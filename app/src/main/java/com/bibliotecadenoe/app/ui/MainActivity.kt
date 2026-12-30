package com.bibliotecadenoe.app.ui

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.FileProvider
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bibliotecadenoe.app.BuildConfig
import com.bibliotecadenoe.app.R
import com.bibliotecadenoe.app.data.Book
import com.bibliotecadenoe.app.data.BookDeduplicator
import com.bibliotecadenoe.app.data.BookDownloadCoordinator
import com.bibliotecadenoe.app.data.BookRepository
import com.bibliotecadenoe.app.data.SearchCriteria
import com.bibliotecadenoe.app.data.SearchEngine
import com.bibliotecadenoe.app.data.SearchNormalizer
import com.bibliotecadenoe.app.data.SearchSnapshot
import com.bibliotecadenoe.app.data.SearchSource
import com.bibliotecadenoe.app.data.SourceStatus
import com.bibliotecadenoe.app.data.UpdateChecker
import com.bibliotecadenoe.app.data.UpdateInfo
import com.bibliotecadenoe.app.data.createDefaultSearchEngine
import com.bibliotecadenoe.app.data.shouldSkipSearchRequest
import com.bibliotecadenoe.app.databinding.ActivityMainBinding
import com.google.android.material.chip.Chip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: BookAdapter
    private lateinit var shelfAdapter: BookAdapter

    private var currentQuery: String? = null
    private var currentLabel: String? = null
    private var nextStartIndex: Int = 1
    private var totalResults: Int = 0
    private var isLoading = false
    private var loadJob: Job? = null
    private var pendingUpdate: UpdateInfo? = null

    private var requestGeneration: Long = 0L
    private var lastRequestedCriteria: SearchCriteria? = null
    private var lastResetSucceeded = false
    private var currentSnapshot: SearchSnapshot? = null

    private val pageSize = 20
    private val searchEngine: SearchEngine by lazy { createDefaultSearchEngine() }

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
        applySavedTheme()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BookDownloadCoordinator.init(applicationContext)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        supportActionBar?.title = ""
        setupCategories()
        setupList()
        setupShelf()
        setupSearch()
        setupRefresh()
        setupBottomNav()

        loadBooks(reset = true)
        checkForUpdates()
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
            if (currentQuery != null) {
                currentQuery = null
                requestReset()
            }
        }
    }

    private fun performSearch() {
        val rawText = binding.searchInput.text?.toString().orEmpty()
        val normalized = SearchNormalizer.normalizeQuery(rawText)
        val display = normalized.orEmpty()
        if (display != rawText) {
            binding.searchInput.setText(display)
            binding.searchInput.setSelection(display.length)
        }
        currentQuery = normalized
        requestReset()
        checkForUpdates()
    }

    private fun setupCategories() {
        binding.categoryChips.removeAllViews()

        val allChip = makeChip(getString(R.string.all), selected = true)
        allChip.setOnClickListener {
            selectOnly(binding.categoryChips, allChip)
            currentLabel = null
            requestReset()
        }
        binding.categoryChips.addView(allChip)

        for (cat in defaultCategories) {
            val chip = makeChip(cat, selected = false)
            chip.setOnClickListener {
                selectOnly(binding.categoryChips, chip)
                currentLabel = cat
                requestReset()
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
            requestReset(force = true)
        }
    }

    private fun loadBooks(reset: Boolean) {
        if (reset) {
            startResetLoad(SearchCriteria(currentQuery, currentLabel).normalized())
        } else {
            loadNextPage()
        }
    }

    /**
     * Reloads the first page unless the same normalized request is already loading or already
     * produced a usable result. Pull-to-refresh and taps on the retry state force a new request.
     */
    private fun requestReset(force: Boolean = false) {
        val criteria = SearchCriteria(currentQuery, currentLabel).normalized()
        currentQuery = criteria.query
        currentLabel = criteria.label
        if (shouldSkipSearchRequest(
                criteria = criteria,
                lastRequested = lastRequestedCriteria,
                force = force,
                isLoading = isLoading,
                lastRequestSucceeded = lastResetSucceeded
            )
        ) {
            return
        }
        startResetLoad(criteria)
    }

    private fun startResetLoad(criteria: SearchCriteria) {
        val generation = ++requestGeneration
        loadJob?.cancel()
        loadJob = null
        isLoading = true
        lastRequestedCriteria = criteria
        lastResetSucceeded = false
        currentSnapshot = null
        nextStartIndex = 1
        totalResults = 0

        adapter.clear()
        showEmpty(false)

        val initialStatus = if (criteria.query == null) {
            getString(R.string.loading_catalog)
        } else {
            getString(R.string.searching_sources, sourceCountLabel(SearchSource.SEARCH_ORDER.size))
        }
        binding.searchStatus.text = initialStatus
        binding.searchStatus.visibility = View.VISIBLE
        binding.progressBar.visibility = if (binding.swipeRefresh.isRefreshing) View.GONE else View.VISIBLE

        loadJob = lifecycleScope.launch {
            try {
                val finalSnapshot = searchEngine.search(criteria) { snapshot ->
                    if (generation == requestGeneration) {
                        applySnapshot(snapshot)
                    }
                }
                if (generation != requestGeneration) return@launch
                applySnapshot(finalSnapshot)
                lastResetSucceeded = finalSnapshot.hasSuccessfulSource
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == requestGeneration) {
                    binding.searchStatus.visibility = View.GONE
                    showEmpty(true, getString(R.string.error_loading) + "\n\n" + (e.message ?: ""))
                }
            } finally {
                if (generation == requestGeneration) {
                    isLoading = false
                    binding.progressBar.visibility = View.GONE
                    binding.swipeRefresh.isRefreshing = false
                }
            }
        }
    }

    private fun applySnapshot(snapshot: SearchSnapshot) {
        currentSnapshot = snapshot

        val blogOutcome = snapshot.blogOutcome
        if (blogOutcome?.status == SourceStatus.SUCCESS) {
            totalResults = blogOutcome.totalResults ?: 0
            nextStartIndex = if (blogOutcome.books.isEmpty()) {
                Int.MAX_VALUE
            } else {
                (blogOutcome.startIndex ?: 1) + blogOutcome.books.size
            }
        } else {
            totalResults = 0
            nextStartIndex = Int.MAX_VALUE
        }

        adapter.submitList(snapshot.results, reset = true)
        renderSearchStatus(snapshot)

        if (snapshot.isComplete) {
            binding.progressBar.visibility = View.GONE
            renderCompletedState(snapshot)
        } else {
            showEmpty(false)
            val showCenterProgress = snapshot.results.isEmpty() && !binding.swipeRefresh.isRefreshing
            binding.progressBar.visibility = if (showCenterProgress) View.VISIBLE else View.GONE
        }
    }

    private fun renderSearchStatus(snapshot: SearchSnapshot) {
        val text = when {
            !snapshot.isComplete -> when {
                snapshot.results.isNotEmpty() -> getString(
                    R.string.showing_partial_results,
                    sourceCountLabel(snapshot.pendingSources.size)
                )
                snapshot.criteria.query == null -> getString(R.string.loading_catalog)
                snapshot.completedCount > 0 -> getString(
                    R.string.searching_sources_progress,
                    snapshot.completedCount,
                    snapshot.sourceOrder.size
                )
                else -> getString(
                    R.string.searching_sources,
                    sourceCountLabel(snapshot.sourceOrder.size)
                )
            }
            snapshot.failedSources.isNotEmpty() && snapshot.results.isNotEmpty() ->
                getString(R.string.partial_results_missing, unavailableNames(snapshot))
            snapshot.failedSources.isNotEmpty() && snapshot.hasSuccessfulSource ->
                getString(R.string.sources_missing, unavailableNames(snapshot))
            else -> ""
        }
        binding.searchStatus.text = text
        binding.searchStatus.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
    }

    private fun renderCompletedState(snapshot: SearchSnapshot) {
        if (snapshot.results.isNotEmpty()) {
            showEmpty(false)
            return
        }
        val message = when {
            !snapshot.hasSuccessfulSource -> {
                val details = snapshot.sourceOrder
                    .mapNotNull { snapshot.outcomes[it] }
                    .filter { it.status != SourceStatus.SUCCESS }
                    .joinToString("\n") { outcome ->
                        val reason = if (outcome.status == SourceStatus.TIMED_OUT) {
                            getString(R.string.error_timeout)
                        } else {
                            outcome.errorMessage?.takeIf { it.isNotBlank() }
                                ?: getString(R.string.error_unknown)
                        }
                        "${outcome.source.displayName}: $reason"
                    }
                getString(R.string.error_loading) + if (details.isBlank()) "" else "\n\n$details"
            }
            snapshot.failedSources.isNotEmpty() -> getString(R.string.no_results_partial)
            else -> getString(R.string.no_results)
        }
        showEmpty(true, message)
    }

    private fun sourceCountLabel(count: Int): String =
        if (count == 1) getString(R.string.one_source) else getString(R.string.many_sources, count)

    private fun unavailableNames(snapshot: SearchSnapshot): String =
        snapshot.failedSources.joinToString(", ") { it.displayName }

    private fun loadNextPage() {
        if (isLoading) return
        if (nextStartIndex > totalResults) return

        val generation = requestGeneration
        val query = currentQuery
        val label = currentLabel
        val startIndex = nextStartIndex

        isLoading = true
        binding.searchStatus.text = getString(R.string.loading_more)
        binding.searchStatus.visibility = View.VISIBLE

        loadJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    BookRepository.fetchBooks(
                        query = query,
                        label = label,
                        startIndex = startIndex,
                        maxResults = pageSize
                    )
                }
                if (generation != requestGeneration) return@launch

                totalResults = result.totalResults
                nextStartIndex = if (result.books.isEmpty()) {
                    Int.MAX_VALUE
                } else {
                    result.startIndex + result.books.size
                }

                val merged = BookDeduplicator.appendUnique(adapter.getItems(), result.books)
                adapter.submitList(merged, reset = true)
                binding.progressBar.visibility = View.GONE
                currentSnapshot?.let { renderSearchStatus(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == requestGeneration) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(
                            R.string.error_loading_more,
                            e.message ?: getString(R.string.error_unknown)
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                    currentSnapshot?.let { renderSearchStatus(it) }
                }
            } finally {
                if (generation == requestGeneration) {
                    isLoading = false
                    binding.progressBar.visibility = View.GONE
                    binding.swipeRefresh.isRefreshing = false
                }
            }
        }
    }

    private fun showEmpty(show: Boolean, message: String = "") {
        binding.emptyState.visibility = if (show) View.VISIBLE else View.GONE
        binding.emptyText.text = message
        if (show && adapter.itemCount == 0) {
            binding.emptyState.setOnClickListener { requestReset(force = true) }
        } else {
            binding.emptyState.setOnClickListener(null)
        }
    }

    private fun checkForUpdates() {
        lifecycleScope.launch {
            val update = withContext(Dispatchers.IO) {
                runCatching { UpdateChecker.check(BuildConfig.VERSION_CODE) }.getOrNull()
            } ?: return@launch

            AlertDialog.Builder(this@MainActivity)
                .setTitle("Actualización disponible")
                .setMessage("Hay una nueva versión de Librerio (${update.versionName}).\n\n¿Querés actualizar ahora?")
                .setPositiveButton("Actualizar") { _, _ -> startUpdate(update) }
                .setNegativeButton("Más tarde", null)
                .show()
        }
    }

    private fun startUpdate(update: UpdateInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingUpdate = update
            Toast.makeText(this, "Permití instalar apps desconocidas para actualizar Librerio", Toast.LENGTH_LONG).show()
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                Toast.makeText(this, "No se pudo abrir la configuración de permisos", Toast.LENGTH_LONG).show()
            }
            return
        }
        downloadAndInstallUpdate(update)
    }

    private fun downloadAndInstallUpdate(update: UpdateInfo) {
        try {
            val fileName = "Librerio-update-${update.versionName}.apk"
            val destination = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
            if (destination.exists()) destination.delete()

            val request = DownloadManager.Request(Uri.parse(update.downloadUrl))
                .setTitle("Actualizando Librerio")
                .setDescription("Descargando versión ${update.versionName}")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, fileName)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)

            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val downloadId = dm.enqueue(request)
            Toast.makeText(this, "Descargando actualización...", Toast.LENGTH_SHORT).show()

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: return
                    if (id != downloadId) return
                    runCatching { unregisterReceiver(this) }
                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    val successful = dm.query(DownloadManager.Query().setFilterById(downloadId))?.use { cursor ->
                        cursor.moveToFirst() &&
                            cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
                    } ?: false
                    if (successful) {
                        installApk(destination)
                    } else {
                        Toast.makeText(this@MainActivity, "No se pudo descargar la actualización", Toast.LENGTH_LONG).show()
                    }
                }
            }

            val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo actualizar: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun installApk(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo abrir el instalador: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun setupShelf() {
        shelfAdapter = BookAdapter { book -> openDetail(book) }
        binding.recyclerShelf.layoutManager = LinearLayoutManager(this)
        binding.recyclerShelf.adapter = shelfAdapter
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_search -> {
                    showSearchSection()
                    true
                }
                R.id.nav_shelf -> {
                    showShelfSection()
                    true
                }
                else -> false
            }
        }
        binding.bottomNav.selectedItemId = R.id.nav_search
    }

    private fun showSearchSection() {
        binding.searchSection.visibility = View.VISIBLE
        binding.shelfSection.visibility = View.GONE
    }

    private fun showShelfSection() {
        binding.searchSection.visibility = View.GONE
        binding.shelfSection.visibility = View.VISIBLE
        loadShelf()
    }

    private fun loadShelf() {
        val favs = com.bibliotecadenoe.app.data.FavoritesStore.all(this)
        shelfAdapter.clear()
        shelfAdapter.submitList(favs, reset = true)
        binding.shelfEmpty.visibility = if (favs.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onResume() {
        super.onResume()
        if (binding.shelfSection.visibility == View.VISIBLE) {
            loadShelf()
        }
        val pending = pendingUpdate
        if (pending != null && (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls())) {
            pendingUpdate = null
            downloadAndInstallUpdate(pending)
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        val isDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        menu.findItem(R.id.action_theme)?.setIcon(if (isDark) R.drawable.ic_sun else R.drawable.ic_moon)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_theme -> {
                toggleTheme()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun applySavedTheme() {
        val prefs = getSharedPreferences("librerio_prefs", Context.MODE_PRIVATE)
        when (prefs.getString("theme_mode", "system")) {
            "dark" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
            "light" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            else -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        }
    }

    private fun toggleTheme() {
        val prefs = getSharedPreferences("librerio_prefs", Context.MODE_PRIVATE)
        val current = prefs.getString("theme_mode", "system")
        val isDarkNow = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val next = if (isDarkNow) "light" else "dark"
        prefs.edit().putString("theme_mode", next).apply()
        applySavedTheme()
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
