package com.bibliotecadenoe.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import com.bibliotecadenoe.app.R
import com.bibliotecadenoe.app.data.BookDownloadCoordinator
import com.bibliotecadenoe.app.data.BookDownloadStatus
import com.bibliotecadenoe.app.data.BookDownloadUiState
import com.bibliotecadenoe.app.data.DriveFile
import com.bibliotecadenoe.app.data.DriveUtils
import com.bibliotecadenoe.app.data.FileNameResolver
import com.bibliotecadenoe.app.data.LectulandiaRepository
import com.bibliotecadenoe.app.databinding.ActivityDetailBinding
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDetailBinding

    private var pendingDownloadUrl: String? = null
    private var pendingDownloadName: String? = null

    private data class FileRowViews(
        val nameView: TextView,
        val iconView: TextView,
        val statusView: TextView
    )

    private val rowViews = mutableMapOf<String, FileRowViews>()
    private var latestDownloadStates: Map<String, BookDownloadUiState> = emptyMap()

    private val requestStoragePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val url = pendingDownloadUrl
        val name = pendingDownloadName
        pendingDownloadUrl = null
        pendingDownloadName = null
        if (granted && url != null && name != null) {
            startDownload(url, name)
        } else if (!granted) {
            Toast.makeText(this, R.string.storage_permission, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val cover = intent.getStringExtra(EXTRA_COVER).orEmpty()
        val description = intent.getStringExtra(EXTRA_DESCRIPTION).orEmpty()
        val date = intent.getStringExtra(EXTRA_DATE).orEmpty()
        val postUrl = intent.getStringExtra(EXTRA_POST_URL).orEmpty()
        val categories = intent.getStringArrayListExtra(EXTRA_CATEGORIES) ?: arrayListOf()
        val downloadUrls = intent.getStringArrayListExtra(EXTRA_DOWNLOAD_URLS) ?: arrayListOf()
        val downloadLabels = intent.getStringArrayListExtra(EXTRA_DOWNLOAD_LABELS) ?: arrayListOf()

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = title.ifBlank { getString(R.string.app_name) }
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        binding.detailTitle.text = title
        binding.detailMeta.text = date
        binding.detailDescription.text = description.ifBlank { "Sin descripción disponible." }

        binding.detailCover.load(cover) {
            crossfade(true)
            placeholder(R.drawable.cover_placeholder)
            error(R.drawable.cover_placeholder)
        }

        binding.detailCategories.removeAllViews()
        for (cat in categories) {
            val chip = Chip(this).apply {
                text = cat
                isClickable = false
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.chip_bg))
                setTextColor(ContextCompat.getColor(context, R.color.green_900))
            }
            binding.detailCategories.addView(chip)
        }

        observeDownloads()
        renderDownloads(downloadUrls, downloadLabels, title, postUrl)

        val currentBook = com.bibliotecadenoe.app.data.Book(
            id = postUrl.substringAfterLast('/').removeSuffix(".html"),
            title = title,
            author = "",
            coverUrl = cover,
            description = description,
            downloadLinks = downloadUrls.mapIndexed { i, u ->
                com.bibliotecadenoe.app.data.DownloadLink(u, downloadLabels.getOrNull(i).orEmpty())
            },
            categories = categories,
            published = date,
            postUrl = postUrl
        )
        fun refreshFav() {
            val fav = com.bibliotecadenoe.app.data.FavoritesStore.isFavorite(this, currentBook)
            binding.favoriteButton.text = if (fav) "Quitar de mi estantería" else "Guardar en mi estantería"
        }
        refreshFav()
        binding.favoriteButton.setOnClickListener {
            val nowFav = com.bibliotecadenoe.app.data.FavoritesStore.toggle(this, currentBook)
            refreshFav()
            android.widget.Toast.makeText(
                this,
                if (nowFav) "Guardado en tu estantería" else "Quitado de tu estantería",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }

        binding.detailTitle.setOnLongClickListener {
            if (postUrl.isNotBlank()) {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, title)
                    putExtra(Intent.EXTRA_TEXT, "$title\n$postUrl")
                }
                startActivity(Intent.createChooser(share, getString(R.string.share)))
                true
            } else false
        }
    }

    private fun renderDownloads(urls: List<String>, labels: List<String>, bookTitle: String, postUrl: String) {
        binding.downloadContainer.removeAllViews()
        rowViews.clear()

        if (urls.isEmpty() && postUrl.contains("lectulandia.com")) {
            resolveLectulandia(postUrl, bookTitle)
            return
        }
        if (urls.isEmpty() && isZlibUrl(postUrl)) {
            resolveZlib(postUrl, bookTitle)
            return
        }

        if (urls.isEmpty()) {
            binding.noDownloadText.text = getString(R.string.no_download)
            binding.noDownloadText.visibility = View.VISIBLE
            return
        }

        binding.downloadProgress.visibility = View.VISIBLE
        binding.noDownloadText.text = getString(R.string.resolving_links)
        binding.noDownloadText.visibility = View.VISIBLE

        lifecycleScope.launch {
            val files = mutableListOf<DriveFile>()

            withContext(Dispatchers.IO) {
                for ((index, url) in urls.withIndex()) {
                    val label = labels.getOrNull(index).orEmpty().ifBlank { bookTitle.ifBlank { "Libro" } }
                    collectResolvedFiles(url, label, bookTitle, files)
                }
            }

            showResolvedFiles(files)
        }
    }

    private fun resolveLectulandia(postUrl: String, bookTitle: String) {
        binding.downloadProgress.visibility = View.VISIBLE
        binding.noDownloadText.text = getString(R.string.resolving_links)
        binding.noDownloadText.visibility = View.VISIBLE

        lifecycleScope.launch {
            val files = mutableListOf<DriveFile>()
            try {
                val detail = withContext(Dispatchers.IO) { LectulandiaRepository.fetchBookDetail(postUrl) }
                if (detail.description.isNotBlank()) {
                    binding.detailDescription.text = detail.description
                }
                if (detail.coverUrl.isNotBlank()) {
                    binding.detailCover.load(detail.coverUrl) {
                        crossfade(true)
                        placeholder(R.drawable.cover_placeholder)
                        error(R.drawable.cover_placeholder)
                    }
                }
                withContext(Dispatchers.IO) {
                    for (link in detail.downloadLinks) {
                        collectResolvedFiles(link.url, link.label, bookTitle, files)
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
                // fall through to empty state
            }
            showResolvedFiles(files)
        }
    }

    private fun resolveZlib(postUrl: String, bookTitle: String) {
        binding.downloadProgress.visibility = View.VISIBLE
        binding.noDownloadText.text = getString(R.string.resolving_links)
        binding.noDownloadText.visibility = View.VISIBLE

        lifecycleScope.launch {
            val files = mutableListOf<DriveFile>()
            try {
                val detail = withContext(Dispatchers.IO) { com.bibliotecadenoe.app.data.ZLibRepository.fetchBookDetail(postUrl) }
                if (detail.description.isNotBlank()) {
                    binding.detailDescription.text = detail.description
                }
                if (detail.coverUrl.isNotBlank()) {
                    binding.detailCover.load(detail.coverUrl) {
                        crossfade(true)
                        placeholder(R.drawable.cover_placeholder)
                        error(R.drawable.cover_placeholder)
                    }
                }
                withContext(Dispatchers.IO) {
                    for (link in detail.downloadLinks) {
                        collectResolvedFiles(link.url, link.label, bookTitle, files)
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
            }
            showResolvedFiles(files)
        }
    }

    private fun isZlibUrl(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("z-lib") || u.contains("z-library") || u.contains("zlib")
    }

    private fun collectResolvedFiles(url: String, label: String, bookTitle: String, out: MutableList<DriveFile>) {
        if (DriveUtils.isDriveUrl(url)) {
            try {
                val resolved = DriveUtils.resolve(url)
                if (resolved.isNotEmpty()) {
                    out.addAll(resolved)
                    return
                }
                val fileId = DriveUtils.extractFileId(url)
                if (fileId != null) {
                    out.add(DriveFile(fileId, label, DriveUtils.directDownloadUrl(fileId)))
                    return
                }
            } catch (_: Exception) {
                val fileId = DriveUtils.extractFileId(url)
                if (fileId != null && !DriveUtils.isFolderUrl(url)) {
                    out.add(DriveFile(fileId, label, DriveUtils.directDownloadUrl(fileId)))
                    return
                }
            }
        }

        // Direct/other URL: download directly in-app.
        val name = guessFileName(url, label, bookTitle)
        out.add(DriveFile(id = url, name = name, downloadUrl = url))
    }

    private fun showResolvedFiles(files: List<DriveFile>) {
        binding.downloadProgress.visibility = View.GONE
        binding.downloadContainer.removeAllViews()
        rowViews.clear()

        if (files.isEmpty()) {
            binding.noDownloadText.text = getString(R.string.no_files_found)
            binding.noDownloadText.visibility = View.VISIBLE
            return
        }

        binding.noDownloadText.visibility = View.GONE
        val unique = files.distinctBy { it.downloadUrl }
        for (file in unique) {
            binding.downloadContainer.addView(createFileRow(file))
        }
    }

    private fun createFileRow(file: DriveFile): View {
        val context = this

        val card = MaterialCardView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = ContextCompat.getColor(context, R.color.green_100)
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.mint_50))
            isClickable = true
            isFocusable = true
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        val iconBox = TextView(context).apply {
            text = badgeText(file.name)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ContextCompat.getColor(context, R.color.white))
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, R.drawable.badge_bg)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(10)
            }
        }

        val nameView = TextView(context).apply {
            text = file.name
            textSize = 14f
            setTextColor(ContextCompat.getColor(context, R.color.black))
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 3
        }

        val hintView = TextView(context).apply {
            text = context.getString(R.string.tap_to_download)
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        }

        textCol.addView(nameView)
        textCol.addView(hintView)

        val action = TextView(context).apply {
            text = "↓"
            textSize = 20f
            setTextColor(ContextCompat.getColor(context, R.color.green_700))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        }

        row.addView(iconBox)
        row.addView(textCol)
        row.addView(action)
        card.addView(row)

        rowViews[file.downloadUrl] = FileRowViews(
            nameView = nameView,
            iconView = iconBox,
            statusView = hintView
        )
        bindRow(file.downloadUrl)

        card.setOnClickListener { enqueueDownload(file.downloadUrl, file.name) }
        return card
    }

    private fun observeDownloads() {
        BookDownloadCoordinator.init(applicationContext)
        lifecycleScope.launch {
            BookDownloadCoordinator.states.collect { states ->
                latestDownloadStates = states
                rowViews.keys.toList().forEach { url -> bindRow(url) }
            }
        }
        lifecycleScope.launch {
            BookDownloadCoordinator.events.collect { event ->
                val message = statusMessage(
                    BookDownloadUiState(event.status, event.detail, event.fileName)
                )
                Toast.makeText(this@DetailActivity, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun bindRow(url: String) {
        val views = rowViews[url] ?: return
        val state = latestDownloadStates[url]
        views.statusView.text = statusMessage(state)
        views.statusView.setTextColor(ContextCompat.getColor(this, statusColor(state)))
        if (state?.status == BookDownloadStatus.VALIDATED && !state.fileName.isNullOrBlank()) {
            views.nameView.text = state.fileName
            views.iconView.text = badgeText(state.fileName)
        }
    }

    private fun statusMessage(state: BookDownloadUiState?): String {
        if (state == null) return getString(R.string.tap_to_download)
        val detail = state.detail?.takeIf { it.isNotBlank() }
        return when (state.status) {
            BookDownloadStatus.DOWNLOADING -> getString(R.string.download_state_downloading)
            BookDownloadStatus.COMPLETED -> getString(R.string.download_state_completed)
            BookDownloadStatus.VALIDATED -> getString(
                R.string.download_state_validated,
                state.fileName ?: FileNameResolver.sanitizeFileName("")
            )
            BookDownloadStatus.FAILED -> if (detail != null) {
                getString(R.string.download_state_failed_detail, detail)
            } else {
                getString(R.string.download_state_failed)
            }
            BookDownloadStatus.UNSUPPORTED_FORMAT -> if (detail != null) {
                getString(R.string.download_state_unsupported_detail, detail)
            } else {
                getString(R.string.download_state_unsupported)
            }
            BookDownloadStatus.INVALID_SERVER_RESPONSE -> if (detail != null) {
                getString(R.string.download_state_invalid_response_detail, detail)
            } else {
                getString(R.string.download_state_invalid_response)
            }
        }
    }

    private fun statusColor(state: BookDownloadUiState?): Int {
        return when (state?.status) {
            BookDownloadStatus.VALIDATED -> R.color.green_700
            BookDownloadStatus.FAILED,
            BookDownloadStatus.UNSUPPORTED_FORMAT,
            BookDownloadStatus.INVALID_SERVER_RESPONSE -> R.color.accent
            else -> R.color.text_secondary
        }
    }

    private fun badgeText(name: String): String {
        val ext = name.substringAfterLast('.', "").uppercase()
        return if (ext == "PDF" || ext == "EPUB" || ext == "MOBI") ext else "LIB"
    }

    private fun enqueueDownload(url: String, fileName: String) {
        if (BookDownloadCoordinator.isActive(url)) {
            Toast.makeText(this, R.string.download_in_progress, Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingDownloadUrl = url
                pendingDownloadName = fileName
                requestStoragePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }
        startDownload(url, fileName)
    }

    private fun startDownload(url: String, fileName: String) {
        try {
            if (BookDownloadCoordinator.isActive(url)) {
                Toast.makeText(this, R.string.download_in_progress, Toast.LENGTH_SHORT).show()
                return
            }
            val displayName = FileNameResolver.sanitizeFileName(fileName)
            BookDownloadCoordinator.enqueue(applicationContext, url, displayName)
            Toast.makeText(this, getString(R.string.download_started, displayName), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.download_failed) + ": ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun guessFileName(url: String, label: String, bookTitle: String): String =
        FileNameResolver.suggestDisplayName(url, label, bookTitle)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_COVER = "extra_cover"
        const val EXTRA_DESCRIPTION = "extra_description"
        const val EXTRA_CATEGORIES = "extra_categories"
        const val EXTRA_DATE = "extra_date"
        const val EXTRA_POST_URL = "extra_post_url"
        const val EXTRA_DOWNLOAD_URLS = "extra_download_urls"
        const val EXTRA_DOWNLOAD_LABELS = "extra_download_labels"
    }
}
