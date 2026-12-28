package com.bibliotecadenoe.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookDeduplicatorTest {

    @Test
    fun dedupe_mergesSameBookFromDifferentProvidersAndKeepsTheRichestCopy() {
        val lectulandia = testBook(
            id = "lectu-1",
            title = "Cien años de soledad",
            author = "Gabriel García Márquez",
            coverUrl = "https://lectulandia.test/cover.jpg",
            postUrl = "https://lectulandia.test/book/cien"
        )
        val zlibrary = testBook(
            id = "zlib-1",
            title = "CIEN AÑOS DE SOLEDAD",
            author = "Gabriel Garcia Marquez",
            categories = listOf("Z-Library"),
            postUrl = "https://z-lib.test/book/123"
        )
        val blog = testBook(
            id = "blog-1",
            title = "  Cien   años de soledad ",
            author = "Gabriel  García Márquez",
            coverUrl = "https://blog.test/cover.jpg",
            description = "Una novela fundamental.",
            downloadLinks = listOf(DownloadLink("https://drive.test/file", "PDF")),
            categories = listOf("Ficción"),
            postUrl = "https://bibliotecadenoe.test/2025/01/cien.html"
        )

        val result = BookDeduplicator.dedupe(listOf(lectulandia, zlibrary, blog))

        assertEquals(1, result.size)
        // The duplicate keeps the position of its first occurrence but uses the richest record.
        assertEquals("blog-1", result[0].id)
        assertEquals("Cien años de soledad", result[0].title)
        assertEquals("Gabriel García Márquez", result[0].author)
        assertEquals(1, result[0].downloadLinks.size)
        assertEquals("Una novela fundamental.", result[0].description)
    }

    @Test
    fun dedupe_doesNotMergeDifferentAuthorsWithTheSameTitle() {
        val austen = testBook(id = "a", title = "Persuasión", author = "Jane Austen", postUrl = "https://a.test/1")
        val other = testBook(id = "b", title = "Persuasión", author = "Charles Dickens", postUrl = "https://b.test/2")

        val result = BookDeduplicator.dedupe(listOf(austen, other))

        assertEquals(listOf("a", "b"), result.map { it.id })
    }

    @Test
    fun dedupe_mergesWhenOneProviderHasNoAuthor() {
        val blog = testBook(id = "blog", title = "Rayuela", author = "Julio Cortázar", description = "Novela.")
        val gutenberg = testBook(
            id = "gut",
            title = "Rayuela",
            author = "",
            downloadLinks = listOf(DownloadLink("https://gutenberg.test/rayuela.epub", "EPUB"))
        )

        val result = BookDeduplicator.dedupe(listOf(blog, gutenberg))

        assertEquals(1, result.size)
        assertEquals("gut", result[0].id)
        assertTrue(result[0].downloadLinks.isNotEmpty())
    }

    @Test
    fun dedupe_mergesSameUrlEvenWhenTitlesDifferSlightly() {
        val first = testBook(
            id = "one",
            title = "El Quijote",
            author = "Miguel de Cervantes",
            postUrl = "https://example.test/libro/1/"
        )
        val second = testBook(
            id = "two",
            title = "El Quijote (Edición especial)",
            author = "Miguel de Cervantes",
            postUrl = "HTTPS://EXAMPLE.TEST/libro/1"
        )

        val result = BookDeduplicator.dedupe(listOf(first, second))

        assertEquals(1, result.size)
        assertEquals("one", result[0].id)
    }

    @Test
    fun dedupe_removesWithinProviderDuplicatesAndKeepsOrder() {
        val a1 = testBook(id = "a1", title = "Uno", author = "Autor A")
        val b = testBook(id = "b", title = "Dos", author = "Autor B")
        val a2 = testBook(id = "a2", title = "UNO", author = "Autor A", coverUrl = "https://example.test/a.jpg")

        val result = BookDeduplicator.dedupe(listOf(a1, b, a2))

        assertEquals(listOf("a2", "b"), result.map { it.id })
    }

    @Test
    fun appendUnique_appendsNewBooksAndSkipsKnownOnes() {
        val existing = listOf(
            testBook(id = "existing", title = "Cien años de soledad", author = "Gabriel García Márquez")
        )
        val incoming = listOf(
            testBook(
                id = "duplicate",
                title = "  cien años de soledad ",
                author = "Gabriel Garcia Marquez",
                postUrl = "https://other.test/cien"
            ),
            testBook(id = "new", title = "La ciudad y los perros", author = "Mario Vargas Llosa")
        )

        val result = BookDeduplicator.appendUnique(existing, incoming)

        assertEquals(listOf("existing", "new"), result.map { it.id })
    }

    @Test
    fun sameBook_isSymmetricForCompatibleDuplicates() {
        val a = testBook(id = "a", title = "Cien años de soledad", author = "Gabriel García Márquez")
        val b = testBook(id = "b", title = "Cien años de soledad", author = "Gabriel Garcia Marquez")

        assertTrue(BookDeduplicator.sameBook(a, b))
        assertTrue(BookDeduplicator.sameBook(b, a))
        assertFalse(BookDeduplicator.sameBook(a, testBook(id = "c", title = "Otro libro")))
    }
}
