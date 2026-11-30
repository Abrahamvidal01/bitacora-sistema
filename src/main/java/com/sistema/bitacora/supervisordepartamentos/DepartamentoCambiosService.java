package com.sistema.bitacora.supervisordepartamentos;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import com.sistema.bitacora.supervisordepartamentos.DepartamentoGestionService.DepartamentoVista;

/** Internal backend only: no HTTP mapping, no startup writes, no schema changes. */
@Service
public class DepartamentoCambiosService {
    static final String AUTH = "hasRole('ADMINISTRADOR') and hasRole('SUPERVISOR')";
    static final ZoneId ZONE = ZoneId.of("America/Mexico_City");
    static final String LOCK_DEPARTMENT = """
        SELECT id, nombre_departamento, clave_departamento, activo, cupo_mensual
        FROM departamentos WHERE id = ? FOR UPDATE
        """;
    static final String LOCK_ACTOR = """
        SELECT u.id, u.correo_institucional, u.activo FROM usuarios u
        WHERE BINARY LOWER(TRIM(u.correo_institucional)) = BINARY ? ORDER BY u.id FOR UPDATE
        """;
    static final String LOCK_ROLES = """
        SELECT r.nombre_rol FROM usuario_roles ur JOIN roles r ON r.id = ur.rol_id
        WHERE ur.usuario_id = ? ORDER BY r.id, ur.rol_id FOR UPDATE
        """;
    static final String DUPLICATE = """
        SELECT COUNT(*) FROM departamentos WHERE nombre_departamento = ? AND id <> ?
        """;
    static final String OPEN_APPOINTMENTS = """
        SELECT COUNT(*) FROM nombramientos_departamento
        WHERE departamento_id = ? AND fecha_fin IS NULL
        """;
    // Any nonterminal/unknown/null status of a not-ended reservation blocks the change.
    static final String NOT_ENDED_RESERVATIONS = """
        SELECT COUNT(*) FROM solicitudes_espacio
        WHERE departamento_solicitante_id = ?
          AND (fecha_evento > ? OR (fecha_evento = ? AND hora_fin > ?))
          AND (estatus_solicitud IS NULL OR BINARY estatus_solicitud NOT IN (BINARY 'RECHAZADA', BINARY 'CANCELADA'))
        """;
    static final String UPDATE_TEXT = """
        UPDATE departamentos SET nombre_departamento = ?, clave_departamento = ? WHERE id = ?
        """;
    static final String DISABLE = "UPDATE departamentos SET activo = 0 WHERE id = ?";
    static final String ENABLE = "UPDATE departamentos SET activo = 1 WHERE id = ?";
    static final String AUDIT = """
        INSERT INTO historial_departamentos
        (departamento_id, realizado_por_usuario_id, tipo_accion,
         nombre_anterior, nombre_nuevo, clave_anterior, clave_nueva,
         activo_anterior, activo_nuevo, cupo_anterior, cupo_nuevo, fecha_evento_utc)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;

    private final JdbcTemplate jdbc;
    private final Clock clock;
    public DepartamentoCambiosService(JdbcTemplate jdbc, @Qualifier("relojReservas") Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.clock = Objects.requireNonNull(clock);
    }

    /** Full visible snapshot: ordinary stale protection, NOT ABA protection or replay identity. */
    public record EstadoEsperado(String nombre, String clave, boolean activo, int cupoMensual) {
        @Override public String toString() { return "EstadoEsperado[REDACTADO]"; }
    }
    public record Edicion(Long id, EstadoEsperado esperado, String nombre, String clave) {
        @Override public String toString() { return "Edicion[REDACTADO]"; }
    }
    public record CambioEstado(Long id, EstadoEsperado esperado) {
        @Override public String toString() { return "CambioEstado[REDACTADO]"; }
    }
    private record Stored(long id, String nombre, String clave, Integer activo, Integer cupo) { }
    private record Actor(long id, String correo, Integer activo) { }

    @PreAuthorize(AUTH)
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
                   rollbackFor = Exception.class, timeout = 30)
    public DepartamentoVista editar(Edicion command, Authentication authentication) {
        String identity = identity(authentication);
        if (command == null) throw invalid();
        checkCommand(command.id(), command.esperado());
        String nombre = normalized(command.nombre(), 100, false);
        String clave = normalized(command.clave(), 20, true);
        // Confirmation uses department -> users; NEVER lock actor -> department here.
        List<Stored> rows = lockDepartment(command.id());
        long actorId = lockActor(identity);
        Stored before = checkedDepartment(rows, command.id());
        checkSnapshot(before, command.esperado());
        if (before.nombre().equals(nombre) && Objects.equals(before.clave(), clave)) throw noChange();
        if (count(DUPLICATE, nombre, before.id()) != 0) throw conflict();
        requireOne(jdbc.update(UPDATE_TEXT, nombre, clave, before.id()));
        Stored after = new Stored(before.id(), nombre, clave, before.activo(), before.cupo());
        audit(before, after, actorId, "EDICION_DEPARTAMENTO", clock.instant());
        return view(after);
    }

    @PreAuthorize(AUTH)
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
                   rollbackFor = Exception.class, timeout = 30)
    public DepartamentoVista desactivar(CambioEstado command, Authentication authentication) {
        String identity = identity(authentication);
        if (command == null) throw invalid();
        checkCommand(command.id(), command.esperado());
        List<Stored> rows = lockDepartment(command.id());
        long actorId = lockActor(identity);
        Stored before = checkedDepartment(rows, command.id());
        checkSnapshot(before, command.esperado());
        if (before.activo() == 0) throw noChange();
        if (count(OPEN_APPOINTMENTS, before.id()) != 0) throw blocked();
        Instant instant = clock.instant();
        LocalDateTime local = LocalDateTime.ofInstant(instant, ZONE);
        if (count(NOT_ENDED_RESERVATIONS, before.id(), local.toLocalDate(),
                local.toLocalDate(), local.toLocalTime()) != 0) throw blocked();
        requireOne(jdbc.update(DISABLE, before.id()));
        Stored after = new Stored(before.id(), before.nombre(), before.clave(), 0, before.cupo());
        audit(before, after, actorId, "DESACTIVACION_DEPARTAMENTO", instant);
        return view(after);
    }

    @PreAuthorize(AUTH)
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
                   rollbackFor = Exception.class, timeout = 30)
    public DepartamentoVista reactivar(CambioEstado command, Authentication authentication) {
        String identity = identity(authentication);
        if (command == null) throw invalid();
        checkCommand(command.id(), command.esperado());
        List<Stored> rows = lockDepartment(command.id());
        long actorId = lockActor(identity);
        Stored before = checkedDepartment(rows, command.id());
        checkSnapshot(before, command.esperado());
        if (before.activo() == 1) throw noChange();
        requireOne(jdbc.update(ENABLE, before.id()));
        Stored after = new Stored(before.id(), before.nombre(), before.clave(), 1, before.cupo());
        audit(before, after, actorId, "ACTIVACION_DEPARTAMENTO", clock.instant());
        return view(after);
    }

    private List<Stored> lockDepartment(Long id) {
        return jdbc.query(LOCK_DEPARTMENT, (RowMapper<Stored>) (rs, n) -> {
            long value = rs.getLong("id");
            if (rs.wasNull()) value = 0;
            return new Stored(value, rs.getString("nombre_departamento"), rs.getString("clave_departamento"),
                              nullableInt(rs, "activo"), nullableInt(rs, "cupo_mensual"));
        }, id);
    }
    private static Stored checkedDepartment(List<Stored> rows, long id) {
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Departamento no disponible.");
        if (rows.size() != 1) throw inconsistent();
        Stored row = rows.getFirst();
        if (row.id() != id || !storedText(row.nombre(), 100, false) || !storedText(row.clave(), 20, true)
                || row.activo() == null || (row.activo() != 0 && row.activo() != 1)
                || row.cupo() == null || (row.cupo() != 1 && row.cupo() != 4)) throw inconsistent();
        return row;
    }
    private long lockActor(String identity) {
        List<Actor> actors = jdbc.query(LOCK_ACTOR, (RowMapper<Actor>) (rs, n) -> {
            long id = rs.getLong("id");
            if (rs.wasNull()) id = 0;
            return new Actor(id, rs.getString("correo_institucional"), nullableInt(rs, "activo"));
        }, identity);
        if (actors.size() != 1) throw forbidden();
        Actor actor = actors.getFirst();
        if (actor.id() <= 0 || actor.activo() == null || actor.activo() != 1
                || actor.correo() == null || !identity.equals(canonicalIdentity(actor.correo()))) throw forbidden();
        List<String> roles = jdbc.query(LOCK_ROLES, (RowMapper<String>) (rs, n) -> rs.getString("nombre_rol"), actor.id());
        if (!roles.contains("ADMINISTRADOR") || !roles.contains("SUPERVISOR")) throw forbidden();
        return actor.id();
    }
    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        if (value == null || value < 0) throw inconsistent();
        return value;
    }
    private void audit(Stored before, Stored after, long actorId, String action, Instant instant) {
        requireOne(jdbc.update(AUDIT, before.id(), actorId, action,
                before.nombre(), after.nombre(), before.clave(), after.clave(),
                before.activo(), after.activo(), before.cupo(), after.cupo(),
                LocalDateTime.ofInstant(instant, ZoneOffset.UTC)));
    }
    private static DepartamentoVista view(Stored row) {
        return new DepartamentoVista(row.id(), row.nombre(), row.clave(), row.activo() == 1, row.cupo());
    }
    private static void checkCommand(Long id, EstadoEsperado expected) {
        if (id == null || id <= 0 || expected == null
                || !storedText(expected.nombre(), 100, false) || !storedText(expected.clave(), 20, true)
                || (expected.cupoMensual() != 1 && expected.cupoMensual() != 4)) throw invalid();
    }
    private static void checkSnapshot(Stored row, EstadoEsperado expected) {
        if (!row.nombre().equals(expected.nombre()) || !Objects.equals(row.clave(), expected.clave())
                || (row.activo() == 1) != expected.activo() || row.cupo() != expected.cupoMensual()) throw conflict();
    }
    private static String identity(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication != SecurityContextHolder.getContext().getAuthentication()
                || authentication instanceof AnonymousAuthenticationToken) throw forbidden();
        Object principal = authentication.getPrincipal();
        if (principal == null || (principal instanceof String text
                && "anonymousUser".equalsIgnoreCase(text.strip()))) throw forbidden();
        var authorities = authentication.getAuthorities();
        if (authorities == null
                || authorities.stream().noneMatch(a -> a != null && "ROLE_ADMINISTRADOR".equals(a.getAuthority()))
                || authorities.stream().noneMatch(a -> a != null && "ROLE_SUPERVISOR".equals(a.getAuthority()))) throw forbidden();
        return canonicalIdentity(authentication.getName());
    }
    private static String canonicalIdentity(String value) {
        if (value == null || !safeUnicode(value)) throw forbidden();
        String text = value.strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty() || "anonymoususer".equals(text) || text.codePointCount(0, text.length()) > 100
                || text.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)
                    || Character.getType(c) == Character.FORMAT)) throw forbidden();
        return text;
    }
    private static String normalized(String value, int maximum, boolean optional) {
        if (value == null) {
            if (optional) return null;
            throw invalid();
        }
        if (!safeUnicode(value)) throw invalid();
        String text = value.strip();
        if (text.isEmpty() || value.isBlank()) {
            if (optional) return null;
            throw invalid();
        }
        if (text.codePointCount(0, text.length()) > maximum) throw invalid();
        return text;
    }
    private static boolean storedText(String value, int maximum, boolean optional) {
        return value == null ? optional : safeUnicode(value)
                && value.codePointCount(0, value.length()) <= maximum && (optional || !value.strip().isEmpty());
    }
    private static boolean safeUnicode(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(++i))) return false;
            } else if (Character.isLowSurrogate(c) || Character.isISOControl(c)) return false;
        }
        return true;
    }
    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }
    private static void requireOne(int count) {
        if (count != 1) throw new IllegalStateException("No se completo una unica escritura.");
    }
    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Datos de cambio no validos.");
    }
    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Se requiere cuenta activa con ambos roles vigentes.");
    }
    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Datos cambiados o nombre no disponible; volver a consultar.");
    }
    private static ResponseStatusException noChange() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "El cambio solicitado no modifica el estado actual.");
    }
    private static ResponseStatusException blocked() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Existen nombramientos abiertos o reservas no finalizadas.");
    }
    private static ResponseStatusException inconsistent() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Datos inconsistentes; requieren revision.");
    }
}
