package com.sistema.bitacora.supervisorbitacora;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Registro interno de entrega y recepción físicas, sin avisos ni movimientos de materiales. */
@Service
public class BitacoraEntregaRecepcionService {
    static final String ENTREGADA = "ENTREGADA";
    static final String RECIBIDA = "RECIBIDA";
    private static final int MAX_TEXTO = 1000;
    private static final ZoneId ZONA = ZoneId.of("America/Mexico_City");
    private static final DateTimeFormatter SQL_FECHA =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT);

    static final String SQL_ACTOR = """
        SELECT DISTINCT u.id FROM usuarios u
        JOIN usuario_roles ur ON ur.usuario_id=u.id JOIN roles r ON r.id=ur.rol_id
        WHERE u.correo_institucional=:correo AND u.activo=1 AND r.nombre_rol='SUPERVISOR'
        """;
    static final String SQL_RESERVA = """
        SELECT id,estatus_solicitud FROM solicitudes_espacio WHERE id=:id FOR UPDATE
        """;
    static final String SQL_ASIGNACION = """
        SELECT supervisor_usuario_id FROM bitacora_operativa_asignaciones
        WHERE solicitud_id=:id FOR UPDATE
        """;
    static final String SQL_USUARIO = """
        SELECT id FROM usuarios WHERE id=:actor FOR UPDATE
        """;
    static final String SQL_ROL = """
        SELECT u.id FROM usuarios u JOIN usuario_roles ur ON ur.usuario_id=u.id
        JOIN roles r ON r.id=ur.rol_id
        WHERE u.id=:actor AND u.correo_institucional=:correo
          AND u.activo=1 AND r.nombre_rol='SUPERVISOR' FOR UPDATE
        """;
    static final String SQL_BITACORA = """
        SELECT id,estatus_bitacora,DATE_FORMAT(hora_entrada_real,'%Y-%m-%dT%H:%i:%s.%f'),
               hora_salida_real IS NULL,observaciones_entrega,observaciones_recepcion,
               registrado_por_usuario_id
        FROM bitacora_espacios WHERE solicitud_id=:id FOR UPDATE
        """;
    static final String SQL_ENTREGA = """
        INSERT INTO bitacora_espacios
          (solicitud_id,hora_entrada_real,observaciones_entrega,hora_salida_real,
           observaciones_recepcion,estatus_bitacora,registrado_por_usuario_id,fecha_registro)
        VALUES (:id,CAST(:hora AS DATETIME),:observaciones,NULL,NULL,:estado,:actor,
                CAST(:registro AS DATETIME))
        """;
    static final String SQL_RECEPCION = """
        UPDATE bitacora_espacios
        SET hora_salida_real=CAST(:hora AS DATETIME),observaciones_recepcion=:observaciones,
            estatus_bitacora=:estado
        WHERE id=:bitacora AND solicitud_id=:id AND estatus_bitacora=:abierta
          AND hora_entrada_real IS NOT NULL AND hora_salida_real IS NULL
          AND observaciones_recepcion IS NULL
        """;

    private final EntityManager em;
    private final Clock clock;

    public BitacoraEntregaRecepcionService(EntityManager em, @Qualifier("relojReservas") Clock clock) {
        this.em = Objects.requireNonNull(em);
        this.clock = Objects.requireNonNull(clock);
    }

    public record Registro(LocalDateTime horaReal, String condicionesEspacio,
                           String materialesEscuela, String materialesRequisicion) {}
    public record Resultado(long solicitudId, String estatusBitacora, LocalDateTime horaRealLocal) {}
    private record Datos(LocalDateTime hora, Instant instante, String observaciones) {}
    private record Abierta(long id, Instant entrada) {}

    @PreAuthorize("hasRole('SUPERVISOR')")
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class, timeout = 20)
    public Resultado registrarEntrega(long solicitudId, Registro registro, Authentication auth) {
        validarAutenticacion(auth);
        Datos datos = validarRegistro(solicitudId, registro);
        long actor = autorizarReserva(solicitudId, auth.getName());
        if (!bloquearBitacora(solicitudId).isEmpty()) {
            throw conflicto("La reserva ya tiene una bitácora; no se registró otra entrega");
        }
        Instant ahora = clock.instant();
        noFutura(datos, ahora);
        LocalDateTime fechaRegistro = LocalDateTime.ofInstant(ahora, ZONA).truncatedTo(ChronoUnit.SECONDS);
        Query insertar = em.createNativeQuery(SQL_ENTREGA)
                .setParameter("id", solicitudId)
                .setParameter("hora", SQL_FECHA.format(datos.hora()))
                .setParameter("observaciones", datos.observaciones())
                .setParameter("estado", ENTREGADA)
                .setParameter("actor", actor)
                .setParameter("registro", SQL_FECHA.format(fechaRegistro));
        int filas;
        try {
            filas = insertar.executeUpdate();
        } catch (RuntimeException ex) {
            if (esDuplicadoMySql(ex)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "La entrega colisionó con un registro existente; no se reemplazó la bitácora", ex);
            }
            throw ex;
        }
        exigirUnaFila(filas);
        return new Resultado(solicitudId, ENTREGADA, datos.hora());
    }

    @PreAuthorize("hasRole('SUPERVISOR')")
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class, timeout = 20)
    public Resultado registrarRecepcion(long solicitudId, Registro registro, Authentication auth) {
        validarAutenticacion(auth);
        Datos datos = validarRegistro(solicitudId, registro);
        autorizarReserva(solicitudId, auth.getName());
        Abierta abierta = exigirAbierta(bloquearBitacora(solicitudId));
        noFutura(datos, clock.instant());
        if (datos.instante().isBefore(abierta.entrada())) {
            throw conflicto("La hora de salida no puede ser anterior a la hora de entrada");
        }
        exigirUnaFila(em.createNativeQuery(SQL_RECEPCION)
                .setParameter("bitacora", abierta.id())
                .setParameter("id", solicitudId)
                .setParameter("hora", SQL_FECHA.format(datos.hora()))
                .setParameter("observaciones", datos.observaciones())
                .setParameter("estado", RECIBIDA)
                .setParameter("abierta", ENTREGADA)
                .executeUpdate());
        return new Resultado(solicitudId, RECIBIDA, datos.hora());
    }

    private long autorizarReserva(long id, String correo) {
        List<?> cuentas = em.createNativeQuery(SQL_ACTOR).setParameter("correo", correo).getResultList();
        if (cuentas.size() != 1 || identificador(cuentas.getFirst()) <= 0) {
            throw prohibido();
        }
        long actor = identificador(cuentas.getFirst());
        // Orden compartido con preparación: solicitud, asignación, usuario, rol, y luego la bitácora.
        List<?> reservas = em.createNativeQuery(SQL_RESERVA).setParameter("id", id).getResultList();
        if (reservas.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Reserva no disponible");
        }
        if (reservas.size() != 1 || !(reservas.getFirst() instanceof Object[] reserva)
                || reserva.length != 2 || identificador(reserva[0]) != id) {
            throw conflicto("La reserva requiere revisión antes de registrar la operación");
        }
        List<?> asignacion = em.createNativeQuery(SQL_ASIGNACION).setParameter("id", id).getResultList();
        if (!coincide(asignacion, actor)) {
            throw prohibido();
        }
        List<?> usuario = em.createNativeQuery(SQL_USUARIO).setParameter("actor", actor).getResultList();
        if (!coincide(usuario, actor)) {
            throw prohibido();
        }
        List<?> rol = em.createNativeQuery(SQL_ROL).setParameter("actor", actor)
                .setParameter("correo", correo).getResultList();
        if (!coincide(rol, actor)) {
            throw prohibido();
        }
        if (!"APROBADA".equals(reserva[1])) {
            throw conflicto("Solo se puede operar una reserva aprobada");
        }
        return actor;
    }

    private List<?> bloquearBitacora(long id) {
        return em.createNativeQuery(SQL_BITACORA).setParameter("id", id).getResultList();
    }

    private static Abierta exigirAbierta(List<?> filas) {
        if (filas.size() != 1 || !(filas.getFirst() instanceof Object[] fila) || fila.length != 7
                || identificador(fila[0]) <= 0 || !ENTREGADA.equals(fila[1])
                || !(fila[2] instanceof String hora) || !esVerdadero(fila[3])
                || !(fila[4] instanceof String entrega) || entrega.isBlank()
                || fila[5] != null || identificador(fila[6]) <= 0) {
            throw bitacoraNoAbierta();
        }
        try {
            LocalDateTime entrada = LocalDateTime.parse(hora);
            Instant instante = aInstanteValido(entrada);
            if (instante == null) {
                throw bitacoraNoAbierta();
            }
            return new Abierta(identificador(fila[0]), instante);
        } catch (DateTimeParseException ex) {
            throw bitacoraNoAbierta();
        }
    }

    private static Datos validarRegistro(long id, Registro registro) {
        if (id <= 0 || registro == null) {
            throw invalida("Solicitud o comando no válido");
        }
        Instant instante = aInstanteValido(registro.horaReal());
        if (instante == null) {
            throw invalida("Indica fecha y hora local de Ciudad de México, con precisión de segundos y sin ambigüedad");
        }
        String condiciones = texto(registro.condicionesEspacio(), true);
        String escuela = texto(registro.materialesEscuela(), false);
        String requisicion = texto(registro.materialesRequisicion(), false);
        String observaciones = seccion("Condiciones del espacio", condiciones) + "\n"
                + seccion("Materiales de la escuela", escuela) + "\n"
                + seccion("Materiales de requisición", requisicion);
        return new Datos(registro.horaReal(), instante, observaciones);
    }

    private static Instant aInstanteValido(LocalDateTime hora) {
        if (hora == null || hora.getYear() < 1000 || hora.getYear() > 9999 || hora.getNano() != 0) {
            return null;
        }
        List<ZoneOffset> offsets = ZONA.getRules().getValidOffsets(hora);
        return offsets.size() == 1 ? hora.toInstant(offsets.getFirst()) : null;
    }

    private static void noFutura(Datos datos, Instant ahora) {
        if (datos.instante().isAfter(ahora)) {
            throw invalida("La hora real no puede estar en el futuro");
        }
    }

    private static String texto(String valor, boolean requerido) {
        if (valor != null) {
            if (valor.length() > 2 * MAX_TEXTO || valor.codePointCount(0, valor.length()) > MAX_TEXTO) {
                throw invalida("Cada observación admite como máximo 1000 caracteres");
            }
            for (int i = 0; i < valor.length(); ) {
                int cp = valor.codePointAt(i);
                if ((cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE)
                        || (Character.isISOControl(cp) && cp != '\n' && cp != '\r' && cp != '\t')
                        || cp == 0x2028 || cp == 0x2029) {
                    throw invalida("Las observaciones contienen caracteres no válidos");
                }
                i += Character.charCount(cp);
            }
            String limpio = valor.replace("\r\n", "\n").replace('\r', '\n').strip();
            if (!limpio.isBlank()) {
                return limpio;
            }
        }
        if (requerido) {
            throw invalida("Registra las condiciones del espacio");
        }
        return "no registrado";
    }

    private static String seccion(String etiqueta, String valor) {
        return etiqueta + ": " + valor.replace("\n", "\n  ");
    }

    private static void validarAutenticacion(Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken
                || auth.getName() == null || auth.getName().isBlank()
                || auth.getAuthorities().stream().noneMatch(a -> "ROLE_SUPERVISOR".equals(a.getAuthority()))) {
            throw prohibido();
        }
    }

    private static boolean esDuplicadoMySql(Throwable ex) {
        for (int i = 0; ex != null && i < 16; i++, ex = ex.getCause()) {
            if (ex instanceof SQLException sql && sql.getErrorCode() == 1062
                    && "23000".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static boolean coincide(List<?> resultados, long id) {
        return resultados.size() == 1 && identificador(resultados.getFirst()) == id;
    }

    private static long identificador(Object valor) {
        return valor instanceof Number n ? n.longValue() : 0;
    }

    private static boolean esVerdadero(Object valor) {
        return Boolean.TRUE.equals(valor) || (valor instanceof Number n && n.intValue() == 1);
    }

    private static void exigirUnaFila(int filas) {
        if (filas != 1) {
            throw conflicto("No se confirmó una sola modificación; no se guardó la operación");
        }
    }

    private static ResponseStatusException prohibido() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Solo el supervisor activo asignado puede registrar la operación");
    }

    private static ResponseStatusException invalida(String motivo) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, motivo);
    }

    private static ResponseStatusException conflicto(String motivo) {
        return new ResponseStatusException(HttpStatus.CONFLICT, motivo);
    }

    private static ResponseStatusException bitacoraNoAbierta() {
        return conflicto("No hay una entrega abierta y consistente; no se registró la recepción");
    }
}
