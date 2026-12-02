package com.sistema.bitacora.supervisorreportes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.sistema.bitacora.supervisorreportes.HistorialNombramientosReporteService.Datos;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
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
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/** Synthetic WebMVC/filter chain only. No SpringBootTest, real SecurityConfig, DB, login or browser. */
class HistorialNombramientosReporteControllerTest {
    private static final String URL="/supervisor/api/reportes/nombramientos";
    private static final String EMAIL="supervisor.qa@example.invalid";
    private static final byte[] PDF="%PDF-isolated-test".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] XLSX="PK-isolated-test".getBytes(StandardCharsets.US_ASCII);
    private AnnotationConfigWebApplicationContext context;
    private HistorialNombramientosReporteService service;
    private GeneradorReporteHistorialNombramientos generator;
    private MockMvc mvc;
    private Datos data;
    @BeforeEach void setup() throws Exception {
        SecurityContextHolder.clearContext();context=new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());context.register(IsolatedWeb.class);context.refresh();
        service=AopTestUtils.getUltimateTargetObject(context.getBean(HistorialNombramientosReporteService.class));
        generator=AopTestUtils.getUltimateTargetObject(context.getBean(GeneradorReporteHistorialNombramientos.class));
        data=new Datos(List.of());
        doReturn(data).when(service).consultar(any());
        doReturn(PDF).when(generator).pdf(any());doReturn(XLSX).when(generator).excel(any());
        mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();clearInvocations(service,generator);
    }
    @AfterEach void close() {SecurityContextHolder.clearContext();if(context!=null)context.close();}
    private static Authentication auth(String name,String...roles) {
        var granted=Arrays.stream(roles).map(r->new SimpleGrantedAuthority("ROLE_"+r)).toList();
        return UsernamePasswordAuthenticationToken.authenticated(new User(name,"not-a-login",granted),null,granted);
    }
    private Authentication supervisor() {return auth(EMAIL,"SUPERVISOR");}
    private MockHttpSession session(Authentication a) {
        var s=new MockHttpSession(context.getServletContext());var c=SecurityContextHolder.createEmptyContext();c.setAuthentication(a);
        s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,c);return s;
    }
    private MockHttpSession session() {return session(supervisor());}
    private static MockHttpServletRequestBuilder request(String format) {return get(URL).param("formato",format);}
    private void invalid(MockHttpServletRequestBuilder builder) throws Exception {
        mvc.perform(builder.session(session())).andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control","no-store, private"))
                .andExpect(jsonPath("$.error").value(message(400))).andExpect(header().doesNotExist("Content-Disposition"));
        verifyNoInteractions(service,generator);
    }
    @ParameterizedTest @ValueSource(strings={"pdf","xlsx"})
    void authorizedDownloadWithFixedNameAndPrivateHeaders(String format) throws Exception {
        Authentication a=supervisor();byte[] bytes=format.equals("pdf")?PDF:XLSX;
        String type=format.equals("pdf")?"application/pdf":"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        mvc.perform(request(format).session(session(a))).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(type)).andExpect(content().bytes(bytes))
                .andExpect(header().string("Content-Disposition","attachment; filename=\"historial_nombramientos."+format+"\""))
                .andExpect(header().string("Cache-Control","no-store, private"))
                .andExpect(header().string("X-Content-Type-Options","nosniff"))
                .andExpect(header().string("Content-Length",Integer.toString(bytes.length)))
                .andExpect(header().string("Pragma","no-cache")).andExpect(header().string("Expires","0"))
                .andExpect(result->assertTrue(result.getResponse().getHeaders("Vary").stream()
                        .flatMap(v->Arrays.stream(v.split(","))).map(String::trim).anyMatch("Cookie"::equalsIgnoreCase)));
        verify(service).consultar(same(a));
        if(format.equals("pdf"))verify(generator).pdf(same(data));else verify(generator).excel(same(data));
        verifyNoMoreInteractions(service,generator);
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5,6,7})
    void supervisorRoleIndependentOfAdministrator(int mask) throws Exception {
        List<String> roles=new ArrayList<>();if((mask&1)!=0)roles.add("ADMINISTRADOR");
        if((mask&2)!=0)roles.add("SUPERVISOR");if((mask&4)!=0)roles.add("SOLICITANTE");
        Authentication a=auth(EMAIL,roles.toArray(String[]::new));boolean allowed=(mask&2)!=0;
        mvc.perform(request("pdf").session(session(a))).andExpect(status().is(allowed?200:403));
        if(allowed){verify(service).consultar(same(a));verify(generator).pdf(same(data));}
        else verifyNoInteractions(service,generator);
    }
    @Test void anonymousDoesNotGenerateReport() throws Exception {
        mvc.perform(request("pdf")).andExpect(status().is3xxRedirection());verifyNoInteractions(service,generator);
    }
    @Test void readOnlyGetNeedsNoCsrf() throws Exception {mvc.perform(request("pdf").session(session())).andExpect(status().isOk());}
    @Test void missingFormatRejected() throws Exception {invalid(get(URL));}
    @Test void repeatedFormatRejected() throws Exception {invalid(request("pdf").param("formato","xlsx"));}
    @Test void repeatedIdenticalFormatAlsoRejected() throws Exception {invalid(request("pdf").param("formato","pdf"));}
    @ParameterizedTest @ValueSource(strings={"mes","departamentoId","usuario_id","actor","estado","desde","_csrf","extra"})
    void anyAdditionalParameterRejected(String field) throws Exception {invalid(request("pdf").param(field,"1"));}
    @ParameterizedTest @ValueSource(strings={"","PDF","csv","xls","xlsx ","../pdf","pdf\r\nX-Test:1"})
    void exactFormatsOnly(String value) throws Exception {invalid(request(value));}
    @ParameterizedTest @ValueSource(strings={"POST","PUT","PATCH","DELETE"})
    void mutationMethodsNotMapped(String method) throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(HttpMethod.valueOf(method),URL)
                .param("formato","pdf").session(session()).with(csrf())).andExpect(status().isMethodNotAllowed());
        verifyNoInteractions(service,generator);
    }
    @ParameterizedTest @ValueSource(ints={400,403,409,401,404,500,503})
    void serviceErrorDetailsAreNotDisclosed(int code) throws Exception {
        doThrow(new ResponseStatusException(HttpStatus.valueOf(code),"secret SQL password")).when(service).consultar(any());
        int expected=List.of(400,403,409).contains(code)?code:503;
        mvc.perform(request("pdf").session(session())).andExpect(status().is(expected))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value(message(expected)))
                .andExpect(header().doesNotExist("Content-Disposition"))
                .andExpect(header().string("Cache-Control","no-store, private"));verifyNoInteractions(generator);
    }
    @Test void databaseRevocationStopsGeneration() throws Exception {
        doThrow(new AccessDeniedException("private reason")).when(service).consultar(any());
        mvc.perform(request("pdf").session(session())).andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value(message(403)));
        verifyNoInteractions(generator);
    }
    @ParameterizedTest @ValueSource(strings={"pdf","xlsx"})
    void generatorIOExceptionHasNoPartialAttachment(String format) throws Exception {
        if(format.equals("pdf"))doThrow(new IOException("private font path")).when(generator).pdf(any());
        else doThrow(new IOException("private output")).when(generator).excel(any());
        mvc.perform(request(format).session(session())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(message(409))).andExpect(header().doesNotExist("Content-Disposition"))
                .andExpect(header().string("Cache-Control","no-store, private"))
                .andExpect(header().string("X-Content-Type-Options","nosniff"))
                .andExpect(result->assertTrue(result.getResponse().getHeaders("Vary").stream()
                        .flatMap(v->Arrays.stream(v.split(","))).map(String::trim).anyMatch("Cookie"::equalsIgnoreCase)));
    }
    @Test void malformedGeneratorDataSanitized() throws Exception {
        doThrow(new IllegalArgumentException("private glyph")).when(generator).pdf(any());
        mvc.perform(request("pdf").session(session())).andExpect(status().isConflict()).andExpect(jsonPath("$.error").value(message(409)));
    }
    @Test void unexpectedFailureSanitized503() throws Exception {
        doThrow(new IllegalStateException("password=secret")).when(service).consultar(any());
        mvc.perform(request("pdf").session(session())).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value(message(503)));verifyNoInteractions(generator);
    }
    @Test void nullDataNotSentToGenerator() throws Exception {
        doReturn(null).when(service).consultar(any());
        mvc.perform(request("pdf").session(session())).andExpect(status().isServiceUnavailable());verifyNoInteractions(generator);
    }
    @Test void emptyByteArrayNotDownloaded() throws Exception {
        doReturn(new byte[0]).when(generator).pdf(any());
        mvc.perform(request("pdf").session(session())).andExpect(status().isServiceUnavailable()).andExpect(header().doesNotExist("Content-Disposition"));
    }
    @Test void nullByteArrayNotDownloaded() throws Exception {
        doReturn(null).when(generator).excel(any());
        mvc.perform(request("xlsx").session(session())).andExpect(status().isServiceUnavailable()).andExpect(header().doesNotExist("Content-Disposition"));
    }
    private HistorialNombramientosReporteController direct() {return new HistorialNombramientosReporteController(service,generator);}
    private MockHttpServletRequest directRequest(Authentication saved) {
        var r=new MockHttpServletRequest();r.setSession(session(saved));r.addParameter("formato","pdf");return r;
    }
    @Test void noSessionMeansNoStatelessTokenAccessAndNoSessionCreated() {
        Authentication a=supervisor();SecurityContextHolder.getContext().setAuthentication(a);var r=new MockHttpServletRequest();
        assertThrows(AccessDeniedException.class,()->direct().descargar(r,a));assertNull(r.getSession(false));verifyNoInteractions(service,generator);
    }
    @Test void currentAuthenticationMustBeSameContextInstance() {
        Authentication a=supervisor();SecurityContextHolder.getContext().setAuthentication(supervisor());
        assertThrows(AccessDeniedException.class,()->direct().descargar(directRequest(a),a));verifyNoInteractions(service,generator);
    }
    @Test void savedSessionIdentityMustMatch() {
        Authentication a=supervisor();SecurityContextHolder.getContext().setAuthentication(a);
        assertThrows(AccessDeniedException.class,()->direct().descargar(directRequest(auth("other@example.invalid","SUPERVISOR")),a));verifyNoInteractions(service,generator);
    }
    @Test void savedSessionMustHaveSupervisorRole() {
        Authentication a=supervisor();SecurityContextHolder.getContext().setAuthentication(a);
        assertThrows(AccessDeniedException.class,()->direct().descargar(directRequest(auth(EMAIL,"ADMINISTRADOR")),a));verifyNoInteractions(service,generator);
    }
    @Test void missingSavedContextDenied() {
        Authentication a=supervisor();SecurityContextHolder.getContext().setAuthentication(a);var r=directRequest(a);
        r.getSession(false).removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertThrows(AccessDeniedException.class,()->direct().descargar(r,a));verifyNoInteractions(service,generator);
    }
    @Test void forgedAnonymousAuthorityDenied() {
        Authentication a=new AnonymousAuthenticationToken("key","anonymousUser",List.of(new SimpleGrantedAuthority("ROLE_SUPERVISOR")));
        SecurityContextHolder.getContext().setAuthentication(a);
        assertThrows(AccessDeniedException.class,()->direct().descargar(directRequest(a),a));verifyNoInteractions(service,generator);
    }
    private static String message(int code) {
        return code==400?"Solicitud de reporte invalida.":code==403?"Operacion no autorizada.":code==409
                ?"No se pudo generar un reporte completo y confiable.":"El reporte no esta disponible en este momento.";
    }
    @Configuration(proxyBeanMethods=false) @EnableWebMvc @EnableWebSecurity @EnableMethodSecurity
    static class IsolatedWeb {
        @Bean static HistorialNombramientosReporteService service(){return mock(HistorialNombramientosReporteService.class);}
        @Bean static GeneradorReporteHistorialNombramientos generator(){return mock(GeneradorReporteHistorialNombramientos.class);}
        @Bean static HistorialNombramientosReporteController controller(HistorialNombramientosReporteService s,GeneradorReporteHistorialNombramientos g){return new HistorialNombramientosReporteController(s,g);}
        @Bean static SecurityFilterChain web(HttpSecurity http) throws Exception {
            http.securityMatcher("/supervisor/**").sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                    .authorizeHttpRequests(a->a.requestMatchers("/supervisor/**").hasRole("SUPERVISOR").anyRequest().authenticated())
                    .formLogin(f->f.loginPage("/login"));return http.build();
        }
    }
}
