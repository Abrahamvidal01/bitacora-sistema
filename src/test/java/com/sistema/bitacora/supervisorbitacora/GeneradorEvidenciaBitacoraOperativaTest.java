package com.sistema.bitacora.supervisorbitacora;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sistema.bitacora.supervisorbitacora.BitacoraOperativaEvidenciaService.Evidencia;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

/** Prueba JUnit de PDFBox en memoria, sin servidor, base de datos ni fuentes del sistema. */
class GeneradorEvidenciaBitacoraOperativaTest {
    private final GeneradorEvidenciaBitacoraOperativa generador = new GeneradorEvidenciaBitacoraOperativa();

    @Test
    void muestraEncabezadosNeutrosHorasNotasLiteralesYSinAutor() throws IOException {
        byte[] pdf = pdf(evidencia("Primera línea\r\n\r\nSegunda línea\tfin", "Recibido <b>literal</b>"));

        try (PDDocument documento = Loader.loadPDF(pdf)) {
            String texto = texto(documento);
            assertFalse(texto.contains("El registro original no se modificó."));
            assertFalse(texto.contains("Los caracteres no representables"));
            assertEquals(1, documento.getNumberOfPages());
            assertTrue(texto.contains("Folio: F-42"));
            assertTrue(texto.contains("Fecha del evento: 2026-11-27"));
            assertTrue(texto.contains("Espacio: Sala Águila"));
            assertTrue(texto.contains("Estado: RECIBIDA"));
            assertTrue(texto.contains("Entrada real: 2026-11-27 14:00:01.123456"));
            assertTrue(texto.contains("Salida real: 2026-11-27 15:00:09"));
            int entrega = texto.indexOf("Observaciones de entrega");
            int primera = texto.indexOf("Primera línea");
            int segunda = texto.indexOf("Segunda línea");
            int recepcion = texto.indexOf("Observaciones de recepción");
            assertTrue(entrega >= 0 && primera > entrega && segunda > primera && recepcion > segunda);
            assertTrue(texto.substring(primera, segunda).contains("\n"));
            assertTrue(texto.contains("Recibido <b>literal</b>"));
            assertNull(documento.getDocumentInformation().getAuthor());
            assertTrue(documento.getPage(0).getAnnotations().isEmpty());
        }
    }

    @Test
    void muestraControlesYGlifosNoDisponiblesConCodigoVisible() throws IOException {
        String control = Character.toString(0);
        String bidireccional = Character.toString(0x202E);
        String sinGlifoHelvetica = Character.toString(0x1F642);
        String original = "Observado " + control + bidireccional + sinGlifoHelvetica + " \\u{0000}";

        try (PDDocument documento = Loader.loadPDF(pdf(evidencia(original, null)))) {
            String texto = texto(documento);
            assertTrue(texto.contains("El registro original no se modificó."));
            assertTrue(texto.contains("\\u{0000}\\u{202E}\\u{1F642}"));
            assertTrue(texto.contains("\\\\u{0000}"));
            assertFalse(texto.contains(control));
            assertFalse(texto.contains(bidireccional));
            assertFalse(texto.contains(sinGlifoHelvetica));
        }
    }

    @Test
    void ajustaPalabraLargaYPaginaSinPerderContenido() throws IOException {
        String palabra = "X".repeat(10_000);
        byte[] pdf = pdf(evidencia("Principio\n" + palabra + "\nFinal de entrega", "Última nota de recepción"));

        try (PDDocument documento = Loader.loadPDF(pdf)) {
            assertTrue(documento.getNumberOfPages() > 1);
            String texto = texto(documento);
            int inicioPalabra = texto.indexOf("Principio");
            int finPalabra = texto.indexOf("Final de entrega");
            assertTrue(inicioPalabra >= 0 && finPalabra > inicioPalabra);
            assertEquals(10_000L, texto.substring(inicioPalabra, finPalabra).chars()
                    .filter(c -> c == 'X').count());
            assertTrue(texto.contains("Página 1"));
            assertTrue(texto.contains("Página 2"));
            int fin = texto.indexOf("Final de entrega");
            assertTrue(fin > texto.indexOf("Principio"));
            assertTrue(texto.indexOf("Última nota de recepción") > fin);
            for (PDPage pagina : documento.getPages()) assertTrue(pagina.getAnnotations().isEmpty());
        }
    }

    @Test
    void muestraObservacionesAusentesSinAtribuirAutor() throws IOException {
        try (PDDocument documento = Loader.loadPDF(pdf(evidencia(null, " \r\n\t")))) {
            String texto = texto(documento);
            String aviso = "Sin observaciones registradas.";
            assertTrue(texto.indexOf(aviso) >= 0);
            assertTrue(texto.lastIndexOf(aviso) > texto.indexOf(aviso));
            assertNull(documento.getDocumentInformation().getAuthor());
        }
    }

    @Test
    void rechazaDatosIncompletosOExcesivosSinDevolverUnPdfParcial() {
        var incompleta = new Evidencia(42, "F-42", LocalDate.of(2026, 11, 27), "Sala Águila",
                null, LocalDateTime.of(2026, 11, 27, 15, 0), null, null);
        assertThrows(IllegalArgumentException.class, () -> pdf(incompleta));
        assertThrows(IllegalArgumentException.class, () -> pdf(evidencia("z".repeat(65_536), null)));
    }

    private byte[] pdf(Evidencia evidencia) throws IOException {
        return generador.pdf(evidencia, documento -> new PDType1Font(Standard14Fonts.FontName.HELVETICA));
    }

    private static String texto(PDDocument documento) throws IOException {
        PDFTextStripper extractor = new PDFTextStripper();
        extractor.setLineSeparator("\n");
        return extractor.getText(documento);
    }

    private static Evidencia evidencia(String entrega, String recepcion) {
        return new Evidencia(42, "F-42", LocalDate.of(2026, 11, 27), "Sala Águila",
                LocalDateTime.of(2026, 11, 27, 14, 0, 1, 123_456_000),
                LocalDateTime.of(2026, 11, 27, 15, 0, 9), entrega, recepcion);
    }
}
