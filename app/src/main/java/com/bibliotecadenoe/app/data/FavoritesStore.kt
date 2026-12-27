package com.bibliotecadenoe.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object FavoritesStore {
    private const val PREFS = "librerio_prefs"
    private const val KEY = "favorites"

    fun all(context: Context): MutableList<Book> {
        val raw = prefs(context).getString(KEY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val out = mutableListOf<Book>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(fromJson(o))
        }
        return out
    }

    fun isFavorite(context: Context, book: Book): Boolean {
        return all(context).any { it.postUrl == book.postUrl && it.title == book.title }
    }

    fun toggle(context: Context, book: Book): Boolean {
        val list = all(context)
        val idx = list.indexOfFirst { it.postUrl == book.postUrl && it.title == book.title }
        val nowFav = if (idx >= 0) {
            list.removeAt(idx)
            false
        } else {
            list.add(0, book)
            true
        }
        save(context, list)
        return nowFav
    }

    private fun save(context: Context, list: List<Book>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    private fun toJson(book: Book): JSONObject {
        return JSONObject().apply {
            put("id", book.id)
            put("title", book.title)
            put("author", book.author)
            put("coverUrl", book.coverUrl)
            put("description", book.description)
            put("published", book.published)
            put("postUrl", book.postUrl)
            put("categories", JSONArray(book.categories))
            put("downloadLinks", JSONArray().apply {
                book.downloadLinks.forEach { dl ->
                    put(JSONObject().apply {
                        put("url", dl.url)
                        put("label", dl.label)
                    })
                }
            })
        }
    }

    private fun fromJson(o: JSONObject): Book {
        val cats = mutableListOf<String>()
        val arr = o.optJSONArray("categories") ?: JSONArray()
        for (i in 0 until arr.length()) cats.add(arr.optString(i))
        val dls = mutableListOf<DownloadLink>()
        val dlArr = o.optJSONArray("downloadLinks") ?: JSONArray()
        for (i in 0 until dlArr.length()) {
            val d = dlArr.optJSONObject(i) ?: continue
            dls.add(DownloadLink(d.optString("url"), d.optString("label")))
        }
        return Book(
            id = o.optString("id"),
            title = o.optString("title"),
            author = o.optString("author"),
            coverUrl = o.optString("coverUrl"),
            description = o.optString("description"),
            downloadLinks = dls,
            categories = cats,
            published = o.optString("published"),
            postUrl = o.optString("postUrl")
        )
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}