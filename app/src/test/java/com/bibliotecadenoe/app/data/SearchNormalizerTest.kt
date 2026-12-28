package com.bibliotecadenoe.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchNormalizerTest {

    @Test
    fun normalizeQuery_trimsAndCollapsesWhitespaceAndKeepsAccents() {
        val raw = "\uFEFF  cien\t años\u00A0de\n soledad\u0007  "
        assertEquals("cien años de soledad", SearchNormalizer.normalizeQuery(raw))
    }

    @Test
    fun normalizeQuery_returnsNullForBlankInput() {
        assertNull(SearchNormalizer.normalizeQuery(null))
        assertNull(SearchNormalizer.normalizeQuery(""))
        assertNull(SearchNormalizer.normalizeQuery(" \t\u00A0\n "))
        assertEquals("", SearchNormalizer.normalizeWhitespace(null))
    }

    @Test
    fun normalizeQuery_usesNfcForm() {
        val decomposed = "cafe\u0301"
        assertEquals("café", SearchNormalizer.normalizeQuery(decomposed))
    }

    @Test
    fun normalizeDescription_keepsLineBreaksButCleansExcessWhitespace() {
        val raw = "Primera   línea.\r\n\r\n\r\n\r\nSegunda\tlínea.\r\n\r\n"
        assertEquals("Primera línea.\n\nSegunda línea.", SearchNormalizer.normalizeDescription(raw))
        assertEquals("", SearchNormalizer.normalizeDescription("   \n  "))
    }

    @Test
    fun normalizeBook_cleansFieldsWithoutChangingTheModel() {
        val original = testBook(
            id = " 1 ",
            title = "  El   Señor\tde los Anillos  ",
            author = " J. R. R.  Tolkien ",
            coverUrl = "  https://example.test/cover.jpg  ",
            description = "Primera línea.\r\n\r\n\r\n\r\nSegunda   línea.\r\n",
            downloadLinks = listOf(
                DownloadLink("  https://example.test/a.pdf  ", " PDF "),
                DownloadLink("https://example.test/a.pdf", "otro"),
                DownloadLink("   ", "vacío")
            ),
            categories = listOf(" Fantasía ", "", "Fantasía"),
            published = " 20/05/2025 ",
            postUrl = "  https://example.test/libro/1  "
        )

        val normalized = SearchNormalizer.normalizeBook(original)

        assertEquals("1", normalized.id)
        assertEquals("El Señor de los Anillos", normalized.title)
        assertEquals("J. R. R. Tolkien", normalized.author)
        assertEquals("https://example.test/cover.jpg", normalized.coverUrl)
        assertEquals("Primera línea.\n\nSegunda línea.", normalized.description)
        assertEquals(listOf("Fantasía"), normalized.categories)
        assertEquals(1, normalized.downloadLinks.size)
        assertEquals("https://example.test/a.pdf", normalized.downloadLinks[0].url)
        assertEquals("PDF", normalized.downloadLinks[0].label)
        assertEquals("20/05/2025", normalized.published)
        assertEquals("https://example.test/libro/1", normalized.postUrl)
        // The original immutable model stays untouched.
        assertEquals("  El   Señor\tde los Anillos  ", original.title)
    }

    @Test
    fun titleKey_ignoresCaseAccentsPunctuationAndExtraSpaces() {
        assertEquals(
            SearchNormalizer.titleKey("Cien años de soledad"),
            SearchNormalizer.titleKey("  CIEN AÑOS DE SOLEDAD!! ")
        )
        assertEquals("harry potter", SearchNormalizer.titleKey("Harry-Potter"))
        assertFalse(
            SearchNormalizer.titleKey("Cien años de soledad") ==
                SearchNormalizer.titleKey("Cien años de soledad 2")
        )
    }

    @Test
    fun authorKeysAndCompatibility_handleCommonVariations() {
        assertEquals(
            SearchNormalizer.authorKey("Pérez, Juan"),
            SearchNormalizer.authorKey("Juan Pérez")
        )
        assertTrue(SearchNormalizer.authorsCompatible("J. R. R. Tolkien", "JRR Tolkien"))
        assertTrue(SearchNormalizer.authorsCompatible("Pérez, Juan", "Juan Pérez"))
        assertTrue(SearchNormalizer.authorsCompatible("Jane Austen", "Jane Austen, Henry Church"))
        assertTrue(SearchNormalizer.authorsCompatible("", "Jane Austen"))
        assertFalse(SearchNormalizer.authorsCompatible("Jane Austen", "Charles Dickens"))
        assertFalse(SearchNormalizer.authorsCompatible("Juan", "Juana"))
    }
}
