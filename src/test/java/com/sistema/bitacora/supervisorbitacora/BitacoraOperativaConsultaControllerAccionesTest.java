package com.sistema.bitacora.supervisorbitacora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Contrato JSON y mapeo con mocks; no ejecuta SQL ni prueba la seguridad HTTP. */
class BitacoraOperativaConsultaControllerAccionesTest {
    private static final String CORREO = "supervisor@example.invalid";
    private static final String MES = "2026-12";
    private static final String JOIN_ASIGNACION =
            "LEFT JOIN bitacora_operativa_asignaciones a ON a.solicitud_id=s.id";
    private static final ObjectMapper JSON = new ObjectMapper();

    private EntityManager em;
    private Query acceso;
    private Query filas;
    private BitacoraOperativaConsultaController controller;
    private Authentication actor;

    @BeforeEach void preparar() {
        em = mock(EntityManager.class);
        acceso = mock(Query.class, RETURNS_SELF);
        filas = mock(Query.class, RETURNS_SELF);
        when(em.createNativeQuery(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            return sql.contains("COALESCE(MAX(u.id),0) FROM usuarios") ? acceso : filas;
        });
        when(acceso.getSingleResult()).thenReturn(1L);
        controller = new BitacoraOperativaConsultaController(em);
        actor = new UsernamePasswordAuthenticationToken(CORREO, "",
                List.of(new SimpleGrantedAuthority("ROLE_SUPERVISOR")));
    }

    @Test void flagAusenteConservaContratoYProyeccionOriginal() throws Exception {
        when(filas.getResultList()).thenReturn(Collections.singletonList(filaBase(4L)));
        ResponseEntity<BitacoraOperativaConsultaController.Mes> respuesta = controller.consultar(MES, actor);
        var esperada = new BitacoraOperativaConsultaController.Reserva(4L, "RES-MOCK", "2026-12-03",
                "10:00", "12:00", "Espacio ficticio", "Departamento ficticio", "Evento ficticio",
                "2 mesas externas", "SIN REGISTRO", "", "");
        assertEquals(List.of(esperada), respuesta.getBody().reservas());
        assertEquals(JSON.readTree("""
                {"mes":"2026-12","reservas":[{"id":4,"folio":"RES-MOCK","fecha":"2026-12-03",
                "inicio":"10:00","fin":"12:00","espacio":"Espacio ficticio",
                "departamento":"Departamento ficticio","evento":"Evento ficticio",
                "recursosExternos":"2 mesas externas","estadoBitacora":"SIN REGISTRO",
                "entradaReal":"","salidaReal":""}]}
                """), json(respuesta.getBody()));
        String sql = sqlFilas();
        assertTrue(sql.contains(JOIN_ASIGNACION));
        assertFalse(sql.contains("observaciones_entrega"));
        verify(filas, never()).setParameter(eq("correoOperativo"), anyString());
    }

    @Test void flagInvalidoNoHabilitaCamposNiProyeccionOperativa() throws Exception {
        configurarFlag("yes");
        when(filas.getResultList()).thenReturn(Collections.singletonList(filaBase(4L)));
        JsonNode reserva = json(controller.consultar(MES, actor).getBody()).path("reservas").get(0);
        assertFalse(reserva.has("accionDisponible"));
        assertFalse(reserva.has("observacionesEntrega"));
        assertFalse(sqlFilas().contains("observaciones_entrega"));
    }

    @Test void flagActivoMapeaEntregaDevolucionYFilasSinPermiso() throws Exception {
        configurarFlag("true");
        Object[] disponible = filaOperativa(4L, null, null, null, 1, null, null);
        Object[] abierta = filaOperativa(5L, "ENTREGADA", 10L, "2026-12-03 10:00", 0,
                "2026-12-03T10:00:00.000000", "Condiciones del espacio: sin daños");
        // Simula CASE sin autorización: el LEFT JOIN sigue entregando los datos de consulta.
        Object[] sinPermiso = filaOperativa(6L, "ENTREGADA", 11L, "2026-12-03 10:00", 0, null, null);
        when(filas.getResultList()).thenReturn(List.of(disponible, abierta, sinPermiso));
        var respuesta = controller.consultar(MES, actor).getBody();
        var reservas = respuesta.reservas();
        assertEquals("ENTREGA", reservas.get(0).accionDisponible());
        assertNull(reservas.get(0).observacionesEntrega());
        assertEquals("DEVOLUCION", reservas.get(1).accionDisponible());
        assertEquals("Condiciones del espacio: sin daños", reservas.get(1).observacionesEntrega());
        assertEquals("ENTREGADA", reservas.get(2).estadoBitacora());
        assertNull(reservas.get(2).accionDisponible());
        assertNull(reservas.get(2).observacionesEntrega());
        JsonNode jsonReservas = json(respuesta).path("reservas");
        assertFalse(jsonReservas.get(0).has("observacionesEntrega"));
        assertEquals("DEVOLUCION", jsonReservas.get(1).path("accionDisponible").asText());
        assertFalse(jsonReservas.get(2).has("accionDisponible"));
        assertFalse(jsonReservas.get(2).has("observacionesEntrega"));
        String sql = sqlFilas();
        assertTrue(sql.contains(JOIN_ASIGNACION));
        assertTrue(sql.contains("AND a.supervisor_usuario_id=:actor"));
        assertTrue(sql.contains("THEN b.observaciones_entrega END"));
        verify(filas).setParameter("correoOperativo", CORREO);
        verify(filas, never()).executeUpdate();
        verify(acceso, never()).executeUpdate();
    }

    @Test void flagActivoOmiteDevolucionConEntradaInvalidaONotasVacias() throws Exception {
        configurarFlag("true");
        Object[] invalida = filaOperativa(4L, "ENTREGADA", 9L, "2026-12-03 10:00", 0,
                "2026-12-03T10:00:00.000001", "No debe mostrarse");
        Object[] notasVacias = filaOperativa(5L, "ENTREGADA", 10L, "2026-12-03 10:00", 0,
                "2026-12-03T10:00:00.000000", " \n\t");
        when(filas.getResultList()).thenReturn(List.of(invalida, notasVacias));
        for (JsonNode reserva : json(controller.consultar(MES, actor).getBody()).path("reservas")) {
            assertFalse(reserva.has("accionDisponible"));
            assertFalse(reserva.has("observacionesEntrega"));
        }
    }

    @Test void flagActivoSinAutoridadExplicitaNoAmpliaConsulta() throws Exception {
        configurarFlag("true");
        Authentication sinAutoridad = new UsernamePasswordAuthenticationToken(CORREO, "", List.of());
        when(filas.getResultList()).thenReturn(Collections.singletonList(filaBase(4L)));
        var reserva = controller.consultar(MES, sinAutoridad).getBody().reservas().getFirst();
        assertNull(reserva.accionDisponible());
        assertNull(reserva.observacionesEntrega());
        assertFalse(sqlFilas().contains("observaciones_entrega"));
    }

    private void configurarFlag(String valor) throws ReflectiveOperationException {
        var campo = BitacoraOperativaConsultaController.class.getDeclaredField("entregaRecepcionHabilitada");
        campo.setAccessible(true);
        campo.set(controller, valor);
    }

    private String sqlFilas() {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(em, times(2)).createNativeQuery(captor.capture());
        return captor.getAllValues().get(1);
    }

    private static JsonNode json(Object valor) throws Exception {
        return JSON.readTree(JSON.writeValueAsString(valor));
    }

    private static Object[] filaBase(long id) {
        return new Object[]{id, "RES-MOCK", "2026-12-03", "10:00", "12:00", "Espacio ficticio",
                "Departamento ficticio", "Evento ficticio", "2 mesas externas", null, null, null, null};
    }

    //prueba de bitacora cerrada
    @Test
    void muestraAmbasNotasDelCierreSinOfrecerOtraAccion() {
        org.springframework.test.util.ReflectionTestUtils.setField(
                controller, "entregaRecepcionHabilitada", "true");

        Object[] cerrada = filaOperativa(
                4L, "RECIBIDA", 10L, "2026-12-03 09:48", 0, null, null);
        cerrada[11] = "2026-12-03 12:10";
        cerrada[16] = "Entrega ficticia: sala limpia";
        cerrada[17] = "Devolución ficticia: sin faltantes";
        when(filas.getResultList()).thenReturn(java.util.Collections.singletonList(cerrada));

        var reserva = controller.consultar(MES, actor).getBody().reservas().getFirst();

        assertEquals("Entrega ficticia: sala limpia", reserva.observacionesEntregaCerrada());
        assertEquals("Devolución ficticia: sin faltantes", reserva.observacionesRecepcion());
        assertNull(reserva.accionDisponible());
    }

    private static Object[] filaOperativa(long id, String estado, Long bitacora, String entradaCorta,
            int puedeEntregar, String entrada, String observaciones) {
        Object[] fila = Arrays.copyOf(filaBase(id), 18);
        fila[9] = estado;
        fila[10] = entradaCorta;
        fila[12] = bitacora;
        fila[13] = puedeEntregar;
        fila[14] = entrada;
        fila[15] = observaciones;
        return fila;
    }
}
