package com.sistema.bitacora.supervisorreportes;

import static org.junit.jupiter.api.Assertions.*;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import com.sistema.bitacora.supervisorreportes.SupervisorAprobadasReporteService.Datos;
import com.sistema.bitacora.supervisorreportes.SupervisorAprobadasReporteService.Fila;

/** In-memory generators and parsers only; no real HTTP, SQL or deployment evidence. */
class GeneradorReporteAprobadasSupervisorTest {
    private static final String NS="http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private final GeneradorReporteAprobadasSupervisor generator=new GeneradorReporteAprobadasSupervisor();
    private static Fila row(long id,String name,String mode,boolean oficio,boolean req,boolean legacy) {
        return new Fila(id,"QA-"+id,name,"Departamento de prueba","Sala de prueba",LocalDate.of(2026,12,3),
            LocalTime.of(10,0),LocalTime.of(11,0),"APROBADA",mode,oficio,req,legacy);
    }
    private static Datos data(Fila...rows) {return new Datos("2026-12",rows.length,List.of(rows));}
    private static Map<String,byte[]> unzip(byte[] bytes) throws Exception {
        Map<String,byte[]> result=new LinkedHashMap<>();
        try(var zip=new ZipInputStream(new ByteArrayInputStream(bytes),StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while((entry=zip.getNextEntry())!=null) {
                assertFalse(entry.isDirectory());assertFalse(result.containsKey(entry.getName()));
                result.put(entry.getName(),zip.readAllBytes());zip.closeEntry();
            }
        }
        return result;
    }
    private static Document xml(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        factory.setXIncludeAware(false);factory.setExpandEntityReferences(false);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }
    private static String cell(Document document,String address) {
        var cells=document.getElementsByTagNameNS(NS,"c");
        for(int i=0;i<cells.getLength();i++) {
            Element c=(Element)cells.item(i);
            if(address.equals(c.getAttribute("r"))) {assertEquals("inlineStr",c.getAttribute("t"));return c.getTextContent();}
        }
        fail("Missing cell "+address);return "";
    }
    @Test void pdfIsReadableWithCorrectTitleMonthCountAndMode() throws Exception {
        byte[] bytes=generator.pdf(data(row(91,"Persona de prueba","NORMAL",true,false,false)));
        assertTrue(new String(bytes,0,5,StandardCharsets.US_ASCII).startsWith("%PDF-"));
        try(var pdf=Loader.loadPDF(bytes)) {
            String text=new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Reservas aprobadas del mes"));assertTrue(text.contains("Mes: 2026-12"));
            assertTrue(text.contains("Total de aprobadas: 1"));assertTrue(text.contains("QA-91"));assertTrue(text.contains("Persona de prueba"));
            assertTrue(text.contains("Estado: APROBADA"));assertTrue(text.contains("Modalidad: Normal"));
            assertFalse(text.contains("Historial de urgencias administrativas"));
            assertEquals("Reservas aprobadas del mes 2026-12",pdf.getDocumentInformation().getTitle());
        }
    }
    @Test void pdfEmptyMonthStillContainsMonthAndZero() throws Exception {
        try(var pdf=Loader.loadPDF(generator.pdf(data()))) {
            assertTrue(pdf.getNumberOfPages()>=1);String text=new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Total de aprobadas: 0"));assertTrue(text.contains("Sin reservas aprobadas"));
        }
    }
    @Test void pdfPaginatesCompleteRows() throws Exception {
        List<Fila> rows=new ArrayList<>();for(int i=1;i<=25;i++)rows.add(row(i,"Persona "+i,"NORMAL",true,false,false));
        try(var pdf=Loader.loadPDF(generator.pdf(new Datos("2026-12",rows.size(),rows)))) {
            assertTrue(pdf.getNumberOfPages()>1);String text=new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Folio: QA-1"));assertTrue(text.contains("Folio: QA-25"));
            assertTrue(text.contains("Total de aprobadas: 25"));assertTrue(text.contains("Mes 2026-12 | Pagina"));
        }
    }
    @Test void xlsxContainsRealPackageAndWellFormedSecurelyParsedXml() throws Exception {
        Map<String,byte[]> zip=unzip(generator.excel(data(row(91,"Persona","NORMAL",true,false,false))));
        assertEquals(5,zip.size());
        for(String name:List.of("[Content_Types].xml","_rels/.rels","xl/workbook.xml","xl/_rels/workbook.xml.rels","xl/worksheets/sheet1.xml")) {
            assertNotNull(zip.get(name));assertNotNull(xml(zip.get(name)));
        }
        assertFalse(zip.keySet().stream().anyMatch(n->n.endsWith(".bin")||n.contains("externalLinks")||n.contains("vbaProject")));
        Document sheet=xml(zip.get("xl/worksheets/sheet1.xml"));
        assertEquals("Reservas aprobadas del mes",cell(sheet,"A1"));assertEquals("2026-12",cell(sheet,"B2"));
        assertEquals("1",cell(sheet,"B3"));assertEquals("Folio",cell(sheet,"A5"));assertEquals("QA-91",cell(sheet,"A6"));
        assertEquals("APROBADA",cell(sheet,"H6"));assertEquals("Normal",cell(sheet,"I6"));assertEquals("Si",cell(sheet,"J6"));
        assertEquals("No",cell(sheet,"K6"));assertEquals("No",cell(sheet,"L6"));
        assertEquals("A5:L6",((Element)sheet.getElementsByTagNameNS(NS,"autoFilter").item(0)).getAttribute("ref"));
    }
    @ParameterizedTest @ValueSource(strings={"=1+1","+SUM(A1:A2)","-1+1","@SUM(A1:A2)","=HYPERLINK(\"https://example.invalid\",\"QA\")"})
    void formulaLikeNamesRemainLiteralInlineText(String name) throws Exception {
        Document sheet=xml(unzip(generator.excel(data(row(91,name,"NORMAL",true,false,false)))).get("xl/worksheets/sheet1.xml"));
        assertEquals(name,cell(sheet,"B6"));assertEquals(0,sheet.getElementsByTagNameNS(NS,"f").getLength());
        assertEquals(0,sheet.getElementsByTagNameNS(NS,"hyperlink").getLength());
    }
    @Test void xmlCharactersAndUnicodeRoundTripWithoutInjection() throws Exception {
        String name="Prueba & < > \" ' \u00d1 \u00e1 \ud83d\ude00";
        Document sheet=xml(unzip(generator.excel(data(row(91,name,"NORMAL",true,false,false)))).get("xl/worksheets/sheet1.xml"));
        assertEquals(name,cell(sheet,"B6"));
        assertEquals(0,sheet.getElementsByTagName("script").getLength());
    }
    @Test void literalDoctypeTextCannotCreateExternalEntity() throws Exception {
        String name="<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///private'>]>";
        Document sheet=xml(unzip(generator.excel(data(row(91,name,"NORMAL",true,false,false)))).get("xl/worksheets/sheet1.xml"));
        assertEquals(name,cell(sheet,"B6"));assertNull(sheet.getDoctype());
    }
    @Test void allModesAndReferenceFlagsRemainSeparateColumns() throws Exception {
        Datos d=data(row(91,"Uno","NORMAL",true,true,false),row(92,"Dos","URGENTE_INVENTARIO",true,false,false),
                row(93,"Tres","URGENTE_REQUISICION",true,true,true));
        Document sheet=xml(unzip(generator.excel(d)).get("xl/worksheets/sheet1.xml"));
        assertEquals("3",cell(sheet,"B3"));assertEquals("Normal",cell(sheet,"I6"));
        assertEquals("Urgente con inventario",cell(sheet,"I7"));assertEquals("Urgente con requisicion",cell(sheet,"I8"));
        assertEquals("Si",cell(sheet,"K6"));assertEquals("No",cell(sheet,"K7"));assertEquals("Si",cell(sheet,"L8"));
        assertTrue(cell(sheet,"A4").contains("no acredita validacion"));
    }
    @Test void emptyXlsxHasHeadersMetadataAndNoInventedReservation() throws Exception {
        Document sheet=xml(unzip(generator.excel(data())).get("xl/worksheets/sheet1.xml"));
        assertEquals("0",cell(sheet,"B3"));assertEquals(5,sheet.getElementsByTagNameNS(NS,"row").getLength());
        assertEquals("A5:L5",((Element)sheet.getElementsByTagNameNS(NS,"autoFilter").item(0)).getAttribute("ref"));
    }
    @Test void nullDataRejectedBeforeGeneration() {
        assertThrows(IllegalArgumentException.class,()->generator.pdf(null));assertThrows(IllegalArgumentException.class,()->generator.excel(null));
    }
    @Test void dtoRejectsPartialOrDuplicatedData() {
        Fila r=row(91,"Persona","NORMAL",true,false,false);
        assertThrows(IllegalArgumentException.class,()->new Datos("2026-12",2,List.of(r)));
        assertThrows(IllegalArgumentException.class,()->new Datos("2026-12",2,List.of(r,r)));
    }
    @Test void rowRejectsOversizedOrMalformedUntrustedText() {
        assertThrows(IllegalArgumentException.class,()->row(91,"x".repeat(151),"NORMAL",true,false,false));
        assertThrows(IllegalArgumentException.class,()->row(91,"A\nB","NORMAL",true,false,false));
        assertThrows(IllegalArgumentException.class,()->row(91,String.valueOf((char)0xD800),"NORMAL",true,false,false));
    }
    @Test void dataCannotSilentlyOverflowReportLimit() {
        List<Fila> rows=new ArrayList<>();for(int i=1;i<=2001;i++)rows.add(row(i,"Persona","NORMAL",true,false,false));
        assertThrows(IllegalArgumentException.class,()->new Datos("2026-12",2001,rows));
    }
}
