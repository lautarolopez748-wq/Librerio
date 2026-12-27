package com.bibliotecadenoe.app.ui

import android.Manifest
import android.app.DownloadManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import com.bibliotecadenoe.app.R
import com.bibliotecadenoe.app.data.DriveFile
import com.bibliotecadenoe.app.data.DriveUtils
import com.bibliotecadenoe.app.databinding.ActivityDetailBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDetailBinding

    private var pendingDownloadUrl: String? = null
    private var pendingDownloadName: String? = null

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
                setChipBackgroundColorResource(R.color.chip_bg)
            }
            binding.detailCategories.addView(chip)
        }

        renderDownloads(downloadUrls, downloadLabels, title, postUrl)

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

        if (urls.isEmpty()) {
            binding.noDownloadText.visibility = View.VISIBLE
            return
        }

        binding.noDownloadText.visibility = View.GONE
        binding.noDownloadText.text = getString(R.string.resolving_links)
        binding.noDownloadText.visibility = View.VISIBLE

        lifecycleScope.launch {
            val resolved = mutableListOf<Pair<String, List<DriveFile>>>()
            val external = mutableListOf<Pair<String, String>>() // url, label

            withContext(Dispatchers.IO) {
                for ((index, url) in urls.withIndex()) {
                    val label = labels.getOrNull(index).orEmpty().ifBlank { getString(R.string.download) }
                    if (DriveUtils.isDriveUrl(url)) {
                        try {
                            val files = DriveUtils.resolve(url)
                            if (files.isNotEmpty()) {
                                resolved.add(label to files)
                            } else {
                                external.add(url to label)
                            }
                        } catch (_: Exception) {
                            // Fallback: if we can at least extract a file id, use it; otherwise open externally
                            val fileId = DriveUtils.extractFileId(url)
                            if (fileId != null && !DriveUtils.isFolderUrl(url)) {
                                resolved.add(label to listOf(DriveFile(fileId, bookTitle.ifBlank { "Libro" }, DriveUtils.directDownloadUrl(fileId))))
                            } else {
                                external.add(url to label)
                            }
                        }
                    } else {
                        external.add(url to label)
                    }
                }
            }

            binding.downloadContainer.removeAllViews()
            binding.noDownloadText.visibility = View.GONE

            var anyButton = false

            for ((sourceLabel, files) in resolved) {
                for (file in files) {
                    val button = MaterialButton(this@DetailActivity).apply {
                        text = if (files.size == 1) "Descargar: ${file.name}" else file.name
                        icon = ContextCompat.getDrawable(context, android.R.drawable.stat_sys_download)
                        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                        setBackgroundColor(ContextCompat.getColor(context, R.color.green_700))
                        setTextColor(ContextCompat.getColor(context, R.color.white))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(8) }
                        setOnClickListener { enqueueDownload(file.downloadUrl, file.name) }
                    }
                    binding.downloadContainer.addView(button)
                    anyButton = true
                }
            }

            for ((url, label) in external) {
                val button = MaterialButton(this@DetailActivity).apply {
                    text = label
                    icon = ContextCompat.getDrawable(context, android.R.drawable.stat_sys_download)
                    iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                    setBackgroundColor(ContextCompat.getColor(context, R.color.green_700))
                    setTextColor(ContextCompat.getColor(context, R.color.white))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                    setOnClickListener { openUrl(url) }
                }
                binding.downloadContainer.addView(button)
                anyButton = true
            }

            if (!anyButton) {
                binding.noDownloadText.text = getString(R.string.no_files_found)
                binding.noDownloadText.visibility = View.VISIBLE
            }

            if (postUrl.isNotBlank()) {
                val openPost = MaterialButton(this@DetailActivity).apply {
                    text = getString(R.string.open_in_browser)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    setBackgroundColor(ContextCompat.getColor(context, android.R.color.transparent))
                    setTextColor(ContextCompat.getColor(context, R.color.green_700))
                    strokeWidth = dp(1)
                    strokeColor = ContextCompat.getColorStateList(context, R.color.green_700)
                    setOnClickListener { openUrl(postUrl) }
                }
                binding.downloadContainer.addView(openPost)
            }
        }
    }

    private fun enqueueDownload(url: String, fileName: String) {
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
            val safeName = sanitizeFileName(fileName)
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(safeName)
                .setDescription("Descargando libro")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)

            // Set MIME type when possible
            val lower = safeName.lowercase()
            when {
                lower.endsWith(".pdf") -> request.setMimeType("application/pdf")
                lower.endsWith(".epub") -> request.setMimeType("application/epub+zip")
                lower.endsWith(".mobi") -> request.setMimeType("application/x-mobipocket-ebook")
            }

            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName)

            val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)

            Toast.makeText(this, getString(R.string.download_started, safeName), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.download_failed) + ": ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun sanitizeFileName(name: String): String {
        var n = name.trim().ifBlank { "libro.pdf" }
        n = n.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (!n.contains('.')) n = "$n.pdf"
        return n
    }

    private fun openUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No se pudo abrir el enlace", Toast.LENGTH_SHORT).show()
        }
    }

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
