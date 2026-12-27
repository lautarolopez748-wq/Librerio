package com.bibliotecadenoe.app.data

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class DriveFile(
    val id: String,
    val name: String,
    val downloadUrl: String
)

object DriveUtils {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val fileIdPatterns = listOf(
        Regex("""/file/d/([a-zA-Z0-9_-]+)"""),
        Regex("""[?&]id=([a-zA-Z0-9_-]+)"""),
        Regex("""/d/([a-zA-Z0-9_-]+)""")
    )

    private val folderPattern = Regex("""/folders/([a-zA-Z0-9_-]+)""")

    fun isDriveUrl(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("drive.google.com") || u.contains("docs.google.com") || u.contains("drive.usercontent.google.com")
    }

    fun isFolderUrl(url: String): Boolean = folderPattern.containsMatchIn(url)

    fun extractFolderId(url: String): String? = folderPattern.find(url)?.groupValues?.getOrNull(1)

    fun extractFileId(url: String): String? {
        for (p in fileIdPatterns) {
            val m = p.find(url)
            val id = m?.groupValues?.getOrNull(1)
            if (!id.isNullOrBlank() && !url.contains("/folders/")) return id
        }
        return null
    }

    fun directDownloadUrl(fileId: String): String =
        "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t"

    fun resolve(url: String): List<DriveFile> {
        if (!isDriveUrl(url)) return emptyList()

        val folderId = extractFolderId(url)
        if (folderId != null) {
            return listFolder(folderId)
        }

        val fileId = extractFileId(url)
        if (fileId != null) {
            return listOf(DriveFile(id = fileId, name = "Libro (PDF)", downloadUrl = directDownloadUrl(fileId)))
        }

        return emptyList()
    }

    fun listFolder(folderId: String): List<DriveFile> {
        val url = "https://drive.google.com/embeddedfolderview?id=$folderId#list"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw RuntimeException("No se pudo abrir la carpeta de Drive (${response.code})")
            }
            val html = response.body?.string().orEmpty()
            return parseFolderHtml(html)
        }
    }

    private fun parseFolderHtml(html: String): List<DriveFile> {
        val results = mutableListOf<DriveFile>()
        val seen = mutableSetOf<String>()

        // Entries look like:
        // <div class="flip-entry" id="entry-FILEID" ...>
        //   <a href="https://drive.google.com/file/d/FILEID/view?usp=drive_web" ...>
        //     <div class="flip-entry-title">NAME</div>
        val entryRegex = Regex(
            """<div class="flip-entry"[^>]*id="entry-([^"]+)"[^>]*>.*?<a href="([^"]+)"[^>]*>.*?<div class="flip-entry-title">(.*?)</div>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        for (m in entryRegex.findAll(html)) {
            val id = m.groupValues[1].trim()
            val name = cleanText(m.groupValues[3])
            if (id.isBlank() || !seen.add(id)) continue
            results.add(DriveFile(id = id, name = name.ifBlank { "Archivo $id" }, downloadUrl = directDownloadUrl(id)))
        }

        // Fallback: look for /file/d/ID patterns
        if (results.isEmpty()) {
            val fallback = Regex("""/file/d/([a-zA-Z0-9_-]+)""")
            for (m in fallback.findAll(html)) {
                val id = m.groupValues[1]
                if (seen.add(id)) {
                    results.add(DriveFile(id = id, name = "Libro (PDF)", downloadUrl = directDownloadUrl(id)))
                }
            }
        }

        return results
    }

    private fun cleanText(s: String): String {
        return s.replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
