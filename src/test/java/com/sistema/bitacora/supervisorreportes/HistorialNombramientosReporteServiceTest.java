package com.sistema.bitacora.supervisorreportes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.sistema.bitacora.supervisorreportes.HistorialNombramientosReporteService.*;
import com.sistema.bitacora.service.NombramientoDepartamentoService;
import com.sistema.bitacora.service.NombramientoDepartamentoService.HistorialNombramientoVista;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Mocks only. These tests do NOT establish real database isolation, SQL compatibility or proxy behavior. */
class HistorialNombramientosReporteServiceTest {
    private static final String EMAIL = "supervisor.qa@example.invalid";
    private static final LocalDateTime T = LocalDateTime.of(2026,12,2,14,29);
    private JdbcTemplate jdbc;
    private NombramientoDepartamentoService history;
    private HistorialNombramientosReporteService service;
    private Authentication auth;
    private Long actors;
    private List<HistorialNombramientoVista> source;
    @BeforeEach void setup() {
        SecurityContextHolder.clearContext(); actors = 1L;
        jdbc = mock(JdbcTemplate.class); history = mock(NombramientoDepartamentoService.class);
        service = new HistorialNombramientosReporteService(jdbc,history);
        auth = actor(EMAIL,"SUPERVISOR"); SecurityContextHolder.getContext().setAuthentication(auth);
        source = new ArrayList<>(); source.add(vista(91L,null));
        doAnswer(call -> actors).when(jdbc).queryForObject(eq(ACTOR),eq(Long.class),any(Object[].class));
        doAnswer(call -> source).when(history).listarHistorialParaVista();
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private static Authentication actor(String name,String...roles) {
        return UsernamePasswordAuthenticationToken.authenticated(name,null,
                Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_"+r)).toList());
    }
    private static HistorialNombramientoVista vista(Long id,LocalDateTime end) {
        return new HistorialNombramientoVista(id,"Departamento de prueba","Persona de prueba", "persona@example.invalid",
                T.minusDays(10),end,T.minusDays(11),"Supervisor de alta",null,null);
    }
    private Datos run() { return service.consultar(auth); }
    private static void status(int code,org.junit.jupiter.api.function.Executable action) {
        assertEquals(code,assertThrows(ResponseStatusException.class,action).getStatusCode().value());
    }
    @Test void actorCheckedBeforeSameExistingHistoryMethod() {
        Datos result = run(); assertEquals(1,result.total()); assertEquals("ABIERTO",result.filas().getFirst().estado());
        var order = inOrder(jdbc,history);
        order.verify(jdbc).queryForObject(ACTOR,Long.class,EMAIL);
        order.verify(history).listarHistorialParaVista(); order.verifyNoMoreInteractions();
    }
    @Test void exactScopeValuesAndInputOrderPreservedWithoutResorting() {
        source = List.of(vista(2L,T),vista(99L,null),vista(1L,T.minusDays(1)));
        var result = run(); assertEquals(List.of(2L,99L,1L),result.filas().stream().map(Fila::id).toList());
        assertEquals("FINALIZADO",result.filas().getFirst().estado());
        assertEquals("ABIERTO",result.filas().get(1).estado());
        var original = source.getFirst(); var row = result.filas().getFirst();
        assertAll(() -> assertEquals(original.departamento(),row.departamento()),
                () -> assertEquals(original.titular(),row.titular()), () -> assertEquals(original.correo(),row.correo()),
                () -> assertEquals(original.fechaInicio(),row.fechaInicio()), () -> assertEquals(original.fechaFin(),row.fechaFin()),
                () -> assertEquals(original.fechaRegistro(),row.fechaRegistro()), () -> assertEquals(original.autorAlta(),row.autorAlta()),
                () -> assertNull(row.autorFin()), () -> assertNull(row.motivoFin()));
    }
    @Test void closedLegacyRowsMayLackFinalizerAndReason() { source=List.of(vista(91L,T)); assertEquals(1,run().total()); }
    @Test void openLegacyOptionalMetadataIsNotSilentlyDiscarded() {
        source=List.of(new HistorialNombramientoVista(91L,"D","P","p@example.invalid",T,null,T,"Alta","Actor legado","Texto legado"));
        var r=run().filas().getFirst();assertEquals("ABIERTO",r.estado());assertEquals("Actor legado",r.autorFin());assertEquals("Texto legado",r.motivoFin());
    }
    @Test void emptyHistoryIsValid() { source=List.of();assertEquals(0,run().total()); }
    @Test void nullHistoryRejected() { doReturn(null).when(history).listarHistorialParaVista();status(409,this::run); }
    @Test void duplicateIdsRejected() { source=List.of(vista(91L,null),vista(91L,T));status(409,this::run); }
    @Test void nullRowRejected() { source.add(null);status(409,this::run); }
    @Test void twoThousandAllowedAndNoPartialTruncation() {
        source.clear();for(long i=1;i<=2000;i++)source.add(vista(i,null)); assertEquals(2000,run().total());
        source.add(vista(2001L,null));status(409,this::run);
        verify(history,times(2)).listarHistorialParaVista(); // cap is AFTER the existing full load
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5,6,7})
    void allRoleCombinationsRequireSupervisorNotAdministrator(int mask) {
        List<String> names=new ArrayList<>();if((mask&1)!=0)names.add("ADMINISTRADOR");
        if((mask&2)!=0)names.add("SUPERVISOR");if((mask&4)!=0)names.add("SOLICITANTE");
        auth=actor(EMAIL,names.toArray(String[]::new));SecurityContextHolder.getContext().setAuthentication(auth);
        if((mask&2)!=0)assertEquals(1,run().total());
        else {status(403,this::run);verifyNoInteractions(jdbc,history);}
    }
    @Test void differentAuthenticationInstanceDenied() {status(403,()->service.consultar(actor(EMAIL,"SUPERVISOR")));verifyNoInteractions(jdbc,history);}
    @Test void nullAuthenticationDenied() {status(403,()->service.consultar(null));verifyNoInteractions(jdbc,history);}
    @Test void unauthenticatedDenied() {
        auth=UsernamePasswordAuthenticationToken.unauthenticated(EMAIL,"unused");SecurityContextHolder.getContext().setAuthentication(auth);
        status(403,this::run);verifyNoInteractions(jdbc,history);
    }
    @Test void anonymousWithForgedRoleDenied() {
        auth=new AnonymousAuthenticationToken("key","anonymousUser",List.of(new SimpleGrantedAuthority("ROLE_SUPERVISOR")));
        SecurityContextHolder.getContext().setAuthentication(auth);status(403,this::run);verifyNoInteractions(jdbc,history);
    }
    @ParameterizedTest @ValueSource(strings={"anonymousUser","anonymoususer","bad name@example.invalid","bad\n@example.invalid","bad\u200B@example.invalid"})
    void invalidIdentityDenied(String name) {
        auth=actor(name,"SUPERVISOR");SecurityContextHolder.getContext().setAuthentication(auth);status(403,this::run);verifyNoInteractions(jdbc,history);
    }
    @ParameterizedTest @ValueSource(longs={0,2})
    void inactiveRevokedMissingOrAmbiguousActorDenied(long count) {
        actors=count;status(403,this::run);verifyNoInteractions(history);
    }
    @Test void nullActorCountDenied() { actors=null;status(403,this::run);verifyNoInteractions(history); }
    @Test void identityCanonicalizedAsApprovedTemplate() {
        auth=actor("  SUPERVISOR.QA@EXAMPLE.INVALID  ","SUPERVISOR");SecurityContextHolder.getContext().setAuthentication(auth);
        run();verify(jdbc).queryForObject(ACTOR,Long.class,EMAIL);
    }
    private static Object[] values() { return new Object[]{91L,"D","P","p@example.invalid",T,null,T,"Alta",null,null}; }
    private static HistorialNombramientoVista from(Object[] v) {
        return new HistorialNombramientoVista((Long)v[0],(String)v[1],(String)v[2],(String)v[3],(LocalDateTime)v[4],
                (LocalDateTime)v[5],(LocalDateTime)v[6],(String)v[7],(String)v[8],(String)v[9]);
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,6,7})
    void missingRequiredFieldRejected(int index) {var v=values();v[index]=null;source=List.of(from(v));status(409,this::run);}
    @ParameterizedTest @ValueSource(longs={-1,0,9007199254740992L})
    void unsafeIdsRejected(long id) {source=List.of(vista(id,null));status(409,this::run);}
    @Test void largestSafeIdAllowed() {source=List.of(vista(MAX_SAFE,null));assertEquals(MAX_SAFE,run().filas().getFirst().id().longValue());}
    @Test void endBeforeStartRejectedButEqualAllowed() {
        source=List.of(vista(91L,T.minusDays(10).minusNanos(1)));status(409,this::run);
        source=List.of(vista(91L,T.minusDays(10)));assertEquals(1,run().total());
    }
    @ParameterizedTest @ValueSource(ints={4,5,6})
    void allDatesRequireSupportedYear(int index) {
        var v=values();v[index]=LocalDateTime.of(999,12,31,23,59);source=List.of(from(v));status(409,this::run);
    }
    @Test void dateRangeInclusive() {
        source=List.of(new HistorialNombramientoVista(1L,"D","P","p@example.invalid",LocalDateTime.of(1000,1,1,0,0),
                LocalDateTime.of(9999,12,31,23,59),T,"Alta",null,null));assertEquals(1,run().total());
    }
    @ParameterizedTest @ValueSource(ints={1,2,3,7,8,9})
    void oversizedTextRejected(int index) {
        int[] limits={0,100,150,100,0,0,0,150,150,255};var v=values();v[index]="x".repeat(limits[index]+1);
        source=List.of(from(v));status(409,this::run);
    }
    @ParameterizedTest @ValueSource(strings={"A\nB","A\tB","A\0B","\uD800","\uDC00","\uFFFE","\uFFFF"})
    void malformedUnicodeControlsAndInvalidXmlRejected(String text) {
        var v=values();v[9]=text;source=List.of(from(v));status(409,this::run);
    }
    @Test void immutableDefensiveCopyAndRedactedToString() {
        var result=run();source.clear();assertEquals(1,result.total());
        assertThrows(UnsupportedOperationException.class,()->result.filas().clear());
        assertEquals("Fila[REDACTADO]",result.filas().getFirst().toString());assertFalse(result.toString().contains("Persona"));
    }
    @Test void methodAnnotationsDescribeNotProveTransactionContract() throws Exception {
        var method=HistorialNombramientosReporteService.class.getMethod("consultar",Authentication.class);
        var tx=method.getAnnotation(Transactional.class);assertTrue(tx.readOnly());assertEquals(30,tx.timeout());
        assertEquals(Propagation.REQUIRES_NEW,tx.propagation());assertEquals(Isolation.REPEATABLE_READ,tx.isolation());
        assertEquals("hasRole('SUPERVISOR')",method.getAnnotation(PreAuthorize.class).value());
        assertTrue(ACTOR.stripLeading().startsWith("SELECT"));assertTrue(ACTOR.contains("u.activo = 1"));
        assertTrue(ACTOR.contains("BINARY 'SUPERVISOR'"));assertFalse(ACTOR.contains("ADMINISTRADOR"));
    }
}
