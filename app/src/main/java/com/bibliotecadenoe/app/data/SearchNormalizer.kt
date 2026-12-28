package com.bibliotecadenoe.app.data

import java.text.Normalizer
import java.util.Locale

/**
 * Normalizes search queries and books so that equivalent requests/results are treated as such.
 * Display text keeps its accents and capitalization; only formatting noise is removed.
 */
object SearchNormalizer {

    private val combiningMarks = Regex("\\p{M}+")

    fun normalizeQuery(raw: String?): String? =
        raw?.let(::normalizeWhitespace)?.takeIf { it.isNotEmpty() }

    fun normalizeWhitespace(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val out = StringBuilder(nfc.length)
        var pendingSpace = false
        for (ch in nfc) {
            when {
                ch == '\uFEFF' -> Unit
                Character.isWhitespace(ch) || Character.isSpaceChar(ch) -> {
                    if (out.isNotEmpty()) pendingSpace = true
                }
                Character.isISOControl(ch) -> Unit
                else -> {
                    if (pendingSpace) {
                        out.append(' ')
                        pendingSpace = false
                    }
                    out.append(ch)
                }
            }
        }
        return out.toString()
    }

    /**
     * Cleans description whitespace while preserving line breaks and paragraph separation.
     */
    fun normalizeDescription(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val normalizedNewlines = raw!!.replace("\r\n", "\n").replace('\r', '\n')
        val lines = Normalizer.normalize(normalizedNewlines, Normalizer.Form.NFC)
            .split('\n')
            .map(::normalizeWhitespace)

        val out = ArrayList<String>(lines.size)
        var previousLineWasBlank = false
        for (line in lines) {
            if (line.isEmpty()) {
                if (out.isNotEmpty() && !previousLineWasBlank) out.add("")
                previousLineWasBlank = true
            } else {
                out.add(line)
                previousLineWasBlank = false
            }
        }
        while (out.isNotEmpty() && out.last().isEmpty()) {
            out.removeAt(out.lastIndex)
        }
        return out.joinToString("\n")
    }

    fun normalizeBook(book: Book): Book {
        val links = book.downloadLinks.asSequence()
            .map { DownloadLink(url = it.url.trim(), label = normalizeWhitespace(it.label)) }
            .filter { it.url.isNotEmpty() }
            .distinctBy { it.url }
            .toList()

        val categories = book.categories.asSequence()
            .map(::normalizeWhitespace)
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .toList()

        return book.copy(
            id = book.id.trim(),
            title = normalizeWhitespace(book.title),
            author = normalizeWhitespace(book.author),
            coverUrl = book.coverUrl.trim(),
            description = normalizeDescription(book.description),
            downloadLinks = links,
            categories = categories,
            published = normalizeWhitespace(book.published),
            postUrl = book.postUrl.trim()
        )
    }

    fun normalizeBooks(books: List<Book>): List<Book> = books.map(::normalizeBook)

    /** Key used to compare titles ignoring case, accents, punctuation and extra whitespace. */
    fun titleKey(title: String): String = matchTokens(title).joinToString(" ")

    /** Order-independent key for authors (handles "Pérez, Juan" vs "Juan Pérez"). */
    fun authorKey(author: String): String = matchTokens(author).sorted().joinToString(" ")

    fun matchCompact(value: String): String = matchTokens(value).joinToString("")

    /**
     * Two authors are compatible when one is missing, they fold to the same compact form
     * (e.g. "J.R.R. Tolkien" vs "JRR Tolkien"), or one is a smaller multi-word subset of the other.
     */
    fun authorsCompatible(first: String, second: String): Boolean {
        val tokensA = matchTokens(first)
        val tokensB = matchTokens(second)
        if (tokensA.isEmpty() || tokensB.isEmpty()) return true
        if (matchCompact(first) == matchCompact(second)) return true
        val setA = tokensA.toSet()
        val setB = tokensB.toSet()
        if (setA == setB) return true
        val smaller = if (setA.size <= setB.size) setA else setB
        val larger = if (setA.size <= setB.size) setB else setA
        return smaller.size >= 2 && larger.containsAll(smaller)
    }

    private fun stripDiacritics(value: String): String {
        val nfc = Normalizer.normalize(normalizeWhitespace(value), Normalizer.Form.NFD)
        return combiningMarks.replace(nfc, "").lowercase(Locale.ROOT)
    }

    private fun matchTokens(value: String): List<String> {
        val folded = stripDiacritics(value)
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var index = 0
        while (index < folded.length) {
            val codePoint = folded.codePointAt(index)
            index += Character.charCount(codePoint)
            if (Character.isLetterOrDigit(codePoint)) {
                current.appendCodePoint(codePoint)
            } else if (current.isNotEmpty()) {
                tokens.add(current.toString())
                current.setLength(0)
            }
        }
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }
}

/**
 * Removes duplicate books across providers. The first occurrence keeps its position and the
 * richest record (download links, description, cover, author) wins for that position.
 */
object BookDeduplicator {

    fun dedupe(books: List<Book>): List<Book> {
        val result = mutableListOf<Book>()
        for (raw in books) {
            val candidate = SearchNormalizer.normalizeBook(raw)
            mergeInto(result, candidate)
        }
        return result
    }

    fun appendUnique(existing: List<Book>, incoming: List<Book>): List<Book> {
        val result = existing.toMutableList()
        for (raw in incoming) {
            val candidate = SearchNormalizer.normalizeBook(raw)
            mergeInto(result, candidate)
        }
        return result
    }

    fun sameBook(first: Book, second: Book): Boolean {
        val urlA = first.postUrl.trim().trimEnd('/').lowercase(Locale.ROOT)
        val urlB = second.postUrl.trim().trimEnd('/').lowercase(Locale.ROOT)
        if (urlA.isNotEmpty() && urlA == urlB) return true

        val titleA = SearchNormalizer.titleKey(first.title)
        val titleB = SearchNormalizer.titleKey(second.title)
        if (titleA.isEmpty() || titleB.isEmpty() || titleA != titleB) return false
        return SearchNormalizer.authorsCompatible(first.author, second.author)
    }

    private fun mergeInto(target: MutableList<Book>, candidate: Book) {
        val index = target.indexOfFirst { sameBook(it, candidate) }
        if (index < 0) {
            target.add(candidate)
        } else if (richness(candidate) > richness(target[index])) {
            target[index] = candidate
        }
    }

    private fun richness(book: Book): Int {
        var score = 0
        if (book.downloadLinks.isNotEmpty()) score += 1000 + minOf(book.downloadLinks.size, 10)
        if (book.description.isNotBlank()) score += 200 + minOf(book.description.length, 100)
        if (book.coverUrl.isNotBlank()) score += 100
        if (book.author.isNotBlank()) score += 20
        score += minOf(book.categories.size, 5)
        return score
    }
}
