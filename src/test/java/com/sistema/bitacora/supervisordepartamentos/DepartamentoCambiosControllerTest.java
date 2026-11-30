package com.sistema.bitacora.supervisordepartamentos;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import com.sistema.bitacora.supervisordepartamentos.DepartamentoCambiosService.CambioEstado;
import com.sistema.bitacora.supervisordepartamentos.DepartamentoCambiosService.Edicion;
import com.sistema.bitacora.supervisordepartamentos.DepartamentoGestionService.DepartamentoVista;

/** Isolated MVC/security/filter tests; NOT real SecurityConfig, login, MariaDB or transactions. */
class DepartamentoCambiosControllerTest {
    private static final String BASE = "/supervisor/api/departamentos/";
    private static final String MAIL = "gestion@example.invalid";
    private AnnotationConfigWebApplicationContext context;
    private DepartamentoCambiosService service;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        SecurityContextHolder.clearContext();
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(IsolatedWeb.class);
        context.refresh();
        service = AopTestUtils.getUltimateTargetObject(context.getBean(DepartamentoCambiosService.class));
        when(service.editar(any(), any())).thenAnswer(call -> {
            Edicion c = call.getArgument(0);
            String key = c.clave() == null || c.clave().isBlank() ? null : c.clave().strip();
            return new DepartamentoVista(c.id(), c.nombre().strip(), key, c.esperado().activo(), c.esperado().cupoMensual());
        });
        when(service.desactivar(any(), any())).thenAnswer(call -> stateResult(call.getArgument(0), false));
        when(service.reactivar(any(), any())).thenAnswer(call -> stateResult(call.getArgument(0), true));
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        // Context and proxy setup may inspect the mock. Clear AFTER initialization, keep stubs.
        clearInvocations(service);
    }
    @AfterEach void close() {
        SecurityContextHolder.clearContext();
        if (context != null) context.close();
    }
    private static DepartamentoVista stateResult(CambioEstado c, boolean active) {
        return new DepartamentoVista(c.id(), c.esperado().nombre(), c.esperado().clave(), active, c.esperado().cupoMensual());
    }
    private static MultiValueMap<String,String> fields(String op) {
        var p = new LinkedMultiValueMap<String,String>();
        p.add("nombreEsperado", "Origen"); p.add("claveEsperadaNula", "false");
        p.add("claveEsperada", "ORI"); p.add("activoEsperado", op.equals("reactivar") ? "false" : "true");
        p.add("cupoEsperado", "4");
        if (op.equals("editar")) { p.add("nombre", "  Nombre nuevo  "); p.add("clave", "  NV  "); }
        return p;
    }
    private static MockHttpServletRequestBuilder request(String id, String op, MultiValueMap<String,String> p) {
        return post(BASE + id + "/" + op).contentType(MediaType.APPLICATION_FORM_URLENCODED).params(p);
    }
    private static MockHttpServletRequestBuilder valid(String op) { return request("87", op, fields(op)); }
    private static Authentication auth(String name, String... roles) {
        var authorities = Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        return UsernamePasswordAuthenticationToken.authenticated(new User(name, "not-a-login", authorities), null, authorities);
    }
    private Authentication manager() { return auth(MAIL,"ADMINISTRADOR","SUPERVISOR","SOLICITANTE"); }
    private MockHttpSession session(Authentication auth) {
        var s = new MockHttpSession(context.getServletContext());
        var saved = SecurityContextHolder.createEmptyContext(); saved.setAuthentication(auth);
        s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,saved);
        return s;
    }
    private MockHttpSession session() { return session(manager()); }
    private void invalid(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request.session(session()).with(csrf())).andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.error").value("Solicitud invalida."));
        verifyNoInteractions(service);
    }

    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5,6,7})
    void everyRoleCombinationOnAllOperations(int mask) throws Exception {
        List<String> roles = new ArrayList<>();
        if ((mask & 1) != 0) roles.add("ADMINISTRADOR");
        if ((mask & 2) != 0) roles.add("SUPERVISOR");
        if ((mask & 4) != 0) roles.add("SOLICITANTE");
        Authentication a = auth(MAIL,roles.toArray(String[]::new));
        boolean accepted = (mask & 3) == 3;
        for (String op : List.of("editar","desactivar","reactivar"))
            mvc.perform(valid(op).session(session(a)).with(csrf())).andExpect(status().is(accepted ? 200 : 403));
        if (accepted) {
            verify(service).editar(any(),same(a)); verify(service).desactivar(any(),same(a));
            verify(service).reactivar(any(),same(a)); verifyNoMoreInteractions(service);
        } else verifyNoInteractions(service);
    }
    @ParameterizedTest @ValueSource(strings={"editar","desactivar","reactivar"})
    void anonymousCannotCallService(String op) throws Exception {
        mvc.perform(valid(op).with(csrf())).andExpect(status().is3xxRedirection()); verifyNoInteractions(service);
    }
    @ParameterizedTest @ValueSource(strings={"editar","desactivar","reactivar"})
    void missingAndInvalidCsrfDenied(String op) throws Exception {
        mvc.perform(valid(op).session(session())).andExpect(status().isForbidden());
        mvc.perform(valid(op).session(session()).with(csrf().useInvalidToken())).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }
    @Test void editValidHeaderCsrfRawCommandAndJson() throws Exception {
        Authentication a = manager();
        mvc.perform(valid("editar").session(session(a)).with(csrf().asHeader()))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(header().doesNotExist("Location"))
            .andExpect(jsonPath("$.id").value(87)).andExpect(jsonPath("$.nombre").value("Nombre nuevo"))
            .andExpect(jsonPath("$.clave").value("NV")).andExpect(jsonPath("$.activo").value(true))
            .andExpect(jsonPath("$.cupoMensual").value(4));
        var captor = ArgumentCaptor.forClass(Edicion.class);
        verify(service).editar(captor.capture(),same(a));
        assertEquals("  Nombre nuevo  ",captor.getValue().nombre());
        assertEquals("  NV  ",captor.getValue().clave());
        assertEquals("Origen",captor.getValue().esperado().nombre());
        assertEquals("ORI",captor.getValue().esperado().clave());
        assertEquals(4,captor.getValue().esperado().cupoMensual());
        verifyNoMoreInteractions(service);
    }
    @ParameterizedTest @ValueSource(strings={"desactivar","reactivar"})
    void stateRoutesOnlyChangeActiveAndPreserveSnapshot(String op) throws Exception {
        mvc.perform(valid(op).session(session()).with(csrf())).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.nombre").value("Origen")).andExpect(jsonPath("$.clave").value("ORI"))
            .andExpect(jsonPath("$.activo").value(op.equals("reactivar")))
            .andExpect(jsonPath("$.cupoMensual").value(4));
        var captor = ArgumentCaptor.forClass(CambioEstado.class);
        if (op.equals("desactivar")) verify(service).desactivar(captor.capture(),any());
        else verify(service).reactivar(captor.capture(),any());
        assertEquals(87L,captor.getValue().id());
        assertEquals(op.equals("desactivar"),captor.getValue().esperado().activo());
        verifyNoMoreInteractions(service);
    }
    @Test void nullKeyMarkerPreservesNull() throws Exception {
        var p = fields("desactivar"); p.set("claveEsperadaNula","true"); p.remove("claveEsperada");
        mvc.perform(request("87","desactivar",p).session(session()).with(csrf())).andExpect(status().isOk())
            .andExpect(jsonPath("$.clave").isEmpty());
        var c = ArgumentCaptor.forClass(CambioEstado.class); verify(service).desactivar(c.capture(),any());
        assertNull(c.getValue().esperado().clave());
    }
    @Test void nonNullEmptyStoredKeyIsNotConvertedToNull() throws Exception {
        var p = fields("desactivar"); p.set("claveEsperada","");
        mvc.perform(request("87","desactivar",p).session(session()).with(csrf())).andExpect(status().isOk());
        var c = ArgumentCaptor.forClass(CambioEstado.class); verify(service).desactivar(c.capture(),any());
        assertEquals("",c.getValue().esperado().clave());
    }
    @Test void snapshotWhitespacePreservedExactly() throws Exception {
        var p = fields("desactivar"); p.set("nombreEsperado"," Origen "); p.set("claveEsperada"," ORI ");
        mvc.perform(request("87","desactivar",p).session(session()).with(csrf())).andExpect(status().isOk());
        var c = ArgumentCaptor.forClass(CambioEstado.class); verify(service).desactivar(c.capture(),any());
        assertEquals(" Origen ",c.getValue().esperado().nombre()); assertEquals(" ORI ",c.getValue().esperado().clave());
    }
    @Test void optionalNewKeyAbsentBecomesNullInCommand() throws Exception {
        var p=fields("editar"); p.remove("clave");
        mvc.perform(request("87","editar",p).session(session()).with(csrf())).andExpect(status().isOk());
        var c=ArgumentCaptor.forClass(Edicion.class); verify(service).editar(c.capture(),any()); assertNull(c.getValue().clave());
    }
    @Test void optionalNewKeyBlankRemainsRawForService() throws Exception {
        var p=fields("editar"); p.set("clave","  ");
        mvc.perform(request("87","editar",p).session(session()).with(csrf())).andExpect(status().isOk());
        var c=ArgumentCaptor.forClass(Edicion.class); verify(service).editar(c.capture(),any()); assertEquals("  ",c.getValue().clave());
    }
    @Test void existingInactiveDepartmentMayBeEditedWithoutReactivation() throws Exception {
        var p=fields("editar"); p.set("activoEsperado","false"); p.set("cupoEsperado","1");
        mvc.perform(request("87","editar",p).session(session()).with(csrf())).andExpect(status().isOk())
            .andExpect(jsonPath("$.activo").value(false)).andExpect(jsonPath("$.cupoMensual").value(1));
    }
    @Test void canonicalLongMaxAccepted() throws Exception {
        mvc.perform(request(Long.toString(Long.MAX_VALUE),"editar",fields("editar")).session(session()).with(csrf()))
            .andExpect(status().isOk());
        var c=ArgumentCaptor.forClass(Edicion.class); verify(service).editar(c.capture(),any());
        assertEquals(Long.MAX_VALUE,c.getValue().id());
    }
    @ParameterizedTest @ValueSource(strings={"0","-1","+1","01"," 1","1 ","1.0","a","9223372036854775808","99999999999999999999"})
    void nonCanonicalOrOverflowIdIs400(String id) throws Exception { invalid(request(id,"editar",fields("editar"))); }
    @ParameterizedTest @ValueSource(strings={"nombreEsperado","claveEsperadaNula","claveEsperada","activoEsperado","cupoEsperado","nombre"})
    void requiredFieldMissingIs400(String field) throws Exception {
        var p=fields("editar"); p.remove(field); invalid(request("87","editar",p));
    }
    @ParameterizedTest @ValueSource(strings={"nombreEsperado","claveEsperadaNula","claveEsperada","activoEsperado","cupoEsperado","nombre","clave"})
    void repeatedBusinessFieldIs400(String field) throws Exception {
        var p=fields("editar"); p.add(field,"extra"); invalid(request("87","editar",p));
    }
    @ParameterizedTest @ValueSource(strings={"id","usuario_id","actor","activo","cupo_mensual","cupoMensual","roles","inesperado","_csrf_fake"})
    void unknownAndMutationFieldsRejected(String field) throws Exception {
        var p=fields("editar"); p.add(field,"1"); invalid(request("87","editar",p));
    }
    @ParameterizedTest @ValueSource(strings={"desactivar","reactivar"})
    void stateRouteRejectsNewNameAndKey(String op) throws Exception {
        for(String field:List.of("nombre","clave")) {
            var p=fields(op); p.add(field,"Otro"); invalid(request("87",op,p));
        }
    }
    @ParameterizedTest @ValueSource(strings={"True","FALSE","1","0","yes"," true",""})
    void booleansMustBeExact(String value) throws Exception {
        for(String field:List.of("activoEsperado","claveEsperadaNula")) {
            var p=fields("editar"); p.set(field,value); invalid(request("87","editar",p));
        }
    }
    @ParameterizedTest @ValueSource(strings={"0","2","04"," 4","4 ","-1",""})
    void quotaSnapshotOnlyOneOrFour(String quota) throws Exception {
        var p=fields("editar"); p.set("cupoEsperado",quota); invalid(request("87","editar",p));
    }
    @Test void nullKeyMarkerRejectsAnyKeyFieldEvenEmpty() throws Exception {
        for(String key:List.of("ORI","")) { var p=fields("editar"); p.set("claveEsperadaNula","true");
            p.set("claveEsperada",key); invalid(request("87","editar",p)); }
    }
    @ParameterizedTest @ValueSource(strings={"nombreEsperado","nombre"})
    void requiredNamesNotBlank(String field) throws Exception {
        var p=fields("editar"); p.set(field,"   "); invalid(request("87","editar",p));
    }
    @Test void textBoundsAndMalformedUnicodeRejected() throws Exception {
        for(String field:List.of("nombre","nombreEsperado","clave","claveEsperada")) {
            var p=fields("editar"); p.set(field,"X".repeat(field.startsWith("clave")?21:101));
            invalid(request("87","editar",p));
            p=fields("editar"); p.set(field,"A"+String.valueOf((char)0)); invalid(request("87","editar",p));
            p=fields("editar"); p.set(field,String.valueOf((char)0xD800)); invalid(request("87","editar",p));
        }
    }
    @Test void unicodeCodepointLimitNotUtf16Length() throws Exception {
        String name=new String(Character.toChars(0x1F600)).repeat(100);
        var p=fields("editar"); p.set("nombre",name);
        mvc.perform(request("87","editar",p).session(session()).with(csrf())).andExpect(status().isOk());
    }
    @ParameterizedTest @ValueSource(strings={"editar","desactivar","reactivar"})
    void anyQueryStringRejectedIncludingEmpty(String op) throws Exception {
        invalid(valid(op).queryParam("extra","1"));
        invalid(valid(op).with(r->{r.setQueryString("");return r;}));
    }
    @ParameterizedTest @ValueSource(strings={"editar","desactivar","reactivar"})
    void jsonIsNotAccepted(String op) throws Exception {
        mvc.perform(post(BASE+"87/"+op).contentType(MediaType.APPLICATION_JSON).content("{}")
            .session(session()).with(csrf())).andExpect(status().isUnsupportedMediaType()); verifyNoInteractions(service);
    }
    @ParameterizedTest @ValueSource(strings={"PUT","PATCH","DELETE","GET"})
    void unsupportedMethodsDoNotInvokeService(String method) throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
            org.springframework.http.HttpMethod.valueOf(method),BASE+"87/editar")
            .session(session()).with(csrf())).andExpect(status().isMethodNotAllowed()); verifyNoInteractions(service);
    }
    @ParameterizedTest @ValueSource(ints={400,403,404,409,401,503})
    void serviceStatusesAreSanitizedAndWhitelisted(int code) throws Exception {
        doThrow(new ResponseStatusException(HttpStatus.valueOf(code),"SQL secret password")).when(service).editar(any(),any());
        int result=List.of(400,403,404,409).contains(code)?code:500;
        mvc.perform(valid("editar").session(session()).with(csrf())).andExpect(status().is(result))
            .andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.error").value(errorText(result)));
        verify(service).editar(any(),any()); verifyNoMoreInteractions(service);
    }
    @Test void integrityFailure409WithoutDatabaseDetails() throws Exception {
        doThrow(new DataIntegrityViolationException("secret SQL constraint")).when(service).desactivar(any(),any());
        mvc.perform(valid("desactivar").session(session()).with(csrf())).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value(errorText(409)));
        verify(service).desactivar(any(),any()); verifyNoMoreInteractions(service);
    }
    @Test void unexpectedFailure500WithoutRetryOrCause() throws Exception {
        doThrow(new IllegalStateException("password=secret")).when(service).reactivar(any(),any());
        mvc.perform(valid("reactivar").session(session()).with(csrf())).andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.error").value(errorText(500)));
        verify(service).reactivar(any(),any()); verifyNoMoreInteractions(service);
    }
    @Test void serviceAccessDenied403() throws Exception {
        doThrow(new AccessDeniedException("private")).when(service).editar(any(),any());
        mvc.perform(valid("editar").session(session()).with(csrf())).andExpect(status().isForbidden())
            .andExpect(jsonPath("$.error").value(errorText(403)));
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5})
    void malformedSuccessIs500AndDoesNotRetry(int variant) throws Exception {
        DepartamentoVista result=variant==0?null:variant==1?new DepartamentoVista(88,"Nombre nuevo","NV",true,4)
            :variant==2?new DepartamentoVista(87,"Nombre nuevo","NV",true,1)
            :variant==3?new DepartamentoVista(87,"Nombre nuevo","NV",false,4)
            :variant==4?new DepartamentoVista(87,"Otro","NV",true,4)
            :new DepartamentoVista(87,"Nombre nuevo","OTHER",true,4);
        doReturn(result).when(service).editar(any(),any());
        mvc.perform(valid("editar").session(session()).with(csrf())).andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.error").value(errorText(500)));
        verify(service).editar(any(),any()); verifyNoMoreInteractions(service);
    }
    @ParameterizedTest @ValueSource(strings={"desactivar","reactivar"})
    void stateResponseCannotChangeTextOrQuotaOrTarget(String op) throws Exception {
        DepartamentoVista bad=new DepartamentoVista(87,"Otro","ORI",op.equals("reactivar"),4);
        if(op.equals("desactivar")) doReturn(bad).when(service).desactivar(any(),any());
        else doReturn(bad).when(service).reactivar(any(),any());
        mvc.perform(valid(op).session(session()).with(csrf())).andExpect(status().isInternalServerError());
    }

    private MockHttpServletRequest directRequest(Authentication saved) {
        var request=new MockHttpServletRequest(); request.setContentType(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
        request.setSession(session(saved));
        fields("editar").forEach((k,v)->request.addParameter(k,v.toArray(String[]::new)));
        return request;
    }
    private void directDenied(MockHttpServletRequest request, Authentication auth) {
        var c=new DepartamentoCambiosController(service);
        assertThrows(AccessDeniedException.class,()->c.editar("87",request,auth));
        assertThrows(AccessDeniedException.class,()->c.desactivar("87",request,auth));
        assertThrows(AccessDeniedException.class,()->c.reactivar("87",request,auth));
        verifyNoInteractions(service);
    }
    @Test void directCallRequiresExistingSessionNoSessionCreated() {
        Authentication a=manager(); SecurityContextHolder.getContext().setAuthentication(a);
        var r=new MockHttpServletRequest(); directDenied(r,a); assertNull(r.getSession(false));
    }
    @Test void differentContextAuthenticationDenied() {
        Authentication a=manager(); SecurityContextHolder.getContext().setAuthentication(manager());
        directDenied(directRequest(a),a);
    }
    @Test void savedSessionDifferentNameDenied() {
        Authentication a=manager(); SecurityContextHolder.getContext().setAuthentication(a);
        directDenied(directRequest(auth("otro@example.invalid","ADMINISTRADOR","SUPERVISOR")),a);
    }
    @Test void savedSessionMissingRequiredRoleDenied() {
        Authentication a=manager(); SecurityContextHolder.getContext().setAuthentication(a);
        directDenied(directRequest(auth(MAIL,"SUPERVISOR")),a);
    }
    @Test void savedSessionMustContainSecurityContextNotString() {
        Authentication a=manager(); SecurityContextHolder.getContext().setAuthentication(a);
        var r=directRequest(a); r.getSession(false).setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,"invalid");
        directDenied(r,a);
    }
    @Test void savedSessionMissingContextDenied() {
        Authentication a=manager(); SecurityContextHolder.getContext().setAuthentication(a);
        var r=directRequest(a);r.getSession(false).removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        directDenied(r,a);
    }
    @Test void anonymousEvenWithBothAuthoritiesDenied() {
        Authentication a=new AnonymousAuthenticationToken("key","anonymousUser",List.of(
            new SimpleGrantedAuthority("ROLE_ADMINISTRADOR"),new SimpleGrantedAuthority("ROLE_SUPERVISOR")));
        SecurityContextHolder.getContext().setAuthentication(a); directDenied(directRequest(a),a);
    }
    @Test void nullAuthDenied() { directDenied(new MockHttpServletRequest(),null); }
    @Test void unauthenticatedDenied() {
        Authentication a=UsernamePasswordAuthenticationToken.unauthenticated(MAIL,"unused");
        SecurityContextHolder.getContext().setAuthentication(a); directDenied(directRequest(a),a);
    }
    @Test void customCsrfParameterParsingUsesActualAttributeNotHardcodedName() {
        // Direct parser/guard test ONLY; CSRF verification itself is tested through the web filter above.
        Authentication a=manager();SecurityContextHolder.getContext().setAuthentication(a);
        var r=directRequest(a);r.setAttribute(CsrfToken.class.getName(),new DefaultCsrfToken("X-CUSTOM","customCsrf","token"));
        r.addParameter("customCsrf","token");
        assertEquals(200,new DepartamentoCambiosController(service).editar("87",r,a).getStatusCode().value());
        verify(service).editar(any(),same(a));
    }
    @Test void duplicateActualCsrfParameterRejectedByParser() {
        Authentication a=manager();SecurityContextHolder.getContext().setAuthentication(a);
        var r=directRequest(a);r.setAttribute(CsrfToken.class.getName(),new DefaultCsrfToken("X-CUSTOM","customCsrf","token"));
        r.addParameter("customCsrf","token","token");
        assertThrows(RuntimeException.class,()->new DepartamentoCambiosController(service).editar("87",r,a));
        verifyNoInteractions(service);
    }
    private static String errorText(int status) {
        return status==400?"Solicitud invalida.":status==403?"Operacion no autorizada."
            :status==404?"Departamento no disponible.":status==409?"No se pudo completar el cambio. Consulta el estado actual."
            :"No se pudo procesar la solicitud.";
    }
    @Configuration(proxyBeanMethods=false) @EnableWebMvc @EnableWebSecurity @EnableMethodSecurity
    static class IsolatedWeb {
        @Bean static DepartamentoCambiosService service() { return mock(DepartamentoCambiosService.class); }
        @Bean static DepartamentoCambiosController controller(DepartamentoCambiosService service) {
            return new DepartamentoCambiosController(service);
        }
        @Bean static SecurityFilterChain web(HttpSecurity http) throws Exception {
            // Synthetic web chain, NOT the real SecurityConfig/ValidacionSesionFilter/JWT configuration.
            http.securityMatcher("/supervisor/**")
                .sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(a->a.requestMatchers("/supervisor/**").hasRole("SUPERVISOR").anyRequest().authenticated())
                .formLogin(f->f.loginPage("/login"));
            return http.build();
        }
    }
}
