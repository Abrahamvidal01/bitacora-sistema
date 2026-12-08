package com.sistema.bitacora.supervisorbitacora;

import com.sistema.bitacora.supervisorbitacora.BitacoraOperativaEvidenciaService.EvidenciaInconsistente;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Descarga individual de solo lectura, bajo la cadena de seguridad existente de supervisor. */
@RestController
@RequestMapping("/supervisor/api/bitacora-operativa")
@PreAuthorize("hasRole('SUPERVISOR')")
public class BitacoraOperativaEvidenciaController {
    private static final Pattern ID_DECIMAL = Pattern.compile("[0-9]{1,19}");
    private final BitacoraOperativaEvidenciaService servicio;
    private final GeneradorEvidenciaBitacoraOperativa generador;

    public BitacoraOperativaEvidenciaController(BitacoraOperativaEvidenciaService servicio,
            GeneradorEvidenciaBitacoraOperativa generador) {
        this.servicio = Objects.requireNonNull(servicio);
        this.generador = Objects.requireNonNull(generador);
    }

    @GetMapping("/{solicitudId}/evidencia.pdf")
    public ResponseEntity<?> descargar(@PathVariable("solicitudId") String solicitudId,
            HttpServletRequest request, Authentication autenticacion) {
        // Spring MVC asocia HEAD a los mappings GET. No consultar ni generar PDF para HEAD.
        if (!HttpMethod.GET.matches(request.getMethod())) {
            HttpHeaders cabeceras = cabecerasPrivadas();
            cabeceras.setAllow(java.util.Set.of(HttpMethod.GET));
            return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).headers(cabeceras).build();
        }
        exigirSesion(request, autenticacion);
        long id = validarId(solicitudId);
        exigirSinParametros(request);

        // El servicio aplica la única bandera de entrega/recepción y autoriza la fila en SQL.
        var resultado = servicio.buscar(id, autenticacion);
        if (resultado.isEmpty()) return error(HttpStatus.NOT_FOUND);
        var evidencia = resultado.get();
        if (evidencia.solicitudId() != id) return error(HttpStatus.CONFLICT);

        final byte[] bytes;
        try {
            bytes = generador.pdf(evidencia);
        } catch (IOException | IllegalArgumentException ex) {
            return error(HttpStatus.CONFLICT);
        }
        if (bytes == null || bytes.length == 0) return error(HttpStatus.CONFLICT);

        HttpHeaders cabeceras = cabecerasPrivadas();
        cabeceras.setContentType(MediaType.APPLICATION_PDF);
        cabeceras.setContentLength(bytes.length);
        cabeceras.setContentDisposition(ContentDisposition.attachment()
                .filename("evidencia_reserva_" + id + ".pdf").build());
        return ResponseEntity.ok().headers(cabeceras).body(bytes);
    }

    private static long validarId(String valor) {
        if (valor == null || !ID_DECIMAL.matcher(valor).matches()) throw new EntradaInvalida();
        try {
            long id = Long.parseLong(valor);
            if (id <= 0) throw new EntradaInvalida();
            return id;
        } catch (NumberFormatException ex) {
            throw new EntradaInvalida();
        }
    }

    private static void exigirSinParametros(HttpServletRequest request) {
        try {
            String consulta = request.getQueryString();
            if ((consulta != null && !consulta.isEmpty()) || !request.getParameterMap().isEmpty()) {
                throw new EntradaInvalida();
            }
        } catch (IllegalArgumentException ex) {
            throw new EntradaInvalida();
        }
    }

    private static void exigirSesion(HttpServletRequest request, Authentication actor) {
        if (!supervisor(actor) || actor != SecurityContextHolder.getContext().getAuthentication()) {
            throw accesoDenegado();
        }
        HttpSession sesion = request.getSession(false);
        if (sesion == null) throw accesoDenegado();
        Object atributo = sesion.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        if (!(atributo instanceof SecurityContext contexto)) throw accesoDenegado();
        Authentication actorSesion = contexto.getAuthentication();
        if (!supervisor(actorSesion) || !actor.getName().equals(actorSesion.getName())) throw accesoDenegado();
    }

    private static boolean supervisor(Authentication actor) {
        if (actor == null || !actor.isAuthenticated() || actor instanceof AnonymousAuthenticationToken
                || actor.getPrincipal() == null || (actor.getPrincipal() instanceof String principal
                        && "anonymousUser".equalsIgnoreCase(principal.strip()))) return false;
        String nombre = actor.getName();
        return nombre != null && !nombre.isBlank() && !"anonymousUser".equalsIgnoreCase(nombre.strip())
                && actor.getAuthorities() != null && actor.getAuthorities().stream()
                        .anyMatch(autoridad -> autoridad != null && "ROLE_SUPERVISOR".equals(autoridad.getAuthority()));
    }

    private static AccessDeniedException accesoDenegado() {
        return new AccessDeniedException("Operación no autorizada.");
    }

    public record ErrorRespuesta(String error) {}

    @ExceptionHandler(EntradaInvalida.class)
    public ResponseEntity<ErrorRespuesta> entradaInvalida() { return error(HttpStatus.BAD_REQUEST); }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorRespuesta> sinAcceso() { return error(HttpStatus.FORBIDDEN); }

    @ExceptionHandler(EvidenciaInconsistente.class)
    public ResponseEntity<ErrorRespuesta> evidenciaInconsistente() { return error(HttpStatus.CONFLICT); }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ErrorRespuesta> inesperado() { return error(HttpStatus.SERVICE_UNAVAILABLE); }

    private static ResponseEntity<ErrorRespuesta> error(HttpStatus estado) {
        String mensaje = switch (estado) {
            case BAD_REQUEST -> "Solicitud de evidencia no válida.";
            case FORBIDDEN -> "Operación no autorizada.";
            case NOT_FOUND -> "Evidencia no disponible.";
            case CONFLICT -> "No se pudo generar una evidencia completa.";
            default -> "La evidencia no está disponible en este momento.";
        };
        return ResponseEntity.status(estado).headers(cabecerasPrivadas())
                .contentType(MediaType.APPLICATION_JSON).body(new ErrorRespuesta(mensaje));
    }

    private static HttpHeaders cabecerasPrivadas() {
        HttpHeaders cabeceras = new HttpHeaders();
        cabeceras.setCacheControl("no-store, private");
        cabeceras.setPragma("no-cache");
        cabeceras.set(HttpHeaders.EXPIRES, "0");
        cabeceras.setVary(java.util.List.of(HttpHeaders.COOKIE));
        cabeceras.set("X-Content-Type-Options", "nosniff");
        return cabeceras;
    }

    private static final class EntradaInvalida extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
