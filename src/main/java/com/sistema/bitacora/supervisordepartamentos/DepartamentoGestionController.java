package com.sistema.bitacora.supervisordepartamentos;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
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
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Session web route. The existing web filter chain must keep CSRF enabled. */
@RestController
@RequestMapping("/supervisor/api/departamentos")
public class DepartamentoGestionController {
    private final DepartamentoGestionService service;

    public DepartamentoGestionController(DepartamentoGestionService service) {
        this.service = Objects.requireNonNull(service);
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('ADMINISTRADOR') and hasRole('SUPERVISOR')")
    public ResponseEntity<List<DepartamentoGestionService.DepartamentoVista>> listar(
            HttpServletRequest request, Authentication authentication) {
        exigirSesion(request, authentication);
        sinQuery(request);
        if (!parametros(request).isEmpty()) throw new EntradaInvalida();
        return respuesta(HttpStatus.OK, service.listar(authentication));
    }

    @PostMapping(consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('ADMINISTRADOR') and hasRole('SUPERVISOR')")
    public ResponseEntity<DepartamentoGestionService.DepartamentoVista> alta(
            HttpServletRequest request, Authentication authentication) {
        exigirSesion(request, authentication);
        sinQuery(request);
        var result = service.alta(extraer(request), authentication);
        // A bad return does not establish whether the service transaction committed.
        if (result == null || result.id() <= 0) {
            throw new IllegalStateException("Resultado de alta no valido.");
        }
        // No Location: no detail endpoint exists in this controller.
        return respuesta(HttpStatus.CREATED, result);
    }

    private static void exigirSesion(HttpServletRequest request, Authentication auth) {
        if (!autorizado(auth)
                || auth != SecurityContextHolder.getContext().getAuthentication()) {
            throw new AccessDeniedException("Operacion no autorizada.");
        }
        HttpSession session = request.getSession(false);
        if (session == null) throw new AccessDeniedException("Operacion no autorizada.");
        Object saved = session.getAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        if (!(saved instanceof SecurityContext context)
                || !autorizado(context.getAuthentication())
                || !auth.getName().equals(context.getAuthentication().getName())) {
            throw new AccessDeniedException("Operacion no autorizada.");
        }
    }

    private static boolean autorizado(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()
                || auth instanceof AnonymousAuthenticationToken || auth.getPrincipal() == null
                || auth.getName() == null || auth.getName().isBlank()
                || "anonymousUser".equalsIgnoreCase(auth.getName().strip())
                || (auth.getPrincipal() instanceof String principal
                    && "anonymousUser".equalsIgnoreCase(principal.strip()))
                || auth.getAuthorities() == null) return false;
        boolean admin = false;
        boolean supervisor = false;
        for (var authority : auth.getAuthorities()) {
            if (authority != null) {
                admin |= "ROLE_ADMINISTRADOR".equals(authority.getAuthority());
                supervisor |= "ROLE_SUPERVISOR".equals(authority.getAuthority());
            }
        }
        return admin && supervisor;
    }

    private static void sinQuery(HttpServletRequest request) {
        if (request.getQueryString() != null) throw new EntradaInvalida();
    }

    private static Map<String, String[]> parametros(HttpServletRequest request) {
        try {
            return request.getParameterMap();
        } catch (IllegalArgumentException malformed) {
            throw new EntradaInvalida();
        }
    }

    private static DepartamentoGestionService.AltaDepartamento extraer(HttpServletRequest request) {
        Map<String, String[]> parameters = parametros(request);
        Object attribute = request.getAttribute(CsrfToken.class.getName());
        String csrfName = attribute instanceof CsrfToken token ? token.getParameterName() : null;
        for (var entry : parameters.entrySet()) {
            String key = entry.getKey();
            boolean csrf = csrfName != null && !csrfName.isBlank() && csrfName.equals(key);
            String[] values = entry.getValue();
            if ((!"nombre".equals(key) && !"clave".equals(key) && !csrf)
                    || values == null || values.length != 1 || values[0] == null) {
                throw new EntradaInvalida();
            }
        }
        String[] nombre = parameters.get("nombre");
        if (nombre == null || nombre.length != 1 || nombre[0] == null || nombre[0].isEmpty()) {
            throw new EntradaInvalida();
        }
        String[] clave = parameters.get("clave");
        // Preserve raw input: service owns Unicode validation and normalization.
        return new DepartamentoGestionService.AltaDepartamento(
                nombre[0], clave == null ? null : clave[0]);
    }

    public record ErrorRespuesta(String error) { }

    @ExceptionHandler(EntradaInvalida.class)
    public ResponseEntity<ErrorRespuesta> entradaInvalida() {
        return fallo(HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorRespuesta> accesoDenegado() {
        return fallo(HttpStatus.FORBIDDEN);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorRespuesta> estadoServicio(ResponseStatusException exception) {
        int status = exception.getStatusCode().value();
        return fallo(status == 400 ? HttpStatus.BAD_REQUEST
                : status == 403 ? HttpStatus.FORBIDDEN
                : status == 409 ? HttpStatus.CONFLICT : HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorRespuesta> conflictoPersistencia() {
        return fallo(HttpStatus.CONFLICT);
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ErrorRespuesta> falloNoEsperado() {
        return fallo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private static ResponseEntity<ErrorRespuesta> fallo(HttpStatus status) {
        String message = status == HttpStatus.BAD_REQUEST ? "Solicitud invalida."
                : status == HttpStatus.FORBIDDEN ? "Operacion no autorizada."
                : status == HttpStatus.CONFLICT ? "No se pudo completar el registro."
                : "No se pudo procesar la solicitud.";
        return respuesta(status, new ErrorRespuesta(message));
    }

    private static <T> ResponseEntity<T> respuesta(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private static final class EntradaInvalida extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
