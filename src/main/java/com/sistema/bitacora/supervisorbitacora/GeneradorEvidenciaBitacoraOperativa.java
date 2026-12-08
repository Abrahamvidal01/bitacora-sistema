package com.sistema.bitacora.supervisorbitacora;

import com.sistema.bitacora.supervisorbitacora.BitacoraOperativaEvidenciaService.Evidencia;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Component;

/** Renderiza solo los datos ya autorizados por el servicio de evidencia. No consulta la BD. */
@Component
public class GeneradorEvidenciaBitacoraOperativa {
    private static final String TITULO = "Evidencia de entrega y recepción";
    private static final String SIN_OBSERVACIONES = "Sin observaciones registradas.";
    private static final String NO_REGISTRADO = "No registrado";
    private static final int MAX_UNIDADES_UTF16_POR_CAMPO = 65_535;
    private static final int MAX_PAGINAS = 500;
    private static final DateTimeFormatter HORA = new DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
            .toFormatter(Locale.ROOT);

    public byte[] pdf(Evidencia evidencia) throws IOException {
        return pdf(evidencia, GeneradorEvidenciaBitacoraOperativa::fuente);
    }

    // Permite una prueba sin depender de fuentes instaladas en la máquina.
    @FunctionalInterface
    interface CargadorFuente {
        PDFont cargar(PDDocument documento) throws IOException;
    }

    byte[] pdf(Evidencia evidencia, CargadorFuente cargador) throws IOException {
        if (evidencia == null || evidencia.solicitudId() <= 0 || evidencia.fechaEvento() == null
                || evidencia.entradaReal() == null || evidencia.salidaReal() == null) {
            throw new IllegalArgumentException("Evidencia incompleta.");
        }
        String folio = campo(evidencia.folio(), NO_REGISTRADO);
        String espacio = campo(evidencia.espacio(), NO_REGISTRADO);
        String entrega = campo(evidencia.observacionesEntrega(), SIN_OBSERVACIONES);
        String recepcion = campo(evidencia.observacionesRecepcion(), SIN_OBSERVACIONES);

        try (PDDocument documento = new PDDocument(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            try (Paginas paginas = new Paginas(documento, cargador.cargar(documento))) {
                paginas.literal("Folio: " + folio, 10);
                paginas.literal("Fecha del evento: " + evidencia.fechaEvento(), 10);
                paginas.literal("Espacio: " + espacio, 10);
                paginas.literal("Estado: RECIBIDA", 10);
                paginas.literal("Entrada real: " + HORA.format(evidencia.entradaReal()), 10);
                paginas.literal("Salida real: " + HORA.format(evidencia.salidaReal()), 10);
                paginas.seccion("Observaciones de entrega", entrega);
                paginas.seccion("Observaciones de recepción", recepcion);
                if (paginas.usoRepresentacionEspecial) {
                    paginas.literal("Algunos símbolos se muestran como códigos o con barras invertidas duplicadas.", 8);
                    paginas.literal("El registro original no se modificó.", 8);
                }
            }
            documento.getDocumentInformation().setTitle(TITULO);
            documento.save(bytes);
            return bytes.toByteArray();
        }
    }

    private static String campo(String valor, String alternativo) {
        if (valor == null) return alternativo;
        if (valor.length() > MAX_UNIDADES_UTF16_POR_CAMPO) {
            throw new IllegalArgumentException("Un campo excede el límite de renderizado.");
        }
        // El formato de salida no modifica el DTO. No se recortan notas no vacías.
        if (valor.isBlank()) return alternativo;
        return valor.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ");
    }

    private static PDFont fuente(PDDocument documento) throws IOException {
        String windows = System.getenv("WINDIR");
        List<Path> fuentes = List.of(Path.of(windows == null ? "C:\\Windows" : windows, "Fonts", "arial.ttf"),
                Path.of("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),
                Path.of("/usr/share/fonts/truetype/liberation2/LiberationSans-Regular.ttf"));
        for (Path ruta : fuentes) {
            if (Files.isRegularFile(ruta)) {
                try (var entrada = Files.newInputStream(ruta)) {
                    return PDType0Font.load(documento, entrada);
                }
            }
        }
        return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    }

    private record Glifo(String texto, float ancho, boolean espacio) {}

    private static final class Paginas implements Closeable {
        private static final float MARGEN = 40;
        private static final float MIN_Y = 55;
        private static final float ANCHO = PDRectangle.A4.getWidth() - 2 * MARGEN;
        private final PDDocument documento;
        private final PDFont fuente;
        private final Map<Integer, Glifo> cacheGlifos = new HashMap<>();
        private PDPageContentStream salida;
        private float y;
        private int pagina;
        private boolean usoRepresentacionEspecial;

        private Paginas(PDDocument documento, PDFont fuente) {
            this.documento = documento;
            this.fuente = fuente;
        }

        private void seccion(String encabezado, String texto) throws IOException {
            // Reservar un renglón de encabezado más el primero del párrafo.
            if (salida == null || y < MIN_Y + 30) nueva();
            y -= 6;
            literal(encabezado, 11);
            literal(texto, 10);
        }

        private void literal(String texto, float tamano) throws IOException {
            // Preservar párrafos y saltos finales; nunca pasar retornos a showText.
            int desde = 0;
            for (int i = 0; i < texto.length(); i++) {
                if (texto.charAt(i) == '\n') {
                    envolver(texto, desde, i, tamano);
                    desde = i + 1;
                }
            }
            envolver(texto, desde, texto.length(), tamano);
        }

        private void envolver(String texto, int desde, int hasta, float tamano) throws IOException {
            if (desde == hasta) {
                imprimir("", tamano);
                return;
            }
            List<Glifo> glifos = new ArrayList<>();
            for (int i = desde; i < hasta;) {
                int codigo = texto.codePointAt(i);
                glifos.add(glifo(codigo));
                i += Character.charCount(codigo);
            }
            for (int inicio = 0; inicio < glifos.size();) {
                int fin = inicio;
                int corte = -1;
                float ancho = 0;
                boolean hayTexto = false;
                while (fin < glifos.size()) {
                    Glifo glifo = glifos.get(fin);
                    float siguiente = ancho + glifo.ancho() * tamano;
                    if (siguiente > ANCHO) break;
                    ancho = siguiente;
                    fin++;
                    if (!glifo.espacio()) hayTexto = true;
                    if (hayTexto && glifo.espacio()) corte = fin;
                }
                if (fin == inicio) throw new IOException("No se pudo ajustar un carácter al ancho de la página.");
                if (fin < glifos.size() && corte > inicio) fin = corte;
                StringBuilder renglon = new StringBuilder();
                for (int i = inicio; i < fin; i++) renglon.append(glifos.get(i).texto());
                imprimir(renglon.toString(), tamano);
                inicio = fin;
            }
        }

        private Glifo glifo(int codigo) throws IOException {
            Glifo previo = cacheGlifos.get(codigo);
            if (previo != null) return previo;
            String texto = new String(Character.toChars(codigo));
            int tipo = Character.getType(codigo);
            if (codigo == '\\') {
                texto = "\\\\";
            } else if (Character.isISOControl(codigo) || tipo == Character.FORMAT
                    || tipo == Character.SURROGATE || tipo == Character.LINE_SEPARATOR
                    || tipo == Character.PARAGRAPH_SEPARATOR) {
                texto = escape(codigo);
            }
            float ancho;
            try {
                ancho = fuente.getStringWidth(texto) / 1000f;
            } catch (IllegalArgumentException noRepresentable) {
                texto = escape(codigo);
                ancho = fuente.getStringWidth(texto) / 1000f;
            }
            if (texto.startsWith("\\u{") || texto.equals("\\\\")) {
                usoRepresentacionEspecial = true;
            }
            Glifo glifo = new Glifo(texto, ancho, codigo == ' ');
            cacheGlifos.put(codigo, glifo);
            return glifo;
        }

        private static String escape(int codigo) {
            return String.format(Locale.ROOT, "\\u{%04X}", codigo);
        }

        private void nueva() throws IOException {
            cerrarPagina();
            if (pagina >= MAX_PAGINAS) throw new IOException("La evidencia excede el límite de páginas.");
            PDPage hoja = new PDPage(PDRectangle.A4);
            documento.addPage(hoja);
            salida = new PDPageContentStream(documento, hoja);
            pagina++;
            float encabezado = PDRectangle.A4.getHeight() - MARGEN;
            dibujar(salida, TITULO, 14, encabezado);
            y = encabezado - 24;
        }

        private void imprimir(String texto, float tamano) throws IOException {
            if (salida == null || y < MIN_Y) nueva();
            if (!texto.isEmpty()) dibujar(salida, texto, tamano, y);
            y -= tamano + 4;
        }

        private void dibujar(PDPageContentStream flujo, String texto, float tamano, float alto) throws IOException {
            flujo.beginText();
            try {
                flujo.setFont(fuente, tamano);
                flujo.newLineAtOffset(MARGEN, alto);
                flujo.showText(texto);
            } finally {
                flujo.endText();
            }
        }

        private void cerrarPagina() throws IOException {
            if (salida == null) return;
            PDPageContentStream flujo = salida;
            salida = null;
            try (flujo) {
                dibujar(flujo, "Página " + pagina, 8, 27);
            }
        }

        @Override
        public void close() throws IOException {
            cerrarPagina();
        }
    }
}
