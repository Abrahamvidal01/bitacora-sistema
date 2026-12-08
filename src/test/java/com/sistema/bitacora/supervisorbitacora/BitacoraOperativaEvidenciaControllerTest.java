package com.sistema.bitacora.supervisorbitacora;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sistema.bitacora.supervisorbitacora.BitacoraOperativaEvidenciaService.Evidencia;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Prueba MVC aislada. Usa la validación explícita del controlador, no la cadena real de filtros. */
class BitacoraOperativaEvidenciaControllerTest {
    private static final String RUTA = "/supervisor/api/bitacora-operativa/{solicitudId}/evidencia.pdf";
    private static final long ID = 42L;
    private static final byte[] PDF = "%PDF-1.7 fixture de la respuesta".getBytes(StandardCharsets.US_ASCII);
    private final BitacoraOperativaEvidenciaService servicio = mock(BitacoraOperativaEvidenciaService.class);
    private final GeneradorEvidenciaBitacoraOperativa generador = mock(GeneradorEvidenciaBitacoraOperativa.class);
    private final MockMvc mvc = mvc(servicio, generador);

    @AfterEach
    void limpiarContexto() { SecurityContextHolder.clearContext(); }

    @Test
    void descargaPdfCompletoPrivadoYUsaElIdNumericoEnElNombre() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        Evidencia evidencia = evidencia(ID);
        when(servicio.buscar(ID, actor)).thenReturn(Optional.of(evidencia));
        when(generador.pdf(evidencia)).thenReturn(PDF);

        privado(mvc.perform(get(RUTA, "00042").principal(actor).session(sesion(actor))))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, Integer.toString(PDF.length)))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"evidencia_reserva_42.pdf\""))
                .andExpect(content().bytes(PDF));
        verify(servicio).buscar(ID, actor);
        verify(generador).pdf(evidencia);
        verifyNoMoreInteractions(servicio, generador);
    }

    @Test
    void reservaAusenteYAjenaTienenMismaRespuestaSinRenderizar() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        MockHttpSession sesion = sesion(actor);
        when(servicio.buscar(41L, actor)).thenReturn(Optional.empty()); // Sin reserva.
        when(servicio.buscar(ID, actor)).thenReturn(Optional.empty()); // Existe, pero fuera del alcance.

        byte[] ausente = noEncontrada(mvc.perform(get(RUTA, 41L).principal(actor).session(sesion)))
                .andReturn().getResponse().getContentAsByteArray();
        byte[] ajena = noEncontrada(mvc.perform(get(RUTA, ID).principal(actor).session(sesion)))
                .andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(ausente, ajena);
        verify(servicio).buscar(41L, actor);
        verify(servicio).buscar(ID, actor);
        verifyNoMoreInteractions(servicio);
        verifyNoInteractions(generador);
    }

    @Test
    void banderaRealApagadaDevuelveElMismo404SinSqlNiRenderizado() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        EntityManager em = mock(EntityManager.class);
        var servicioApagado = new BitacoraOperativaEvidenciaService(em, "false");

        noEncontrada(mvc(servicioApagado, generador)
                .perform(get(RUTA, ID).principal(actor).session(sesion(actor))));
        verifyNoInteractions(em, generador);
    }

    @Test
    void deniegaTokenSinSesionSesionAjenaYRolIncorrecto() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        error(privado(mvc.perform(get(RUTA, ID).principal(actor))), 403);
        error(privado(mvc.perform(get(RUTA, ID).principal(actor).session(new MockHttpSession()))), 403);
        error(privado(mvc.perform(get(RUTA, ID).principal(actor)
                .session(sesion(supervisor("otra@example.test"))))), 403);
        Authentication sinRol = activar(new TestingAuthenticationToken("supervisor@example.test", "n/a", "ROLE_ADMIN"));
        error(privado(mvc.perform(get(RUTA, ID).principal(sinRol).session(sesion(sinRol)))), 403);
        verifyNoInteractions(servicio, generador);
    }

    @Test
    void rechazaActorFueraDelContextoActivoSinConsultar() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        Authentication otroObjeto = supervisor("supervisor@example.test");

        error(privado(mvc.perform(get(RUTA, ID).principal(otroObjeto).session(sesion(actor)))), 403);
        verifyNoInteractions(servicio, generador);
    }

    @Test
    void rechazaIdInvalidoDesbordadoYParametrosAntesDeConsultar() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        MockHttpSession sesion = sesion(actor);
        for (String id : new String[] {"-1", "0", "mal", "9223372036854775808"}) {
            error(privado(mvc.perform(get(RUTA, id).principal(actor).session(sesion))), 400);
        }
        error(privado(mvc.perform(get(RUTA, ID).queryParam("mes", "2026-11")
                .principal(actor).session(sesion))), 400);
        verifyNoInteractions(servicio, generador);
    }

    @Test
    void headYPostNoConsultanNiRenderizan() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        MockHttpSession sesion = sesion(actor);

        privado(mvc.perform(head(RUTA, ID).principal(actor).session(sesion)))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string(HttpHeaders.ALLOW, "GET"))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
        mvc.perform(post(RUTA, ID).principal(actor).session(sesion)).andExpect(status().isMethodNotAllowed());
        verifyNoInteractions(servicio, generador);
    }

    @Test
    void falloAlGenerarDevuelve409SinAdjuntoNiDetalle() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        Evidencia evidencia = evidencia(ID);
        when(servicio.buscar(ID, actor)).thenReturn(Optional.of(evidencia));
        when(generador.pdf(evidencia)).thenThrow(new IOException("detalle privado"));

        var respuesta = error(privado(mvc.perform(get(RUTA, ID).principal(actor).session(sesion(actor)))), 409)
                .andReturn().getResponse();
        assertFalse(respuesta.getContentAsString().contains("detalle privado"));
    }

    @Test
    void dtoDeOtroIdNoSeRenderiza() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        when(servicio.buscar(ID, actor)).thenReturn(Optional.of(evidencia(43L)));

        error(privado(mvc.perform(get(RUTA, ID).principal(actor).session(sesion(actor)))), 409);
        verifyNoInteractions(generador);
    }

    @Test
    void falloImprevistoDevuelve503GenericoSinAdjunto() throws Exception {
        Authentication actor = activar(supervisor("supervisor@example.test"));
        when(servicio.buscar(anyLong(), any(Authentication.class)))
                .thenThrow(new IllegalStateException("detalle de infraestructura"));

        var respuesta = error(privado(mvc.perform(get(RUTA, ID).principal(actor).session(sesion(actor)))), 503)
                .andReturn().getResponse();
        assertFalse(respuesta.getContentAsString().contains("detalle de infraestructura"));
        verifyNoInteractions(generador);
    }

    private static ResultActions noEncontrada(ResultActions resultado) throws Exception {
        return error(privado(resultado), 404).andExpect(content().string("{\"error\":\"Evidencia no disponible.\"}"));
    }

    private static ResultActions error(ResultActions resultado, int codigo) throws Exception {
        return resultado.andExpect(status().is(codigo))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
    }

    private static ResultActions privado(ResultActions resultado) throws Exception {
        return resultado.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, private"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(header().string(HttpHeaders.EXPIRES, "0"))
                .andExpect(header().string(HttpHeaders.VARY, "Cookie"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().doesNotExist(HttpHeaders.ETAG))
                .andExpect(header().doesNotExist(HttpHeaders.LAST_MODIFIED));
    }

    private static Authentication supervisor(String nombre) {
        return new TestingAuthenticationToken(nombre, "n/a", "ROLE_SUPERVISOR");
    }

    private static Authentication activar(Authentication actor) {
        SecurityContext contexto = SecurityContextHolder.createEmptyContext();
        contexto.setAuthentication(actor);
        SecurityContextHolder.setContext(contexto);
        return actor;
    }

    private static MockHttpSession sesion(Authentication actor) {
        MockHttpSession sesion = new MockHttpSession();
        SecurityContext contexto = SecurityContextHolder.createEmptyContext();
        contexto.setAuthentication(actor);
        sesion.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, contexto);
        return sesion;
    }

    private static MockMvc mvc(BitacoraOperativaEvidenciaService servicio,
            GeneradorEvidenciaBitacoraOperativa generador) {
        return MockMvcBuilders.standaloneSetup(new BitacoraOperativaEvidenciaController(servicio, generador)).build();
    }

    private static Evidencia evidencia(long id) {
        return new Evidencia(id, "Folio libre y no apto para el encabezado", LocalDate.of(2026, 11, 27),
                "Sala A", LocalDateTime.of(2026, 11, 27, 14, 0), LocalDateTime.of(2026, 11, 27, 15, 0),
                "Observación privada de entrega", "Observación privada de recepción");
    }
}
