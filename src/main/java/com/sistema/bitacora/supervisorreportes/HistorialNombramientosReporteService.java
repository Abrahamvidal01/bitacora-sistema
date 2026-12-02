package com.sistema.bitacora.supervisorreportes;

import com.sistema.bitacora.service.NombramientoDepartamentoService;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Invoke through Spring: actor check and existing history bean share the outer read-only snapshot. */
@Service
public class HistorialNombramientosReporteService {
    static final int LIMITE = 2000;
    static final long MAX_SAFE = 9007199254740991L;
    static final long MAX_UTF8 = 8L * 1024 * 1024;
    static final String ACTOR = """
        SELECT COUNT(*) FROM usuarios u
        WHERE u.correo_institucional = ? AND u.activo = 1
          AND EXISTS (SELECT 1 FROM usuario_roles ur JOIN roles r ON r.id = ur.rol_id
                      WHERE ur.usuario_id = u.id AND BINARY r.nombre_rol = BINARY 'SUPERVISOR')
        """;
    private final JdbcTemplate jdbc;
    private final NombramientoDepartamentoService historial;

    public HistorialNombramientosReporteService(JdbcTemplate jdbc, NombramientoDepartamentoService historial) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.historial = Objects.requireNonNull(historial);
    }

    @PreAuthorize("hasRole('SUPERVISOR')")
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW,
            isolation = Isolation.REPEATABLE_READ, timeout = 30)
    public Datos consultar(Authentication authentication) {
        String identity = identidad(authentication);
        Long actors = jdbc.queryForObject(ACTOR, Long.class, identity);
        if (actors == null || actors != 1L) throw denied();
        // SAME bean/method as ViewController. The existing method loads ALL rows first.
        // This cap is deliberately AFTER that load: it is NOT a bounded database query.
        var source = historial.listarHistorialParaVista();
        if (source == null || source.size() > LIMITE) throw inconsistent();
        try {
            List<Fila> rows = new ArrayList<>(source.size());
            for (var r : source) {
                if (r == null) throw new IllegalArgumentException("Historial inconsistente.");
                rows.add(new Fila(r.id(), r.departamento(), r.titular(), r.correo(), r.fechaInicio(),
                        r.fechaFin(), r.fechaRegistro(), r.autorAlta(), r.autorFin(), r.motivoFin()));
            }
            return new Datos(rows); // no sorting, no active-account or department filter
        } catch (IllegalArgumentException exception) { throw inconsistent(); }
    }

    public record Fila(Long id, String departamento, String titular, String correo,
            LocalDateTime fechaInicio, LocalDateTime fechaFin, LocalDateTime fechaRegistro,
            String autorAlta, String autorFin, String motivoFin) {
        public Fila {
            if (id == null || id <= 0 || id > MAX_SAFE || !texto(departamento,100,true)
                    || !texto(titular,150,true) || !texto(correo,100,true) || !fecha(fechaInicio)
                    || !fecha(fechaRegistro) || (fechaFin != null && (!fecha(fechaFin)
                    || fechaFin.isBefore(fechaInicio))) || !texto(autorAlta,150,true)
                    || !texto(autorFin,150,false) || !texto(motivoFin,255,false))
                throw new IllegalArgumentException("Fila de reporte no valida.");
        }
        public String estado() { return fechaFin == null ? "ABIERTO" : "FINALIZADO"; }
        @Override public String toString() { return "Fila[REDACTADO]"; }
    }
    public record Datos(List<Fila> filas) {
        public Datos {
            if (filas == null || filas.size() > LIMITE) throw new IllegalArgumentException("Reporte incompleto.");
            Set<Long> ids = new HashSet<>();
            long bytes = 0;
            for (Fila row : filas) {
                if (row == null || !ids.add(row.id())) throw new IllegalArgumentException("Reporte inconsistente.");
                for (String s : new String[]{row.departamento(),row.titular(),row.correo(),row.autorAlta(),row.autorFin(),row.motivoFin()})
                    if (s != null) bytes += s.getBytes(StandardCharsets.UTF_8).length;
                if (bytes > MAX_UTF8) throw new IllegalArgumentException("Reporte demasiado extenso.");
            }
            filas = List.copyOf(filas);
        }
        public int total() { return filas.size(); }
        @Override public String toString() { return "Datos[total=" + total() + ",filas=REDACTADAS]"; }
    }
    private static boolean fecha(LocalDateTime value) {
        return value != null && value.getYear() >= 1000 && value.getYear() <= 9999;
    }
    static boolean texto(String value, int max, boolean required) {
        if (value == null) return !required;
        if ((required && value.isBlank()) || value.codePointCount(0,value.length()) > max) return false;
        for (int i = 0; i < value.length();) {
            int c = value.codePointAt(i);
            if (Character.isISOControl(c) || c < 32 || (c >= 0xD800 && c <= 0xDFFF)
                    || c == 0xFFFE || c == 0xFFFF) return false;
            i += Character.charCount(c);
        }
        return true;
    }
    private static String identidad(Authentication auth) {
        if (auth == null || auth != SecurityContextHolder.getContext().getAuthentication()
                || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken
                || auth.getPrincipal() == null || auth.getAuthorities() == null
                || auth.getAuthorities().stream().noneMatch(a -> a != null && "ROLE_SUPERVISOR".equals(a.getAuthority()))) throw denied();
        if (auth.getPrincipal() instanceof String p && "anonymousUser".equalsIgnoreCase(p.strip())) throw denied();
        String name = auth.getName();
        if (!texto(name,100,true)) throw denied();
        String canonical = name.strip().toLowerCase(Locale.ROOT);
        if ("anonymoususer".equals(canonical) || canonical.codePoints().anyMatch(c -> Character.isWhitespace(c)
                || Character.isSpaceChar(c) || Character.getType(c) == Character.FORMAT)) throw denied();
        return canonical;
    }
    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,"Se requiere supervisor activo.");
    }
    private static ResponseStatusException inconsistent() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"No se puede generar un reporte completo y confiable.");
    }
}
