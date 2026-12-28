package com.bibliotecadenoe.app.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object GutenbergRepository {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun search(query: String): List<Book> {
        val normalizedQuery = SearchNormalizer.normalizeQuery(query) ?: return emptyList()
        val q = URLEncoder.encode(normalizedQuery, "UTF-8")
        val url = "https://gutendex.com/books?search=$q&languages=es,en"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Librerio/1.0")
            .build()

        client.newCall(req).awaitResponse().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Error del servidor (${resp.code})")
            val body = resp.body?.string().orEmpty()
            val json = JSONObject(body)
            val results = json.optJSONArray("results") ?: return emptyList()
            val out = mutableListOf<Book>()
            for (i in 0 until minOf(results.length(), 15)) {
                val b = results.optJSONObject(i) ?: continue
                val id = b.optInt("id")
                val title = b.optString("title").trim()
                if (title.isBlank()) continue

                val authorsArr = b.optJSONArray("authors")
                val author = if (authorsArr != null && authorsArr.length() > 0) {
                    authorsArr.optJSONObject(0)?.optString("name").orEmpty()
                } else ""

                val formats = b.optJSONObject("formats")
                val cover = formats?.optString("image/jpeg").orEmpty()
                val downloads = mutableListOf<DownloadLink>()

                fun addFmt(key: String, label: String) {
                    val u = formats?.optString(key).orEmpty()
                    if (u.isNotBlank()) downloads.add(DownloadLink(u, label))
                }
                addFmt("application/epub+zip", "Descargar EPUB")
                addFmt("application/pdf", "Descargar PDF")
                addFmt("application/octet-stream", "Descargar Kindle")
                // Gutenberg fallback URLs by id
                if (downloads.none { it.label.contains("EPUB") }) {
                    downloads.add(DownloadLink("https://www.gutenberg.org/ebooks/$id.epub3.images", "Descargar EPUB"))
                }

                val subjects = mutableListOf<String>()
                val shelves = b.optJSONArray("bookshelves")
                if (shelves != null) {
                    for (j in 0 until minOf(shelves.length(), 3)) {
                        val s = shelves.optString(j).replace("Browsing: ", "").trim()
                        if (s.isNotBlank()) subjects.add(s)
                    }
                }
                if (author.isNotBlank()) subjects.add(0, author)
                subjects.add("Project Gutenberg")

                out.add(
                    Book(
                        id = "gutenberg-$id",
                        title = title,
                        author = author,
                        coverUrl = cover,
                        description = b.optJSONArray("summaries")?.optString(0).orEmpty(),
                        downloadLinks = downloads,
                        categories = subjects,
                        published = "Project Gutenberg",
                        postUrl = "https://www.gutenberg.org/ebooks/$id"
                    )
                )
            }
            return out
        }
    }
}