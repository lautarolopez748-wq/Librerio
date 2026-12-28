package com.bibliotecadenoe.app.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object BookRepository {

    private const val BASE = "https://bibliotecadenoe.blogspot.com"
    private const val FEED = "$BASE/feeds/posts/default"

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    data class FeedResult(
        val books: List<Book>,
        val totalResults: Int,
        val startIndex: Int
    )

    suspend fun fetchBooks(
        query: String? = null,
        label: String? = null,
        startIndex: Int = 1,
        maxResults: Int = 20
    ): FeedResult {
        val normalizedQuery = SearchNormalizer.normalizeQuery(query)
        val normalizedLabel = SearchNormalizer.normalizeQuery(label)
        val safeStart = startIndex.coerceAtLeast(1)
        val safeMax = maxResults.coerceIn(1, 100)

        val url = buildString {
            if (normalizedLabel != null) {
                append(FEED).append("/-/").append(encode(normalizedLabel))
            } else {
                append(FEED)
            }
            append("?alt=json")
            append("&max-results=").append(safeMax)
            append("&start-index=").append(safeStart)
            if (normalizedQuery != null) {
                append("&q=").append(encode(normalizedQuery))
            }
        }

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "BibliotecaDeNoe-Android/1.0")
            .build()

        client.newCall(request).awaitResponse().use { response ->
            if (!response.isSuccessful) {
                throw RuntimeException("Error del servidor (${response.code})")
            }
            val body = response.body?.string().orEmpty()
            return parseFeed(body)
        }
    }

    fun fetchBookByUrl(postUrl: String): Book? {
        // Fetch single post by searching its path via the feed is not direct;
        // instead we fetch and match. As fallback, fetch the post's feed entry by id is complex.
        // Simpler: request the post URL and scrape minimal info is not needed because
        // we always come from a list that already has the data. Kept for completeness.
        val request = Request.Builder()
            .url(postUrl)
            .header("User-Agent", "BibliotecaDeNoe-Android/1.0")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val html = response.body?.string().orEmpty()
            return parseBookFromHtml(postUrl, html)
        }
    }

    private fun parseFeed(json: String): FeedResult {
        val root = JSONObject(json)
        val feed = root.optJSONObject("feed") ?: return FeedResult(emptyList(), 0, 1)

        val total = feed.optJSONObject("openSearch\$totalResults")?.optString("\$t")?.toIntOrNull() ?: 0
        val start = feed.optJSONObject("openSearch\$startIndex")?.optString("\$t")?.toIntOrNull() ?: 1

        val entries = feed.optJSONArray("entry") ?: return FeedResult(emptyList(), total, start)
        val books = mutableListOf<Book>()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            books.add(parseEntry(entry))
        }
        return FeedResult(books, total, start)
    }

    private fun parseEntry(entry: JSONObject): Book {
        val id = entry.optJSONObject("id")?.optString("\$t").orEmpty()
            .substringAfterLast("post-")
        val title = entry.optJSONObject("title")?.optString("\$t").orEmpty().trim()
        val published = entry.optJSONObject("published")?.optString("\$t").orEmpty()
        val contentHtml = entry.optJSONObject("content")?.optString("\$t").orEmpty()

        val categories = mutableListOf<String>()
        val cats = entry.optJSONArray("category")
        if (cats != null) {
            for (i in 0 until cats.length()) {
                val term = cats.optJSONObject(i)?.optString("term").orEmpty().trim()
                if (term.isNotEmpty()) categories.add(term)
            }
        }

        var postUrl = ""
        val links = entry.optJSONArray("link")
        if (links != null) {
            for (i in 0 until links.length()) {
                val l = links.optJSONObject(i) ?: continue
                if (l.optString("rel") == "alternate") {
                    postUrl = l.optString("href")
                    break
                }
            }
        }

        val thumbRaw = entry.optJSONObject("media\$thumbnail")?.optString("url").orEmpty()
        val coverUrl = upgradeThumbnail(thumbRaw)

        val author = entry.optJSONArray("author")
            ?.optJSONObject(0)
            ?.optJSONObject("name")
            ?.optString("\$t").orEmpty()

        val downloadLinks = extractDownloadLinks(contentHtml)
        val description = htmlToText(contentHtml)

        return Book(
            id = id,
            title = title,
            author = author,
            coverUrl = coverUrl,
            description = description,
            downloadLinks = downloadLinks,
            categories = categories,
            published = formatDate(published),
            postUrl = postUrl
        )
    }

    private fun extractDownloadLinks(html: String): List<DownloadLink> {
        val results = mutableListOf<DownloadLink>()
        val seen = mutableSetOf<String>()

        // 1) Anchors that wrap an image whose src/alt contains "descarg"
        val anchorRegex = Regex(
            """<a[^>]+href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        for (m in anchorRegex.findAll(html)) {
            val href = m.groupValues[1].trim()
            val inner = m.groupValues[2]
            val isDownloadImage = inner.contains("descarg", ignoreCase = true)
            val isDownloadHost = isDownloadHost(href)
            if ((isDownloadImage || isDownloadHost) && isHttp(href) && seen.add(normalize(href))) {
                results.add(DownloadLink(href, labelFor(href)))
            }
        }

        // 2) Any remaining known-host links not already captured
        val hrefRegex = Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        for (m in hrefRegex.findAll(html)) {
            val href = m.groupValues[1].trim()
            if (isDownloadHost(href) && isHttp(href) && seen.add(normalize(href))) {
                results.add(DownloadLink(href, labelFor(href)))
            }
        }

        return results
    }

    private fun isHttp(url: String): Boolean =
        url.startsWith("http://", true) || url.startsWith("https://", true)

    private fun isDownloadHost(url: String): Boolean {
        val u = url.lowercase()
        val hosts = listOf(
            "drive.google.com",
            "docs.google.com",
            "mediafire.com",
            "mega.nz",
            "mega.co.nz",
            "dropbox.com",
            "1drv.ms",
            "onedrive.live.com",
            "box.com",
            "disk.yandex",
            "yadi.sk",
            "zippyshare",
            "upload",
            "workupload",
            "terabox",
            "4shared",
            "uppit",
            "userscloud"
        )
        return hosts.any { u.contains(it) }
    }

    private fun labelFor(url: String): String {
        val u = url.lowercase()
        return when {
            u.contains("drive.google.com/drive/folders") -> "Google Drive (carpeta)"
            u.contains("drive.google.com") || u.contains("docs.google.com") -> "Google Drive"
            u.contains("mediafire.com") -> "MediaFire"
            u.contains("mega.nz") || u.contains("mega.co.nz") -> "MEGA"
            u.contains("dropbox.com") -> "Dropbox"
            u.contains("1drv.ms") || u.contains("onedrive") -> "OneDrive"
            u.contains("terabox") -> "TeraBox"
            else -> "Descargar"
        }
    }

    private fun normalize(url: String): String = url.trim().trimEnd('/')

    private fun upgradeThumbnail(url: String): String {
        if (url.isBlank()) return url
        // Blogger thumbnails look like /s72-c/ or /s72-w...-h...-c/
        // Replace with a larger size for better quality.
        return url.replace(Regex("/s\\d+(-[^/]*)?/"), "/w600/")
    }

    private fun htmlToText(html: String): String {
        var t = html
        // drop script/style
        t = t.replace(Regex("<(script|style)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        // line breaks for block tags
        t = t.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        t = t.replace(Regex("</(p|div|h[1-6]|li)>", RegexOption.IGNORE_CASE), "\n")
        t = t.replace(Regex("<[^>]+>"), " ")
        // decode common entities
        t = t.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&aacute;", "á").replace("&eacute;", "é")
            .replace("&iacute;", "í").replace("&oacute;", "ó")
            .replace("&uacute;", "ú").replace("&ntilde;", "ñ")
            .replace("&Aacute;", "Á").replace("&Eacute;", "É")
            .replace("&Iacute;", "Í").replace("&Oacute;", "Ó")
            .replace("&Uacute;", "Ú").replace("&Ntilde;", "Ñ")
            .replace("&ldquo;", "\"").replace("&rdquo;", "\"")
            .replace("&lsquo;", "'").replace("&rsquo;", "'")
            .replace("&hellip;", "...")
        // collapse whitespace
        t = t.replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
        t = t.replace(Regex(" *\\n *"), "\n")
        t = t.replace(Regex("\\n{3,}"), "\n\n")
        return t.trim()
    }

    private fun formatDate(iso: String): String {
        // Input like 2025-05-20T16:24:00.002-03:00
        return try {
            val date = iso.take(10) // yyyy-MM-dd
            val parts = date.split("-")
            if (parts.size == 3) "${parts[2]}/${parts[1]}/${parts[0]}" else iso
        } catch (_: Exception) {
            iso
        }
    }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

    // Fallback: parse a post page directly (used rarely)
    private fun parseBookFromHtml(url: String, html: String): Book {
        val title = Regex("<h1[^>]*>(.*?)</h1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)?.let { htmlToText(it) }.orEmpty()
        val cover = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1).orEmpty()
        val desc = Regex("""<meta[^>]+property=["']og:description["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1).orEmpty()
        val links = extractDownloadLinks(html)
        return Book(
            id = url.substringAfterLast("/").substringBefore(".html"),
            title = title,
            author = "",
            coverUrl = cover,
            description = desc,
            downloadLinks = links,
            categories = emptyList(),
            published = "",
            postUrl = url
        )
    }
}
