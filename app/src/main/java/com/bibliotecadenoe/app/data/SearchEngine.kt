package com.bibliotecadenoe.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

enum class SearchSource(val displayName: String, val defaultTimeoutMs: Long) {
    BIBLIOTECA("Biblioteca de Noé", 12_000L),
    LECTULANDIA("Lectulandia", 8_000L),
    GUTENBERG("Project Gutenberg", 8_000L),
    ZLIB("Z-Library", 8_000L);

    companion object {
        /** Order used for web searches: external providers first, blog results last, like before. */
        val SEARCH_ORDER = listOf(LECTULANDIA, GUTENBERG, ZLIB, BIBLIOTECA)

        /** Browsing the catalog (no query) only hits Biblioteca de Noé. */
        val CATALOG_ORDER = listOf(BIBLIOTECA)
    }
}

data class SearchCriteria(
    val query: String? = null,
    val label: String? = null
) {
    fun normalized(): SearchCriteria = SearchCriteria(
        query = SearchNormalizer.normalizeQuery(query),
        label = SearchNormalizer.normalizeQuery(label)
    )

    /** True when both criteria describe the same request (case/whitespace-insensitive query). */
    fun matches(other: SearchCriteria?): Boolean {
        if (other == null) return false
        val a = normalized()
        val b = other.normalized()
        val sameQuery = a.query?.lowercase(Locale.ROOT) == b.query?.lowercase(Locale.ROOT)
        return sameQuery && a.label == b.label
    }
}

/**
 * Decides whether a reset reload would be redundant. The same normalized request is skipped
 * while it is loading or after it produced usable results, unless the user forces a refresh.
 * Failed requests still allow an immediate retry.
 */
fun shouldSkipSearchRequest(
    criteria: SearchCriteria,
    lastRequested: SearchCriteria?,
    force: Boolean,
    isLoading: Boolean,
    lastRequestSucceeded: Boolean
): Boolean = !force && criteria.matches(lastRequested) && (isLoading || lastRequestSucceeded)

data class SearchRequest(
    val query: String?,
    val label: String?,
    val maxResults: Int
)

data class ProviderResult(
    val books: List<Book>,
    val totalResults: Int? = null,
    val startIndex: Int? = null
)

fun interface SearchProvider {
    suspend fun search(request: SearchRequest): ProviderResult
}

enum class SourceStatus { SUCCESS, FAILED, TIMED_OUT }

data class SourceOutcome(
    val source: SearchSource,
    val status: SourceStatus,
    val books: List<Book> = emptyList(),
    val totalResults: Int? = null,
    val startIndex: Int? = null,
    val errorMessage: String? = null
)

data class SearchSnapshot(
    val criteria: SearchCriteria,
    val results: List<Book>,
    val outcomes: Map<SearchSource, SourceOutcome>,
    val sourceOrder: List<SearchSource>
) {
    val pendingSources: List<SearchSource>
        get() = sourceOrder.filterNot { outcomes.containsKey(it) }

    /** Sources that finished with an error or timeout. */
    val failedSources: List<SearchSource>
        get() = sourceOrder.filter { outcomes[it]?.let { outcome -> outcome.status != SourceStatus.SUCCESS } == true }

    val completedCount: Int
        get() = sourceOrder.count { outcomes.containsKey(it) }

    val isComplete: Boolean
        get() = pendingSources.isEmpty()

    val hasSuccessfulSource: Boolean
        get() = sourceOrder.any { outcomes[it]?.status == SourceStatus.SUCCESS }

    val blogOutcome: SourceOutcome?
        get() = outcomes[SearchSource.BIBLIOTECA]
}

/**
 * Accumulates source outcomes and produces de-duplicated, canonically ordered snapshots.
 * Only outcomes for sources in [sourceOrder] are taken into account.
 */
class SearchResultAggregator(private val sourceOrder: List<SearchSource>) {

    private val outcomes = linkedMapOf<SearchSource, SourceOutcome>()

    fun record(outcome: SourceOutcome) {
        if (outcome.source !in sourceOrder) return
        val prepared = if (outcome.status == SourceStatus.SUCCESS) {
            outcome.copy(books = SearchNormalizer.normalizeBooks(outcome.books))
        } else {
            outcome.copy(books = emptyList())
        }
        outcomes[outcome.source] = prepared
    }

    fun snapshot(criteria: SearchCriteria): SearchSnapshot {
        val candidates = ArrayList<Book>()
        for (source in sourceOrder) {
            val outcome = outcomes[source] ?: continue
            if (outcome.status == SourceStatus.SUCCESS) candidates.addAll(outcome.books)
        }
        return SearchSnapshot(
            criteria = criteria,
            results = BookDeduplicator.dedupe(candidates),
            outcomes = outcomes.toMap(),
            sourceOrder = sourceOrder.toList()
        )
    }
}

/**
 * Runs all relevant providers concurrently, emits a snapshot as each one finishes (so slow
 * providers never block results that are already available), isolates per-source failures and
 * timeouts, and cancels all in-flight providers if the calling coroutine is cancelled.
 */
class SearchEngine(
    private val providers: Map<SearchSource, SearchProvider>,
    private val timeoutsMs: Map<SearchSource, Long> = emptyMap()
) {

    suspend fun search(
        criteria: SearchCriteria,
        onUpdate: (SearchSnapshot) -> Unit
    ): SearchSnapshot {
        val normalized = criteria.normalized()
        val sourceOrder = if (normalized.query == null) {
            SearchSource.CATALOG_ORDER
        } else {
            SearchSource.SEARCH_ORDER
        }
        val aggregator = SearchResultAggregator(sourceOrder)
        val request = SearchRequest(
            query = normalized.query,
            label = normalized.label,
            maxResults = DEFAULT_MAX_RESULTS
        )

        return coroutineScope {
            val outcomes = Channel<SourceOutcome>(Channel.UNLIMITED)
            for (source in sourceOrder) {
                launch(Dispatchers.IO) {
                    outcomes.send(runSource(source, request))
                }
            }
            repeat(sourceOrder.size) {
                val outcome = outcomes.receive()
                aggregator.record(outcome)
                onUpdate(aggregator.snapshot(normalized))
            }
            outcomes.close()
            aggregator.snapshot(normalized)
        }
    }

    private suspend fun runSource(source: SearchSource, request: SearchRequest): SourceOutcome {
        val provider = providers[source]
            ?: return SourceOutcome(
                source = source,
                status = SourceStatus.FAILED,
                errorMessage = "Fuente no configurada"
            )
        val timeout = timeoutsMs[source] ?: source.defaultTimeoutMs
        return try {
            val result = if (timeout > 0) {
                withTimeoutOrNull(timeout) { provider.search(request) }
            } else {
                provider.search(request)
            }
            if (result == null) {
                SourceOutcome(
                    source = source,
                    status = SourceStatus.TIMED_OUT,
                    errorMessage = "Tiempo de espera agotado"
                )
            } else {
                SourceOutcome(
                    source = source,
                    status = SourceStatus.SUCCESS,
                    books = result.books,
                    totalResults = result.totalResults,
                    startIndex = result.startIndex
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SourceOutcome(
                source = source,
                status = SourceStatus.FAILED,
                errorMessage = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            )
        }
    }

    companion object {
        const val DEFAULT_MAX_RESULTS = 20
    }
}
