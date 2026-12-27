package com.bibliotecadenoe.app.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val downloadUrl: String,
    val releaseName: String
)

object UpdateChecker {
    private const val LATEST_URL =
        "https://api.github.com/repos/lautarolopez748-wq/Librerio/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun check(currentVersionCode: Int): UpdateInfo? {
        val req = Request.Builder()
            .url(LATEST_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Librerio-App")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            val json = JSONObject(body)
            val releaseBody = json.optString("body", "")
            val releaseName = json.optString("name", "Nueva versión")

            val remoteCode = Regex("""versionCode:\s*(\d+)""").find(releaseBody)
                ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return null
            val remoteName = Regex("""versionName:\s*([0-9.]+)""").find(releaseBody)
                ?.groupValues?.getOrNull(1) ?: "1.0.$remoteCode"

            if (remoteCode <= currentVersionCode) return null

            val assets = json.optJSONArray("assets") ?: return null
            var apkUrl = ""
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "")
                val url = asset.optString("browser_download_url", "")
                if (name.endsWith(".apk") && url.isNotBlank()) {
                    apkUrl = url
                    break
                }
            }
            if (apkUrl.isBlank()) return null

            return UpdateInfo(
                versionCode = remoteCode,
                versionName = remoteName,
                downloadUrl = apkUrl,
                releaseName = releaseName
            )
        }
    }
}