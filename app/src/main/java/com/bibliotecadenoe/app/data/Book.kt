package com.bibliotecadenoe.app.data

import java.io.Serializable

data class Book(
    val id: String,
    val title: String,
    val author: String,
    val coverUrl: String,
    val description: String,
    val downloadLinks: List<DownloadLink>,
    val categories: List<String>,
    val published: String,
    val postUrl: String
) : Serializable

data class DownloadLink(
    val url: String,
    val label: String
) : Serializable
