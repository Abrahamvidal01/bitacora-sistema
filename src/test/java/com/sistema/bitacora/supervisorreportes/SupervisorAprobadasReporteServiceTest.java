package com.sistema.bitacora.supervisorreportes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.sistema.bitacora.supervisorreportes.SupervisorAprobadasReporteService.*;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.time.LocalDate;
import java.time.LocalTime;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

/** Mock JDBC only: no SQL, datasource, Spring transactions or database writes executed here. */
class SupervisorAprobadasReporteServiceTest {
    private JdbcTemplate jdbc;
    private SupervisorAprobadasReporteService service;
    private Authentication auth;
    private Long actors;
    private List<Map<String,Object>> summaries, details;
    private final List<String> reads = new ArrayList<>();
    private final List<Object[]> bounds = new ArrayList<>();
    private static final String EMAIL = "supervisor.qa@example.invalid";
    @BeforeEach void setup() {
        SecurityContextHolder.clearContext(); reads.clear(); bounds.clear(); actors = 1L;
        jdbc = mock(JdbcTemplate.class); service = new SupervisorAprobadasReporteService(jdbc);
        auth = actor("SUPERVISOR"); SecurityContextHolder.getContext().setAuthentication(auth);
        summaries = new ArrayList<>(); summaries.add(summary(1,1,1,1,1));
        details = new ArrayList<>(); details.add(detail(91,"NORMAL"));
        doAnswer(call -> { reads.add(call.getArgument(0)); return actors; })
                .when(jdbc).queryForObject(eq(ACTOR),eq(Long.class),any(Object[].class));
        doAnswer(call -> {
            String sql = call.getArgument(0);
            RowMapper<?> mapper = call.getArgument(1);
            reads.add(sql); bounds.add(((Object[])call.getRawArguments()[2]).clone());
            List<Map<String,Object>> data;
            if (RESUMEN.equals(sql)) data = summaries;
            else if (FILAS.equals(sql)) data = details;
            else throw new AssertionError("Unexpected query");
            List<Object> result = new ArrayList<>();
            for(int i=0;i<data.size();i++) result.add(mapper.mapRow(resultSet(data.get(i)),i));
            return result;
        }).when(jdbc).query(anyString(),ArgumentMatchers.<RowMapper<Object>>any(),any(Object[].class));
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private static Map<String,Object> row(Object... pairs) {
        Map<String,Object> data = new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) data.put((String)pairs[i],pairs[i+1]);
        return data;
    }
    private static Map<String,Object> summary(long total,long unique,long classified,long known,long approved) {
        return row("total",total,"unicas",unique,"clasificadas",classified,"reconocidas",known,"aprobadas",approved);
    }
    private static Map<String,Object> detail(long id,String mode) {
        return row("id",id,"folio","QA-"+id,"solicitante","Persona de prueba","departamento","Departamento de prueba",
                "espacio","Sala de prueba","fecha_evento",Date.valueOf("2026-12-03"),"hora_inicio",Time.valueOf("10:00:00"),
                "hora_fin",Time.valueOf("11:00:00"),"estatus_solicitud","APROBADA","modalidad",mode,
                "oficio",1,"requisicion",0,"legada",0);
    }
    private static ResultSet resultSet(Map<String,Object> data) throws SQLException {
        ResultSet rs = mock(ResultSet.class); boolean[] nil = {false};
        when(rs.getObject(anyString())).thenAnswer(c -> { Object v=data.get(c.getArgument(0));nil[0]=v==null;return v; });
        when(rs.getString(anyString())).thenAnswer(c -> { Object v=data.get(c.getArgument(0));nil[0]=v==null;return (String)v; });
        when(rs.getDate(anyString())).thenAnswer(c -> { Object v=data.get(c.getArgument(0));nil[0]=v==null;return (Date)v; });
        when(rs.getTime(anyString())).thenAnswer(c -> { Object v=data.get(c.getArgument(0));nil[0]=v==null;return (Time)v; });
        when(rs.getInt(anyString())).thenAnswer(c -> { Object v=data.get(c.getArgument(0));nil[0]=v==null;return v==null?0:((Number)v).intValue(); });
        when(rs.wasNull()).thenAnswer(c -> nil[0]); return rs;
    }
    private static Authentication actor(String... names) {
        return UsernamePasswordAuthenticationToken.authenticated(EMAIL,null,
                Arrays.stream(names).map(n->new SimpleGrantedAuthority("ROLE_"+n)).toList());
    }
    private void status(int value,org.junit.jupiter.api.function.Executable action) {
        assertEquals(value,assertThrows(ResponseStatusException.class,action).getStatusCode().value());
    }
    private Datos run() { return service.consultar("2026-12",auth); }
    private void assertOnlySelects() { assertTrue(reads.stream().allMatch(s->s.stripLeading().startsWith("SELECT"))); }
    @Test void approvedNormalIncluded() {
        Datos data=run(); assertEquals(1,data.total()); assertEquals("NORMAL",data.filas().getFirst().modalidad());
        assertEquals("2026-12",data.mes()); assertOnlySelects();
        assertEquals(List.of(ACTOR,RESUMEN,FILAS),reads);
        for(Object[] values:bounds) assertArrayEquals(new Object[]{Date.valueOf("2026-12-01"),Date.valueOf("2027-01-01")},values);
    }
    @ParameterizedTest @ValueSource(strings={"NORMAL","URGENTE_INVENTARIO","URGENTE_REQUISICION"})
    void everyModeIncludedWithoutDocumentWhereFilter(String mode) {
        details.set(0,detail(91,mode)); details.getFirst().put("oficio",0);details.getFirst().put("requisicion",0);
        Datos data=run();assertEquals(mode,data.filas().getFirst().modalidad());assertFalse(data.filas().getFirst().oficioRegistrado());
        String where=FILAS.substring(FILAS.indexOf("WHERE"),FILAS.indexOf("ORDER BY"));
        assertFalse(where.contains("modalidad"));assertFalse(where.contains("ruta_"));assertTrue(where.contains("APROBADA"));
    }
    @Test void threeModesCountEachReservationOnce() {
        summaries.set(0,summary(5,5,5,5,3));details=List.of(detail(91,"NORMAL"),detail(92,"URGENTE_INVENTARIO"),detail(93,"URGENTE_REQUISICION"));
        assertEquals(3,run().total());
    }
    @Test void referenceFlagsAreNotValidation() {
        details.getFirst().put("requisicion",1);details.getFirst().put("legada",1);
        Fila row=run().filas().getFirst();assertTrue(row.oficioRegistrado());assertTrue(row.requisicionRegistrada());assertTrue(row.referenciaLegada());
    }
    @Test void noApprovedRowsStillGeneratesEmptyData() {
        summaries.set(0,summary(3,3,3,3,0));details.clear();assertEquals(new Datos("2026-12",0,List.of()),run());
    }
    @Test void completelyEmptyMonthAllowed() {
        summaries.set(0,summary(0,0,0,0,0));details.clear();assertEquals(0,run().total());
    }
    @ParameterizedTest @ValueSource(strings={"","ADMINISTRADOR","SOLICITANTE","ADMINISTRADOR,SOLICITANTE"})
    void noSupervisorRoleDeniedBeforeSql(String roles) {
        auth=roles.isEmpty()?actor():actor(roles.split(","));SecurityContextHolder.getContext().setAuthentication(auth);
        status(403,this::run);verifyNoInteractions(jdbc);
    }
    @Test void multiRoleDoesNotRequireAdmin() {
        auth=actor("SUPERVISOR","SOLICITANTE");SecurityContextHolder.getContext().setAuthentication(auth);assertEquals(1,run().total());
    }
    @Test void nullAuthenticationDenied() {status(403,()->service.consultar("2026-12",null));verifyNoInteractions(jdbc);}
    @Test void differentContextObjectDenied() {status(403,()->service.consultar("2026-12",actor("SUPERVISOR")));verifyNoInteractions(jdbc);}
    @Test void anonymousDenied() {
        auth=new AnonymousAuthenticationToken("key","anonymousUser",List.of(new SimpleGrantedAuthority("ROLE_SUPERVISOR")));
        SecurityContextHolder.getContext().setAuthentication(auth);status(403,this::run);verifyNoInteractions(jdbc);
    }
    @Test void unauthenticatedDenied() {
        auth=UsernamePasswordAuthenticationToken.unauthenticated(EMAIL,"unused");SecurityContextHolder.getContext().setAuthentication(auth);
        status(403,this::run);verifyNoInteractions(jdbc);
    }
    @Test void inactiveOrRevokedDatabaseActorDenied() {actors=0L;status(403,this::run);assertEquals(List.of(ACTOR),reads);}
    @Test void ambiguousActorDenied() {actors=2L;status(403,this::run);assertEquals(List.of(ACTOR),reads);}
    @Test void nullActorCountDenied() {actors=null;status(403,this::run);}
    @ParameterizedTest @ValueSource(strings={"2026-1","2026-00","2026-13","0999-12","9999-01","2026-12 "," 2026-12","2026-12-01","２０２６-１２","","2026-12\n"})
    void strictMonthRejectedBeforeSql(String month) {status(400,()->service.consultar(month,auth));verifyNoInteractions(jdbc);}
    @Test void nullMonthRejectedBeforeSql() {status(400,()->service.consultar(null,auth));verifyNoInteractions(jdbc);}
    @ParameterizedTest @ValueSource(strings={"1000-01","9998-12","2028-02"})
    void validMonthBoundsUseExclusiveNextMonth(String month) {
        summaries.set(0,summary(0,0,0,0,0));details.clear();service.consultar(month,auth);
        var ym=java.time.YearMonth.parse(month);
        assertArrayEquals(new Object[]{Date.valueOf(ym.atDay(1)),Date.valueOf(ym.plusMonths(1).atDay(1))},bounds.getFirst());
    }
    @Test void missingConfirmationRejectedEvenIfUnapproved() {
        summaries.set(0,summary(2,2,1,2,1));status(409,this::run);assertEquals(2,reads.size());
    }
    @Test void unknownStateRejectedEvenIfUnapproved() {summaries.set(0,summary(2,2,2,1,1));status(409,this::run);}
    @Test void duplicateConfirmationRejected() {summaries.set(0,summary(2,1,2,2,2));status(409,this::run);}
    @Test void moreApprovedThanTotalRejected() {summaries.set(0,summary(1,1,1,1,2));status(409,this::run);}
    @Test void noSummaryRejected() {summaries.clear();status(409,this::run);}
    @Test void multipleSummariesRejected() {summaries.add(summary(1,1,1,1,1));status(409,this::run);}
    @Test void countNullRejected() {summaries.getFirst().put("aprobadas",null);status(409,this::run);}
    @Test void fractionalCountRejected() {summaries.getFirst().put("total",new BigDecimal("1.5"));status(409,this::run);}
    @Test void negativeCountRejected() {summaries.getFirst().put("total",-1L);status(409,this::run);}
    @Test void overflowCountRejected() {summaries.getFirst().put("total",new BigDecimal("9007199254740992"));status(409,this::run);}
    @Test void nonnumericCountRejected() {summaries.getFirst().put("total","1");status(409,this::run);}
    @Test void approvedLimitFailsWithoutPartialQuery() {
        summaries.set(0,summary(2001,2001,2001,2001,2001));status(409,this::run);assertEquals(List.of(ACTOR,RESUMEN),reads);
    }
    @Test void unapprovedTotalOverLimitDoesNotBlockSmallApprovedReport() {summaries.set(0,summary(3000,3000,3000,3000,1));assertEquals(1,run().total());}
    @Test void detailCountMismatchRejected() {details.clear();status(409,this::run);}
    @Test void duplicatedDetailIdsRejected() {summaries.set(0,summary(2,2,2,2,2));details.add(detail(91,"NORMAL"));status(409,this::run);}
    @Test void detailOutsideMonthRejected() {details.getFirst().put("fecha_evento",Date.valueOf("2027-01-01"));status(409,this::run);}
    @ParameterizedTest @ValueSource(strings={"solicitante","departamento","espacio","folio","fecha_evento","hora_inicio","hora_fin","modalidad","estatus_solicitud"})
    void nullDetailMetadataRejected(String column) {details.getFirst().put(column,null);status(409,this::run);}
    @Test void zeroIdRejected() {details.getFirst().put("id",0L);status(409,this::run);}
    @Test void fractionalIdRejected() {details.getFirst().put("id",new BigDecimal("1.1"));status(409,this::run);}
    @Test void unsafeIdRejected() {details.getFirst().put("id",9007199254740992L);status(409,this::run);}
    @Test void wrongStateRejected() {details.getFirst().put("estatus_solicitud","PENDIENTE");status(409,this::run);}
    @Test void unknownModeRejected() {details.getFirst().put("modalidad","OTRA");status(409,this::run);}
    @Test void endMustFollowStart() {details.getFirst().put("hora_fin",Time.valueOf("09:00:00"));status(409,this::run);}
    @Test void invalidFlagRejected() {details.getFirst().put("oficio",2);status(409,this::run);}
    @Test void nullFlagRejected() {details.getFirst().put("legada",null);status(409,this::run);}
    @Test void malformedUnicodeRejected() {details.getFirst().put("solicitante",String.valueOf((char)0xD800));status(409,this::run);}
    @Test void controlsRejected() {details.getFirst().put("departamento","Texto\n");status(409,this::run);}
    @Test void dataRowsAreImmutable() {
        Datos d=run();assertThrows(UnsupportedOperationException.class,()->d.filas().clear());
        assertFalse(d.toString().contains("Persona"));assertEquals("Fila[REDACTADO]",d.filas().getFirst().toString());
    }
    @Test void dataCopiesCallerList() {
        List<Fila> mutable=new ArrayList<>(run().filas());Datos d=new Datos("2026-12",1,mutable);mutable.clear();assertEquals(1,d.filas().size());
    }
    @Test void exactly2000ImmutableRowsAllowed() {
        List<Fila> values=new ArrayList<>();
        for(int i=1;i<=2000;i++) values.add(new Fila(i,"QA-"+i,"Persona","Departamento","Espacio",LocalDate.of(2026,12,1),LocalTime.of(10,0),LocalTime.of(11,0),"APROBADA","NORMAL",true,false,false));
        assertEquals(2000,new Datos("2026-12",2000,values).total());
    }
    @Test void sqlContractHasNoInnerJoinHidingIncompleteMetadata() {
        assertTrue(RESUMEN.contains("LEFT JOIN confirmaciones_reserva"));assertTrue(RESUMEN.contains("COUNT(DISTINCT s.id)"));
        assertTrue(FILAS.contains("LEFT JOIN usuarios"));assertTrue(FILAS.contains("LIMIT 2001"));
        assertTrue(ACTOR.contains("u.activo = 1"));assertTrue(ACTOR.contains("EXISTS"));
        assertFalse(FILAS.contains("correo_institucional"));assertFalse(FILAS.contains("motivo_evento"));
    }
}
