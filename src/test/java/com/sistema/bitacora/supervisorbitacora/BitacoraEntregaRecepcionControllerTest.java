package com.sistema.bitacora.supervisorbitacora;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sistema.bitacora.supervisorbitacora.BitacoraEntregaRecepcionService.Registro;
import com.sistema.bitacora.supervisorbitacora.BitacoraEntregaRecepcionService.Resultado;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.RememberMeAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

// Servicio simulado; MockMvc standalone no carga la cadena de filtros de producción ni una BD.
class BitacoraEntregaRecepcionControllerTest {
    private static final long ID = 42;
    private static final String RUTA = "/supervisor/api/bitacora-entrega-recepcion/42";
    private static final String HORA_ISO = "2026-12-04T09:08:07";
    private static final LocalDateTime HORA = LocalDateTime.parse(HORA_ISO);
    private static final String CONDICIONES = "Espacio limpio";
    private static final String DETALLE_INTERNO = "dato-interno-no-exponer";
    private static final String CUENTA = "supervisor@example.test";
    private static final List<SimpleGrantedAuthority> ROL_SUP =
            List.of(new SimpleGrantedAuthority("ROLE_SUPERVISOR"));
    private static final CsrfToken CSRF = new DefaultCsrfToken("X-CSRF-TOKEN", "csrfWeb", "valor-de-prueba");
    private static final String CLAVE_SESION = HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;

    private BitacoraEntregaRecepcionService servicio;
    private BitacoraEntregaRecepcionController controlador;
    private MockMvc mvc;
    private Authentication auth;

    @BeforeEach
    void preparar() {
        servicio = mock(BitacoraEntregaRecepcionService.class);
        controlador = new BitacoraEntregaRecepcionController(servicio);
        mvc = MockMvcBuilders.standaloneSetup(controlador).build();
        auth = identidad(CUENTA, "ROLE_SUPERVISOR");
        SecurityContextHolder.setContext(contexto(auth));
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void entregaDelegaSoloElComandoDeEntregaYConservaLaIdentidad() {
        var solicitud = formulario();
        solicitud.addParameter("materialesEscuela", "2 mesas");
        solicitud.addParameter("materialesRequisicion", "1 cable");
        solicitud.addParameter(CSRF.getParameterName(), CSRF.getToken());
        var registro = new Registro(HORA, CONDICIONES, "2 mesas", "1 cable");
        var resultado = new Resultado(ID, "ENTREGADA", HORA);
        when(servicio.registrarEntrega(eq(ID), eq(registro), same(auth))).thenReturn(resultado);

        var respuesta = controlador.entrega("42", solicitud, auth);

        assertEquals(HttpStatus.OK, respuesta.getStatusCode());
        assertEquals("no-store", respuesta.getHeaders().getCacheControl());
        assertEquals(resultado, respuesta.getBody());
        verify(servicio).registrarEntrega(eq(ID), eq(registro), same(auth));
        verifyNoMoreInteractions(servicio);
    }

    @Test
    void devolucionDelegaSoloARecepcionConMinutosYOpcionalesAusentes() {
        var solicitud = formulario();
        solicitud.setParameter("horaReal", "2026-12-04T09:08");
        LocalDateTime hora = HORA.withSecond(0);
        var registro = new Registro(hora, CONDICIONES, null, null);
        var resultado = new Resultado(ID, "RECIBIDA", hora);
        when(servicio.registrarRecepcion(eq(ID), eq(registro), same(auth))).thenReturn(resultado);

        var respuesta = controlador.devolucion("42", solicitud, auth);

        assertEquals(HttpStatus.OK, respuesta.getStatusCode());
        assertEquals(resultado, respuesta.getBody());
        verify(servicio).registrarRecepcion(eq(ID), eq(registro), same(auth));
        verifyNoMoreInteractions(servicio);
    }

    @Test
    void rechazaAnonimoAusenteNoAutenticadoRecordadoYAdministradorSinRolSupervisor() {
        assertThrows(AccessDeniedException.class, () -> controlador.entrega("42", formulario(), null));
        var anonimo = new AnonymousAuthenticationToken("test", "anonymousUser", ROL_SUP);
        var recordado = new RememberMeAuthenticationToken("test", CUENTA, ROL_SUP);
        var noAutenticado = UsernamePasswordAuthenticationToken.unauthenticated(CUENTA, "");
        var soloAdmin = identidad(CUENTA, "ROLE_ADMINISTRADOR");
        for (Authentication identidad : List.of(anonimo, recordado, noAutenticado, soloAdmin)) {
            SecurityContextHolder.setContext(contexto(identidad));
            var solicitud = formulario();
            solicitud.setSession(sesion(identidad));
            assertThrows(AccessDeniedException.class, () -> controlador.devolucion("42", solicitud, identidad));
        }
        verifyNoInteractions(servicio);
    }

    @Test
    void rechazaSesionAusenteIdentidadDistintaPermisosRetiradosYCredencialFueraDelContexto() {
        var solicitud = formulario();
        solicitud.setSession(null);
        assertThrows(AccessDeniedException.class, () -> controlador.entrega("42", solicitud, auth));
        assertNull(solicitud.getSession(false));
        solicitud.setSession(new MockHttpSession());
        assertThrows(AccessDeniedException.class, () -> controlador.entrega("42", solicitud, auth));
        solicitud.setSession(sesion(identidad("otra@example.test", "ROLE_SUPERVISOR")));
        assertThrows(AccessDeniedException.class, () -> controlador.entrega("42", solicitud, auth));
        solicitud.setSession(sesion(identidad(CUENTA, "ROLE_ADMINISTRADOR")));
        assertThrows(AccessDeniedException.class, () -> controlador.entrega("42", solicitud, auth));
        solicitud.setSession(sesion(auth));
        var fueraDelContexto = identidad(CUENTA, "ROLE_SUPERVISOR");
        assertThrows(AccessDeniedException.class, () -> controlador.entrega("42", solicitud, fueraDelContexto));
        verifyNoInteractions(servicio);
    }

    @Test
    void rechazaFaltaDeMetadatosCsrfSinPretenderValidarElTokenEnMvc() throws Exception {
        mvc.perform(post(RUTA + "/entrega").principal(auth).session(sesion(auth))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("horaReal", HORA_ISO).param("condicionesEspacio", CONDICIONES))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.mensaje").value("Acceso no autorizado."));
        verifyNoInteractions(servicio);
    }

    @Test
    void rechazaParametrosDesconocidosDuplicadosYCualquierQuery() throws Exception {
        for (String desconocido : List.of("actorId", "solicitudId", "estado", "_csrf", "_method")) {
            mvc.perform(postFormulario("/entrega").param(desconocido, "un-valor"))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(postFormulario("/devolucion").param("horaReal", HORA_ISO))
                .andExpect(status().isBadRequest());
        mvc.perform(postFormulario("/devolucion").param("materialesEscuela", "mesa", "silla"))
                .andExpect(status().isBadRequest());
        mvc.perform(postFormulario("/entrega").param(CSRF.getParameterName(), "uno", "dos"))
                .andExpect(status().isBadRequest());
        mvc.perform(postFormulario("/entrega").queryParam("materialesEscuela", "mesa"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(servicio);
    }

    @Test
    void rechazaIdsHorasYObservacionesInvalidosSinDespachar() throws Exception {
        for (String id : List.of("0", "-1", "001", "9223372036854775808")) {
            mvc.perform(formularioMvc(post("/supervisor/api/bitacora-entrega-recepcion/{id}/entrega", id))
                            .param("horaReal", HORA_ISO).param("condicionesEspacio", CONDICIONES))
                    .andExpect(status().isBadRequest());
        }
        for (String hora : List.of("", "2026-02-30T09:08:07", "2026-12-04T24:00", HORA_ISO + "Z", HORA_ISO + ".100")) {
            mvc.perform(formularioMvc(post(RUTA + "/entrega")).param("horaReal", hora)
                            .param("condicionesEspacio", CONDICIONES))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(formularioMvc(post(RUTA + "/entrega")).param("horaReal", HORA_ISO))
                .andExpect(status().isBadRequest());
        mvc.perform(formularioMvc(post(RUTA + "/entrega")).param("horaReal", HORA_ISO)
                        .param("condicionesEspacio", " \t"))
                .andExpect(status().isBadRequest());
        mvc.perform(postFormulario("/devolucion").param("materialesRequisicion", "a".repeat(1001)))
                .andExpect(status().isBadRequest());
        mvc.perform(postFormulario("/devolucion").param("materialesRequisicion", "a" + (char) 0 + "b"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(servicio);
    }

    @Test
    void lasRutasNoAceptanLecturasNiJson() throws Exception {
        mvc.perform(get(RUTA + "/entrega")).andExpect(status().isMethodNotAllowed());
        mvc.perform(get(RUTA + "/devolucion")).andExpect(status().isMethodNotAllowed());
        mvc.perform(post(RUTA + "/devolucion").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(servicio);
    }

    @Test
    void traduceErroresDeServicioSinRevelarDetallesNiExistencia() throws Exception {
        when(servicio.registrarEntrega(eq(ID), any(Registro.class), same(auth)))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, DETALLE_INTERNO))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, DETALLE_INTERNO))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, DETALLE_INTERNO))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, DETALLE_INTERNO));
        mvc.perform(postFormulario("/entrega")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.resultadoIncierto").value(false));
        for (int intento = 0; intento < 2; intento++) {
            mvc.perform(postFormulario("/entrega")).andExpect(status().isNotFound())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.mensaje").value("Reserva no disponible."))
                    .andExpect(jsonPath("$.resultadoIncierto").value(false))
                    .andExpect(respuesta -> assertFalse(respuesta.getResponse().getContentAsString().contains(DETALLE_INTERNO)));
        }
        mvc.perform(postFormulario("/entrega")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.resultadoIncierto").value(false))
                .andExpect(respuesta -> assertFalse(respuesta.getResponse().getContentAsString().contains(DETALLE_INTERNO)));
    }

    @Test
    void errorInesperadoORespuestaInconsistenteNoSePresentanComoExito() throws Exception {
        when(servicio.registrarRecepcion(eq(ID), any(Registro.class), same(auth)))
                .thenThrow(new IllegalStateException(DETALLE_INTERNO))
                .thenReturn(new Resultado(ID + 1, "RECIBIDA", HORA));
        for (int intento = 0; intento < 2; intento++) {
            mvc.perform(postFormulario("/devolucion")).andExpect(status().isInternalServerError())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.resultadoIncierto").value(true))
                    .andExpect(respuesta -> assertFalse(respuesta.getResponse().getContentAsString().contains(DETALLE_INTERNO)));
        }
    }

    @Test
    void laBanderaExigeActivacionExplicita() {
        var bandera = BitacoraEntregaRecepcionController.class.getAnnotation(ConditionalOnProperty.class);
        assertNotNull(bandera);
        assertEquals(List.of("bitacora.supervisor.entrega-recepcion-habilitada"), List.of(bandera.name()));
        assertEquals("true", bandera.havingValue());
        assertFalse(bandera.matchIfMissing());
    }

    private MockHttpServletRequest formulario() {
        var solicitud = new MockHttpServletRequest("POST", RUTA + "/entrega");
        solicitud.setSession(sesion(auth));
        solicitud.setAttribute(CsrfToken.class.getName(), CSRF);
        solicitud.setContentType(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
        solicitud.addParameter("horaReal", HORA_ISO);
        solicitud.addParameter("condicionesEspacio", CONDICIONES);
        return solicitud;
    }

    private MockHttpServletRequestBuilder postFormulario(String operacion) {
        return formularioMvc(post(RUTA + operacion)).param("horaReal", HORA_ISO)
                .param("condicionesEspacio", CONDICIONES);
    }

    private MockHttpServletRequestBuilder formularioMvc(MockHttpServletRequestBuilder builder) {
        return builder.principal(auth).session(sesion(auth)).requestAttr(CsrfToken.class.getName(), CSRF)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED);
    }

    private static Authentication identidad(String nombre, String rol) {
        return UsernamePasswordAuthenticationToken.authenticated(nombre, null, List.of(new SimpleGrantedAuthority(rol)));
    }

    private static MockHttpSession sesion(Authentication auth) {
        var sesion = new MockHttpSession();
        sesion.setAttribute(CLAVE_SESION, contexto(auth));
        return sesion;
    }

    private static SecurityContext contexto(Authentication auth) {
        var contexto = SecurityContextHolder.createEmptyContext();
        contexto.setAuthentication(auth);
        return contexto;
    }
}
