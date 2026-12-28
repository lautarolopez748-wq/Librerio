package com.bibliotecadenoe.app.data

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object LectulandiaRepository {

    private const val BASE = "https://ww3.lectulandia.com"

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun search(query: String, page: Int = 1): List<Book> {
        val normalizedQuery = SearchNormalizer.normalizeQuery(query) ?: return emptyList()
        val q = URLEncoder.encode(normalizedQuery, "UTF-8")
        val safePage = page.coerceAtLeast(1)
        val url = if (safePage <= 1) "$BASE/?s=$q" else "$BASE/page/$safePage/?s=$q"
        val html = fetchAsync(url)
        return parseList(html)
    }

    fun fetchBookDetail(url: String): Book {
        val html = fetch(url)
        val title = meta(html, "og:title").ifBlank { extractTitle(html) }
            .replace(" - Epub y PDF", "", ignoreCase = true)
            .replace(" - EPUB y PDF", "", ignoreCase = true)
            .trim()
        val cover = meta(html, "og:image")
        val desc = meta(html, "og:description")
        val downloads = extractDownloads(html)
        return Book(
            id = url.trimEnd('/').substringAfterLast('/'),
            title = title,
            author = "",
            coverUrl = cover,
            description = desc,
            downloadLinks = downloads,
            categories = listOf("Lectulandia"),
            published = "",
            postUrl = url
        )
    }

    private fun parseList(html: String): List<Book> {
        val results = mutableListOf<Book>()
        val articleRegex = Regex("""<article[^>]*class="card"[^>]*>(.*?)</article>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (m in articleRegex.findAll(html)) {
            val block = m.groupValues[1]
            val href = Regex("""href="(/book/[^"]+/)"""").find(block)?.groupValues?.get(1).orEmpty()
            if (href.isBlank()) continue
            val fullUrl = BASE + href

            val title = Regex("""<a[^>]*class="title"[^>]*title="([^"]*)"[^>]*>""").find(block)?.groupValues?.get(1)?.trim()
                ?.ifBlank {
                    Regex("""<a[^>]*class="title"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).find(block)?.groupValues?.get(1)?.let { clean(it) }
                }.orEmpty()
            if (title.isBlank()) continue

            val cover = Regex("""<img[^>]*class="cover"[^>]*src="([^"]+)"""").find(block)?.groupValues?.get(1).orEmpty()
            val author = Regex("""<a[^>]*href="/autor/[^"]*"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
                .find(block)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
            val desc = Regex("""<div class="description">\s*<p>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
                .find(block)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()

            val categories = mutableListOf<String>()
            if (author.isNotBlank()) categories.add(author)
            Regex("""<a[^>]*href="/serie/[^"]*"[^>]*title="([^"]*)"[^>]*>""").find(block)?.groupValues?.get(1)?.let {
                if (it.isNotBlank()) categories.add(it)
            }

            results.add(
                Book(
                    id = href.trim('/').substringAfterLast('/'),
                    title = title,
                    author = author,
                    coverUrl = cover,
                    description = desc,
                    downloadLinks = emptyList(), // resolved on detail open
                    categories = categories,
                    published = "Lectulandia",
                    postUrl = fullUrl
                )
            )
        }
        return results
    }

    private fun extractDownloads(html: String): List<DownloadLink> {
        val results = mutableListOf<DownloadLink>()
        val regex = Regex("""<a[^>]+href="(/download\.php[^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (m in regex.findAll(html)) {
            val href = m.groupValues[1]
            val inner = m.groupValues[2]
            val full = if (href.startsWith("http")) href else BASE + href
            val value = Regex("""value="([^"]+)"""", RegexOption.IGNORE_CASE).find(inner)?.groupValues?.get(1).orEmpty()
            val label = when {
                value.contains("pdf", true) || href.contains("t=2") -> "Descargar PDF"
                value.contains("epub", true) || href.contains("t=1") -> "Descargar EPUB"
                else -> "Descargar"
            }
            if (results.none { it.url == full }) results.add(DownloadLink(full, label))
        }
        return results
    }

    private fun meta(html: String, property: String): String {
        val r1 = Regex("""property="$property"\s+content="([^"]*)"""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
        if (!r1.isNullOrBlank()) return clean(r1)
        val r2 = Regex("""content="([^"]*)"\s+property="$property"""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
        return clean(r2.orEmpty())
    }

    private fun extractTitle(html: String): String {
        return Regex("""<h1[^>]*class="[^"]*book-title[^"]*"[^>]*>(.*?)</h1>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
    }

    private fun clean(s: String): String {
        return s.replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&#8211;", "-")
            .replace("&#8230;", "...")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun buildRequest(url: String): Request = Request.Builder()
        .url(url)
        .header("User-Agent", "Mozilla/5.0 (Android) Librerio/1.0")
        .header("Accept-Language", "es-AR,es;q=0.9")
        .build()

    private fun fetch(url: String): String {
        client.newCall(buildRequest(url)).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Error del servidor (${resp.code})")
            return resp.body?.string().orEmpty()
        }
    }

    private suspend fun fetchAsync(url: String): String {
        client.newCall(buildRequest(url)).awaitResponse().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Error del servidor (${resp.code})")
            return resp.body?.string().orEmpty()
        }
    }
}
