package com.sistema.bitacora.supervisorbitacora;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Prueba unitaria de contrato con JPA simulado. No ejecuta SQL ni activa el proxy transaccional.
 * La autorización por fila se debe comprobar contra el motor real antes de integrar.
 */
class BitacoraOperativaEvidenciaServiceTest {
    private static final String CORREO = "supervisor@example.test";
    private static final long ID = 42L;
    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class);

    @AfterEach
    void limpiarContexto() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void devuelveUnaFilaYConservaNotasMultilineaYHorasLocales() {
        String entrega = "  Línea uno\r\n\r\nLínea dos\tfin  ";
        String recepcion = "Recepción\nEquipo completo";
        simularFilas(Collections.singletonList(fila(entrega, recepcion)));
        Authentication actor = supervisor();

        var evidencia = servicio("TrUe").buscar(ID, actor).orElseThrow();

        assertEquals(ID, evidencia.solicitudId());
        assertEquals("F-42", evidencia.folio());
        assertEquals(LocalDate.of(2026, 11, 27), evidencia.fechaEvento());
        assertEquals("Sala A", evidencia.espacio());
        assertEquals(LocalDateTime.parse("2026-11-27T14:00:01.123456"), evidencia.entradaReal());
        assertEquals(LocalDateTime.parse("2026-11-27T15:00:09"), evidencia.salidaReal());
        assertEquals(entrega, evidencia.observacionesEntrega());
        assertEquals(recepcion, evidencia.observacionesRecepcion());
        assertEquals("Evidencia[contenido omitido]", evidencia.toString());

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(em).createNativeQuery(captor.capture());
        String sql = captor.getValue().replaceAll("\\s+", " ").trim();
        assertTrue(sql.contains("WHERE s.id = :solicitudId AND s.id > 0"));
        assertTrue(sql.contains("CAST(s.estatus_solicitud AS BINARY) = CAST('APROBADA' AS BINARY)"));
        assertTrue(sql.contains("a.supervisor_usuario_id > 0 AND a.supervisor_usuario_id = ( SELECT CASE WHEN COUNT(*) = 1 THEN MAX(ux.id) END"));
        assertTrue(sql.contains("ux.correo_institucional = :correoOperativo AND ux.activo = 1 AND rx.nombre_rol = 'SUPERVISOR'"));
        assertTrue(sql.contains("FROM bitacora_operativa_asignaciones ax WHERE ax.solicitud_id = s.id) = 1"));
        assertTrue(sql.contains("CAST(b.estatus_bitacora AS BINARY) = CAST('RECIBIDA' AS BINARY)"));
        assertTrue(sql.contains("b.hora_entrada_real IS NOT NULL AND b.hora_salida_real IS NOT NULL"));
        assertTrue(sql.contains("FROM bitacora_espacios bx WHERE bx.solicitud_id = s.id) = 1"));
        assertFalse(sql.contains(CORREO));
        assertFalse(sql.contains("registrado_por_usuario_id"));
        assertFalse(sql.contains("motivo_evento"));
        assertFalse(sql.contains("recursos_externos"));
        verify(query).setParameter("solicitudId", ID);
        verify(query).setParameter("correoOperativo", CORREO);
        verify(query).setMaxResults(2);
        verify(query).getResultList();
        verifyNoMoreInteractions(em, query);
    }

    @Test
    void permiteNotasNulasOEnBlancoSinConfundirlasConFaltaDeAutorizacion() {
        simularFilas(Collections.singletonList(fila(null, "  \n")));

        var evidencia = servicio("true").buscar(ID, supervisor()).orElseThrow();

        assertNull(evidencia.observacionesEntrega());
        assertEquals("  \n", evidencia.observacionesRecepcion());
    }

    @Test
    void sinFilasDevuelveVacioSinBuscarExistenciaPorSeparado() {
        simularFilas(List.of());

        assertTrue(servicio("true").buscar(ID, supervisor()).isEmpty());

        verify(em).createNativeQuery(anyString());
        verifyNoMoreInteractions(em);
    }

    @Test
    void dosFilasDevuelvenVacioSinElegirUna() {
        simularFilas(List.of(fila("uno", null), fila("dos", null)));

        assertTrue(servicio("true").buscar(ID, supervisor()).isEmpty());
    }

    @Test
    void banderaApagadaOAusenteNoConsulta() {
        Authentication actor = supervisor();

        assertTrue(servicio("false").buscar(ID, actor).isEmpty());
        assertTrue(servicio(null).buscar(ID, actor).isEmpty());
        assertTrue(servicio(" true ").buscar(ID, actor).isEmpty());
        verifyNoInteractions(em, query);
    }

    @Test
    void deniegaSiElActorNoEsElDelContextoActivo() {
        supervisor();
        Authentication otroObjeto = new TestingAuthenticationToken(CORREO, "n/a", "ROLE_SUPERVISOR");

        assertThrows(AccessDeniedException.class, () -> servicio("true").buscar(ID, otroObjeto));
        verifyNoInteractions(em, query);
    }

    @Test
    void deniegaActorAusenteSinRolNoAutenticadoOAnonimo() {
        var servicio = servicio("true");
        assertThrows(AccessDeniedException.class, () -> servicio.buscar(ID, null));

        Authentication otroRol = enContexto(new TestingAuthenticationToken(CORREO, "n/a", "ROLE_ADMIN"));
        assertThrows(AccessDeniedException.class, () -> servicio.buscar(ID, otroRol));

        var noAutenticado = new TestingAuthenticationToken(CORREO, "n/a", "ROLE_SUPERVISOR");
        noAutenticado.setAuthenticated(false);
        enContexto(noAutenticado);
        assertThrows(AccessDeniedException.class, () -> servicio.buscar(ID, noAutenticado));

        Authentication anonimo = enContexto(new AnonymousAuthenticationToken("fixture", CORREO,
                List.of(new SimpleGrantedAuthority("ROLE_SUPERVISOR"))));
        assertThrows(AccessDeniedException.class, () -> servicio.buscar(ID, anonimo));
        verifyNoInteractions(em, query);
    }

    @Test
    void rechazaIdentificadorNoPositivoAntesDeConsultar() {
        Authentication actor = supervisor();

        assertThrows(IllegalArgumentException.class, () -> servicio("true").buscar(0, actor));
        assertThrows(IllegalArgumentException.class, () -> servicio("true").buscar(-1, actor));
        verifyNoInteractions(em, query);
    }

    @Test
    void rechazaHoraInconsistenteSinIncluirElDatoEnElError() {
        Object[] fila = fila("nota privada", "otra nota");
        fila[5] = "dato inválido privado";
        simularFilas(Collections.singletonList(fila));
        Authentication actor = supervisor();

        var ex = assertThrows(BitacoraOperativaEvidenciaService.EvidenciaInconsistente.class,
                () -> servicio("true").buscar(ID, actor));

        assertEquals("No se pudo obtener evidencia consistente.", ex.getMessage());
        assertNull(ex.getCause());
    }

    private BitacoraOperativaEvidenciaService servicio(String bandera) {
        return new BitacoraOperativaEvidenciaService(em, bandera);
    }

    private void simularFilas(List<?> filas) {
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter("solicitudId", ID)).thenReturn(query);
        when(query.setParameter("correoOperativo", CORREO)).thenReturn(query);
        when(query.setMaxResults(2)).thenReturn(query);
        when(query.getResultList()).thenReturn(filas);
    }

    private static Object[] fila(String entrega, String recepcion) {
        return new Object[] {ID, "F-42", "2026-11-27", "Sala A", "2026-11-27T14:00:01.123456",
                "2026-11-27T15:00:09.000000", entrega, recepcion};
    }

    private static Authentication supervisor() {
        return enContexto(new TestingAuthenticationToken(CORREO, "n/a", "ROLE_SUPERVISOR"));
    }

    private static Authentication enContexto(Authentication actor) {
        var contexto = SecurityContextHolder.createEmptyContext();
        contexto.setAuthentication(actor);
        SecurityContextHolder.setContext(contexto);
        return actor;
    }
}
