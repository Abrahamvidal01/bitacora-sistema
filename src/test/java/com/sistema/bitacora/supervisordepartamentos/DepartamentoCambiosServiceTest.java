package com.sistema.bitacora.supervisordepartamentos;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.sistema.bitacora.supervisordepartamentos.DepartamentoCambiosService.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

/** Isolated mocks: does NOT prove Spring proxies, SQL execution, rollback or concurrency. */
class DepartamentoCambiosServiceTest {
    private JdbcTemplate jdbc;
    private DepartamentoCambiosService service;
    private Authentication auth;
    private List<Map<String,Object>> departments;
    private List<Map<String,Object>> actors;
    private List<String> roles;
    private Long duplicates, appointments, reservations;
    private final List<Write> writes = new ArrayList<>();
    private final List<Read> counts = new ArrayList<>();
    private final Map<String,Integer> rowCounts = new LinkedHashMap<>();
    private String failingWrite;
    private static final Instant NOW = Instant.parse("2026-11-30T00:30:40.123456Z");
    private static final long ID = 87L;
    private static final long ACTOR = 23L;
    private static final String MAIL = "gestion@example.invalid";
    private record Write(String sql, Object[] args) { }
    private record Read(String sql, Object[] args) { }

    @BeforeEach
    void setup() {
        SecurityContextHolder.clearContext();
        writes.clear(); counts.clear(); rowCounts.clear(); failingWrite = null;
        jdbc = mock(JdbcTemplate.class);
        service = new DepartamentoCambiosService(jdbc, Clock.fixed(NOW, ZoneId.of("America/Mexico_City")));
        auth = authentication("ADMINISTRADOR", "SUPERVISOR", "SOLICITANTE");
        SecurityContextHolder.getContext().setAuthentication(auth);
        departments = new ArrayList<>(); departments.add(department("Origen", "ORI", 1, 4));
        actors = new ArrayList<>(); actors.add(row("id", ACTOR, "correo_institucional", MAIL, "activo", 1));
        roles = new ArrayList<>(List.of("ADMINISTRADOR", "SUPERVISOR", "SOLICITANTE"));
        duplicates = 0L; appointments = 0L; reservations = 0L;
        doAnswer(call -> {
            String sql = call.getArgument(0);
            RowMapper<?> mapper = call.getArgument(1);
            List<Map<String,Object>> data;
            if (LOCK_DEPARTMENT.equals(sql)) data = departments;
            else if (LOCK_ACTOR.equals(sql)) data = actors;
            else if (LOCK_ROLES.equals(sql)) {
                data = new ArrayList<>();
                for (String role : roles) data.add(row("nombre_rol", role));
            } else throw new AssertionError("Unexpected read SQL");
            List<Object> result = new ArrayList<>();
            for (int i = 0; i < data.size(); i++) result.add(mapper.mapRow(resultSet(data.get(i)), i));
            return result;
        }).when(jdbc).query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), any(Object[].class));
        doAnswer(call -> {
            String sql = call.getArgument(0);
            Object[] args = (Object[]) call.getRawArguments()[2];
            counts.add(new Read(sql, args.clone()));
            if (DUPLICATE.equals(sql)) return duplicates;
            if (OPEN_APPOINTMENTS.equals(sql)) return appointments;
            if (NOT_ENDED_RESERVATIONS.equals(sql)) return reservations;
            throw new AssertionError("Unexpected count SQL");
        }).when(jdbc).queryForObject(anyString(), eq(Long.class), any(Object[].class));
        doAnswer(call -> {
            String sql = call.getArgument(0);
            Object[] args = (Object[]) call.getRawArguments()[1];
            writes.add(new Write(sql, args.clone()));
            if (sql.equals(failingWrite)) throw new DataIntegrityViolationException("synthetic failure");
            return rowCounts.getOrDefault(sql, 1);
        }).when(jdbc).update(anyString(), any(Object[].class));
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    private static Map<String,Object> row(Object... pairs) {
        Map<String,Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String)pairs[i], pairs[i+1]);
        return result;
    }
    private static Map<String,Object> department(String nombre, String clave, Integer activo, Integer cupo) {
        return row("id", ID, "nombre_departamento", nombre, "clave_departamento", clave,
                   "activo", activo, "cupo_mensual", cupo);
    }
    private static ResultSet resultSet(Map<String,Object> values) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        boolean[] wasNull = {false};
        when(rs.getLong(anyString())).thenAnswer(call -> {
            Object value = values.get(call.getArgument(0)); wasNull[0] = value == null;
            return value == null ? 0L : ((Number)value).longValue();
        });
        when(rs.getInt(anyString())).thenAnswer(call -> {
            Object value = values.get(call.getArgument(0)); wasNull[0] = value == null;
            return value == null ? 0 : ((Number)value).intValue();
        });
        when(rs.getString(anyString())).thenAnswer(call -> {
            Object value = values.get(call.getArgument(0)); wasNull[0] = value == null;
            return value == null ? null : (String)value;
        });
        when(rs.wasNull()).thenAnswer(call -> wasNull[0]);
        return rs;
    }
    private static Authentication authentication(String... names) {
        return UsernamePasswordAuthenticationToken.authenticated(MAIL, null,
            Arrays.stream(names).map(n -> new SimpleGrantedAuthority("ROLE_" + n)).toList());
    }
    private EstadoEsperado expected() { return new EstadoEsperado("Origen", "ORI", true, 4); }
    private Edicion edit(String nombre, String clave) { return new Edicion(ID, expected(), nombre, clave); }
    private CambioEstado state() { return new CambioEstado(ID, expected()); }
    private void status(int status, org.junit.jupiter.api.function.Executable executable) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, executable);
        assertEquals(status, ex.getStatusCode().value());
    }
    private void noWrites() { assertTrue(writes.isEmpty()); }
    private void operation(String op) {
        if (op.equals("editar")) service.editar(edit("Nuevo", "NUE"), auth);
        else if (op.equals("desactivar")) service.desactivar(state(), auth);
        else {
            departments.set(0, department("Origen", "ORI", 0, 4));
            service.reactivar(new CambioEstado(ID, new EstadoEsperado("Origen", "ORI", false, 4)), auth);
        }
    }

    @Test void editNormalizesOnlyTextAndKeepsQuotaFour() {
        var result = service.editar(edit("  Nombre nuevo  ", "  NV  "), auth);
        assertEquals("Nombre nuevo", result.nombre()); assertEquals("NV", result.clave());
        assertEquals(ID, result.id()); assertTrue(result.activo()); assertEquals(4, result.cupoMensual());
        assertEquals(2, writes.size()); assertEquals(UPDATE_TEXT, writes.get(0).sql());
        assertArrayEquals(new Object[]{"Nombre nuevo", "NV", ID}, writes.get(0).args());
        assertArrayEquals(new Object[]{ID, ACTOR, "EDICION_DEPARTAMENTO", "Origen", "Nombre nuevo", "ORI", "NV",
                1, 1, 4, 4, LocalDateTime.of(2026,11,30,0,30,40,123456000)}, writes.get(1).args());
    }
    @ParameterizedTest @ValueSource(strings={"editar","desactivar","reactivar"})
    void locksDepartmentBeforeActorAndRoles(String op) {
        operation(op);
        InOrder order = inOrder(jdbc);
        order.verify(jdbc).query(eq(LOCK_DEPARTMENT), ArgumentMatchers.<RowMapper<Object>>any(), eq(ID));
        order.verify(jdbc).query(eq(LOCK_ACTOR), ArgumentMatchers.<RowMapper<Object>>any(), eq(MAIL));
        order.verify(jdbc).query(eq(LOCK_ROLES), ArgumentMatchers.<RowMapper<Object>>any(), eq(ACTOR));
    }
    @ParameterizedTest @ValueSource(strings={"", "SOLICITANTE", "ADMINISTRADOR", "SUPERVISOR", "ADMINISTRADOR,SOLICITANTE", "SUPERVISOR,SOLICITANTE"})
    void missingCombinedAuthoritiesStopsBeforeSql(String encoded) {
        auth = encoded.isEmpty() ? authentication() : authentication(encoded.split(","));
        SecurityContextHolder.getContext().setAuthentication(auth);
        status(403, () -> service.editar(edit("Otro", null), auth)); verifyNoInteractions(jdbc);
    }
    @Test void nullAuthenticationDenied() {
        status(403, () -> service.desactivar(state(), null)); verifyNoInteractions(jdbc);
    }
    @Test void differentAuthenticationObjectDenied() {
        Authentication other = authentication("ADMINISTRADOR", "SUPERVISOR", "SOLICITANTE");
        status(403, () -> service.desactivar(state(), other)); verifyNoInteractions(jdbc);
    }
    @Test void unauthenticatedDenied() {
        auth = UsernamePasswordAuthenticationToken.unauthenticated(MAIL, "unused");
        SecurityContextHolder.getContext().setAuthentication(auth);
        status(403, () -> service.desactivar(state(), auth)); verifyNoInteractions(jdbc);
    }
    @Test void anonymousTokenDeniedEvenWithAuthorities() {
        auth = new AnonymousAuthenticationToken("key", "anonymousUser", List.of(
            new SimpleGrantedAuthority("ROLE_ADMINISTRADOR"), new SimpleGrantedAuthority("ROLE_SUPERVISOR")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        status(403, () -> service.desactivar(state(), auth)); verifyNoInteractions(jdbc);
    }
    @Test void inactiveDatabaseActorDenied() {
        actors.getFirst().put("activo", 0);
        status(403, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void missingDatabaseActorDenied() {
        actors.clear(); status(403, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void ambiguousDatabaseActorDenied() {
        actors.add(actors.getFirst()); status(403, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void differentDatabaseIdentityDenied() {
        actors.getFirst().put("correo_institucional", "other@example.invalid");
        status(403, () -> service.desactivar(state(), auth)); noWrites();
    }
    @ParameterizedTest @ValueSource(strings={"ADMINISTRADOR", "SUPERVISOR"})
    void revokedDatabaseRoleDenied(String removed) {
        roles.remove(removed); status(403, () -> service.editar(edit("Otro", null), auth)); noWrites();
    }
    @Test void noFixedManagerAllowlist() {
        actors.getFirst().put("id", 909L);
        service.editar(edit("Otro", null), auth);
        assertEquals(909L, writes.get(1).args()[1]);
    }
    @Test void missingDepartmentReturns404AfterActorValidation() {
        departments.clear(); status(404, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void unknownDepartmentDoesNotBypassDatabaseRoleCheck() {
        departments.clear(); roles.clear(); status(403, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void invalidStoredActiveFailsClosed() {
        departments.getFirst().put("activo", 2); status(409, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void nullStoredActiveFailsClosed() {
        departments.getFirst().put("activo", null); status(409, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void invalidStoredQuotaFailsClosed() {
        departments.getFirst().put("cupo_mensual", 3); status(409, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void staleNameRejected() {
        departments.getFirst().put("nombre_departamento", "Cambio concurrente");
        status(409, () -> service.editar(edit("Otro", null), auth)); noWrites();
    }
    @Test void staleKeyRejected() {
        departments.getFirst().put("clave_departamento", "CAMBIO");
        status(409, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void staleActiveRejected() {
        departments.getFirst().put("activo", 0);
        status(409, () -> service.desactivar(state(), auth)); noWrites();
    }
    @Test void staleOrForgedQuotaCannotModifyQuota() {
        status(409, () -> service.editar(new Edicion(ID, new EstadoEsperado("Origen","ORI",true,1),"Otro",null), auth));
        noWrites();
    }
    @Test void nullCommandRejected() {
        status(400, () -> service.editar(null, auth)); verifyNoInteractions(jdbc);
    }
    @Test void nullExpectedRejected() {
        status(400, () -> service.desactivar(new CambioEstado(ID, null), auth)); verifyNoInteractions(jdbc);
    }
    @Test void invalidIdRejected() {
        status(400, () -> service.editar(new Edicion(0L, expected(), "Otro", null), auth)); verifyNoInteractions(jdbc);
    }
    @Test void missingRequiredNameRejected() {
        status(400, () -> service.editar(edit(null,null), auth)); verifyNoInteractions(jdbc);
    }
    @ParameterizedTest @ValueSource(strings={"", "   ", "\t", "Nombre\n", "Nombre\u0000"})
    void blankOrControlNamesRejected(String name) {
        status(400, () -> service.editar(edit(name,null), auth)); verifyNoInteractions(jdbc);
    }
    @Test void unicodeScalarNameAtLimitAccepted() {
        String name = new String(Character.toChars(0x1F600)).repeat(100);
        assertEquals(name, service.editar(edit(name,null), auth).nombre());
    }
    @Test void nameOverLimitRejected() {
        status(400, () -> service.editar(edit("a".repeat(101),null), auth)); verifyNoInteractions(jdbc);
    }
    @Test void keyAtLimitAccepted() { assertEquals("K".repeat(20), service.editar(edit("Otro", "K".repeat(20)),auth).clave()); }
    @Test void keyOverLimitRejected() {
        status(400, () -> service.editar(edit("Otro", "K".repeat(21)), auth)); verifyNoInteractions(jdbc);
    }
    @Test void loneHighSurrogateRejected() {
        status(400, () -> service.editar(edit(String.valueOf((char)0xD800),null), auth)); verifyNoInteractions(jdbc);
    }
    @Test void loneLowSurrogateRejected() {
        status(400, () -> service.editar(edit("Otro",String.valueOf((char)0xDC00)), auth)); verifyNoInteractions(jdbc);
    }
    @Test void controlInOptionalBlankKeyNotSilentlyTrimmed() {
        status(400, () -> service.editar(edit("Otro", "\t"), auth)); verifyNoInteractions(jdbc);
    }
    @Test void blankOptionalKeyBecomesNull() { assertNull(service.editar(edit("Otro", "  "),auth).clave()); }
    @Test void editInactiveDoesNotReactivate() {
        departments.getFirst().put("activo",0);
        var command = new Edicion(ID,new EstadoEsperado("Origen","ORI",false,4),"Otro",null);
        assertFalse(service.editar(command,auth).activo());
        assertEquals(UPDATE_TEXT,writes.getFirst().sql());
    }
    @Test void unchangedTextIsConflictWithoutAudit() {
        status(409, () -> service.editar(edit("  Origen  ", "ORI"), auth)); noWrites();
    }
    @Test void duplicateIncludingInactiveIsConflict() {
        duplicates = 1L; status(409, () -> service.editar(edit("Otro",null),auth)); noWrites();
        assertFalse(DUPLICATE.contains("activo"));
        assertArrayEquals(new Object[]{"Otro",ID},counts.getFirst().args());
    }
    @Test void nullCountFailsClosed() {
        duplicates = null; status(409, () -> service.editar(edit("Otro",null),auth)); noWrites();
    }
    @Test void negativeCountFailsClosed() {
        appointments = -1L; status(409, () -> service.desactivar(state(),auth)); noWrites();
    }
    @Test void openAppointmentBlocksBeforeReservationCheck() {
        appointments = 1L; status(409, () -> service.desactivar(state(),auth)); noWrites();
        assertEquals(1,counts.size()); assertEquals(OPEN_APPOINTMENTS,counts.getFirst().sql());
    }
    @Test void notEndedReservationBlocks() {
        reservations = 1L; status(409, () -> service.desactivar(state(),auth)); noWrites();
    }
    @Test void deactivationUsesLocalEventBoundaryAndUtcAuditSameInstant() {
        var result = service.desactivar(state(),auth);
        assertFalse(result.activo()); assertEquals(4,result.cupoMensual());
        assertEquals(NOT_ENDED_RESERVATIONS,counts.get(1).sql());
        assertArrayEquals(new Object[]{ID,LocalDate.of(2026,11,29),LocalDate.of(2026,11,29),
            LocalTime.of(18,30,40,123456000)},counts.get(1).args());
        assertEquals(DISABLE,writes.getFirst().sql());
        assertArrayEquals(new Object[]{ID,ACTOR,"DESACTIVACION_DEPARTAMENTO","Origen","Origen","ORI","ORI",
            1,0,4,4,LocalDateTime.of(2026,11,30,0,30,40,123456000)},writes.get(1).args());
    }
    @Test void blockerSqlContractIsConservativeNotDatabaseExecution() {
        assertTrue(NOT_ENDED_RESERVATIONS.contains("fecha_evento > ?"));
        assertTrue(NOT_ENDED_RESERVATIONS.contains("hora_fin > ?"));
        assertTrue(NOT_ENDED_RESERVATIONS.contains("estatus_solicitud IS NULL"));
        assertTrue(NOT_ENDED_RESERVATIONS.contains("BINARY estatus_solicitud NOT IN (BINARY 'RECHAZADA', BINARY 'CANCELADA')"));
        assertTrue(OPEN_APPOINTMENTS.contains("fecha_fin IS NULL"));
    }
    @Test void alreadyInactiveDoesNotAuditAgain() {
        departments.getFirst().put("activo",0);
        status(409, () -> service.desactivar(new CambioEstado(ID,new EstadoEsperado("Origen","ORI",false,4)),auth));
        noWrites();
    }
    @Test void reactivateKeepsNameKeyQuotaAndDoesNotCreateOtherEntities() {
        departments.getFirst().put("activo",0);
        var result = service.reactivar(new CambioEstado(ID,new EstadoEsperado("Origen","ORI",false,4)),auth);
        assertTrue(result.activo()); assertEquals("Origen",result.nombre()); assertEquals("ORI",result.clave());
        assertEquals(4,result.cupoMensual()); assertTrue(counts.isEmpty()); assertEquals(2,writes.size());
        assertEquals(ENABLE,writes.getFirst().sql()); assertEquals("ACTIVACION_DEPARTAMENTO",writes.get(1).args()[2]);
    }
    @Test void alreadyActiveDoesNotAuditAgain() {
        status(409, () -> service.reactivar(state(),auth)); noWrites();
    }
    @ParameterizedTest @ValueSource(ints={0,2})
    void wrongUpdateCountThrowsBeforeAudit(int amount) {
        rowCounts.put(UPDATE_TEXT,amount);
        assertThrows(IllegalStateException.class, () -> service.editar(edit("Otro",null),auth));
        assertEquals(1,writes.size());
    }
    @ParameterizedTest @ValueSource(ints={0,2})
    void wrongAuditCountThrowsForProxyRollbackPendingRealProof(int amount) {
        rowCounts.put(AUDIT,amount);
        assertThrows(IllegalStateException.class, () -> service.desactivar(state(),auth));
        assertEquals(2,writes.size());
    }
    @Test void auditSqlFailurePropagatesNoSwallowOrRetry() {
        failingWrite = AUDIT;
        assertThrows(DataIntegrityViolationException.class, () -> service.desactivar(state(),auth));
        assertEquals(2,writes.size());
    }
    @Test void concurrentUniqueViolationPropagatesWithoutAuditOrRetry() {
        failingWrite = UPDATE_TEXT;
        assertThrows(DataIntegrityViolationException.class, () -> service.editar(edit("Otro",null),auth));
        assertEquals(1,writes.size());
    }
    @Test void auditFollowsDepartmentWrite() {
        service.editar(edit("Otro",null),auth);
        assertEquals(UPDATE_TEXT,writes.get(0).sql()); assertEquals(AUDIT,writes.get(1).sql());
    }
    @Test void commandsRedactDataInToString() {
        assertEquals("Edicion[REDACTADO]",edit("Secreto",null).toString());
        assertEquals("CambioEstado[REDACTADO]",state().toString());
        assertEquals("EstadoEsperado[REDACTADO]",expected().toString());
    }
}
