package com.bibliotecadenoe.app.data

internal fun testBook(
    id: String,
    title: String = "Título $id",
    author: String = "Autor $id",
    coverUrl: String = "",
    description: String = "",
    downloadLinks: List<DownloadLink> = emptyList(),
    categories: List<String> = emptyList(),
    published: String = "",
    postUrl: String = "https://example.test/book/$id"
) = Book(
    id = id,
    title = title,
    author = author,
    coverUrl = coverUrl,
    description = description,
    downloadLinks = downloadLinks,
    categories = categories,
    published = published,
    postUrl = postUrl
)
