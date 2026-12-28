package com.bibliotecadenoe.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class SearchEngineTest {

    @Test
    fun catalogSearch_onlyCallsBibliotecaForwardsLabelAndKeepsMetadata() = runBlocking {
        val calls = Collections.synchronizedList(mutableListOf<Pair<SearchSource, SearchRequest>>())
        val providers = SearchSource.values().associateWith { source ->
            SearchProvider { request ->
                calls.add(source to request)
                if (source == SearchSource.BIBLIOTECA) {
                    ProviderResult(
                        books = listOf(testBook(id = "blog-1", title = "  Rayuela  ", author = "Julio Cortázar")),
                        totalResults = 45,
                        startIndex = 1
                    )
                } else {
                    ProviderResult(emptyList())
                }
            }
        }
        val updates = mutableListOf<SearchSnapshot>()

        val snapshot = SearchEngine(providers).search(SearchCriteria("   ", "  Fantasía  ")) { updates += it }

        assertEquals(1, calls.size)
        assertEquals(SearchSource.BIBLIOTECA, calls[0].first)
        assertNull(calls[0].second.query)
        assertEquals("Fantasía", calls[0].second.label)
        assertEquals(SearchEngine.DEFAULT_MAX_RESULTS, calls[0].second.maxResults)
        assertTrue(snapshot.isComplete)
        assertEquals(1, updates.size)
        assertEquals(listOf("blog-1"), updates.single().results.map { it.id })
        assertEquals("Rayuela", snapshot.results.single().title)
        assertEquals(45, snapshot.blogOutcome?.totalResults)
        assertEquals(1, snapshot.blogOutcome?.startIndex)
        assertEquals(SearchSource.CATALOG_ORDER, snapshot.sourceOrder)
    }

    @Test
    fun querySearch_normalizesQueryDedupesAcrossSourcesAndKeepsCanonicalOrder() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<Pair<SearchSource, SearchRequest>>())
        fun providerFor(source: SearchSource, books: List<Book>) = SearchProvider { request ->
            requests.add(source to request)
            ProviderResult(books)
        }
        val providers = mapOf(
            SearchSource.BIBLIOTECA to providerFor(
                SearchSource.BIBLIOTECA,
                listOf(
                    testBook(
                        id = "blog-cien",
                        title = "Cien años de soledad",
                        author = "Gabriel García Márquez",
                        description = "Novela.",
                        downloadLinks = listOf(DownloadLink("https://drive.test/cien", "PDF"))
                    ),
                    testBook(id = "blog-rayuela", title = "Rayuela", author = "Julio Cortázar")
                )
            ),
            SearchSource.LECTULANDIA to providerFor(
                SearchSource.LECTULANDIA,
                listOf(
                    testBook(
                        id = "lectu-cien",
                        title = "CIEN AÑOS DE SOLEDAD",
                        author = "Gabriel Garcia Marquez",
                        coverUrl = "https://lectu.test/cien.jpg"
                    )
                )
            ),
            SearchSource.GUTENBERG to providerFor(
                SearchSource.GUTENBERG,
                listOf(
                    testBook(
                        id = "gut-quijote",
                        title = "El ingenioso hidalgo don Quijote de la Mancha",
                        author = "Miguel de Cervantes",
                        downloadLinks = listOf(DownloadLink("https://gutenberg.test/q.epub", "EPUB"))
                    )
                )
            ),
            SearchSource.ZLIB to providerFor(SearchSource.ZLIB, emptyList())
        )

        val snapshot = SearchEngine(providers).search(SearchCriteria("  cien   AÑOS ", null)) { }

        assertEquals(4, requests.size)
        assertTrue(requests.all { it.second.query == "cien AÑOS" })
        assertEquals(
            listOf("blog-cien", "gut-quijote", "blog-rayuela"),
            snapshot.results.map { it.id }
        )
        assertEquals(1, snapshot.results.first { it.id == "blog-cien" }.downloadLinks.size)
        assertTrue(snapshot.isComplete)
        assertTrue(snapshot.failedSources.isEmpty())
    }

    @Test
    fun slowSource_doesNotBlockAvailableResults() = runBlocking {
        withTimeout(5_000) {
            val slowStarted = CompletableDeferred<Unit>()
            val releaseSlow = CompletableDeferred<Unit>()
            val providers = mapOf(
                SearchSource.BIBLIOTECA to SearchProvider {
                    slowStarted.complete(Unit)
                    releaseSlow.await()
                    ProviderResult(listOf(testBook(id = "blog-slow", title = "Libro lento", author = "Autor Lento")))
                },
                SearchSource.LECTULANDIA to SearchProvider {
                    ProviderResult(listOf(testBook(id = "lectu-fast", title = "Libro rápido", author = "Autor Rápido")))
                },
                SearchSource.GUTENBERG to SearchProvider { ProviderResult(emptyList()) },
                SearchSource.ZLIB to SearchProvider { ProviderResult(emptyList()) }
            )
            val updates = mutableListOf<SearchSnapshot>()
            val searchJob = launch {
                SearchEngine(providers).search(SearchCriteria("libro", null)) { updates += it }
            }

            slowStarted.await()
            while (updates.size < 3) delay(5)

            // The three fast providers already delivered while Biblioteca de Noé is still pending.
            assertEquals(3, updates.size)
            assertEquals(listOf(SearchSource.BIBLIOTECA), updates.last().pendingSources)
            assertTrue(updates.none { it.isComplete })
            assertTrue(updates.any { snapshot -> snapshot.results.any { it.id == "lectu-fast" } })

            releaseSlow.complete(Unit)
            searchJob.join()

            val final = updates.last()
            assertTrue(final.isComplete)
            assertEquals(listOf("lectu-fast", "blog-slow"), final.results.map { it.id })
            assertEquals(4, updates.size) // one update per finished source
        }
    }

    @Test
    fun sourceFailuresAndTimeouts_areIsolatedAndReported() = runBlocking {
        withTimeout(5_000) {
            val providers = mapOf(
                SearchSource.BIBLIOTECA to SearchProvider {
                    ProviderResult(listOf(testBook(id = "blog", title = "Dune", author = "Frank Herbert")))
                },
                SearchSource.LECTULANDIA to SearchProvider {
                    delay(10_000)
                    ProviderResult(emptyList())
                },
                SearchSource.GUTENBERG to SearchProvider {
                    ProviderResult(listOf(testBook(id = "gut", title = "Dune Messiah", author = "Frank Herbert")))
                },
                SearchSource.ZLIB to SearchProvider { throw RuntimeException("HTTP 503") }
            )
            val engine = SearchEngine(
                providers = providers,
                timeoutsMs = mapOf(
                    SearchSource.BIBLIOTECA to 2_000L,
                    SearchSource.LECTULANDIA to 80L,
                    SearchSource.GUTENBERG to 2_000L,
                    SearchSource.ZLIB to 2_000L
                )
            )
            val updates = mutableListOf<SearchSnapshot>()
            val startedAt = System.nanoTime()

            val snapshot = engine.search(SearchCriteria("dune", null)) { updates += it }
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

            assertTrue("La búsqueda tardó demasiado: $elapsedMs ms", elapsedMs < 3_000)
            assertEquals(SourceStatus.TIMED_OUT, snapshot.outcomes[SearchSource.LECTULANDIA]?.status)
            assertEquals(SourceStatus.FAILED, snapshot.outcomes[SearchSource.ZLIB]?.status)
            assertEquals("HTTP 503", snapshot.outcomes[SearchSource.ZLIB]?.errorMessage)
            assertEquals(SourceStatus.SUCCESS, snapshot.outcomes[SearchSource.GUTENBERG]?.status)
            assertEquals(listOf("gut", "blog"), snapshot.results.map { it.id })
            assertEquals(
                listOf(SearchSource.LECTULANDIA, SearchSource.ZLIB),
                snapshot.failedSources
            )
            assertTrue(snapshot.isComplete)
            assertTrue(snapshot.hasSuccessfulSource)
            assertTrue(updates.any { !it.isComplete && it.results.isNotEmpty() })
        }
    }

    @Test
    fun missingProvider_isReportedAsFailedWithoutAffectingOthers() = runBlocking {
        val providers = mapOf(
            SearchSource.BIBLIOTECA to SearchProvider {
                ProviderResult(listOf(testBook(id = "blog", title = "Rayuela", author = "Julio Cortázar")))
            }
        )

        val snapshot = SearchEngine(providers).search(SearchCriteria("rayuela", null)) { }

        assertEquals(SourceStatus.SUCCESS, snapshot.outcomes[SearchSource.BIBLIOTECA]?.status)
        assertEquals(SourceStatus.FAILED, snapshot.outcomes[SearchSource.LECTULANDIA]?.status)
        assertEquals(SourceStatus.FAILED, snapshot.outcomes[SearchSource.GUTENBERG]?.status)
        assertEquals(SourceStatus.FAILED, snapshot.outcomes[SearchSource.ZLIB]?.status)
        assertEquals(listOf("blog"), snapshot.results.map { it.id })
        assertTrue(snapshot.isComplete)
    }

    @Test
    fun cancellingSearch_cancelsInFlightProvidersAndStopsDeliveringUpdates() = runBlocking {
        withTimeout(5_000) {
            val blogStarted = CompletableDeferred<Unit>()
            val blogCancelled = CompletableDeferred<Unit>()
            val providers = mapOf(
                SearchSource.BIBLIOTECA to SearchProvider {
                    blogStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        blogCancelled.complete(Unit)
                    }
                },
                SearchSource.LECTULANDIA to SearchProvider { ProviderResult(emptyList()) },
                SearchSource.GUTENBERG to SearchProvider { ProviderResult(emptyList()) },
                SearchSource.ZLIB to SearchProvider { ProviderResult(emptyList()) }
            )
            val updates = mutableListOf<SearchSnapshot>()
            val job = launch {
                SearchEngine(providers).search(SearchCriteria("dune", null)) { updates += it }
            }

            blogStarted.await()
            while (updates.size < 3) delay(5)
            assertEquals(3, updates.size)
            assertFalse(updates.last().isComplete)

            job.cancelAndJoin()

            assertTrue(blogCancelled.isCompleted)
            assertEquals(3, updates.size) // no stale update after cancellation
        }
    }

    @Test
    fun aggregator_tracksPendingPartialAndFailedSources_andDiscardsBooksFromFailures() {
        val criteria = SearchCriteria("cien años", null).normalized()
        val aggregator = SearchResultAggregator(SearchSource.SEARCH_ORDER)

        var snapshot = aggregator.snapshot(criteria)
        assertEquals(4, snapshot.pendingSources.size)
        assertFalse(snapshot.isComplete)
        assertFalse(snapshot.hasSuccessfulSource)
        assertTrue(snapshot.results.isEmpty())

        aggregator.record(
            SourceOutcome(
                source = SearchSource.GUTENBERG,
                status = SourceStatus.SUCCESS,
                books = listOf(
                    testBook(
                        id = "gut",
                        title = "Cien años de soledad",
                        author = "Gabriel García Márquez",
                        postUrl = "https://gut.test/1"
                    )
                )
            )
        )
        snapshot = aggregator.snapshot(criteria)
        assertEquals(
            listOf(SearchSource.LECTULANDIA, SearchSource.ZLIB, SearchSource.BIBLIOTECA),
            snapshot.pendingSources
        )
        assertEquals(listOf("gut"), snapshot.results.map { it.id })
        assertTrue(snapshot.hasSuccessfulSource)
        assertFalse(snapshot.isComplete)

        aggregator.record(
            SourceOutcome(
                source = SearchSource.ZLIB,
                status = SourceStatus.FAILED,
                books = listOf(testBook(id = "ignored", title = "No debe aparecer")),
                errorMessage = "HTTP 503"
            )
        )
        aggregator.record(
            SourceOutcome(
                source = SearchSource.LECTULANDIA,
                status = SourceStatus.TIMED_OUT,
                errorMessage = "Tiempo de espera agotado"
            )
        )
        snapshot = aggregator.snapshot(criteria)
        assertEquals(listOf(SearchSource.LECTULANDIA, SearchSource.ZLIB), snapshot.failedSources)
        assertEquals(listOf("gut"), snapshot.results.map { it.id })

        aggregator.record(
            SourceOutcome(
                source = SearchSource.BIBLIOTECA,
                status = SourceStatus.SUCCESS,
                books = listOf(
                    testBook(
                        id = "blog",
                        title = "  CIEN AÑOS DE SOLEDAD ",
                        author = "Gabriel Garcia Marquez",
                        downloadLinks = listOf(DownloadLink("https://drive.test/1", "PDF")),
                        postUrl = "https://blog.test/1"
                    )
                ),
                totalResults = 30,
                startIndex = 1
            )
        )
        snapshot = aggregator.snapshot(criteria)
        assertTrue(snapshot.isComplete)
        assertEquals(1, snapshot.results.size)
        assertEquals("blog", snapshot.results[0].id)
        // Display casing is preserved; only extra whitespace is normalized.
        assertEquals("CIEN AÑOS DE SOLEDAD", snapshot.results[0].title)
        assertEquals(1, snapshot.results[0].downloadLinks.size)
        assertEquals(30, snapshot.blogOutcome?.totalResults)
        assertEquals(listOf(SearchSource.LECTULANDIA, SearchSource.ZLIB), snapshot.failedSources)
    }

    @Test
    fun aggregator_ignoresOutcomesFromSourcesOutsideItsOrder() {
        val aggregator = SearchResultAggregator(SearchSource.CATALOG_ORDER)
        val criteria = SearchCriteria(null, null).normalized()

        aggregator.record(
            SourceOutcome(
                source = SearchSource.LECTULANDIA,
                status = SourceStatus.SUCCESS,
                books = listOf(testBook(id = "lectu", title = "No corresponde"))
            )
        )

        val snapshot = aggregator.snapshot(criteria)
        assertEquals(listOf(SearchSource.BIBLIOTECA), snapshot.pendingSources)
        assertTrue(snapshot.outcomes.isEmpty())
        assertTrue(snapshot.results.isEmpty())
    }

    @Test
    fun redundantRequestPolicy_skipsSameCriteriaWhileLoadingOrLoaded_andAllowsRetryOrForce() {
        val criteria = SearchCriteria("  Harry   Potter ", null).normalized()
        val equivalent = SearchCriteria("harry potter", null)

        assertTrue(
            shouldSkipSearchRequest(
                criteria = criteria,
                lastRequested = equivalent,
                force = false,
                isLoading = true,
                lastRequestSucceeded = false
            )
        )
        assertTrue(
            shouldSkipSearchRequest(
                criteria = criteria,
                lastRequested = equivalent,
                force = false,
                isLoading = false,
                lastRequestSucceeded = true
            )
        )
        // A failed request can be retried immediately.
        assertFalse(
            shouldSkipSearchRequest(
                criteria = criteria,
                lastRequested = equivalent,
                force = false,
                isLoading = false,
                lastRequestSucceeded = false
            )
        )
        // Pull-to-refresh or retry always forces a new request.
        assertFalse(
            shouldSkipSearchRequest(
                criteria = criteria,
                lastRequested = equivalent,
                force = true,
                isLoading = false,
                lastRequestSucceeded = true
            )
        )
        // Different query or first request is never skipped.
        assertFalse(
            shouldSkipSearchRequest(
                criteria = criteria,
                lastRequested = SearchCriteria("otra cosa", null),
                force = false,
                isLoading = true,
                lastRequestSucceeded = true
            )
        )
        assertFalse(
            shouldSkipSearchRequest(
                criteria = criteria,
                lastRequested = null,
                force = false,
                isLoading = false,
                lastRequestSucceeded = true
            )
        )
    }

    @Test
    fun criteria_matchesEquivalentNormalizedRequests() {
        assertTrue(
            SearchCriteria("  Harry   Potter ", null)
                .matches(SearchCriteria("harry potter", "  "))
        )
        assertTrue(SearchCriteria(null, "  ").matches(SearchCriteria("", null)))
        assertFalse(
            SearchCriteria("harry potter", null)
                .matches(SearchCriteria("harry potter", "Fantasía"))
        )
        assertFalse(
            SearchCriteria("harry potter", null)
                .matches(SearchCriteria("harry potter 2", null))
        )
        assertFalse(SearchCriteria("harry potter", null).matches(null))
    }
}
