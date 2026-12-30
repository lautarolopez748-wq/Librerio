package com.bibliotecadenoe.app.data

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookFileValidatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun pdfValido_seAceptaPorFirmaYEstructura() {
        val file = write("libro.pdf", validPdf())
        assertEquals(BookValidationResult.Valid(BookFormat.PDF), BookFileValidator.validate(file))
    }

    @Test
    fun pdfValido_conFirmaDentroDeLosPrimeros1024Bytes_seAcepta() {
        val prefix = ByteArray(500) { ' '.code.toByte() }
        val file = write("libro.pdf", prefix + validPdf())
        assertEquals(BookValidationResult.Valid(BookFormat.PDF), BookFileValidator.validate(file))
    }

    @Test
    fun pdfTruncado_seRechaza() {
        val file = write("truncado.pdf", "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n".toByteArray())
        assertEquals(
            BookValidationResult.Corrupted(BookFormat.PDF, CorruptionReason.TRUNCATED_OR_CORRUPT),
            BookFileValidator.validate(file, "application/pdf")
        )
    }

    @Test
    fun pdfConFirmaFueraDeLosPrimeros1024Bytes_noSeConfundeConPdf() {
        val prefix = ByteArray(1100) { ' '.code.toByte() }
        val file = write("tarde.pdf", prefix + validPdf())
        assertEquals(
            BookValidationResult.UnsupportedFormat(UnsupportedPayload.UNKNOWN),
            BookFileValidator.validate(file, "application/pdf")
        )
    }

    @Test
    fun epubValido_seAcepta() {
        val file = write("libro.epub", validEpub())
        assertEquals(BookValidationResult.Valid(BookFormat.EPUB), BookFileValidator.validate(file))
    }

    @Test
    fun zipQueNoEsEpub_seRechazaComoFormatoNoCompatible() {
        val file = write("cualquier.zip", zipOf("leeme.txt" to "no es un epub"))
        assertEquals(
            BookValidationResult.UnsupportedFormat(UnsupportedPayload.ZIP),
            BookFileValidator.validate(file, "application/epub+zip")
        )
    }

    @Test
    fun epubSinContainerXml_seRechaza() {
        val file = write("sin-container.epub", epubBytes(includeContainer = false))
        assertEquals(
            BookValidationResult.UnsupportedFormat(UnsupportedPayload.ZIP),
            BookFileValidator.validate(file)
        )
    }

    @Test
    fun epubConMimetypeIncorrecto_seRechaza() {
        val file = write("mimetype-malo.epub", epubBytes(mimetype = "application/zip"))
        assertEquals(
            BookValidationResult.UnsupportedFormat(UnsupportedPayload.ZIP),
            BookFileValidator.validate(file)
        )
    }

    @Test
    fun epubTruncado_seRechazaComoCorrupto() {
        val file = write("roto.epub", byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00, 0x08, 0x00))
        assertEquals(
            BookValidationResult.Corrupted(null, CorruptionReason.TRUNCATED_OR_CORRUPT),
            BookFileValidator.validate(file, "application/epub+zip")
        )
    }

    @Test
    fun htmlDePaginaIntermedia_seRechazaAunqueElMimeSeaPdf() {
        val html = """
            <!DOCTYPE html>
            <html><head><script src="/uCommon.js"></script></head>
            <body><script>var linkCode = "abc";</script>
            <p>En un momento serás redirigido a la página de descarga...</p>
            <script>fetch('/admin-ajax.php')</script></body></html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val file = write("Descargar EPUB.pdf", html)
        assertEquals(
            BookValidationResult.InvalidServerResponse(ServerPayload.HTML),
            BookFileValidator.validate(file, "application/pdf")
        )
    }

    @Test
    fun htmlConBomComentarioYEspaciosIniciales_seDetecta() {
        val body = "\uFEFF  \n<!-- aviso -->\n<html><body>error</body></html>"
        val file = write("pagina.bin", body.toByteArray(StandardCharsets.UTF_8))
        assertEquals(
            BookValidationResult.InvalidServerResponse(ServerPayload.HTML),
            BookFileValidator.validate(file, "application/octet-stream")
        )
    }

    @Test
    fun fragmentoHtmlDeErrorSeRechazaAunqueElMimeSeaPdf() {
        val file = write("error-pdf.pdf", "<div class=\"error\">Acceso denegado</div>".toByteArray())
        assertEquals(
            BookValidationResult.InvalidServerResponse(ServerPayload.HTML),
            BookFileValidator.validate(file, "application/pdf")
        )
    }

    @Test
    fun jsonDeError_seRechazaComoRespuestaInvalida() {
        val json = "{\"error\":\"enlace no disponible\",\"code\":404}".toByteArray()
        val file = write("error.json", json)
        assertEquals(
            BookValidationResult.InvalidServerResponse(ServerPayload.JSON),
            BookFileValidator.validate(file, "application/json")
        )
        assertEquals(
            BookValidationResult.InvalidServerResponse(ServerPayload.JSON),
            BookFileValidator.validate(write("error-sin-mime.bin", json), "application/octet-stream")
        )
    }

    @Test
    fun archivoDeCeroBytes_seRechaza() {
        val file = write("vacio.pdf", ByteArray(0))
        assertEquals(
            BookValidationResult.Corrupted(null, CorruptionReason.EMPTY),
            BookFileValidator.validate(file, "application/pdf")
        )
    }

    @Test
    fun contenidoDesconocido_seRechazaComoFormatoNoCompatible() {
        val file = write("desconocido.bin", "esto no es un libro".toByteArray())
        assertEquals(
            BookValidationResult.UnsupportedFormat(UnsupportedPayload.UNKNOWN),
            BookFileValidator.validate(file, "application/octet-stream")
        )
    }

    @Test
    fun mobiValido_seAcepta() {
        assertEquals(
            BookValidationResult.Valid(BookFormat.MOBI),
            BookFileValidator.validate(write("libro.mobi", validMobi()))
        )
    }

    @Test
    fun mobiTruncado_seRechaza() {
        assertEquals(
            BookValidationResult.Corrupted(BookFormat.MOBI, CorruptionReason.TRUNCATED_OR_CORRUPT),
            BookFileValidator.validate(write("roto.mobi", validMobi().copyOf(85)))
        )
    }

    private fun write(name: String, bytes: ByteArray): File {
        val file = File(tempFolder.root, name)
        file.writeBytes(bytes)
        return file
    }

    private fun validPdf(): ByteArray =
        "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\nstartxref\n0\n%%EOF\n".toByteArray(StandardCharsets.US_ASCII)

    private fun validEpub(): ByteArray = epubBytes()

    private fun epubBytes(
        mimetype: String = "application/epub+zip",
        includeContainer: Boolean = true
    ): ByteArray {
        val entries = mutableListOf("mimetype" to mimetype)
        if (includeContainer) {
            entries.add(
                "META-INF/container.xml" to
                    "<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>"
            )
        }
        entries.add("OEBPS/content.opf" to "<package></package>")
        return zipOf(*entries.toTypedArray())
    }

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun validMobi(): ByteArray {
        val bytes = ByteArray(100)
        val type = "BOOKMOBI".toByteArray(StandardCharsets.US_ASCII)
        type.copyInto(bytes, destinationOffset = 60)
        // 1 registro en el offset 76.
        bytes[77] = 1
        // La lista de registros termina en 78 + 8 * 1 = 86; el primer registro empieza ahí.
        bytes[81] = 0x56
        return bytes
    }
}
