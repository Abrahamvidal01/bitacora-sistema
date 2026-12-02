package com.sistema.bitacora.supervisorreportes;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Read-only web download, using session authentication, not a stateless JWT-only route. */
@RestController
@RequestMapping("/supervisor/api/reportes")
public class SupervisorAprobadasReporteController {
    private final SupervisorAprobadasReporteService service;
    private final GeneradorReporteAprobadasSupervisor generator;
    public SupervisorAprobadasReporteController(SupervisorAprobadasReporteService service,
            GeneradorReporteAprobadasSupervisor generator) {
        this.service = Objects.requireNonNull(service); this.generator = Objects.requireNonNull(generator);
    }
    @GetMapping(value = "/aprobadas")
    @PreAuthorize("hasRole('SUPERVISOR')")
    public ResponseEntity<?> descargar(HttpServletRequest request, Authentication authentication) {
        exigirSesion(request, authentication);
        Map<String,String[]> parameters;
        try { parameters = request.getParameterMap(); }
        catch (IllegalArgumentException exception) { throw invalid(); }
        if (parameters.size() != 2 || !parameters.containsKey("mes") || !parameters.containsKey("formato")) throw invalid();
        String month = scalar(parameters,"mes"), format = scalar(parameters,"formato");
        SupervisorAprobadasReporteService.mes(month);
        if (!"pdf".equals(format) && !"xlsx".equals(format)) throw invalid();
        var data = service.consultar(month, authentication);
        if (data == null || !month.equals(data.mes())) throw new IllegalStateException("Reporte no consistente.");
        final byte[] bytes;
        try { bytes = "pdf".equals(format) ? generator.pdf(data) : generator.excel(data); }
        catch (IOException | IllegalArgumentException exception) { return error(HttpStatus.CONFLICT); }
        if (bytes == null || bytes.length == 0) throw new IllegalStateException("Reporte no disponible.");
        String type = "pdf".equals(format) ? "application/pdf"
                : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(type))
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"reservas_aprobadas_" + month + "." + format + "\"")
                .header(HttpHeaders.CACHE_CONTROL,"no-store, private")
                .header("Pragma","no-cache").header("Expires","0").varyBy("Cookie")
                .header("X-Content-Type-Options","nosniff").contentLength(bytes.length).body(bytes);
    }
    private static String scalar(Map<String,String[]> parameters, String name) {
        String[] values = parameters.get(name);
        if (values == null || values.length != 1 || values[0] == null || values[0].isEmpty()) throw invalid();
        return values[0];
    }
    private static void exigirSesion(HttpServletRequest request, Authentication auth) {
        if (!autorizado(auth) || auth != SecurityContextHolder.getContext().getAuthentication()) throw denied();
        HttpSession session = request.getSession(false);
        if (session == null) throw denied();
        Object value = session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        if (!(value instanceof SecurityContext context) || !autorizado(context.getAuthentication())
                || !auth.getName().equals(context.getAuthentication().getName())) throw denied();
    }
    private static boolean autorizado(Authentication auth) {
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)
                && auth.getPrincipal() != null && auth.getName() != null && !auth.getName().isBlank()
                && !"anonymousUser".equalsIgnoreCase(auth.getName().strip())
                && !(auth.getPrincipal() instanceof String p && "anonymousUser".equalsIgnoreCase(p.strip()))
                && auth.getAuthorities() != null && auth.getAuthorities().stream()
                    .anyMatch(a -> a != null && "ROLE_SUPERVISOR".equals(a.getAuthority()));
    }
    public record ErrorRespuesta(String error) { }
    @ExceptionHandler(EntradaInvalida.class)
    public ResponseEntity<ErrorRespuesta> entrada() { return error(HttpStatus.BAD_REQUEST); }
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorRespuesta> acceso() { return error(HttpStatus.FORBIDDEN); }
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorRespuesta> servicio(ResponseStatusException exception) {
        int status = exception.getStatusCode().value();
        return error(status == 400 ? HttpStatus.BAD_REQUEST : status == 403 ? HttpStatus.FORBIDDEN
                : status == 409 ? HttpStatus.CONFLICT : HttpStatus.SERVICE_UNAVAILABLE);
    }
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ErrorRespuesta> inesperado() { return error(HttpStatus.SERVICE_UNAVAILABLE); }
    private static ResponseEntity<ErrorRespuesta> error(HttpStatus status) {
        String message = status == HttpStatus.BAD_REQUEST ? "Solicitud de reporte invalida."
                : status == HttpStatus.FORBIDDEN ? "Operacion no autorizada."
                : status == HttpStatus.CONFLICT ? "No se pudo generar un reporte completo y confiable."
                : "El reporte no esta disponible en este momento.";
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CACHE_CONTROL,"no-store, private").header("Pragma","no-cache")
                .header("Expires","0").varyBy("Cookie").header("X-Content-Type-Options","nosniff")
                .body(new ErrorRespuesta(message));
    }
    private static EntradaInvalida invalid() { return new EntradaInvalida(); }
    private static AccessDeniedException denied() { return new AccessDeniedException("Operacion no autorizada."); }
    private static final class EntradaInvalida extends RuntimeException { private static final long serialVersionUID = 1L; }
}
