package com.bibliotecadenoe.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bibliotecadenoe.app.R
import com.bibliotecadenoe.app.data.Book
import com.bibliotecadenoe.app.data.BookRepository
import com.bibliotecadenoe.app.data.LectulandiaRepository
import com.bibliotecadenoe.app.data.ZLibRepository
import com.bibliotecadenoe.app.databinding.ActivityMainBinding
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: BookAdapter

    private var currentQuery: String? = null
    private var currentLabel: String? = null
    private var nextStartIndex: Int = 1
    private var totalResults: Int = 0
    private var isLoading = false
    private var loadJob: Job? = null

    private val pageSize = 20

    private val defaultCategories = listOf(
        "Romance",
        "Fantasía",
        "Ficción",
        "Juvenil",
        "Jóvenes Adultos",
        "Erótico",
        "Ciencia Ficción",
        "Misterio",
        "Terror",
        "Suspenso",
        "Histórica",
        "New Adult"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        setupCategories()
        setupList()
        setupSearch()
        setupRefresh()

        loadBooks(reset = true)
    }

    private fun setupList() {
        adapter = BookAdapter { book -> openDetail(book) }
        binding.recyclerBooks.layoutManager = LinearLayoutManager(this)
        binding.recyclerBooks.adapter = adapter

        binding.recyclerBooks.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                if (dy <= 0) return
                val lm = recyclerView.layoutManager as LinearLayoutManager
                val lastVisible = lm.findLastVisibleItemPosition()
                val total = adapter.itemCount
                if (!isLoading && total > 0 && lastVisible >= total - 4) {
                    if (nextStartIndex <= totalResults) {
                        loadBooks(reset = false)
                    }
                }
            }
        })
    }

    private fun setupSearch() {
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch()
                true
            } else {
                false
            }
        }

        binding.searchInput.addTextChangedListener { text ->
            binding.clearSearch.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        binding.clearSearch.setOnClickListener {
            binding.searchInput.setText("")
            if (!currentQuery.isNullOrEmpty()) {
                currentQuery = null
                loadBooks(reset = true)
            }
        }
    }

    private fun performSearch() {
        val q = binding.searchInput.text?.toString()?.trim().orEmpty()
        currentQuery = q.ifBlank { null }
        loadBooks(reset = true)
    }

    private fun setupCategories() {
        binding.categoryChips.removeAllViews()

        val allChip = makeChip(getString(R.string.all), selected = true)
        allChip.setOnClickListener {
            selectOnly(binding.categoryChips, allChip)
            currentLabel = null
            loadBooks(reset = true)
        }
        binding.categoryChips.addView(allChip)

        for (cat in defaultCategories) {
            val chip = makeChip(cat, selected = false)
            chip.setOnClickListener {
                selectOnly(binding.categoryChips, chip)
                currentLabel = cat
                loadBooks(reset = true)
            }
            binding.categoryChips.addView(chip)
        }
    }

    private fun makeChip(text: String, selected: Boolean): Chip {
        return Chip(this).apply {
            this.text = text
            isCheckable = true
            isChecked = selected
            isClickable = true
            setChipBackgroundColorResource(R.color.chip_bg)
        }
    }

    private fun selectOnly(group: com.google.android.material.chip.ChipGroup, selected: Chip) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is Chip) child.isChecked = child == selected
        }
    }

    private fun setupRefresh() {
        binding.swipeRefresh.setColorSchemeResources(R.color.green_700)
        binding.swipeRefresh.setOnRefreshListener {
            loadBooks(reset = true)
        }
    }

    private fun loadBooks(reset: Boolean) {
        if (isLoading) {
            if (reset) {
                loadJob?.cancel()
                isLoading = false
            } else {
                return
            }
        }

        if (reset) {
            nextStartIndex = 1
            totalResults = 0
            adapter.clear()
            showEmpty(false)
        }

        isLoading = true
        if (!binding.swipeRefresh.isRefreshing && adapter.itemCount == 0) {
            binding.progressBar.visibility = View.VISIBLE
        }

        val query = currentQuery
        val label = currentLabel

        loadJob = lifecycleScope.launch {
            try {
                val merged = withContext(Dispatchers.IO) {
                    val blogDeferred = async {
                        runCatching {
                            BookRepository.fetchBooks(
                                query = query,
                                label = label,
                                startIndex = nextStartIndex,
                                maxResults = pageSize
                            )
                        }.getOrNull()
                    }

                    val lectuDeferred = async {
                        if (reset && !query.isNullOrBlank()) {
                            runCatching { LectulandiaRepository.search(query) }.getOrElse { emptyList() }
                        } else emptyList()
                    }

                    val zlibDeferred = async {
                        if (reset && !query.isNullOrBlank()) {
                            runCatching { ZLibRepository.search(query) }.getOrElse { emptyList() }
                        } else emptyList()
                    }

                    val blog = blogDeferred.await()
                    val lectu = lectuDeferred.await()
                    val zlib = zlibDeferred.await()

                    val list = mutableListOf<Book>()
                    // When searching, show blog + external results together.
                    if (!query.isNullOrBlank()) {
                        list.addAll(lectu)
                        list.addAll(zlib)
                    }
                    if (blog != null) list.addAll(blog.books)

                    val seen = mutableSetOf<String>()
                    val unique = list.filter { b ->
                        val key = (b.title.lowercase().trim() + "|" + b.postUrl.lowercase().trim())
                        seen.add(key)
                    }

                    Pair(unique, blog)
                }

                val books = merged.first
                val blog = merged.second

                if (blog != null) {
                    totalResults = blog.totalResults
                    nextStartIndex = blog.startIndex + blog.books.size
                } else {
                    totalResults = 0
                    nextStartIndex = Int.MAX_VALUE
                }

                if (books.isNotEmpty()) {
                    adapter.submitList(books, reset = false)
                }

                if (adapter.itemCount == 0) {
                    showEmpty(true, getString(R.string.no_results))
                } else {
                    showEmpty(false)
                }
            } catch (e: Exception) {
                if (adapter.itemCount == 0) {
                    showEmpty(true, getString(R.string.error_loading) + "\n\n" + (e.message ?: ""))
                } else {
                    Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                isLoading = false
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
            }
        }
    }

    private fun showEmpty(show: Boolean, message: String = "") {
        binding.emptyState.visibility = if (show) View.VISIBLE else View.GONE
        binding.emptyText.text = message
        if (show && adapter.itemCount == 0) {
            binding.emptyState.setOnClickListener { loadBooks(reset = true) }
        } else {
            binding.emptyState.setOnClickListener(null)
        }
    }

    private fun openDetail(book: Book) {
        val intent = Intent(this, DetailActivity::class.java)
        intent.putExtra(DetailActivity.EXTRA_TITLE, book.title)
        intent.putExtra(DetailActivity.EXTRA_COVER, book.coverUrl)
        intent.putExtra(DetailActivity.EXTRA_DESCRIPTION, book.description)
        intent.putExtra(DetailActivity.EXTRA_CATEGORIES, ArrayList(book.categories))
        intent.putExtra(DetailActivity.EXTRA_DATE, book.published)
        intent.putExtra(DetailActivity.EXTRA_POST_URL, book.postUrl)
        intent.putStringArrayListExtra(
            DetailActivity.EXTRA_DOWNLOAD_URLS,
            ArrayList(book.downloadLinks.map { it.url })
        )
        intent.putStringArrayListExtra(
            DetailActivity.EXTRA_DOWNLOAD_LABELS,
            ArrayList(book.downloadLinks.map { it.label })
        )
        startActivity(intent)
    }
}
