package com.sistema.bitacora.supervisordepartamentos;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import com.sistema.bitacora.supervisordepartamentos.DepartamentoCambiosService.CambioEstado;
import com.sistema.bitacora.supervisordepartamentos.DepartamentoCambiosService.Edicion;
import com.sistema.bitacora.supervisordepartamentos.DepartamentoCambiosService.EstadoEsperado;
import com.sistema.bitacora.supervisordepartamentos.DepartamentoGestionService.DepartamentoVista;

/** Session web endpoints. Keep CSRF enabled in the existing /supervisor web chain. */
@RestController
@RequestMapping("/supervisor/api/departamentos/{id}")
public class DepartamentoCambiosController {
    private static final String AUTH = "hasRole('ADMINISTRADOR') and hasRole('SUPERVISOR')";
    private static final Set<String> COMMON = Set.of("nombreEsperado", "claveEsperadaNula",
            "claveEsperada", "activoEsperado", "cupoEsperado");
    private final DepartamentoCambiosService service;

    public DepartamentoCambiosController(DepartamentoCambiosService service) {
        this.service = Objects.requireNonNull(service);
    }

    @PostMapping(value = "/editar", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize(AUTH)
    public ResponseEntity<DepartamentoVista> editar(@PathVariable("id") String id,
            HttpServletRequest request, Authentication authentication) {
        exigirSesion(request, authentication);
        long target = id(id);
        Map<String, String[]> params = extraer(request, true);
        EstadoEsperado before = esperado(params);
        String nombre = scalar(params, "nombre", true, false);
        String clave = scalar(params, "clave", false, true);
        if (!storedText(nombre, 100, false) || !storedText(clave, 20, true)) throw invalid();
        DepartamentoVista result = service.editar(new Edicion(target, before, nombre, clave), authentication);
        validarResultado(result, target, before);
        if (result.activo() != before.activo()
                || !nombre.strip().equals(result.nombre())
                || !Objects.equals(normalizedOptional(clave), result.clave())) throw unexpected();
        return ok(result);
    }

    @PostMapping(value = "/desactivar", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize(AUTH)
    public ResponseEntity<DepartamentoVista> desactivar(@PathVariable("id") String id,
            HttpServletRequest request, Authentication authentication) {
        exigirSesion(request, authentication);
        long target = id(id);
        EstadoEsperado before = esperado(extraer(request, false));
        DepartamentoVista result = service.desactivar(new CambioEstado(target, before), authentication);
        validarResultadoEstado(result, target, before, false);
        return ok(result);
    }

    @PostMapping(value = "/reactivar", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize(AUTH)
    public ResponseEntity<DepartamentoVista> reactivar(@PathVariable("id") String id,
            HttpServletRequest request, Authentication authentication) {
        exigirSesion(request, authentication);
        long target = id(id);
        EstadoEsperado before = esperado(extraer(request, false));
        DepartamentoVista result = service.reactivar(new CambioEstado(target, before), authentication);
        validarResultadoEstado(result, target, before, true);
        return ok(result);
    }

    private static Map<String, String[]> extraer(HttpServletRequest request, boolean edit) {
        if (request.getQueryString() != null) throw invalid();
        final Map<String, String[]> params;
        try { params = request.getParameterMap(); }
        catch (IllegalArgumentException exception) { throw invalid(); }
        Object attribute = request.getAttribute(CsrfToken.class.getName());
        String csrfName = attribute instanceof CsrfToken csrf ? csrf.getParameterName() : null;
        for (var entry : params.entrySet()) {
            String name = entry.getKey();
            boolean token = csrfName != null && !csrfName.isBlank() && csrfName.equals(name);
            boolean field = COMMON.contains(name) || (edit && ("nombre".equals(name) || "clave".equals(name)));
            String[] values = entry.getValue();
            if ((!field && !token) || values == null || values.length != 1 || values[0] == null) throw invalid();
        }
        return params;
    }

    private static EstadoEsperado esperado(Map<String, String[]> params) {
        String nombre = scalar(params, "nombreEsperado", true, false);
        boolean nullKey = bool(scalar(params, "claveEsperadaNula", true, false));
        String clave;
        if (nullKey) {
            if (params.containsKey("claveEsperada")) throw invalid();
            clave = null;
        } else clave = scalar(params, "claveEsperada", true, true);
        boolean activo = bool(scalar(params, "activoEsperado", true, false));
        String quota = scalar(params, "cupoEsperado", true, false);
        if (!"1".equals(quota) && !"4".equals(quota)) throw invalid();
        if (!storedText(nombre, 100, false) || !storedText(clave, 20, true)) throw invalid();
        // Preserve exact snapshot: no trim, null/empty conversion or quota mutation.
        return new EstadoEsperado(nombre, clave, activo, Integer.parseInt(quota));
    }

    private static String scalar(Map<String, String[]> params, String key, boolean required, boolean emptyAllowed) {
        String[] values = params.get(key);
        if (values == null) {
            if (required) throw invalid();
            return null;
        }
        if (values.length != 1 || values[0] == null || (!emptyAllowed && values[0].isEmpty())) throw invalid();
        return values[0];
    }
    private static boolean bool(String value) {
        if ("true".equals(value)) return true;
        if ("false".equals(value)) return false;
        throw invalid();
    }
    private static long id(String text) {
        if (text == null || !text.matches("[1-9][0-9]{0,18}")) throw invalid();
        try { return Long.parseLong(text); }
        catch (NumberFormatException exception) { throw invalid(); }
    }
    private static String normalizedOptional(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }
    private static boolean storedText(String text, int limit, boolean optional) {
        if (text == null) return optional;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(++i))) return false;
            } else if (Character.isLowSurrogate(c) || Character.isISOControl(c)) return false;
        }
        return text.codePointCount(0, text.length()) <= limit && (optional || !text.strip().isEmpty());
    }
    private static void validarResultado(DepartamentoVista result, long target, EstadoEsperado before) {
        if (result == null || result.id() != target || result.id() <= 0
                || result.cupoMensual() != before.cupoMensual()
                || !storedText(result.nombre(), 100, false) || !storedText(result.clave(), 20, true)) throw unexpected();
    }
    private static void validarResultadoEstado(DepartamentoVista result, long target,
            EstadoEsperado before, boolean active) {
        validarResultado(result, target, before);
        if (result.activo() != active || !result.nombre().equals(before.nombre())
                || !Objects.equals(result.clave(), before.clave())) throw unexpected();
    }
    private static void exigirSesion(HttpServletRequest request, Authentication auth) {
        if (!autorizado(auth) || auth != SecurityContextHolder.getContext().getAuthentication()) throw denied();
        HttpSession session = request.getSession(false);
        if (session == null) throw denied();
        Object value = session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        if (!(value instanceof SecurityContext saved) || !autorizado(saved.getAuthentication())
                || !auth.getName().equals(saved.getAuthentication().getName())) throw denied();
    }
    private static boolean autorizado(Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken
                || auth.getPrincipal() == null || auth.getName() == null || auth.getName().isBlank()
                || "anonymousUser".equalsIgnoreCase(auth.getName().strip())
                || (auth.getPrincipal() instanceof String principal && "anonymousUser".equalsIgnoreCase(principal.strip()))
                || auth.getAuthorities() == null) return false;
        boolean admin = false, supervisor = false;
        for (var authority : auth.getAuthorities()) if (authority != null) {
            admin |= "ROLE_ADMINISTRADOR".equals(authority.getAuthority());
            supervisor |= "ROLE_SUPERVISOR".equals(authority.getAuthority());
        }
        return admin && supervisor;
    }

    public record ErrorRespuesta(String error) { }
    @ExceptionHandler(EntradaInvalida.class)
    public ResponseEntity<ErrorRespuesta> entradaInvalida() { return error(HttpStatus.BAD_REQUEST); }
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorRespuesta> accesoDenegado() { return error(HttpStatus.FORBIDDEN); }
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorRespuesta> estadoServicio(ResponseStatusException exception) {
        int status = exception.getStatusCode().value();
        return error(status == 400 ? HttpStatus.BAD_REQUEST : status == 403 ? HttpStatus.FORBIDDEN
                : status == 404 ? HttpStatus.NOT_FOUND : status == 409 ? HttpStatus.CONFLICT
                : HttpStatus.INTERNAL_SERVER_ERROR);
    }
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorRespuesta> integridad() { return error(HttpStatus.CONFLICT); }
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ErrorRespuesta> falloNoEsperado() { return error(HttpStatus.INTERNAL_SERVER_ERROR); }
    private static ResponseEntity<ErrorRespuesta> error(HttpStatus status) {
        String text = status == HttpStatus.BAD_REQUEST ? "Solicitud invalida."
                : status == HttpStatus.FORBIDDEN ? "Operacion no autorizada."
                : status == HttpStatus.NOT_FOUND ? "Departamento no disponible."
                : status == HttpStatus.CONFLICT ? "No se pudo completar el cambio. Consulta el estado actual."
                : "No se pudo procesar la solicitud.";
        return response(status, new ErrorRespuesta(text));
    }
    private static ResponseEntity<DepartamentoVista> ok(DepartamentoVista view) { return response(HttpStatus.OK, view); }
    private static <T> ResponseEntity<T> response(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON).body(body);
    }
    private static EntradaInvalida invalid() { return new EntradaInvalida(); }
    private static AccessDeniedException denied() { return new AccessDeniedException("Operacion no autorizada."); }
    private static IllegalStateException unexpected() {
        // The transaction may already have committed. This is not a retry signal.
        return new IllegalStateException("Resultado de cambio no valido.");
    }
    private static final class EntradaInvalida extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
