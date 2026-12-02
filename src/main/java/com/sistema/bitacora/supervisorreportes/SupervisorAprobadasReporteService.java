package com.sistema.bitacora.supervisorreportes;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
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

/** Read-only report query. Invoke through the Spring transactional proxy. */
@Service
public class SupervisorAprobadasReporteService {
    static final int LIMITE = 2000;
    static final long MAX_SAFE = 9007199254740991L;
    static final Set<String> MODALIDADES = Set.of("NORMAL", "URGENTE_INVENTARIO", "URGENTE_REQUISICION");
    static final String ACTOR = """
        SELECT COUNT(*) FROM usuarios u
        WHERE u.correo_institucional = ? AND u.activo = 1
          AND EXISTS (SELECT 1 FROM usuario_roles ur JOIN roles r ON r.id = ur.rol_id
                      WHERE ur.usuario_id = u.id AND BINARY r.nombre_rol = BINARY 'SUPERVISOR')
        """;
    // Same known states/modalities as the KPI; duplicates are additionally rejected.
    static final String RESUMEN = """
        SELECT COUNT(*) AS total, COUNT(DISTINCT s.id) AS unicas,
          COALESCE(SUM(CASE WHEN BINARY c.modalidad IN
            ('NORMAL','URGENTE_INVENTARIO','URGENTE_REQUISICION') THEN 1 ELSE 0 END),0) AS clasificadas,
          COALESCE(SUM(CASE WHEN BINARY s.estatus_solicitud IN
            ('APROBADA','PENDIENTE','RECHAZADA','CANCELADA') THEN 1 ELSE 0 END),0) AS reconocidas,
          COALESCE(SUM(CASE WHEN BINARY s.estatus_solicitud = BINARY 'APROBADA' THEN 1 ELSE 0 END),0) AS aprobadas
        FROM solicitudes_espacio s
        LEFT JOIN confirmaciones_reserva c ON c.solicitud_id = s.id
        WHERE s.fecha_evento >= ? AND s.fecha_evento < ?
        """;
    static final String FILAS = """
        SELECT s.id, s.folio, u.nombre_completo AS solicitante,
          d.nombre_departamento AS departamento, e.nombre_espacio AS espacio,
          s.fecha_evento, s.hora_inicio, s.hora_fin, s.estatus_solicitud, c.modalidad,
          CASE WHEN s.ruta_oficio_reservacion IS NOT NULL AND TRIM(s.ruta_oficio_reservacion) <> '' THEN 1 ELSE 0 END AS oficio,
          CASE WHEN s.ruta_requisicion IS NOT NULL AND TRIM(s.ruta_requisicion) <> '' THEN 1 ELSE 0 END AS requisicion,
          CASE WHEN s.ruta_oficio_requisicion IS NOT NULL AND TRIM(s.ruta_oficio_requisicion) <> '' THEN 1 ELSE 0 END AS legada
        FROM solicitudes_espacio s
        LEFT JOIN confirmaciones_reserva c ON c.solicitud_id = s.id
        LEFT JOIN usuarios u ON u.id = s.usuario_id
        LEFT JOIN departamentos d ON d.id = s.departamento_solicitante_id
        LEFT JOIN espacios e ON e.id = s.espacio_id
        WHERE s.fecha_evento >= ? AND s.fecha_evento < ?
          AND BINARY s.estatus_solicitud = BINARY 'APROBADA'
        ORDER BY s.fecha_evento ASC, s.hora_inicio ASC, s.id ASC LIMIT 2001
        """;
    private final JdbcTemplate jdbc;
    public SupervisorAprobadasReporteService(JdbcTemplate jdbc) { this.jdbc = Objects.requireNonNull(jdbc); }

    @PreAuthorize("hasRole('SUPERVISOR')")
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW,
            isolation = Isolation.REPEATABLE_READ, timeout = 30)
    public Datos consultar(String mes, Authentication authentication) {
        String identity = identidad(authentication);
        YearMonth month = mes(mes);
        Long actors = jdbc.queryForObject(ACTOR, Long.class, identity);
        if (actors == null || actors != 1L) throw denied();
        Date start = Date.valueOf(month.atDay(1));
        Date end = Date.valueOf(month.plusMonths(1).atDay(1));
        List<Sumas> sums = jdbc.query(RESUMEN, (RowMapper<Sumas>) (rs, n) -> new Sumas(
                count(rs.getObject("total")), count(rs.getObject("unicas")),
                count(rs.getObject("clasificadas")), count(rs.getObject("reconocidas")),
                count(rs.getObject("aprobadas"))), start, end);
        if (sums.size() != 1) throw inconsistent();
        Sumas sum = sums.getFirst();
        if (sum.total() != sum.unicas() || sum.clasificadas() != sum.total()
                || sum.reconocidas() != sum.total() || sum.aprobadas() > sum.total()
                || sum.aprobadas() > LIMITE) throw inconsistent();
        try {
            List<Fila> rows = jdbc.query(FILAS, (RowMapper<Fila>) (rs, n) -> {
                Date day = rs.getDate("fecha_evento");
                java.sql.Time startTime = rs.getTime("hora_inicio"), endTime = rs.getTime("hora_fin");
                return new Fila(positive(rs.getObject("id")), rs.getString("folio"),
                        rs.getString("solicitante"), rs.getString("departamento"), rs.getString("espacio"),
                        day == null ? null : day.toLocalDate(), startTime == null ? null : startTime.toLocalTime(),
                        endTime == null ? null : endTime.toLocalTime(), rs.getString("estatus_solicitud"),
                        rs.getString("modalidad"), flag(rs, "oficio"), flag(rs, "requisicion"), flag(rs, "legada"));
            }, start, end);
            if (rows.size() != sum.aprobadas()) throw inconsistent();
            return new Datos(month.toString(), sum.aprobadas(), rows);
        } catch (IllegalArgumentException malformed) { throw inconsistent(); }
    }

    private record Sumas(long total, long unicas, long clasificadas, long reconocidas, long aprobadas) { }
    public record Fila(long id, String folio, String solicitante, String departamento, String espacio,
            LocalDate fecha, LocalTime inicio, LocalTime fin, String estado, String modalidad,
            boolean oficioRegistrado, boolean requisicionRegistrada, boolean referenciaLegada) {
        public Fila {
            if (id <= 0 || id > MAX_SAFE || !texto(folio, 30) || !texto(solicitante, 150)
                    || !texto(departamento, 100) || !texto(espacio, 500)
                    || fecha == null || inicio == null || fin == null || !fin.isAfter(inicio)
                    || !"APROBADA".equals(estado) || !MODALIDADES.contains(modalidad == null ? "" : modalidad)) {
                throw new IllegalArgumentException("Fila de reporte no valida.");
            }
        }
        @Override public String toString() { return "Fila[REDACTADO]"; }
    }
    public record Datos(String mes, long total, List<Fila> filas) {
        public Datos {
            YearMonth month = SupervisorAprobadasReporteService.mes(mes);
            if (filas == null || total < 0 || total > LIMITE || filas.size() != total)
                throw new IllegalArgumentException("Reporte incompleto.");
            Set<Long> ids = new HashSet<>();
            for (Fila row : filas) {
                if (row == null || !YearMonth.from(row.fecha()).equals(month) || !ids.add(row.id()))
                    throw new IllegalArgumentException("Reporte inconsistente.");
            }
            filas = List.copyOf(filas);
        }
        @Override public String toString() { return "Datos[mes=" + mes + ",total=" + total + ",filas=REDACTADAS]"; }
    }
    static YearMonth mes(String value) {
        if (value == null || !value.matches("[1-9][0-9]{3}-(0[1-9]|1[0-2])")) throw invalid();
        YearMonth month = YearMonth.parse(value);
        if (month.getYear() < 1000 || month.getYear() > 9998) throw invalid();
        return month;
    }
    static boolean texto(String value, int max) {
        if (value == null || value.strip().isEmpty() || value.codePointCount(0, value.length()) > max) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(++i))) return false;
            } else if (Character.isLowSurrogate(c) || Character.isISOControl(c)) return false;
        }
        return true;
    }
    static long count(Object value) {
        if (!(value instanceof Number number)) throw inconsistent();
        try {
            long count = new BigDecimal(number.toString()).longValueExact();
            if (count < 0 || count > MAX_SAFE) throw inconsistent();
            return count;
        } catch (ArithmeticException | NumberFormatException exception) { throw inconsistent(); }
    }
    private static long positive(Object value) {
        long result = count(value);
        if (result == 0) throw inconsistent();
        return result;
    }
    private static boolean flag(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        if (rs.wasNull() || (value != 0 && value != 1)) throw inconsistent();
        return value == 1;
    }
    private static String identidad(Authentication auth) {
        if (auth == null || auth != SecurityContextHolder.getContext().getAuthentication()
                || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken
                || auth.getPrincipal() == null || auth.getAuthorities() == null
                || auth.getAuthorities().stream().noneMatch(a -> a != null && "ROLE_SUPERVISOR".equals(a.getAuthority()))) throw denied();
        if (auth.getPrincipal() instanceof String p && "anonymousUser".equalsIgnoreCase(p.strip())) throw denied();
        String name = auth.getName();
        if (!texto(name, 100)) throw denied();
        String canonical = name.strip().toLowerCase(Locale.ROOT);
        if ("anonymoususer".equals(canonical) || canonical.codePoints().anyMatch(c -> Character.isWhitespace(c)
                || Character.isSpaceChar(c) || Character.getType(c) == Character.FORMAT)) throw denied();
        return canonical;
    }
    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Selecciona un mes valido entre 1000-01 y 9998-12.");
    }
    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Se requiere supervisor activo.");
    }
    private static ResponseStatusException inconsistent() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "No se puede generar un reporte completo y confiable.");
    }
}
