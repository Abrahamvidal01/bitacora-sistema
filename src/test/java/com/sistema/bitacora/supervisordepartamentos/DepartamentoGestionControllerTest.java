package com.sistema.bitacora.supervisordepartamentos;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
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
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/**
 * Static, unexecuted proposal. Isolated MVC + method-security + web CSRF chain.
 * Does not import real SecurityConfig, log in, start Boot, or connect to a DB.
 * Passing these tests would not prove real HTTP/DB, rollback or concurrency.
 */
class DepartamentoGestionControllerTest {
    private static final String PATH = "/supervisor/api/departamentos";
    private static final String NAME = "  Investigación  ";
    private static final String KEY = "  INV  ";
    private static final DepartamentoGestionService.DepartamentoVista CREATED =
            new DepartamentoGestionService.DepartamentoVista(23L, "Investigación", "INV", true, 1);
    private AnnotationConfigWebApplicationContext context;
    private DepartamentoGestionService service;
    private MockMvc mvc;

    @BeforeEach
    void preparar() {
        SecurityContextHolder.clearContext();
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(SoloMvcSeguridad.class);
        context.refresh();
        service = AopTestUtils.getUltimateTargetObject(
                context.getBean(DepartamentoGestionService.class));
        when(service.listar(any())).thenReturn(List.of(CREATED));
        when(service.alta(any(), any())).thenReturn(CREATED);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        // Clear lifecycle calls AFTER all initialization; preserve the stubs above.
        clearInvocations(service);
    }

    @AfterEach
    void cerrar() {
        SecurityContextHolder.clearContext();
        if (context != null) context.close();
    }

    record RoleCase(List<String> roles, boolean accepted) { }

    static Stream<RoleCase> roleCases() {
        return IntStream.range(0, 8).mapToObj(mask -> {
            List<String> roles = new ArrayList<>();
            if ((mask & 1) != 0) roles.add("ADMINISTRADOR");
            if ((mask & 2) != 0) roles.add("SUPERVISOR");
            if ((mask & 4) != 0) roles.add("SOLICITANTE");
            return new RoleCase(List.copyOf(roles), (mask & 3) == 3);
        });
    }

    @ParameterizedTest
    @MethodSource("roleCases")
    void ochoCombinacionesEnGetYPostExigenAmbosRoles(RoleCase item) throws Exception {
        Authentication auth = auth("person@example.org", item.roles().toArray(String[]::new));
        mvc.perform(get(PATH).session(session(auth)))
                .andExpect(status().is(item.accepted() ? 200 : 403));
        mvc.perform(valid().session(session(auth)).with(csrf()))
                .andExpect(status().is(item.accepted() ? 201 : 403));
        if (item.accepted()) {
            verify(service).listar(same(auth));
            verify(service).alta(any(), same(auth));
            verifyNoMoreInteractions(service);
        } else verifyNoInteractions(service);
    }

    @Test
    void anonimoNoInvocaServicio() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().is3xxRedirection());
        mvc.perform(valid().with(csrf())).andExpect(status().is3xxRedirection());
        verifyNoInteractions(service);
    }

    @Test
    void csrfAusenteOInvalidoEs403SinLlamadas() throws Exception {
        mvc.perform(valid().session(privilegedSession())).andExpect(status().isForbidden());
        mvc.perform(valid().session(privilegedSession()).with(csrf().useInvalidToken()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void csrfValidoAltaUnaSolaVezConDtoYCamposCrudosSinLocation() throws Exception {
        Authentication auth = auth("person@example.org", "ADMINISTRADOR", "SUPERVISOR");
        mvc.perform(valid().session(session(auth)).with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("Location"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").value(23))
                .andExpect(jsonPath("$.nombre").value("Investigación"))
                .andExpect(jsonPath("$.clave").value("INV"))
                .andExpect(jsonPath("$.activo").value(true))
                .andExpect(jsonPath("$.cupoMensual").value(1));
        ArgumentCaptor<DepartamentoGestionService.AltaDepartamento> command =
                ArgumentCaptor.forClass(DepartamentoGestionService.AltaDepartamento.class);
        verify(service).alta(command.capture(), same(auth));
        assertEquals(NAME, command.getValue().nombre());
        assertEquals(KEY, command.getValue().clave());
        verifyNoMoreInteractions(service);
    }

    @Test
    void catalogoConservaCuatroFilasActivasInactivasYCuposSinMutar() throws Exception {
        var rows = List.of(
                new DepartamentoGestionService.DepartamentoVista(1, "A", null, true, 1),
                new DepartamentoGestionService.DepartamentoVista(2, "B", "B", false, 1),
                new DepartamentoGestionService.DepartamentoVista(3, "C", "C", true, 4),
                new DepartamentoGestionService.DepartamentoVista(4, "D", "D", false, 4));
        when(service.listar(any())).thenReturn(rows);
        mvc.perform(get(PATH).session(privilegedSession()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].nombre").value("A"))
                .andExpect(jsonPath("$[0].clave").isEmpty())
                .andExpect(jsonPath("$[0].activo").value(true))
                .andExpect(jsonPath("$[1].activo").value(false))
                .andExpect(jsonPath("$[1].cupoMensual").value(1))
                .andExpect(jsonPath("$[2].cupoMensual").value(4))
                .andExpect(jsonPath("$[3].activo").value(false))
                .andExpect(jsonPath("$[3].cupoMensual").value(4));
        verify(service).listar(any());
        verifyNoMoreInteractions(service);
    }

    @Test
    void claveAusenteLlegaNullYCsrfPuedeIrEnCabecera() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("nombre", NAME).session(privilegedSession()).with(csrf().asHeader()))
                .andExpect(status().isCreated());
        var command = ArgumentCaptor.forClass(DepartamentoGestionService.AltaDepartamento.class);
        verify(service).alta(command.capture(), any());
        assertNull(command.getValue().clave());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void claveVaciaOBlancaSeEntregaSinNormalizar(String raw) throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("nombre", NAME).param("clave", raw)
                .session(privilegedSession()).with(csrf())).andExpect(status().isCreated());
        var command = ArgumentCaptor.forClass(DepartamentoGestionService.AltaDepartamento.class);
        verify(service).alta(command.capture(), any());
        assertEquals(raw, command.getValue().clave());
    }

    @ParameterizedTest
    @ValueSource(strings = {"activo", "cupoMensual", "cupo_mensual", "actor", "actorId",
            "actorid", "id", "authentication", "roles", "clave[]", "nombre[]", "otro"})
    void rechazaCamposFueraDeContrato(String key) throws Exception {
        invalid(valid().param(key, "SECRET_MARKER"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"nombre", "clave"})
    void rechazaEscalaresRepetidos(String key) throws Exception {
        invalid(valid().param(key, "SECRET_MARKER"));
    }

    @Test
    void rechazaCsrfRepetidoAunqueCabeceraSeaValida() throws Exception {
        mvc.perform(valid().param("_csrf", "x", "y").session(privilegedSession())
                .with(csrf().asHeader())).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void nombreAusenteOVacioEs400() throws Exception {
        invalid(post(PATH).contentType(MediaType.APPLICATION_FORM_URLENCODED));
        invalid(post(PATH).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("nombre", ""));
    }

    @Test
    void postNoAceptaQueryYGetNoAceptaQueryNiParametros() throws Exception {
        invalid(valid().queryParam("nombre", "SECRET_MARKER"));
        invalid(get(PATH).queryParam("clave", "SECRET_MARKER"));
        invalid(get(PATH).param("nombre", "SECRET_MARKER"));
        invalid(get(PATH).with(request -> { request.setQueryString(""); return request; }));
    }

    @Test
    void jsonEs415ConSesionYCsrfValidos() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                .content("{\"nombre\":\"SECRET_MARKER\"}")
                .session(privilegedSession()).with(csrf()))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(service);
    }

    @Test
    void putPatchDeleteNoEstanImplementadosConCsrfValido() throws Exception {
        for (var request : List.of(put(PATH), patch(PATH), delete(PATH))) {
            mvc.perform(request.session(privilegedSession()).with(csrf()))
                    .andExpect(status().isMethodNotAllowed());
        }
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 403, 409, 422, 503})
    void statusDelServicioNoFiltraRazonNiCausa(int code) throws Exception {
        when(service.alta(any(), any())).thenThrow(new ResponseStatusException(
                HttpStatus.valueOf(code), "SECRET_MARKER", new IllegalStateException("SECRET_MARKER")));
        safeServiceFailure(code == 400 || code == 403 || code == 409 ? code : 500);
    }

    @Test
    void integridadEs409GenericoNoAseguraDuplicado() throws Exception {
        when(service.alta(any(), any())).thenThrow(new DataIntegrityViolationException("SECRET_MARKER"));
        safeServiceFailure(409);
    }

    @Test
    void accesoDenegadoExplicitoEs403SinCausa() throws Exception {
        when(service.alta(any(), any())).thenThrow(new AccessDeniedException("SECRET_MARKER"));
        safeServiceFailure(403);
    }

    @Test
    void runtimeEs500SinReintento() throws Exception {
        when(service.alta(any(), any())).thenThrow(new IllegalStateException("SECRET_MARKER"));
        safeServiceFailure(500);
    }

    @Test
    void retornoNullEs500SinAfirmarRollback() throws Exception {
        when(service.alta(any(), any())).thenReturn(null);
        safeServiceFailure(500);
    }

    @Test
    void retornoConIdNoPositivoEs500() throws Exception {
        when(service.alta(any(), any())).thenReturn(
                new DepartamentoGestionService.DepartamentoVista(0, "A", null, true, 1));
        safeServiceFailure(500);
    }

    @Test
    void falloDeListadoTambienEsGenericoYNoStore() throws Exception {
        when(service.listar(any())).thenThrow(new IllegalStateException("SECRET_MARKER"));
        mvc.perform(get(PATH).session(privilegedSession())).andExpect(status().isInternalServerError())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(errorBody(500)));
        verify(service).listar(any());
        verifyNoMoreInteractions(service);
    }

    @Test
    void guardiaDirectaNoCreaSesion() {
        Authentication auth = auth("person@example.org", "ADMINISTRADOR", "SUPERVISOR");
        SecurityContextHolder.getContext().setAuthentication(auth);
        var request = new MockHttpServletRequest();
        denied(request, auth);
        assertNull(request.getSession(false));
    }

    @Test
    void guardiaDirectaRechazaContextoAusenteInvalidoOtroActorORolInsuficiente() {
        Authentication auth = auth("person@example.org", "ADMINISTRADOR", "SUPERVISOR");
        SecurityContextHolder.getContext().setAuthentication(auth);
        var invalid = new MockHttpSession(context.getServletContext());
        invalid.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, "not-context");
        for (var saved : List.of(new MockHttpSession(context.getServletContext()), invalid,
                session(auth("other@example.org", "ADMINISTRADOR", "SUPERVISOR")),
                session(auth("person@example.org", "SUPERVISOR")))) {
            var request = new MockHttpServletRequest();
            request.setSession(saved);
            denied(request, auth);
        }
    }

    @Test
    void guardiaDirectaRechazaDiferenteObjetoEnContextoActualYAnonimo() {
        Authentication auth = auth("person@example.org", "ADMINISTRADOR", "SUPERVISOR");
        var request = new MockHttpServletRequest();
        request.setSession(session(auth));
        SecurityContextHolder.getContext().setAuthentication(
                auth("person@example.org", "ADMINISTRADOR", "SUPERVISOR"));
        denied(request, auth);
        Authentication anonymous = new AnonymousAuthenticationToken("test", "anonymousUser", List.of(
                new SimpleGrantedAuthority("ROLE_ADMINISTRADOR"), new SimpleGrantedAuthority("ROLE_SUPERVISOR")));
        SecurityContextHolder.getContext().setAuthentication(anonymous);
        request.setSession(session(anonymous));
        denied(request, anonymous);
        SecurityContextHolder.clearContext();
        denied(request, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"principal", "nombre", "authorities", "authenticated"})
    void guardiaDirectaRechazaAutenticacionIncompleta(String missing) {
        Authentication auth = mock(Authentication.class);
        when(auth.isAuthenticated()).thenReturn(!"authenticated".equals(missing));
        when(auth.getPrincipal()).thenReturn("principal".equals(missing) ? null : "person@example.org");
        when(auth.getName()).thenReturn("nombre".equals(missing) ? " " : "person@example.org");
        if (!"authorities".equals(missing)) {
            doReturn(List.of(new SimpleGrantedAuthority("ROLE_ADMINISTRADOR"),
                    new SimpleGrantedAuthority("ROLE_SUPERVISOR"))).when(auth).getAuthorities();
        } else doReturn(null).when(auth).getAuthorities();
        SecurityContextHolder.getContext().setAuthentication(auth);
        var request = new MockHttpServletRequest();
        request.setSession(session(auth));
        denied(request, auth);
    }

    private void denied(MockHttpServletRequest request, Authentication auth) {
        var controller = new DepartamentoGestionController(service);
        assertThrows(AccessDeniedException.class, () -> controller.listar(request, auth));
        assertThrows(AccessDeniedException.class, () -> controller.alta(request, auth));
        verifyNoInteractions(service);
    }

    private void invalid(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request.session(privilegedSession()).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(errorBody(400)));
        verifyNoInteractions(service);
    }

    private void safeServiceFailure(int status) throws Exception {
        mvc.perform(valid().session(privilegedSession()).with(csrf()))
                .andExpect(status().is(status))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().string(errorBody(status)));
        verify(service).alta(any(), any());
        verifyNoMoreInteractions(service);
    }

    private static String errorBody(int status) {
        String message = status == 400 ? "Solicitud invalida."
                : status == 403 ? "Operacion no autorizada."
                : status == 409 ? "No se pudo completar el registro."
                : "No se pudo procesar la solicitud.";
        return "{\"error\":\"" + message + "\"}";
    }

    private MockHttpSession privilegedSession() {
        return session(auth("person@example.org", "ADMINISTRADOR", "SUPERVISOR"));
    }

    private MockHttpSession session(Authentication auth) {
        var session = new MockHttpSession(context.getServletContext());
        var saved = SecurityContextHolder.createEmptyContext();
        saved.setAuthentication(auth);
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, saved);
        return session;
    }

    private static Authentication auth(String name, String... roles) {
        var authorities = Arrays.stream(roles)
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList();
        return UsernamePasswordAuthenticationToken.authenticated(
                new User(name, "test-only-not-a-login", authorities), null, authorities);
    }

    private static MockHttpServletRequestBuilder valid() {
        return post(PATH).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("nombre", NAME).param("clave", KEY);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @EnableMethodSecurity
    static class SoloMvcSeguridad {
        @Bean
        static DepartamentoGestionService service() { return mock(DepartamentoGestionService.class); }

        @Bean
        static DepartamentoGestionController controller(DepartamentoGestionService service) {
            return new DepartamentoGestionController(service);
        }

        @Bean
        static SecurityFilterChain webAislada(HttpSecurity http) throws Exception {
            // Deliberately NOT the real SecurityConfig/ValidacionSesionFilter/JWT chain.
            // Default CSRF remains enabled for the web session route.
            http.securityMatcher("/supervisor/**")
                    .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                    .authorizeHttpRequests(auth -> auth.requestMatchers("/supervisor/**")
                            .hasRole("SUPERVISOR").anyRequest().authenticated())
                    .formLogin(form -> form.loginPage("/login"));
            return http.build();
        }
    }
}
