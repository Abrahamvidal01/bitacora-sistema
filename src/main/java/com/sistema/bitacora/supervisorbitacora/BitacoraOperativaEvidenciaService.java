package com.sistema.bitacora.supervisorbitacora;

import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Consulta interna de evidencia de una reserva. No expone una ruta ni genera documentos. */
@Service
public class BitacoraOperativaEvidenciaService {
    private static final String SQL = """
            SELECT s.id, s.folio,
                   DATE_FORMAT(s.fecha_evento, '%Y-%m-%d'), e.nombre_espacio,
                   DATE_FORMAT(b.hora_entrada_real, '%Y-%m-%dT%H:%i:%s.%f'),
                   DATE_FORMAT(b.hora_salida_real, '%Y-%m-%dT%H:%i:%s.%f'),
                   b.observaciones_entrega, b.observaciones_recepcion
            FROM solicitudes_espacio s
            JOIN espacios e ON e.id = s.espacio_id
            JOIN bitacora_operativa_asignaciones a ON a.solicitud_id = s.id
            JOIN bitacora_espacios b ON b.solicitud_id = s.id
            WHERE s.id = :solicitudId AND s.id > 0
              AND CAST(s.estatus_solicitud AS BINARY) = CAST('APROBADA' AS BINARY)
              AND a.supervisor_usuario_id > 0
              AND a.supervisor_usuario_id = (
                  SELECT CASE WHEN COUNT(*) = 1 THEN MAX(ux.id) END
                  FROM usuarios ux
                  JOIN usuario_roles urx ON urx.usuario_id = ux.id
                  JOIN roles rx ON rx.id = urx.rol_id
                  WHERE ux.correo_institucional = :correoOperativo
                    AND ux.activo = 1
                    AND rx.nombre_rol = 'SUPERVISOR'
              )
              AND (SELECT COUNT(*) FROM bitacora_operativa_asignaciones ax
                   WHERE ax.solicitud_id = s.id) = 1
              AND b.id > 0
              AND CAST(b.estatus_bitacora AS BINARY) = CAST('RECIBIDA' AS BINARY)
              AND b.hora_entrada_real IS NOT NULL
              AND b.hora_salida_real IS NOT NULL
              AND (SELECT COUNT(*) FROM bitacora_espacios bx
                   WHERE bx.solicitud_id = s.id) = 1
            """;

    private final EntityManager em;
    private final boolean habilitada;

    public BitacoraOperativaEvidenciaService(EntityManager em,
            @Value("${bitacora.supervisor.entrega-recepcion-habilitada:false}") String valorBandera) {
        this.em = Objects.requireNonNull(em);
        this.habilitada = "true".equalsIgnoreCase(valorBandera);
    }

    /**
     * Exige el Authentication del contexto Spring activo. No valida una sesión HTTP;
     * el futuro controlador debe exigirla antes de invocar este servicio.
     * Devuelve vacío para bandera apagada, reserva ausente, ajena o no elegible.
     */
    @Transactional(readOnly = true, timeout = 20)
    public Optional<Evidencia> buscar(long solicitudId, Authentication actor) {
        String correo = correoSupervisor(actor);
        if (solicitudId <= 0) throw new IllegalArgumentException("Solicitud no válida.");
        if (!habilitada) return Optional.empty();

        List<?> filas = em.createNativeQuery(SQL)
                .setParameter("solicitudId", solicitudId)
                .setParameter("correoOperativo", correo)
                .setMaxResults(2)
                .getResultList();
        if (filas.size() != 1) return Optional.empty();
        return Optional.of(mapear(filas.get(0), solicitudId));
    }

    private static String correoSupervisor(Authentication actor) {
        if (actor == null || actor != SecurityContextHolder.getContext().getAuthentication()
                || !actor.isAuthenticated() || actor instanceof AnonymousAuthenticationToken
                || actor.getPrincipal() == null
                || (actor.getPrincipal() instanceof String p && "anonymousUser".equalsIgnoreCase(p.strip()))) {
            throw accesoDenegado();
        }
        String correo = actor.getName();
        if (correo == null || correo.isBlank() || "anonymousUser".equalsIgnoreCase(correo.strip())
                || actor.getAuthorities() == null || actor.getAuthorities().stream()
                        .noneMatch(a -> a != null && "ROLE_SUPERVISOR".equals(a.getAuthority()))) {
            throw accesoDenegado();
        }
        return correo;
    }

    private static Evidencia mapear(Object resultado, long solicitudId) {
        if (!(resultado instanceof Object[] fila) || fila.length != 8
                || !(fila[0] instanceof Number id) || id.longValue() != solicitudId) {
            throw new EvidenciaInconsistente();
        }
        try {
            return new Evidencia(solicitudId, texto(fila[1]), LocalDate.parse(textoRequerido(fila[2])),
                    texto(fila[3]), LocalDateTime.parse(textoRequerido(fila[4])),
                    LocalDateTime.parse(textoRequerido(fila[5])), texto(fila[6]), texto(fila[7]));
        } catch (DateTimeParseException ex) {
            // No conservar la causa: puede contener el dato de entrada.
            throw new EvidenciaInconsistente();
        }
    }

    private static String texto(Object valor) {
        if (valor == null || valor instanceof String) return (String) valor;
        throw new EvidenciaInconsistente();
    }

    private static String textoRequerido(Object valor) {
        String texto = texto(valor);
        if (texto == null) throw new EvidenciaInconsistente();
        return texto;
    }

    private static AccessDeniedException accesoDenegado() {
        return new AccessDeniedException("Operación no autorizada.");
    }

    public static final class EvidenciaInconsistente extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private EvidenciaInconsistente() {
            super("No se pudo obtener evidencia consistente.");
        }
    }

    /** Horas locales registradas, sin conversión de zona. Conserva notas y nulos tal como se leyeron. */
    public record Evidencia(long solicitudId, String folio, LocalDate fechaEvento, String espacio,
            LocalDateTime entradaReal, LocalDateTime salidaReal, String observacionesEntrega,
            String observacionesRecepcion) {
        @Override
        public String toString() {
            return "Evidencia[contenido omitido]";
        }
    }
}
