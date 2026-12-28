package com.bibliotecadenoe.app.data

import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object ZLibRepository {

    private val mirrors = listOf(
        "https://z-lib.sk",
        "https://z-library.sk",
        "https://z-library.im",
        "https://z-lib.fm"
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun search(query: String): List<Book> {
        val normalizedQuery = SearchNormalizer.normalizeQuery(query) ?: return emptyList()
        val q = URLEncoder.encode(normalizedQuery, "UTF-8")
        var lastError: Exception? = null
        var reachableMirror = false
        for (base in mirrors) {
            try {
                val html = fetchAsync("$base/s/$q")
                reachableMirror = true
                val books = parseResults(html, base)
                if (books.isNotEmpty()) return books
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                // try next mirror
            }
        }
        if (!reachableMirror) {
            throw lastError ?: RuntimeException("No hay espejos disponibles")
        }
        return emptyList()
    }

    private fun parseResults(html: String, base: String): List<Book> {
        val results = mutableListOf<Book>()
        val seen = mutableSetOf<String>()

        val cardRegex = Regex(
            """<div[^>]*class="[^"]*(?:book-item|resItemBox|z-bookcard)[^"]*"[^>]*>(.*?)</div>\s*</div>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        val blocks = cardRegex.findAll(html).map { it.groupValues[1] }.toList().ifEmpty {
            Regex("""<a[^>]+href="(/book/[^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .findAll(html).map { it.value }.toList()
        }

        for (block in blocks) {
            val href = Regex("""href="(/book/[^"]+)"""").find(block)?.groupValues?.get(1)
                ?: Regex("""href="(https?://[^"]*/book/[^"]+)"""").find(block)?.groupValues?.get(1)
                ?: continue

            val fullUrl = when {
                href.startsWith("http") -> href
                else -> base.trimEnd('/') + href
            }
            if (!seen.add(fullUrl)) continue

            val title = Regex("""<h3[^>]*itemprop="name"[^>]*>(.*?)</h3>""", RegexOption.DOT_MATCHES_ALL).find(block)?.groupValues?.get(1)?.let { clean(it) }
                ?: Regex("""title="([^"]+)"""").find(block)?.groupValues?.get(1)?.let { clean(it) }
                ?: Regex("""<a[^>]+href="[^"]*/book/[^"]+"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).find(block)?.groupValues?.get(1)?.let { clean(it) }
                ?: continue

            if (title.isBlank() || title.length < 2) continue

            val cover = Regex("""<img[^>]+src="([^"]+)"""").find(block)?.groupValues?.get(1).orEmpty()
            val author = Regex("""itemprop="author"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).find(block)?.groupValues?.get(1)?.let { clean(it) }
                ?: Regex("""<div[^>]*class="[^"]*authors?[^"]*"[^>]*>(.*?)</div>""", RegexOption.DOT_MATCHES_ALL).find(block)?.groupValues?.get(1)?.let { clean(it) }
                ?: ""

            results.add(
                Book(
                    id = href.trimEnd('/').substringAfterLast('/'),
                    title = title,
                    author = author,
                    coverUrl = normalizeUrl(base, cover),
                    description = "",
                    downloadLinks = emptyList(),
                    categories = listOfNotNull(author.takeIf { it.isNotBlank() }, "Z-Library"),
                    published = "Z-Library",
                    postUrl = fullUrl
                )
            )
            if (results.size >= 20) break
        }

        return results
    }

    fun fetchBookDetail(url: String): Book {
        val html = fetch(url)
        val title = Regex("""<h1[^>]*>(.*?)</h1>""", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
        val cover = Regex("""property="og:image"\s+content="([^"]+)"""").find(html)?.groupValues?.get(1).orEmpty()
        val desc = Regex("""property="og:description"\s+content="([^"]+)"""").find(html)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()

        val downloads = mutableListOf<DownloadLink>()
        val dlRegex = Regex("""<a[^>]+class="[^"]*(?:dlButton|btn-download|addDownloadedBook)[^"]*"[^>]+href="([^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (m in dlRegex.findAll(html)) {
            val href = m.groupValues[1]
            val full = normalizeUrl(urlBase(url), href)
            val label = clean(m.groupValues[2]).ifBlank { "Descargar" }
            if (full.isNotBlank() && downloads.none { it.url == full }) {
                downloads.add(DownloadLink(full, label))
            }
        }

        if (downloads.isEmpty()) {
            val dl2 = Regex("""href="(/dl/[^"]+)"""").findAll(html)
            for (m in dl2) {
                val full = normalizeUrl(urlBase(url), m.groupValues[1])
                if (downloads.none { it.url == full }) downloads.add(DownloadLink(full, "Descargar"))
            }
        }

        return Book(
            id = url.trimEnd('/').substringAfterLast('/'),
            title = title,
            author = "",
            coverUrl = normalizeUrl(urlBase(url), cover),
            description = desc,
            downloadLinks = downloads,
            categories = listOf("Z-Library"),
            published = "",
            postUrl = url
        )
    }

    private fun buildRequest(url: String): Request = Request.Builder()
        .url(url)
        .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
        .header("Accept-Language", "es-AR,es;q=0.9,en;q=0.8")
        .build()

    private fun fetch(url: String): String {
        client.newCall(buildRequest(url)).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private suspend fun fetchAsync(url: String): String {
        client.newCall(buildRequest(url)).awaitResponse().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun clean(s: String): String {
        return s.replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ").trim()
    }

    private fun normalizeUrl(base: String, url: String): String {
        if (url.isBlank()) return url
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        if (url.startsWith("//")) return "https:$url"
        return base.trimEnd('/') + "/" + url.trimStart('/')
    }

    private fun urlBase(url: String): String {
        val m = Regex("""^(https?://[^/]+)""").find(url)
        return m?.groupValues?.get(1) ?: "https://z-lib.sk"
    }
}