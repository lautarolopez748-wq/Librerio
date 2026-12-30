package com.bibliotecadenoe.app.data

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Genera nombres de archivo a partir de la URL, el título y el texto visible del botón.
 *
 * El label del botón nunca se guarda como si fuera un nombre de archivo completo y la extensión
 * final se agrega recién cuando [BookFileValidator] confirma el formato real.
 */
object FileNameResolver {

    private const val DEFAULT_BASE_NAME = "libro"
    private const val MAX_NAME_LENGTH = 120

    private val invalidChars = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F\\u007F]")
    private val whitespace = Regex("\\s+")

    private val knownBookExtensions = setOf("pdf", "epub", "mobi")
    private val intermediateExtensions = setOf(
        "php", "php3", "php4", "php5", "phtml",
        "html", "htm", "xhtml", "shtml",
        "asp", "aspx", "jsp", "jspx", "cgi", "pl",
        "json", "xml", "js", "do", "action"
    )
    private val genericStems = setOf(
        "download", "index", "file", "archivo", "get", "view", "redirect", "link", "dl"
    )
    private val genericLabelPrefixes = listOf(
        "descargar", "descarga", "download", "google drive", "mediafire", "mega",
        "dropbox", "onedrive", "terabox", "z-library", "zlib", "lectulandia",
        "epub", "pdf", "mobi", "libro"
    )

    /**
     * Nombre visible antes de descargar. Puede conservar una extensión original reconocida
     * (por ejemplo `libro.pdf`), pero nunca agrega una extensión supuesta.
     */
    fun suggestDisplayName(url: String, label: String, bookTitle: String): String {
        usableUrlFileName(url)?.let { return it }
        usableLabelFileName(label)?.let { return it }

        val title = sanitizeCandidate(bookTitle)
        if (title.isNotBlank()) return title

        val labelText = sanitizeCandidate(label)
        if (labelText.isNotBlank() && !isGenericLabel(labelText)) return labelText

        return DEFAULT_BASE_NAME
    }

    /**
     * Sanea un nombre sin inventar extensiones. Si queda vacío usa `libro`.
     */
    fun sanitizeFileName(name: String): String = sanitizeCandidate(name).ifBlank { DEFAULT_BASE_NAME }

    /**
     * Nombre final para publicar en Descargas: reemplaza una extensión de libro o de página
     * intermedia por la extensión del formato realmente verificado.
     */
    fun finalName(displayName: String, format: BookFormat): String {
        var base = sanitizeCandidate(displayName)
        val extension = extensionOf(base)
        if (extension != null && (extension in knownBookExtensions || extension in intermediateExtensions)) {
            base = base.substringBeforeLast('.', "").trim(' ', '.')
            if (extension in intermediateExtensions && base.lowercase(Locale.ROOT) in genericStems) {
                base = ""
            }
        }
        if (base.isBlank() || base.equals("Libro (PDF)", ignoreCase = true)) {
            base = DEFAULT_BASE_NAME
        }
        return "$base.${format.extension}"
    }

    /**
     * Devuelve [desiredName] si está libre; si no, agrega `-1`, `-2`, ... antes de la extensión.
     * La comparación ignora mayúsculas/minúsculas.
     */
    fun uniqueName(desiredName: String, existingNames: Set<String>): String {
        val desired = sanitizeCandidate(desiredName).ifBlank { DEFAULT_BASE_NAME }
        val taken = existingNames.mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }
        if (desired.lowercase(Locale.ROOT) !in taken) return desired

        val dot = desired.lastIndexOf('.')
        val base = if (dot > 0) desired.substring(0, dot) else desired
        val extension = if (dot > 0) desired.substring(dot) else ""

        var index = 1
        while (true) {
            val candidate = "$base-$index$extension"
            if (candidate.lowercase(Locale.ROOT) !in taken) return candidate
            index++
        }
    }

    private fun usableUrlFileName(url: String): String? {
        val segment = lastPathSegment(url).trim()
        if (segment.isBlank()) return null
        val extension = extensionOf(segment) ?: return null
        if (extension !in knownBookExtensions) return null
        val base = segment.substringBeforeLast('.', "").trim(' ', '.')
        if (base.isBlank()) return null
        return sanitizeCandidate(segment).ifBlank { null }
    }

    private fun usableLabelFileName(label: String): String? {
        val cleaned = sanitizeCandidate(label)
        if (cleaned.isBlank()) return null
        val extension = extensionOf(cleaned) ?: return null
        if (extension !in knownBookExtensions) return null
        val base = cleaned.substringBeforeLast('.', "").trim(' ', '.')
        if (base.isBlank() || isGenericLabel(base)) return null
        return cleaned
    }

    private fun lastPathSegment(url: String): String {
        val withoutQuery = url.substringBefore('#').substringBefore('?')
        val path = runCatching { URI(withoutQuery).rawPath }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: withoutQuery
        val rawSegment = path.trimEnd('/').substringAfterLast('/')
        return decodePathSegment(rawSegment)
    }

    private fun decodePathSegment(segment: String): String {
        return runCatching {
            URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(segment)
    }

    private fun sanitizeCandidate(raw: String): String {
        var name = raw.trim()
        if (name.isEmpty()) return ""
        name = invalidChars.replace(name, "_")
        name = whitespace.replace(name, " ")
        name = name.trim(' ', '.')
        if (name.isEmpty() || name == "." || name == "..") return ""

        if (name.length > MAX_NAME_LENGTH) {
            val extension = extensionOf(name)
            if (extension != null && extension in knownBookExtensions) {
                val suffix = ".$extension"
                val base = name.substringBeforeLast('.', "").take((MAX_NAME_LENGTH - suffix.length).coerceAtLeast(1)).trimEnd(' ', '.')
                name = base.ifBlank { DEFAULT_BASE_NAME } + suffix
            } else {
                name = name.take(MAX_NAME_LENGTH).trimEnd(' ', '.')
            }
        }
        return name
    }

    private fun extensionOf(name: String): String? {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return null
        return name.substring(dot + 1).lowercase(Locale.ROOT)
    }

    private fun isGenericLabel(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        return genericLabelPrefixes.any { prefix ->
            lower == prefix || lower.startsWith("$prefix ") || lower.startsWith("$prefix(") || lower.startsWith("$prefix:")
        }
    }
}
