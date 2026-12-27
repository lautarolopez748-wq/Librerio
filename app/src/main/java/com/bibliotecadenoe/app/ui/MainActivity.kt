package com.bibliotecadenoe.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bibliotecadenoe.app.R
import com.bibliotecadenoe.app.data.Book
import com.bibliotecadenoe.app.data.BookRepository
import com.bibliotecadenoe.app.databinding.ActivityMainBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder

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

    private enum class SourceMode { BLOG, ZLIB }
    private var sourceMode: SourceMode = SourceMode.BLOG
    private var selectedZlibMirror: String = ZLIB_MIRRORS.first().second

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
        setupSources()
        setupCategories()
        setupZlibMirrors()
        setupList()
        setupSearch()
        setupRefresh()

        loadBooks(reset = true)
    }

    private fun setupSources() {
        binding.sourceChips.removeAllViews()
        val blogChip = makeChip("Biblioteca de Noe", selected = true)
        blogChip.setOnClickListener {
            selectOnly(binding.sourceChips, blogChip)
            switchSource(SourceMode.BLOG)
        }
        val zlibChip = makeChip("Z-Library", selected = false)
        zlibChip.setOnClickListener {
            selectOnly(binding.sourceChips, zlibChip)
            switchSource(SourceMode.ZLIB)
        }
        binding.sourceChips.addView(blogChip)
        binding.sourceChips.addView(zlibChip)
    }

    private fun switchSource(mode: SourceMode) {
        sourceMode = mode
        if (mode == SourceMode.BLOG) {
            binding.categoryScroll.visibility = View.VISIBLE
            binding.catalogContainer.visibility = View.VISIBLE
            binding.zlibContainer.visibility = View.GONE
            binding.searchInput.hint = getString(R.string.search_hint)
            if (adapter.itemCount == 0 && !isLoading) loadBooks(reset = true)
        } else {
            binding.categoryScroll.visibility = View.GONE
            binding.catalogContainer.visibility = View.GONE
            binding.zlibContainer.visibility = View.VISIBLE
            binding.searchInput.hint = "Buscar en Z-Library…"
        }
    }

    private fun setupZlibMirrors() {
        binding.zlibMirrorContainer.removeAllViews()
        ZLIB_MIRRORS.forEachIndexed { index, (name, url) ->
            val button = MaterialButton(this).apply {
                text = name
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                if (index == 0) {
                    setBackgroundColor(ContextCompat.getColor(context, R.color.green_700))
                    setTextColor(ContextCompat.getColor(context, R.color.white))
                } else {
                    setBackgroundColor(ContextCompat.getColor(context, android.R.color.transparent))
                    setTextColor(ContextCompat.getColor(context, R.color.green_700))
                    strokeWidth = dp(1)
                    strokeColor = ContextCompat.getColorStateList(context, R.color.green_700)
                }
                setOnClickListener {
                    selectedZlibMirror = url
                    updateMirrorButtons()
                    openZlib(url, name)
                }
            }
            button.tag = url
            binding.zlibMirrorContainer.addView(button)
        }
    }

    private fun updateMirrorButtons() {
        for (i in 0 until binding.zlibMirrorContainer.childCount) {
            val v = binding.zlibMirrorContainer.getChildAt(i)
            if (v is MaterialButton) {
                val selected = v.tag == selectedZlibMirror
                if (selected) {
                    v.setBackgroundColor(ContextCompat.getColor(this, R.color.green_700))
                    v.setTextColor(ContextCompat.getColor(this, R.color.white))
                    v.strokeWidth = 0
                } else {
                    v.setBackgroundColor(ContextCompat.getColor(this, android.R.color.transparent))
                    v.setTextColor(ContextCompat.getColor(this, R.color.green_700))
                    v.strokeWidth = dp(1)
                    v.strokeColor = ContextCompat.getColorStateList(this, R.color.green_700)
                }
            }
        }
    }

    private fun openZlib(baseUrl: String, title: String) {
        val query = binding.searchInput.text?.toString()?.trim().orEmpty()
        val target = if (query.isBlank()) {
            baseUrl
        } else {
            baseUrl.trimEnd('/') + "/s/" + URLEncoder.encode(query, "UTF-8")
        }
        val intent = Intent(this, WebViewActivity::class.java)
        intent.putExtra(WebViewActivity.EXTRA_URL, target)
        intent.putExtra(WebViewActivity.EXTRA_TITLE, title)
        startActivity(intent)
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
            if (sourceMode == SourceMode.BLOG && !currentQuery.isNullOrEmpty()) {
                currentQuery = null
                loadBooks(reset = true)
            }
        }
    }

    private fun performSearch() {
        val q = binding.searchInput.text?.toString()?.trim().orEmpty()
        if (sourceMode == SourceMode.ZLIB) {
            if (q.isBlank()) {
                Toast.makeText(this, "Escribí qué libro querés buscar", Toast.LENGTH_SHORT).show()
                return
            }
            val mirrorName = ZLIB_MIRRORS.firstOrNull { it.second == selectedZlibMirror }?.first ?: "Z-Library"
            openZlib(selectedZlibMirror, mirrorName)
            return
        }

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
            if (sourceMode == SourceMode.BLOG) {
                loadBooks(reset = true)
            } else {
                binding.swipeRefresh.isRefreshing = false
            }
        }
    }

    private fun loadBooks(reset: Boolean) {
        if (sourceMode != SourceMode.BLOG) return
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

        loadJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    BookRepository.fetchBooks(
                        query = currentQuery,
                        label = currentLabel,
                        startIndex = nextStartIndex,
                        maxResults = pageSize
                    )
                }

                totalResults = result.totalResults
                if (result.books.isNotEmpty()) {
                    adapter.submitList(result.books, reset = false)
                    nextStartIndex = result.startIndex + result.books.size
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private val ZLIB_MIRRORS = listOf(
            "z-lib.sk" to "https://z-lib.sk/",
            "z-library.sk" to "https://z-library.sk/",
            "z-library.im" to "https://z-library.im/",
            "z-lib.fm" to "https://z-lib.fm/"
        )
    }
}
