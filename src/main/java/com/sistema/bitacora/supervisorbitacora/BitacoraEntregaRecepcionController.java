package com.sistema.bitacora.supervisorbitacora;

import com.sistema.bitacora.supervisorbitacora.BitacoraEntregaRecepcionService.Registro;
import com.sistema.bitacora.supervisorbitacora.BitacoraEntregaRecepcionService.Resultado;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/supervisor/api/bitacora-entrega-recepcion")
@PreAuthorize("isFullyAuthenticated() and hasRole('SUPERVISOR')")
@ConditionalOnProperty(name = "bitacora.supervisor.entrega-recepcion-habilitada",
        havingValue = "true", matchIfMissing = false)
public class BitacoraEntregaRecepcionController {
    private static final Set<String> CAMPOS = Set.of(
            "horaReal", "condicionesEspacio", "materialesEscuela", "materialesRequisicion");
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Pattern HORA = Pattern.compile(
            "[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(?::[0-9]{2})?");
    private static final int MAX_OBSERVACION = 1000;
    private static final AuthenticationTrustResolver CONFIANZA = new AuthenticationTrustResolverImpl();
    private final BitacoraEntregaRecepcionService servicio;

    public BitacoraEntregaRecepcionController(BitacoraEntregaRecepcionService servicio) {
        this.servicio = Objects.requireNonNull(servicio);
    }

    @PostMapping(value = "/{id}/entrega", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Resultado> entrega(@PathVariable("id") String id,
            HttpServletRequest request, Authentication auth) {
        exigirSesion(request, auth);
        long solicitudId = solicitudId(id);
        Registro registro = registro(request);
        return confirmada(servicio.registrarEntrega(solicitudId, registro, auth),
                solicitudId, BitacoraEntregaRecepcionService.ENTREGADA, registro.horaReal());
    }

    @PostMapping(value = "/{id}/devolucion", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Resultado> devolucion(@PathVariable("id") String id,
            HttpServletRequest request, Authentication auth) {
        exigirSesion(request, auth);
        long solicitudId = solicitudId(id);
        Registro registro = registro(request);
        return confirmada(servicio.registrarRecepcion(solicitudId, registro, auth),
                solicitudId, BitacoraEntregaRecepcionService.RECIBIDA, registro.horaReal());
    }

    private static void exigirSesion(HttpServletRequest request, Authentication auth) {
        if (!esSupervisor(auth) || auth != SecurityContextHolder.getContext().getAuthentication()) {
            throw denegado();
        }
        HttpSession sesion = request.getSession(false);
        if (sesion == null) throw denegado();
        final Object valor;
        try {
            valor = sesion.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        } catch (IllegalStateException sesionInvalidada) {
            throw denegado();
        }
        if (!(valor instanceof SecurityContext guardado)) throw denegado();
        Authentication persistida = guardado.getAuthentication();
        // El filtro web puede actualizar la instancia al refrescar los permisos de la misma cuenta.
        if (!esSupervisor(persistida) || !auth.getName().equals(persistida.getName())) throw denegado();
    }

    private static boolean esSupervisor(Authentication auth) {
        return CONFIANZA.isFullyAuthenticated(auth) && auth.getPrincipal() != null
                && auth.getName() != null && !auth.getName().isBlank() && auth.getAuthorities() != null
                && auth.getAuthorities().stream()
                        .anyMatch(a -> a != null && "ROLE_SUPERVISOR".equals(a.getAuthority()));
    }

    private static long solicitudId(String id) {
        if (id == null || !ID.matcher(id).matches()) throw invalida();
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException ex) {
            throw invalida();
        }
    }

    private static Registro registro(HttpServletRequest request) {
        // CsrfFilter valida el token antes de MVC. Solo se usa su metadato para distinguir el campo.
        Object atributo = request.getAttribute(CsrfToken.class.getName());
        if (!(atributo instanceof CsrfToken token)) throw denegado();
        String nombreCsrf = token.getParameterName();
        if (nombreCsrf == null || nombreCsrf.isBlank() || CAMPOS.contains(nombreCsrf)) throw denegado();
        if (request.getQueryString() != null) throw invalida();

        final Map<String, String[]> parametros;
        try {
            parametros = request.getParameterMap();
        } catch (IllegalArgumentException ex) {
            throw invalida();
        }
        for (var entrada : parametros.entrySet()) {
            String nombre = entrada.getKey();
            String[] valores = entrada.getValue();
            boolean esCsrf = nombreCsrf.equals(nombre);
            if (nombre == null || (!esCsrf && !CAMPOS.contains(nombre)) || valores == null
                    || valores.length != 1 || valores[0] == null || (esCsrf && valores[0].isBlank())) {
                throw invalida();
            }
        }

        String fecha = campo(parametros, "horaReal");
        if (fecha == null || !HORA.matcher(fecha).matches()) throw invalida();
        final LocalDateTime hora;
        try {
            hora = LocalDateTime.parse(fecha);
        } catch (DateTimeParseException ex) {
            throw invalida();
        }
        // El servicio conserva las reglas de zona horaria, orden, autorización y persistencia.
        return new Registro(hora,
                observacion(campo(parametros, "condicionesEspacio"), true),
                observacion(campo(parametros, "materialesEscuela"), false),
                observacion(campo(parametros, "materialesRequisicion"), false));
    }

    private static String campo(Map<String, String[]> parametros, String nombre) {
        String[] valores = parametros.get(nombre);
        return valores == null ? null : valores[0];
    }

    private static String observacion(String texto, boolean requerida) {
        if (texto == null || texto.isBlank()) {
            if (requerida) throw invalida();
        }
        if (texto != null && (texto.length() > 2 * MAX_OBSERVACION
                || texto.codePointCount(0, texto.length()) > MAX_OBSERVACION
                || texto.codePoints().anyMatch(BitacoraEntregaRecepcionController::caracterProhibido))) {
            throw invalida();
        }
        return texto;
    }

    private static boolean caracterProhibido(int cp) {
        return (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE)
                || (Character.isISOControl(cp) && cp != '\n' && cp != '\r' && cp != '\t')
                || cp == 0x2028 || cp == 0x2029;
    }

    private static ResponseEntity<Resultado> confirmada(Resultado resultado, long id,
            String estado, LocalDateTime hora) {
        if (resultado == null || resultado.solicitudId() != id || !estado.equals(resultado.estatusBitacora())
                || !hora.equals(resultado.horaRealLocal())) {
            throw new IllegalStateException("Resultado inesperado");
        }
        return respuesta(HttpStatus.OK, resultado);
    }

    public record Fallo(String mensaje, boolean resultadoIncierto) { }

    @ExceptionHandler(EntradaInvalida.class)
    public ResponseEntity<Fallo> entradaInvalida() {
        return fallo(HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Fallo> accesoDenegado() {
        return fallo(HttpStatus.FORBIDDEN);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Fallo> estadoServicio(ResponseStatusException ex) {
        return fallo(switch (ex.getStatusCode().value()) {
            case 400 -> HttpStatus.BAD_REQUEST;
            // No distinguir una reserva inexistente de una que no corresponde a la sesión.
            case 403, 404 -> HttpStatus.NOT_FOUND;
            case 409 -> HttpStatus.CONFLICT;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        });
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<Fallo> resultadoIncierto() {
        return fallo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private static ResponseEntity<Fallo> fallo(HttpStatus status) {
        String mensaje = switch (status) {
            case BAD_REQUEST -> "Entrada no válida; no se registró la operación.";
            case FORBIDDEN -> "Acceso no autorizado.";
            case NOT_FOUND -> "Reserva no disponible.";
            case CONFLICT -> "No se pudo registrar la operación. Consulta el estado actual de la bitácora.";
            default -> "No se pudo confirmar el resultado. Consulta el estado de la bitácora antes de volver a enviar.";
        };
        return respuesta(status, new Fallo(mensaje, status == HttpStatus.INTERNAL_SERVER_ERROR));
    }

    private static <T> ResponseEntity<T> respuesta(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private static AccessDeniedException denegado() {
        return new AccessDeniedException("Acceso no autorizado");
    }

    private static EntradaInvalida invalida() {
        return new EntradaInvalida();
    }

    private static final class EntradaInvalida extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
