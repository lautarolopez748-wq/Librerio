package com.bibliotecadenoe.app.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Formatos de libro que Librerio ya reconoce al descargar.
 *
 * La extensión y el MIME se usan únicamente después de verificar el contenido real.
 */
enum class BookFormat(val extension: String, val mimeType: String, val displayName: String) {
    PDF("pdf", "application/pdf", "PDF"),
    EPUB("epub", "application/epub+zip", "EPUB"),
    MOBI("mobi", "application/x-mobipocket-ebook", "MOBI")
}

enum class ServerPayload(val displayName: String) {
    HTML("HTML"),
    JSON("JSON")
}

enum class UnsupportedPayload(val displayName: String) {
    ZIP("ZIP"),
    UNKNOWN("desconocido")
}

enum class CorruptionReason {
    EMPTY,
    TRUNCATED_OR_CORRUPT
}

sealed class BookValidationResult {
    data class Valid(val format: BookFormat) : BookValidationResult()
    data class InvalidServerResponse(val payload: ServerPayload) : BookValidationResult()
    data class UnsupportedFormat(val detected: UnsupportedPayload) : BookValidationResult()
    data class Corrupted(val expectedFormat: BookFormat?, val reason: CorruptionReason) : BookValidationResult()
}

/**
 * Valida archivos de libros por firma y estructura real, sin confiar en la extensión,
 * en el nombre sugerido por el proveedor ni en el Content-Type declarado.
 */
object BookFileValidator {

    private const val PDF_HEADER_WINDOW = 1024
    private const val PDF_TAIL_WINDOW = 4096
    private const val HEAD_BYTES = 4096
    private const val JSON_TAIL_BYTES = 256
    private const val EPUB_MIMETYPE = "application/epub+zip"
    private const val MAX_EPUB_MIMETYPE_BYTES = 64
    private const val MAX_JSON_BYTES = 64 * 1024

    private val pdfMagic = "%PDF-".toByteArray(StandardCharsets.US_ASCII)
    private val zipMagics = listOf(
        byteArrayOf(0x50, 0x4B, 0x03, 0x04),
        byteArrayOf(0x50, 0x4B, 0x05, 0x06),
        byteArrayOf(0x50, 0x4B, 0x07, 0x08)
    )

    fun validate(file: File, declaredContentType: String? = null): BookValidationResult {
        val length = if (file.isFile) file.length() else 0L
        if (length <= 0L) {
            return BookValidationResult.Corrupted(null, CorruptionReason.EMPTY)
        }

        val head = runCatching { readPrefix(file, HEAD_BYTES) }
            .getOrElse { return BookValidationResult.Corrupted(null, CorruptionReason.TRUNCATED_OR_CORRUPT) }
        val mime = normalizeMime(declaredContentType)

        val pdfIndex = indexOf(head, pdfMagic, 0, minOf(head.size, PDF_HEADER_WINDOW))
        if (pdfIndex >= 0) {
            if (hasPdfStructure(file, length)) {
                return BookValidationResult.Valid(BookFormat.PDF)
            }
            if (looksLikeHtml(head)) {
                return BookValidationResult.InvalidServerResponse(ServerPayload.HTML)
            }
            return BookValidationResult.Corrupted(BookFormat.PDF, CorruptionReason.TRUNCATED_OR_CORRUPT)
        }

        if (zipMagics.any { startsWith(head, it) }) {
            return validateZip(file)
        }

        if (looksLikeMobi(head)) {
            return validateMobi(file)
        }

        if (looksLikeHtml(head)) {
            return BookValidationResult.InvalidServerResponse(ServerPayload.HTML)
        }
        if (looksLikeJson(file, head, length)) {
            return BookValidationResult.InvalidServerResponse(ServerPayload.JSON)
        }

        // El MIME declarado solo se usa como pista para clasificar respuestas de error.
        // Nunca convierte por sí solo un archivo desconocido en un libro válido.
        if (mime == "text/html" || mime == "application/xhtml+xml") {
            return BookValidationResult.InvalidServerResponse(ServerPayload.HTML)
        }
        if (mime == "application/json" || mime.endsWith("+json")) {
            return BookValidationResult.InvalidServerResponse(ServerPayload.JSON)
        }

        return BookValidationResult.UnsupportedFormat(UnsupportedPayload.UNKNOWN)
    }

    private fun hasPdfStructure(file: File, length: Long): Boolean {
        if (length < 20L) return false
        val tail = runCatching { readTail(file, PDF_TAIL_WINDOW) }.getOrNull() ?: return false
        val tailText = String(tail, StandardCharsets.ISO_8859_1)
        return tailText.contains("startxref") && tailText.contains("%%EOF")
    }

    private fun validateZip(file: File): BookValidationResult {
        return try {
            ZipFile(file).use { zip ->
                val mimeEntry = zip.getEntry("mimetype")
                val containerEntry = zip.getEntry("META-INF/container.xml")
                if (mimeEntry == null || mimeEntry.isDirectory || containerEntry == null || containerEntry.isDirectory) {
                    return BookValidationResult.UnsupportedFormat(UnsupportedPayload.ZIP)
                }
                val mimeBytes = zip.getInputStream(mimeEntry).use { readAtMost(it, MAX_EPUB_MIMETYPE_BYTES) }
                val mime = String(mimeBytes, StandardCharsets.UTF_8).trim()
                if (mime != EPUB_MIMETYPE) {
                    return BookValidationResult.UnsupportedFormat(UnsupportedPayload.ZIP)
                }
                BookValidationResult.Valid(BookFormat.EPUB)
            }
        } catch (_: ZipException) {
            BookValidationResult.Corrupted(null, CorruptionReason.TRUNCATED_OR_CORRUPT)
        } catch (_: IOException) {
            BookValidationResult.Corrupted(null, CorruptionReason.TRUNCATED_OR_CORRUPT)
        } catch (_: RuntimeException) {
            BookValidationResult.Corrupted(null, CorruptionReason.TRUNCATED_OR_CORRUPT)
        }
    }

    private fun looksLikeMobi(head: ByteArray): Boolean {
        if (head.size < 68) return false
        return String(head, 60, 8, StandardCharsets.US_ASCII) == "BOOKMOBI"
    }

    private fun validateMobi(file: File): BookValidationResult {
        val length = file.length()
        if (length < 79L) {
            return BookValidationResult.Corrupted(BookFormat.MOBI, CorruptionReason.TRUNCATED_OR_CORRUPT)
        }
        return try {
            val header = readPrefix(file, 78)
            if (header.size < 78) {
                return BookValidationResult.Corrupted(BookFormat.MOBI, CorruptionReason.TRUNCATED_OR_CORRUPT)
            }
            val recordCount = ((header[76].toInt() and 0xFF) shl 8) or (header[77].toInt() and 0xFF)
            if (recordCount <= 0) {
                return BookValidationResult.Corrupted(BookFormat.MOBI, CorruptionReason.TRUNCATED_OR_CORRUPT)
            }
            val recordListEnd = 78L + 8L * recordCount
            if (length <= recordListEnd) {
                return BookValidationResult.Corrupted(BookFormat.MOBI, CorruptionReason.TRUNCATED_OR_CORRUPT)
            }
            val firstRecordInfo = ByteArray(8)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(78L)
                raf.readFully(firstRecordInfo)
            }
            val firstRecordOffset = readUInt32Be(firstRecordInfo, 0)
            if (firstRecordOffset < recordListEnd || firstRecordOffset >= length) {
                BookValidationResult.Corrupted(BookFormat.MOBI, CorruptionReason.TRUNCATED_OR_CORRUPT)
            } else {
                BookValidationResult.Valid(BookFormat.MOBI)
            }
        } catch (_: IOException) {
            BookValidationResult.Corrupted(BookFormat.MOBI, CorruptionReason.TRUNCATED_OR_CORRUPT)
        }
    }

    private fun looksLikeHtml(bytes: ByteArray): Boolean {
        var text = decodeTextPrefix(bytes).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (text.isEmpty()) return false

        while (text.startsWith("<!--")) {
            val end = text.indexOf("-->")
            if (end < 0) break
            text = text.substring(end + 3).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        }
        val lower = text.lowercase(Locale.ROOT)
        if (lower.startsWith("<!--")) {
            return lower.contains("<!doctype html") || lower.contains("<html")
        }
        if (lower.startsWith("<?xml")) {
            return lower.contains("<!doctype html") || lower.contains("<html")
        }
        return htmlStartMarkers.any { lower.startsWith(it) }
    }

    private fun looksLikeJson(file: File, head: ByteArray, length: Long): Boolean {
        val bytes = if (length <= MAX_JSON_BYTES) {
            runCatching { file.readBytes() }.getOrElse { head }
        } else {
            head
        }
        val text = decodeTextPrefix(bytes).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (text.isEmpty()) return false
        val first = text.first()
        if (first != '{' && first != '[') return false

        val tailText = if (length <= MAX_JSON_BYTES) {
            text
        } else {
            val tail = runCatching { readTail(file, JSON_TAIL_BYTES) }.getOrNull() ?: return false
            decodeTextPrefix(tail)
        }.trimEnd(' ', '\t', '\r', '\n')
        return when (first) {
            '{' -> tailText.endsWith("}")
            '[' -> tailText.endsWith("]")
            else -> false
        }
    }

    private fun normalizeMime(value: String?): String =
        value.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)

    private fun decodeTextPrefix(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun readPrefix(file: File, maxBytes: Int): ByteArray {
        file.inputStream().use { input ->
            return readAtMost(input, maxBytes)
        }
    }

    private fun readTail(file: File, maxBytes: Int): ByteArray {
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            val toRead = minOf(length, maxBytes.toLong()).toInt()
            if (toRead <= 0) return ByteArray(0)
            val buffer = ByteArray(toRead)
            raf.seek(length - toRead)
            raf.readFully(buffer)
            return buffer
        }
    }

    private fun readAtMost(input: InputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(maxBytes, 256))
        val buffer = ByteArray(minOf(maxBytes, 256).coerceAtLeast(1))
        var remaining = maxBytes
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read <= 0) break
            output.write(buffer, 0, read)
            remaining -= read
        }
        return output.toByteArray()
    }

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i]) return false
        }
        return true
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int, toExclusive: Int): Int {
        val limit = minOf(toExclusive, haystack.size) - needle.size
        if (from > limit) return -1
        for (i in from..limit) {
            var matched = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return i
        }
        return -1
    }

    private fun readUInt32Be(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private val htmlStartMarkers = listOf(
        "<!doctype html",
        "<html",
        "<head",
        "<body",
        "<script",
        "<meta",
        "<title",
        "<link",
        "<style",
        "<div",
        "<p",
        "<h1", "<h2", "<h3", "<h4", "<h5", "<h6",
        "<table",
        "<form",
        "<center",
        "<pre",
        "<main",
        "<section",
        "<article",
        "<iframe",
        "<base",
        "<font"
    )
}
