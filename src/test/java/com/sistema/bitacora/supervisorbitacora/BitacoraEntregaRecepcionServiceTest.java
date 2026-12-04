package com.sistema.bitacora.supervisorbitacora;

import static com.sistema.bitacora.supervisorbitacora.BitacoraEntregaRecepcionService.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.Query;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.web.server.ResponseStatusException;

class BitacoraEntregaRecepcionServiceTest {
    private static final long SOLICITUD = 101L;
    private static final long ACTOR = 7L;
    private static final long BITACORA = 43L;
    private static final long AUTOR_HISTORICO = 8L;
    private static final String CORREO = "supervisor@example.test";
    private static final LocalDateTime HORA = LocalDateTime.parse("2026-12-04T09:00:00");
    private static final Instant AHORA = Instant.parse("2026-12-04T16:30:05.123Z");

    private EntityManager em;
    private BitacoraEntregaRecepcionService servicio;
    private Authentication auth;

    @BeforeEach
    void preparar() {
        em = mock(EntityManager.class);
        servicio = new BitacoraEntregaRecepcionService(em, Clock.fixed(AHORA, ZoneOffset.UTC));
        auth = autenticadoCon("ROLE_SUPERVISOR");
    }

    @Test
    void entregaInsertaUnaFilaConHoraLocalYSeccionesSinEscribirOtrasTablas() {
        autorizar();
        filas(SQL_BITACORA, List.of());
        Query insertar = escritura(SQL_ENTREGA, 1);
        Resultado resultado = servicio.registrarEntrega(SOLICITUD,
                new Registro(HORA, "  Limpio\r\nSin daños  ", "Dos mesas", null), auth);

        assertEquals(new Resultado(SOLICITUD, ENTREGADA, HORA), resultado);
        verify(insertar).setParameter("id", SOLICITUD);
        verify(insertar).setParameter("actor", ACTOR);
        verify(insertar).setParameter("hora", "2026-12-04 09:00:00");
        verify(insertar).setParameter("registro", "2026-12-04 10:30:05");
        verify(insertar).setParameter("estado", ENTREGADA);
        verify(insertar).setParameter("observaciones", "Condiciones del espacio: Limpio\n  Sin daños\n"
                + "Materiales de la escuela: Dos mesas\nMateriales de requisición: no registrado");
        verify(insertar).executeUpdate();
        InOrder orden = inOrder(em);
        orden.verify(em).createNativeQuery(SQL_ACTOR);
        orden.verify(em).createNativeQuery(SQL_RESERVA);
        orden.verify(em).createNativeQuery(SQL_ASIGNACION);
        orden.verify(em).createNativeQuery(SQL_USUARIO);
        orden.verify(em).createNativeQuery(SQL_ROL);
        orden.verify(em).createNativeQuery(SQL_BITACORA);
        orden.verify(em).createNativeQuery(SQL_ENTREGA);
        verifyNoMoreInteractions(em);
    }

    @Test
    void recepcionActualizaLaMismaFilaSinAtribuirseLaEntregaOriginal() {
        autorizar();
        filas(SQL_BITACORA, unaFila(abierta("2026-12-04T09:00:00.000000")));
        Query actualizar = escritura(SQL_RECEPCION, 1);
        Resultado resultado = servicio.registrarRecepcion(SOLICITUD,
                new Registro(HORA, "Sin novedades", " ", "Proyector devuelto"), auth);

        assertEquals(new Resultado(SOLICITUD, RECIBIDA, HORA), resultado);
        verify(actualizar).setParameter("bitacora", BITACORA);
        verify(actualizar).setParameter("id", SOLICITUD);
        verify(actualizar).setParameter("hora", "2026-12-04 09:00:00");
        verify(actualizar).setParameter("observaciones", "Condiciones del espacio: Sin novedades\n"
                + "Materiales de la escuela: no registrado\nMateriales de requisición: Proyector devuelto");
        verify(actualizar).setParameter("estado", RECIBIDA);
        verify(actualizar).setParameter("abierta", ENTREGADA);
        verify(actualizar).executeUpdate();
        verifyNoMoreInteractions(actualizar);
        verify(em, never()).createNativeQuery(SQL_ENTREGA);
    }

    @Test
    void unaEntregaNoSobrescribeUnaFilaExistenteAunqueEsteIncompleta() {
        autorizar();
        filas(SQL_BITACORA, unaFila(new Object[]{BITACORA, null, null, 1, null, null, ACTOR}));
        estado(HttpStatus.CONFLICT, () -> servicio.registrarEntrega(SOLICITUD, registro(HORA), auth));
        sinEscrituras();
    }

    @Test
    void recepcionSinEntregaEsConflicto() {
        autorizar();
        filas(SQL_BITACORA, List.of());
        estado(HttpStatus.CONFLICT, () -> servicio.registrarRecepcion(SOLICITUD, registro(HORA), auth));
        sinEscrituras();
    }

    @Test
    void recepcionRepetidaOConDatosDeSalidaInconsistentesEsConflicto() {
        autorizar();
        Query consulta = filas(SQL_BITACORA, unaFila(new Object[]{BITACORA, RECIBIDA,
                "2026-12-04T08:00:00.000000", 0, "Entrega original", "Recibido", AUTOR_HISTORICO}));
        estado(HttpStatus.CONFLICT, () -> servicio.registrarRecepcion(SOLICITUD, registro(HORA), auth));
        doReturn(unaFila(new Object[]{BITACORA, ENTREGADA, "2026-12-04T08:00:00.000000", 1,
                "Entrega original", "Recepción previa sin hora", AUTOR_HISTORICO}))
                .when(consulta).getResultList();
        estado(HttpStatus.CONFLICT, () -> servicio.registrarRecepcion(SOLICITUD, registro(HORA), auth));
        sinEscrituras();
    }

    @Test
    void salidaNoPuedeSerAnteriorALaEntrada() {
        autorizar();
        filas(SQL_BITACORA, unaFila(abierta("2026-12-04T09:00:01.000000")));
        estado(HttpStatus.CONFLICT, () -> servicio.registrarRecepcion(SOLICITUD, registro(HORA), auth));
        sinEscrituras();
    }

    @Test
    void niEntregaNiRecepcionPuedenUsarUnaHoraFutura() {
        autorizar();
        Query consulta = filas(SQL_BITACORA, List.of());
        Registro futuro = registro(LocalDateTime.parse("2026-12-04T10:30:06"));
        estado(HttpStatus.BAD_REQUEST, () -> servicio.registrarEntrega(SOLICITUD, futuro, auth));
        doReturn(unaFila(abierta("2026-12-04T09:00:00.000000"))).when(consulta).getResultList();
        estado(HttpStatus.BAD_REQUEST, () -> servicio.registrarRecepcion(SOLICITUD, futuro, auth));
        sinEscrituras();
    }

    @Test
    void rechazaHoraAmbiguaInexistenteOConFraccionYTextosInvalidosSinAccederALaBd() {
        for (Registro invalido : List.of(
                registro(LocalDateTime.parse("2022-10-30T01:30:00")),
                registro(LocalDateTime.parse("2022-04-03T02:30:00")),
                registro(HORA.plusNanos(1)),
                new Registro(HORA, " ", null, null),
                new Registro(HORA, "Limpio", "x".repeat(1001), null),
                new Registro(HORA, "Limpio", null, "x" + (char) 0))) {
            estado(HttpStatus.BAD_REQUEST, () -> servicio.registrarEntrega(SOLICITUD, invalido, auth));
        }
        verifyNoInteractions(em);
    }

    @Test
    void requiereRolDeSupervisorEnLaAutenticacion() {
        estado(HttpStatus.FORBIDDEN, () -> servicio.registrarEntrega(SOLICITUD, registro(HORA),
                autenticadoCon("ROLE_USER")));
        verifyNoInteractions(em);
    }

    @Test
    void exigeCuentaActivaYRevalidaElRolVigenteBajoBloqueo() {
        autorizar();
        Query actor = filas(SQL_ACTOR, List.of());
        estado(HttpStatus.FORBIDDEN, () -> servicio.registrarEntrega(SOLICITUD, registro(HORA), auth));
        verify(em, never()).createNativeQuery(SQL_RESERVA);
        doReturn(List.of(ACTOR)).when(actor).getResultList();
        filas(SQL_ROL, List.of());
        estado(HttpStatus.FORBIDDEN, () -> servicio.registrarEntrega(SOLICITUD, registro(HORA), auth));
        verify(em, never()).createNativeQuery(SQL_BITACORA);
        sinEscrituras();
    }

    @Test
    void exigeQueElSupervisorSeaElAsignado() {
        autorizar();
        filas(SQL_ASIGNACION, List.of(99L));
        estado(HttpStatus.FORBIDDEN, () -> servicio.registrarRecepcion(SOLICITUD, registro(HORA), auth));
        verify(em, never()).createNativeQuery(SQL_BITACORA);
        sinEscrituras();
    }

    @Test
    void exigeReservaAprobada() {
        autorizar();
        filas(SQL_RESERVA, unaFila(new Object[]{SOLICITUD, "CANCELADA"}));
        estado(HttpStatus.CONFLICT, () -> servicio.registrarEntrega(SOLICITUD, registro(HORA), auth));
        verify(em, never()).createNativeQuery(SQL_BITACORA);
        sinEscrituras();
    }

    @Test
    void duplicadoDeMysqlDaConflictoSinReintentarNiActualizar() {
        autorizar();
        filas(SQL_BITACORA, List.of());
        Query insertar = escritura(SQL_ENTREGA, 1);
        doThrow(new PersistenceException(new SQLException("Duplicate entry", "23000", 1062)))
                .when(insertar).executeUpdate();
        estado(HttpStatus.CONFLICT, () -> servicio.registrarEntrega(SOLICITUD, registro(HORA), auth));
        verify(insertar).executeUpdate();
        verify(em, never()).createNativeQuery(SQL_RECEPCION);
    }

    @Test
    void actualizacionSinFilaDaConflictoSinReintentarNiInsertar() {
        autorizar();
        filas(SQL_BITACORA, unaFila(abierta("2026-12-04T08:00:00.000000")));
        Query actualizar = escritura(SQL_RECEPCION, 0);
        estado(HttpStatus.CONFLICT, () -> servicio.registrarRecepcion(SOLICITUD, registro(HORA), auth));
        verify(actualizar).executeUpdate();
        verify(em, never()).createNativeQuery(SQL_ENTREGA);
    }

    private void autorizar() {
        filas(SQL_ACTOR, List.of(ACTOR));
        filas(SQL_RESERVA, unaFila(new Object[]{SOLICITUD, "APROBADA"}));
        filas(SQL_ASIGNACION, List.of(ACTOR));
        filas(SQL_USUARIO, List.of(ACTOR));
        filas(SQL_ROL, List.of(ACTOR));
    }

    private Query filas(String sql, List<?> resultados) {
        Query q = consulta(sql);
        doReturn(resultados).when(q).getResultList();
        return q;
    }

    private Query escritura(String sql, int afectadas) {
        Query q = consulta(sql);
        doReturn(afectadas).when(q).executeUpdate();
        return q;
    }

    private Query consulta(String sql) {
        Query q = mock(Query.class);
        doReturn(q).when(em).createNativeQuery(eq(sql));
        doReturn(q).when(q).setParameter(anyString(), any());
        return q;
    }

    private void sinEscrituras() {
        verify(em, never()).createNativeQuery(SQL_ENTREGA);
        verify(em, never()).createNativeQuery(SQL_RECEPCION);
    }

    private static Registro registro(LocalDateTime hora) {
        return new Registro(hora, "Limpio", null, null);
    }

    private static Object[] abierta(String hora) {
        return new Object[]{BITACORA, ENTREGADA, hora, 1, "Entrega original", null, AUTOR_HISTORICO};
    }

    private static List<Object[]> unaFila(Object[] fila) {
        List<Object[]> filas = new ArrayList<>(1);
        filas.add(fila);
        return filas;
    }

    private static Authentication autenticadoCon(String rol) {
        return new UsernamePasswordAuthenticationToken(CORREO, "", AuthorityUtils.createAuthorityList(rol));
    }

    private static void estado(HttpStatus esperado, Executable llamada) {
        assertEquals(esperado, assertThrows(ResponseStatusException.class, llamada).getStatusCode());
    }
}
