package com.bibliotecadenoe.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNameResolverTest {

    @Test
    fun nombreSinExtension_usaTituloYNoAsumePdf() {
        val display = FileNameResolver.suggestDisplayName(
            url = "https://ww3.lectulandia.com/download.php?t=1",
            label = "Descargar EPUB",
            bookTitle = "Cien años de soledad"
        )
        assertEquals("Cien años de soledad", display)
        assertFalse(display.lowercase().endsWith(".pdf"))
        assertEquals("Cien años de soledad.epub", FileNameResolver.finalName(display, BookFormat.EPUB))
        assertEquals("Cien años de soledad.pdf", FileNameResolver.finalName(display, BookFormat.PDF))
    }

    @Test
    fun urlDownloadPhp_noSeUsaComoNombreNiComoExtension() {
        val display = FileNameResolver.suggestDisplayName(
            url = "https://ww3.lectulandia.com/download.php?token=secreto",
            label = "Descargar",
            bookTitle = "Rayuela"
        )
        assertEquals("Rayuela", display)
        val final = FileNameResolver.finalName(display, BookFormat.EPUB)
        assertEquals("Rayuela.epub", final)
        assertFalse(final.contains("download", ignoreCase = true))
        assertFalse(final.endsWith(".php", ignoreCase = true))
    }

    @Test
    fun urlConExtensionIncorrecta_seCorrigeSegunContenidoVerificado() {
        val display = FileNameResolver.suggestDisplayName(
            url = "https://books.example/El%20Quijote.pdf?token=abc",
            label = "Descargar EPUB",
            bookTitle = "El Quijote"
        )
        assertEquals("El Quijote.pdf", display)
        assertEquals("El Quijote.epub", FileNameResolver.finalName(display, BookFormat.EPUB))
        assertEquals("El Quijote.pdf", FileNameResolver.finalName(display, BookFormat.PDF))
    }

    @Test
    fun urlConExtensionMobiPeroContenidoEpub_terminaEnEpub() {
        val display = FileNameResolver.suggestDisplayName(
            url = "https://books.example/Novela.mobi",
            label = "Descargar",
            bookTitle = "Novela"
        )
        assertEquals("Novela.mobi", display)
        assertEquals("Novela.epub", FileNameResolver.finalName(display, BookFormat.EPUB))
    }

    @Test
    fun urlDeGutenbergConEpub3Images_noConservaExtensionTecnica() {
        val display = FileNameResolver.suggestDisplayName(
            url = "https://www.gutenberg.org/ebooks/2000.epub3.images",
            label = "Descargar EPUB",
            bookTitle = "Don Quijote"
        )
        assertEquals("Don Quijote", display)
        assertEquals("Don Quijote.epub", FileNameResolver.finalName(display, BookFormat.EPUB))
    }

    @Test
    fun urlHtmlIntermedia_noSeUsaComoNombre() {
        val display = FileNameResolver.suggestDisplayName(
            url = "https://example.test/pagina/redirect.html?to=libro",
            label = "Descargar PDF",
            bookTitle = "La casa de los espíritus"
        )
        assertEquals("La casa de los espíritus", display)
        assertEquals("La casa de los espíritus.pdf", FileNameResolver.finalName(display, BookFormat.PDF))
    }

    @Test
    fun labelConNombreDeArchivoValido_sePreserva() {
        val display = FileNameResolver.suggestDisplayName(
            url = "https://example.test/download.php?id=7",
            label = "El Quijote.epub",
            bookTitle = "El Quijote"
        )
        assertEquals("El Quijote.epub", display)
        assertEquals("El Quijote.epub", FileNameResolver.finalName(display, BookFormat.EPUB))
    }

    @Test
    fun labelGenericoNoSeConvierteEnNombreDeArchivo() {
        val display = FileNameResolver.suggestDisplayName(
            url = "https://example.test/download.php",
            label = "Descargar EPUB",
            bookTitle = ""
        )
        assertEquals("libro", display)
        assertEquals("libro.epub", FileNameResolver.finalName(display, BookFormat.EPUB))
    }

    @Test
    fun sanitizeFileName_noAgregaExtensionYReemplazaCaracteresInvalidos() {
        assertEquals("Descargar EPUB", FileNameResolver.sanitizeFileName("  Descargar EPUB  "))
        assertEquals("libro", FileNameResolver.sanitizeFileName("   "))
        val sanitized = FileNameResolver.sanitizeFileName("Mi/Libro: \"Test\"?*")
        assertFalse(sanitized.contains('/'))
        assertFalse(sanitized.contains(':'))
        assertFalse(sanitized.contains('"'))
        assertFalse(sanitized.endsWith(".pdf"))
        assertTrue(sanitized.startsWith("Mi_Libro"))
    }

    @Test
    fun finalName_descartaPaginasIntermediasYUsaFormatoReal() {
        assertEquals("libro.epub", FileNameResolver.finalName("download.php", BookFormat.EPUB))
        assertEquals("libro.pdf", FileNameResolver.finalName("archivo.html", BookFormat.PDF))
        assertEquals("libro.epub", FileNameResolver.finalName("archivo.html", BookFormat.EPUB))
        assertEquals("libro.epub", FileNameResolver.finalName("Libro (PDF)", BookFormat.EPUB))
        assertEquals("libro.pdf", FileNameResolver.finalName("Libro (PDF)", BookFormat.PDF))
    }

    @Test
    fun nombresDuplicados_agreganSufijoAntesDeLaExtension() {
        assertEquals(
            "Cien años.epub",
            FileNameResolver.uniqueName("Cien años.epub", emptySet())
        )
        assertEquals(
            "Cien años-1.epub",
            FileNameResolver.uniqueName("Cien años.epub", setOf("cien años.EPUB"))
        )
        assertEquals(
            "Cien años-2.epub",
            FileNameResolver.uniqueName("Cien años.epub", setOf("Cien años.epub", "Cien años-1.epub"))
        )
    }

    @Test
    fun nombreOriginalConEspaciosYAcentos_sePreservaAlSanear() {
        val display = FileNameResolver.suggestDisplayName(
            url = "https://books.example/Cr%C3%B3nica%20de%20una%20muerte.pdf",
            label = "Descargar",
            bookTitle = "Crónica de una muerte anunciada"
        )
        assertEquals("Crónica de una muerte.pdf", display)
        assertEquals("Crónica de una muerte.pdf", FileNameResolver.finalName(display, BookFormat.PDF))
    }
}
