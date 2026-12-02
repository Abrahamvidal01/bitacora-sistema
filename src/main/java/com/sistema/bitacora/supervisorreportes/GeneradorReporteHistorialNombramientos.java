package com.sistema.bitacora.supervisorreportes;

import com.sistema.bitacora.supervisorreportes.HistorialNombramientosReporteService.Datos;
import com.sistema.bitacora.supervisorreportes.HistorialNombramientosReporteService.Fila;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Component;

/** In-memory PDFBox 3 and genuine OOXML ZIP. No POI, formulas, external links or database access. */
@Component
public class GeneradorReporteHistorialNombramientos {
    static final String TITULO = "Historial de nombramientos";
    static final String CRITERIO = "Historial global: abiertos y finalizados; mismo orden que el panel supervisor.";
    static final String NOTA = "Fechas locales institucionales, sin conversion UTC. Nombres y correos vinculados actuales.";
    static final List<String> CABECERAS = List.of("ID", "Departamento", "Titular", "Correo institucional",
            "Fecha de inicio", "Fecha de fin", "Estado", "Fecha de registro", "Autor del alta", "Autor del fin", "Motivo del fin");
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm",Locale.ROOT);

    public byte[] pdf(Datos datos) throws IOException {
        validar(datos);
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            PDFont font = fuente(document);
            try (Paginas pages = new Paginas(document,font)) {
                pages.linea(TITULO,14);
                pages.linea("Total de nombramientos: " + datos.total(),10);
                pages.linea(CRITERIO,9); pages.linea(NOTA,9);
                pages.linea("Campos: " + String.join(" | ",CABECERAS),8);
                if (datos.filas().isEmpty()) pages.linea("Sin nombramientos registrados.",10);
                int n = 0;
                for (Fila row : datos.filas()) {
                    pages.linea("--------------------------------------------------------------",9);
                    pages.linea("Nombramiento " + (++n) + " | ID " + row.id(),10);
                    List<String> values = valores(row);
                    for (int i = 0; i < CABECERAS.size(); i++) pages.linea(CABECERAS.get(i) + ": " + values.get(i),9);
                }
            }
            document.getDocumentInformation().setTitle(TITULO);
            document.save(bytes);
            return bytes.toByteArray();
        } catch (IllegalArgumentException unsupported) {
            // Font encoding/width failures must never be replaced with question marks or a partial file.
            throw new IOException("No se pudo representar el reporte completo.",unsupported);
        }
    }

    /** Every cell is literal inlineStr, including IDs, dates and formula-looking user content. */
    public byte[] excel(Datos datos) throws IOException {
        validar(datos);
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            try (ZipOutputStream zip = new ZipOutputStream(bytes,StandardCharsets.UTF_8)) {
                entrada(zip,"[Content_Types].xml","""
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Default Extension="xml" ContentType="application/xml"/>
                    <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                    <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                    </Types>
                    """);
                entrada(zip,"_rels/.rels","""
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                    </Relationships>
                    """);
                entrada(zip,"xl/workbook.xml","""
                    <?xml version="1.0" encoding="UTF-8"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><bookViews><workbookView/></bookViews><sheets><sheet name="Nombramientos" sheetId="1" r:id="rId1"/></sheets></workbook>
                    """);
                entrada(zip,"xl/_rels/workbook.xml.rels","""
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    </Relationships>
                    """);
                StringBuilder sheet = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                        + "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                        + "<sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"5\" topLeftCell=\"A6\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews>"
                        + "<cols><col min=\"1\" max=\"11\" width=\"26\" customWidth=\"1\"/></cols><sheetData>");
                fila(sheet,1,List.of(TITULO));
                fila(sheet,2,List.of("Total de nombramientos",Integer.toString(datos.total())));
                fila(sheet,3,List.of(CRITERIO)); fila(sheet,4,List.of(NOTA)); fila(sheet,5,CABECERAS);
                int row = 5;
                for (Fila r : datos.filas()) fila(sheet,++row,valores(r));
                sheet.append("</sheetData><autoFilter ref=\"A5:K").append(row).append("\"/></worksheet>");
                entrada(zip,"xl/worksheets/sheet1.xml",sheet.toString());
            }
            return bytes.toByteArray();
        }
    }
    private static void validar(Datos datos) {
        if (datos == null) throw new IllegalArgumentException("Reporte no disponible.");
        new Datos(datos.filas());
    }
    private static String fecha(LocalDateTime date) { return date == null ? "No registrado" : FECHA.format(date); }
    private static String opcional(String value) { return value == null || value.isBlank() ? "No registrado" : value; }
    private static List<String> valores(Fila r) {
        return List.of(r.id().toString(),r.departamento(),r.titular(),r.correo(),fecha(r.fechaInicio()),
                fecha(r.fechaFin()),r.estado(),fecha(r.fechaRegistro()),r.autorAlta(),opcional(r.autorFin()),opcional(r.motivoFin()));
    }
    private static String xml(String value) {
        if (value.length() > 32767) throw new IllegalArgumentException("Celda demasiado extensa.");
        for (int i = 0; i < value.length();) {
            int c = value.codePointAt(i);
            if (!(c == 9 || c == 10 || c == 13 || (c >= 32 && c <= 0xD7FF)
                    || (c >= 0xE000 && c <= 0xFFFD) || (c >= 0x10000 && c <= 0x10FFFF)))
                throw new IllegalArgumentException("Texto no representable.");
            i += Character.charCount(c);
        }
        return value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
                .replace("\"","&quot;").replace("'","&apos;");
    }
    private static void fila(StringBuilder sheet, int row, List<String> values) {
        sheet.append("<row r=\"").append(row).append("\">");
        for (int col = 0; col < values.size(); col++)
            sheet.append("<c r=\"").append((char)('A' + col)).append(row)
                    .append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                    .append(xml(values.get(col))).append("</t></is></c>");
        sheet.append("</row>");
    }
    private static void entrada(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(name)); zip.write(text.getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
    }
    private static PDFont fuente(PDDocument document) throws IOException {
        String windows = System.getenv("WINDIR");
        List<Path> candidates = List.of(Path.of(windows == null ? "C:\\Windows" : windows,"Fonts","arial.ttf"),
                Path.of("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),
                Path.of("/usr/share/fonts/truetype/liberation2/LiberationSans-Regular.ttf"));
        for (Path path : candidates) if (Files.isRegularFile(path))
            try (var stream = Files.newInputStream(path)) { return PDType0Font.load(document,stream); }
        return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    }
    private static final class Paginas implements Closeable {
        private final PDDocument document;
        private final PDFont font;
        private PDPageContentStream output;
        private float y;
        private int page;
        private Paginas(PDDocument document, PDFont font) { this.document = document; this.font = font; }
        private void nueva() throws IOException {
            cerrar(); PDPage next = new PDPage(PDRectangle.A4); document.addPage(next);
            output = new PDPageContentStream(document,next); page++; y = 795;
            if (page > 1) { dibujar(TITULO + " (continuacion)",9,40,y); y -= 18; }
        }
        private void dibujar(String text, float size, float x, float position) throws IOException {
            output.beginText(); output.setFont(font,size); output.newLineAtOffset(x,position);
            output.showText(text); output.endText();
        }
        private void linea(String text, float size) throws IOException {
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < text.length();) {
                int code = text.codePointAt(i); String c = new String(Character.toChars(code));
                // getStringWidth validates glyphs. Unsupported code points are NOT substituted.
                float width = font.getStringWidth(line.toString() + c) * size / 1000;
                if (!line.isEmpty() && width > 510) { imprimir(line.toString(),size); line.setLength(0); }
                if (font.getStringWidth(c) * size / 1000 > 510) throw new IOException("Glifo no representable.");
                line.append(c); i += Character.charCount(code);
            }
            imprimir(line.toString(),size);
        }
        private void imprimir(String text, float size) throws IOException {
            if (output == null || y < 55) nueva();
            dibujar(text,size,40,y); y -= size + 4;
        }
        private void cerrar() throws IOException {
            if (output != null) {
                try { dibujar(TITULO + " | Pagina " + page,8,40,27); }
                finally { output.close(); output = null; }
            }
        }
        @Override public void close() throws IOException { cerrar(); }
    }
}
