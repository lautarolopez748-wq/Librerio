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
import com.bibliotecadenoe.app.data.BookRepository
import com.bibliotecadenoe.app.data.GutenbergRepository
import com.bibliotecadenoe.app.data.LectulandiaRepository
import com.bibliotecadenoe.app.data.UpdateChecker
import com.bibliotecadenoe.app.data.UpdateInfo
import com.bibliotecadenoe.app.data.ZLibRepository
import com.bibliotecadenoe.app.databinding.ActivityMainBinding
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
        applySavedTheme()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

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
        checkForUpdates()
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
                            withTimeoutOrNull(8000) {
                                runCatching { LectulandiaRepository.search(query) }.getOrElse { emptyList() }
                            } ?: emptyList()
                        } else emptyList()
                    }

                    val zlibDeferred = async {
                        if (reset && !query.isNullOrBlank()) {
                            withTimeoutOrNull(8000) {
                                runCatching { ZLibRepository.search(query) }.getOrElse { emptyList() }
                            } ?: emptyList()
                        } else emptyList()
                    }

                    val gutDeferred = async {
                        if (reset && !query.isNullOrBlank()) {
                            withTimeoutOrNull(8000) {
                                runCatching { GutenbergRepository.search(query) }.getOrElse { emptyList() }
                            } ?: emptyList()
                        } else emptyList()
                    }

                    val blog = blogDeferred.await()
                    val lectu = lectuDeferred.await()
                    val zlib = zlibDeferred.await()
                    val gut = gutDeferred.await()

                    val list = mutableListOf<Book>()
                    // When searching, show blog + external results together.
                    if (!query.isNullOrBlank()) {
                        list.addAll(lectu)
                        list.addAll(gut)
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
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
