package com.sistema.bitacora.supervisorbitacora;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;

/**
 * Consulta de solo lectura: no registra entregas, devoluciones, avisos ni correos.
 */
@Controller
@ResponseBody
@RequestMapping("/supervisor/api/bitacora-operativa")
@PreAuthorize("hasRole('SUPERVISOR')")
public class BitacoraOperativaConsultaController {
    private static final ZoneId ZONA = ZoneId.of("America/Mexico_City");
    private static final String SQL_COLUMNAS = """
            SELECT s.id,s.folio,DATE_FORMAT(s.fecha_evento,'%Y-%m-%d'),
                   TIME_FORMAT(s.hora_inicio,'%H:%i'),TIME_FORMAT(s.hora_fin,'%H:%i'),
                   e.nombre_espacio,d.nombre_departamento,s.motivo_evento,s.recursos_externos,
                   b.estatus_bitacora,
                   DATE_FORMAT(b.hora_entrada_real,'%Y-%m-%d %H:%i'),
                   DATE_FORMAT(b.hora_salida_real,'%Y-%m-%d %H:%i'),b.id
            """;
    private static final String SQL_FILAS = """
            FROM solicitudes_espacio s
            JOIN espacios e ON e.id=s.espacio_id
            JOIN departamentos d ON d.id=s.departamento_solicitante_id
            LEFT JOIN bitacora_espacios b ON b.solicitud_id=s.id
            LEFT JOIN bitacora_operativa_asignaciones a ON a.solicitud_id=s.id
            WHERE s.estatus_solicitud='APROBADA'
              AND s.fecha_evento>=:desde AND s.fecha_evento<:hasta
              AND (s.usuario_id=:actor OR s.registrado_por_usuario_id=:actor OR a.supervisor_usuario_id=:actor)
            ORDER BY s.fecha_evento,s.hora_inicio,s.id
            """;
    private static final String SQL_SUPERVISOR_ASIGNADO = """
            s.id > 0
            AND CAST(s.estatus_solicitud AS BINARY)=CAST('APROBADA' AS BINARY)
            AND a.supervisor_usuario_id=:actor
            AND (SELECT COUNT(*) FROM bitacora_operativa_asignaciones ax
                 WHERE ax.solicitud_id=s.id)=1
            AND (SELECT CASE WHEN COUNT(*)=1 THEN MAX(ux.id) END
                 FROM usuarios ux
                 JOIN usuario_roles urx ON urx.usuario_id=ux.id
                 JOIN roles rx ON rx.id=urx.rol_id
                 WHERE ux.correo_institucional=:correoOperativo AND ux.activo=1
                   AND rx.nombre_rol='SUPERVISOR')=:actor
            """;
    private static final String SQL_ENTREGA_ABIERTA = """
            b.id > 0
            AND CAST(b.estatus_bitacora AS BINARY)=CAST('ENTREGADA' AS BINARY)
            AND b.hora_entrada_real IS NOT NULL AND b.hora_salida_real IS NULL
            AND b.observaciones_entrega IS NOT NULL AND b.observaciones_recepcion IS NULL
            AND b.registrado_por_usuario_id > 0
            AND (SELECT COUNT(*) FROM bitacora_espacios bx WHERE bx.solicitud_id=s.id)=1
            """;

    private static final String SQL_RECEPCION_CERRADA = """
            b.id > 0
            AND CAST(b.estatus_bitacora AS BINARY)=CAST('RECIBIDA' AS BINARY)
            AND b.hora_entrada_real IS NOT NULL AND b.hora_salida_real IS NOT NULL
            AND (SELECT COUNT(*) FROM bitacora_espacios bx WHERE bx.solicitud_id=s.id)=1
            """;


    private static final String SQL_COLUMNAS_OPERATIVAS = """
            ,CASE WHEN (/* asignado */) AND b.id IS NULL
                   AND NOT EXISTS (SELECT 1 FROM bitacora_espacios bx WHERE bx.solicitud_id=s.id)
                  THEN 1 ELSE 0 END,
             CASE WHEN (/* asignado */) AND (/* abierta */)
                  THEN DATE_FORMAT(b.hora_entrada_real,'%Y-%m-%dT%H:%i:%s.%f') END,
             CASE WHEN (/* asignado */) AND (/* abierta */)
                  THEN b.observaciones_entrega END
                               ,CASE WHEN (/* asignado */) AND (/* cerrada */)
                                     THEN b.observaciones_entrega END
                               ,CASE WHEN (/* asignado */) AND (/* cerrada */)
                                     THEN b.observaciones_recepcion END
            """.replace("/* asignado */", SQL_SUPERVISOR_ASIGNADO)
            .replace("/* abierta */", SQL_ENTREGA_ABIERTA)
            .replace("/* cerrada */", SQL_RECEPCION_CERRADA);

    private final EntityManager em;
    @Value("${bitacora.supervisor.entrega-recepcion-habilitada:false}")
    private String entregaRecepcionHabilitada;

    public BitacoraOperativaConsultaController(EntityManager em) {
        this.em = em;
    }

    public record Reserva(long id, String folio, String fecha, String inicio, String fin,
                          String espacio, String departamento, String evento, String recursosExternos,
                          String estadoBitacora, String entradaReal, String salidaReal,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String accionDisponible,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String observacionesEntrega,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String observacionesEntregaCerrada,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String observacionesRecepcion) {
        public Reserva(long id, String folio, String fecha, String inicio, String fin,
                       String espacio, String departamento, String evento, String recursosExternos,
                       String estadoBitacora, String entradaReal, String salidaReal) {
            this(id, folio, fecha, inicio, fin, espacio, departamento, evento, recursosExternos,
                    estadoBitacora, entradaReal, salidaReal, null, null, null, null);
        }

        private Reserva conAccion(String accion, String observaciones) {
            return new Reserva(id, folio, fecha, inicio, fin, espacio, departamento, evento,
                    recursosExternos, estadoBitacora, entradaReal, salidaReal, accion, observaciones, null, null);
        }
    }

    public record Mes(String mes, List<Reserva> reservas) {
    }

    static YearMonth validarMes(String mes) {
        if (mes == null || !mes.matches("[0-9]{4}-(0[1-9]|1[0-2])")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mes no valido");
        }
        try {
            YearMonth valor = YearMonth.parse(mes);
            if (valor.getYear() < 1000 || valor.getYear() > 9998) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mes fuera de rango");
            }
            return valor;
        } catch (DateTimeParseException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mes no valido");
        }
    }

    @GetMapping
    @Transactional(readOnly = true, timeout = 20)
    public ResponseEntity<Mes> consultar(@RequestParam("mes") String mes, Authentication actor) {
        if (actor == null || !actor.isAuthenticated() || actor.getName() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Acceso no autorizado");
        }
        Number acceso = (Number) em.createNativeQuery("""
                SELECT COALESCE(MAX(u.id),0) FROM usuarios u
                JOIN usuario_roles ur ON ur.usuario_id=u.id
                JOIN roles r ON r.id=ur.rol_id
                WHERE u.correo_institucional=:correo AND u.activo=1
                  AND r.nombre_rol='SUPERVISOR'
                """).setParameter("correo", actor.getName()).getSingleResult();
        if (acceso.longValue() == 0) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Acceso no autorizado");
        }
        YearMonth periodo = validarMes(mes);
        boolean operativa = "true".equalsIgnoreCase(entregaRecepcionHabilitada)
                && acceso.longValue() > 0 && !(actor instanceof AnonymousAuthenticationToken)
                && !actor.getName().isBlank() && actor.getAuthorities() != null
                && actor.getAuthorities().stream().anyMatch(a -> a != null
                && "ROLE_SUPERVISOR".equals(a.getAuthority()));
        Query consulta = em.createNativeQuery(SQL_COLUMNAS
                        + (operativa ? SQL_COLUMNAS_OPERATIVAS : "") + SQL_FILAS)
                .setParameter("desde", java.sql.Date.valueOf(periodo.atDay(1)))
                .setParameter("hasta", java.sql.Date.valueOf(periodo.plusMonths(1).atDay(1)))
                .setParameter("actor", acceso.longValue());
        if (operativa) {
            consulta.setParameter("correoOperativo", actor.getName());
        }
        @SuppressWarnings("unchecked")
        List<Object[]> filas = consulta.setMaxResults(201).getResultList();
        if (filas.size() > 200) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "El mes supera 200 reservas; se requiere paginacion. No se muestran resultados recortados");
        }
        List<Reserva> reservas = filas.stream()
                .map(fila -> operativa ? reservaOperativa(fila) : reserva(fila)).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Mes(mes, reservas));
    }

    private static Reserva reserva(Object[] f) {
        return new Reserva(
                ((Number) f[0]).longValue(), texto(f[1]), texto(f[2]), texto(f[3]), texto(f[4]),
                texto(f[5]), texto(f[6]), texto(f[7]), texto(f[8]),
                f[12] == null ? "SIN REGISTRO" : (f[9] == null ? "ESTADO NO INFORMADO" : texto(f[9])),
                texto(f[10]), texto(f[11]));
    }

    private static Reserva reservaOperativa(Object[] f) {
        Reserva r = reserva(f);
        if (Boolean.TRUE.equals(f[13]) || (f[13] instanceof Number n && n.intValue() == 1)) {
            return r.conAccion("ENTREGA", null);
        }
        if (f[14] instanceof String hora && f[15] instanceof String entrega
                && !entrega.isBlank() && entradaValida(hora)) {
            return r.conAccion("DEVOLUCION", entrega);
        }
        String entregaCerrada = f[16] instanceof String nota && !nota.isBlank() ? nota : null;
        String recepcion = f[17] instanceof String nota && !nota.isBlank() ? nota : null;

        if (entregaCerrada == null && recepcion == null) {
            return r;
        }

        return new Reserva(
                r.id(), r.folio(), r.fecha(), r.inicio(), r.fin(),
                r.espacio(), r.departamento(), r.evento(), r.recursosExternos(),
                r.estadoBitacora(), r.entradaReal(), r.salidaReal(),
                null, null, entregaCerrada, recepcion);
    }

    private static boolean entradaValida(String valor) {
        try {
            LocalDateTime hora = LocalDateTime.parse(valor);
            return hora.getYear() >= 1000 && hora.getYear() <= 9999 && hora.getNano() == 0
                    && ZONA.getRules().getValidOffsets(hora).size() == 1;
        } catch (DateTimeParseException ex) {
            return false;
        }
    }

    private static String texto(Object valor) {
        return valor == null ? "" : valor.toString();
    }
}
