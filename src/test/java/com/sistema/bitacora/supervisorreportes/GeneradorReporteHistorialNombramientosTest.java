package com.sistema.bitacora.supervisorreportes;

import static org.junit.jupiter.api.Assertions.*;
import com.sistema.bitacora.supervisorreportes.HistorialNombramientosReporteService.Datos;
import com.sistema.bitacora.supervisorreportes.HistorialNombramientosReporteService.Fila;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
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

/** In-memory generation/parsing with synthetic data. Not an Excel application or deployment test. */
class GeneradorReporteHistorialNombramientosTest {
    private static final String NS="http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final LocalDateTime T=LocalDateTime.of(2026,12,2,14,29,45);
    private final GeneradorReporteHistorialNombramientos generator=new GeneradorReporteHistorialNombramientos();
    private static Fila row(long id,String title,boolean closed) {
        return new Fila(id,"Departamento de prueba",title,"persona@example.invalid",T.minusDays(10),
                closed?T:null,T.minusDays(11),"Supervisor alta",closed?"Supervisor fin":null,closed?"Cierre de prueba":null);
    }
    private static Datos data(Fila...rows) { return new Datos(List.of(rows)); }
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
        var f=DocumentBuilderFactory.newInstance();f.setNamespaceAware(true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        f.setFeature("http://xml.org/sax/features/external-general-entities",false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        f.setXIncludeAware(false);f.setExpandEntityReferences(false);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }
    private static String cell(Document document,String address) {
        var cells=document.getElementsByTagNameNS(NS,"c");
        for(int i=0;i<cells.getLength();i++) {
            Element c=(Element)cells.item(i);
            if(address.equals(c.getAttribute("r"))) {assertEquals("inlineStr",c.getAttribute("t"));return c.getTextContent();}
        }
        fail("Missing cell "+address);return "";
    }
    private Document sheet(Datos d) throws Exception {return xml(unzip(generator.excel(d)).get("xl/worksheets/sheet1.xml"));}
    @Test void pdfAllFieldsReadableAndLocalTimesNotConverted() throws Exception {
        byte[] bytes=generator.pdf(data(row(91,"Muñoz Álvarez",true)));
        assertEquals("%PDF-",new String(bytes,0,5,StandardCharsets.US_ASCII));
        try(var pdf=Loader.loadPDF(bytes)) {
            String text=new PDFTextStripper().getText(pdf);
            for(String s:List.of("Historial de nombramientos","Total de nombramientos: 1","ID: 91","Departamento de prueba",
                    "Muñoz Álvarez","persona@example.invalid","22/11/2026 14:29","02/12/2026 14:29","FINALIZADO",
                    "21/11/2026 14:29","Supervisor alta","Supervisor fin","Cierre de prueba","Pagina 1")) assertTrue(text.contains(s),s);
            assertFalse(text.contains("Reservas aprobadas del mes"));assertEquals("Historial de nombramientos",pdf.getDocumentInformation().getTitle());
        }
    }
    @Test void emptyPdfHasZeroAndNoInventedAppointment() throws Exception {
        try(var pdf=Loader.loadPDF(generator.pdf(data()))) {
            var text=new PDFTextStripper().getText(pdf);assertTrue(text.contains("Total de nombramientos: 0"));
            assertTrue(text.contains("Sin nombramientos registrados."));assertTrue(text.contains("Campos: ID"));assertTrue(pdf.getNumberOfPages()>=1);
        }
    }
    @Test void pdfWrapsLongValuesAndPaginatesThroughLastRecord() throws Exception {
        String longName="W".repeat(140)+"FIN";String longReason="W".repeat(240)+"FINMOTIVO";
        List<Fila> rows=new ArrayList<>();for(long i=1;i<=25;i++) {
            var r=row(i,longName,true);
            rows.add(new Fila(r.id(),r.departamento(),r.titular(),r.correo(),r.fechaInicio(),r.fechaFin(),r.fechaRegistro(),r.autorAlta(),r.autorFin(),longReason));
        }
        try(var pdf=Loader.loadPDF(generator.pdf(new Datos(rows)))) {
            assertTrue(pdf.getNumberOfPages()>1);String text=new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Nombramiento 25 | ID 25"));
            String joined=text.replaceAll("\\s+","");assertTrue(joined.contains(longName));assertTrue(joined.contains(longReason));
            assertTrue(text.contains("(continuacion)"));
        }
    }
    @Test void unsupportedPdfGlyphFailsInsteadOfQuestionMarkSubstitution() {
        String unsupported=new String(Character.toChars(0x10FFFF));
        assertThrows(IOException.class,()->generator.pdf(data(row(91,unsupported,false))));
    }
    @Test void xlsxIsRealZipWithFiveSecurelyParsedXmlPartsAndElevenColumns() throws Exception {
        Map<String,byte[]> zip=unzip(generator.excel(data(row(91,"Persona",true))));assertEquals(5,zip.size());
        for(String name:List.of("[Content_Types].xml","_rels/.rels","xl/workbook.xml","xl/_rels/workbook.xml.rels","xl/worksheets/sheet1.xml"))
            assertNotNull(xml(zip.get(name)));
        assertFalse(zip.keySet().stream().anyMatch(n->n.endsWith(".bin")||n.contains("externalLinks")||n.contains("vbaProject")));
        Document s=xml(zip.get("xl/worksheets/sheet1.xml"));assertEquals("Historial de nombramientos",cell(s,"A1"));assertEquals("1",cell(s,"B2"));
        for(int i=0;i<11;i++)assertEquals(GeneradorReporteHistorialNombramientos.CABECERAS.get(i),cell(s,""+(char)('A'+i)+5));
        assertEquals("91",cell(s,"A6"));assertEquals("Departamento de prueba",cell(s,"B6"));assertEquals("Persona",cell(s,"C6"));
        assertEquals("persona@example.invalid",cell(s,"D6"));assertEquals("22/11/2026 14:29",cell(s,"E6"));assertEquals("02/12/2026 14:29",cell(s,"F6"));
        assertEquals("FINALIZADO",cell(s,"G6"));assertEquals("21/11/2026 14:29",cell(s,"H6"));
        assertEquals("Supervisor alta",cell(s,"I6"));assertEquals("Supervisor fin",cell(s,"J6"));assertEquals("Cierre de prueba",cell(s,"K6"));
        assertEquals("A5:K6",((Element)s.getElementsByTagNameNS(NS,"autoFilter").item(0)).getAttribute("ref"));
    }
    @Test void xlsxBothStatusesRetainExactInputOrderAndMissingValuesAreNotFabricated() throws Exception {
        Document s=sheet(data(row(99,"Abierto",false),row(2,"Cerrado",true),
                new Fila(1L,"D","Legado","p@example.invalid",T,T,T,"Alta",null,null)));
        assertEquals("99",cell(s,"A6"));assertEquals("2",cell(s,"A7"));assertEquals("1",cell(s,"A8"));
        assertEquals("ABIERTO",cell(s,"G6"));assertEquals("No registrado",cell(s,"F6"));
        assertEquals("No registrado",cell(s,"J8"));assertEquals("No registrado",cell(s,"K8"));
    }
    @ParameterizedTest @ValueSource(strings={"=1+1","+SUM(A1:A2)","-1+1","@SUM(A1:A2)","=HYPERLINK(\"https://example.invalid\",\"QA\")"})
    void everyUntrustedTextColumnIsLiteralNotFormula(String value) throws Exception {
        Document s=sheet(data(new Fila(91L,value,value,value,T,T,T,value,value,value)));
        for(String address:List.of("B6","C6","D6","I6","J6","K6"))assertEquals(value,cell(s,address));
        assertEquals(0,s.getElementsByTagNameNS(NS,"f").getLength());assertEquals(0,s.getElementsByTagNameNS(NS,"hyperlink").getLength());
    }
    @Test void xmlSpecialCharactersAccentsAndSupplementaryUnicodeRoundTrip() throws Exception {
        String name="Prueba & < > \" ' Ñ á "+new String(Character.toChars(0x1F600));
        Document s=sheet(data(row(91,name,false)));assertEquals(name,cell(s,"C6"));assertEquals(0,s.getElementsByTagName("script").getLength());
    }
    @Test void literalDoctypeCannotBecomeExternalEntity() throws Exception {
        String text="<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///private'>]>";
        Document s=sheet(data(row(91,text,false)));assertEquals(text,cell(s,"C6"));assertNull(s.getDoctype());
    }
    @Test void emptyXlsxStillHasAllHeadersAndZero() throws Exception {
        Document s=sheet(data());assertEquals("0",cell(s,"B2"));assertEquals(5,s.getElementsByTagNameNS(NS,"row").getLength());
        assertEquals("Motivo del fin",cell(s,"K5"));assertEquals("A5:K5",((Element)s.getElementsByTagNameNS(NS,"autoFilter").item(0)).getAttribute("ref"));
    }
    @Test void twoThousandRowsNotSilentlyTruncated() throws Exception {
        List<Fila> rows=new ArrayList<>();for(long i=1;i<=2000;i++)rows.add(row(i,"P",false));
        Document s=sheet(new Datos(rows));assertEquals("2000",cell(s,"B2"));assertEquals("2000",cell(s,"A2005"));
        rows.add(row(2001,"P",false));assertThrows(IllegalArgumentException.class,()->new Datos(rows));
    }
    @Test void nullDataRejected() {
        assertThrows(IllegalArgumentException.class,()->generator.pdf(null));assertThrows(IllegalArgumentException.class,()->generator.excel(null));
    }
}
