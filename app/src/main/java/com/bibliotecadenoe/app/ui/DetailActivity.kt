package com.bibliotecadenoe.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import coil.load
import com.bibliotecadenoe.app.R
import com.bibliotecadenoe.app.databinding.ActivityDetailBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip

class DetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDetailBinding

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

        renderDownloads(downloadUrls, downloadLabels)

        // Long press title to share/open post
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

    private fun renderDownloads(urls: List<String>, labels: List<String>) {
        binding.downloadContainer.removeAllViews()

        if (urls.isEmpty()) {
            binding.noDownloadText.visibility = View.VISIBLE
            return
        }

        binding.noDownloadText.visibility = View.GONE

        urls.forEachIndexed { index, url ->
            val label = labels.getOrNull(index).orEmpty().ifBlank { getString(R.string.download) }
            val button = MaterialButton(this).apply {
                text = label
                icon = ContextCompat.getDrawable(context, android.R.drawable.stat_sys_download)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                setBackgroundColor(ContextCompat.getColor(context, R.color.green_700))
                setTextColor(ContextCompat.getColor(context, R.color.white))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener { openUrl(url) }
            }
            binding.downloadContainer.addView(button)
        }

        // Also show raw link as secondary action (open post) when there is a post url
        val postUrl = intent.getStringExtra(EXTRA_POST_URL).orEmpty()
        if (postUrl.isNotBlank()) {
            val openPost = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.open_in_browser)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener { openUrl(postUrl) }
            }
            binding.downloadContainer.addView(openPost)
        }
    }

    private fun openUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (e: Exception) {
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
