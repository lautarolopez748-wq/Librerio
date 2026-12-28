package com.bibliotecadenoe.app.data

/**
 * Wires the production repositories into the search engine without changing their public models.
 */
fun createDefaultSearchEngine(): SearchEngine = SearchEngine(
    providers = mapOf(
        SearchSource.BIBLIOTECA to SearchProvider { request ->
            val result = BookRepository.fetchBooks(
                query = request.query,
                label = request.label,
                startIndex = 1,
                maxResults = request.maxResults
            )
            ProviderResult(
                books = result.books,
                totalResults = result.totalResults,
                startIndex = result.startIndex
            )
        },
        SearchSource.LECTULANDIA to SearchProvider { request ->
            ProviderResult(LectulandiaRepository.search(request.query.orEmpty()))
        },
        SearchSource.GUTENBERG to SearchProvider { request ->
            ProviderResult(GutenbergRepository.search(request.query.orEmpty()))
        },
        SearchSource.ZLIB to SearchProvider { request ->
            ProviderResult(ZLibRepository.search(request.query.orEmpty()))
        }
    )
)
