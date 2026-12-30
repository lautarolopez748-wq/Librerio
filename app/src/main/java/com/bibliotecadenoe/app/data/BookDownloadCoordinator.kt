package com.bibliotecadenoe.app.data

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.UUID

enum class BookDownloadStatus {
    DOWNLOADING,
    COMPLETED,
    VALIDATED,
    FAILED,
    UNSUPPORTED_FORMAT,
    INVALID_SERVER_RESPONSE
}

data class BookDownloadUiState(
    val status: BookDownloadStatus,
    val detail: String? = null,
    val fileName: String? = null
)

data class BookDownloadEvent(
    val url: String,
    val status: BookDownloadStatus,
    val detail: String? = null,
    val fileName: String? = null
)

/**
 * Coordina las descargas de libros usando Android DownloadManager.
 *
 * DownloadManager descarga primero a un archivo temporal privado de la app. Cuando termina,
 * se valida el contenido real; solo si es un libro válido se publica en Descargas con el nombre
 * y MIME correspondientes. Si no es válido, se elimina el temporal y se informa el error.
 */
object BookDownloadCoordinator {

    private const val PREFS_NAME = "librerio_downloads_state"
    private const val KEY_PENDING = "pending_downloads"
    private const val KEY_PUBLISHED = "published_names"
    private const val TEMP_PREFIX = ".librerio-dl-"
    private const val TEMP_SUFFIX = ".part"
    private const val MAX_REMEMBERED_NAMES = 300

    private data class PendingDownload(
        val id: Long,
        val url: String,
        val displayName: String,
        val tempFileName: String
    )

    private data class DownloadInfo(
        val status: Int,
        val reason: Int,
        val mediaType: String?
    )

    private lateinit var appContext: Context
    private lateinit var downloadsDir: File
    private var initialized = false

    private val lock = Any()
    private val publishLock = Any()
    private val pending = linkedMapOf<Long, PendingDownload>()
    private val processingIds = Collections.synchronizedSet(mutableSetOf<Long>())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _states = MutableStateFlow<Map<String, BookDownloadUiState>>(emptyMap())
    val states: StateFlow<Map<String, BookDownloadUiState>> = _states.asStateFlow()

    private val _events = MutableSharedFlow<BookDownloadEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<BookDownloadEvent> = _events.asSharedFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val ids = intent.getLongArrayExtra(DownloadManager.EXTRA_DOWNLOAD_ID) ?: return
            for (id in ids) {
                val isPending = synchronized(lock) { pending.containsKey(id) }
                if (isPending) {
                    scope.launch { checkDownload(id) }
                }
            }
        }
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (initialized) return
            appContext = context.applicationContext
            downloadsDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(appContext.filesDir, "librerio-downloads")
            loadPendingLocked()
            initialized = true
            registerCompletionReceiver()
        }
        scope.launch { reconcileAndCleanup() }
    }

    fun isActive(url: String): Boolean = synchronized(lock) {
        pending.values.any { it.url == url }
    }

    fun enqueue(context: Context, url: String, displayName: String): Long {
        init(context)
        if (isActive(url)) {
            throw IllegalStateException("La descarga ya está en curso")
        }
        val externalDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: throw IOException("Almacenamiento externo no disponible")
        downloadsDir = externalDir

        val safeDisplayName = FileNameResolver.sanitizeFileName(displayName)
        val tempName = "$TEMP_PREFIX${UUID.randomUUID()}$TEMP_SUFFIX"
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(safeDisplayName)
            .setDescription("Descargando en Librerio")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .addRequestHeader("User-Agent", "Mozilla/5.0")
            .setDestinationInExternalFilesDir(appContext, Environment.DIRECTORY_DOWNLOADS, tempName)

        val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val id = synchronized(lock) {
            if (pending.values.any { it.url == url }) {
                throw IllegalStateException("La descarga ya está en curso")
            }
            val newId = dm.enqueue(request)
            if (newId < 0L) throw IOException("DownloadManager rechazó la descarga")
            pending[newId] = PendingDownload(id = newId, url = url, displayName = safeDisplayName, tempFileName = tempName)
            savePendingLocked()
            newId
        }
        _states.update { it + (url to BookDownloadUiState(BookDownloadStatus.DOWNLOADING)) }
        return id
    }

    private fun reconcileAndCleanup() {
        val snapshot = synchronized(lock) { pending.values.toList() }
        for (record in snapshot) {
            checkDownload(record.id)
        }
        synchronized(lock) {
            val activeTemps = pending.values.mapTo(HashSet()) { it.tempFileName }
            runCatching {
                downloadsDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.name.startsWith(TEMP_PREFIX) && file.name.endsWith(TEMP_SUFFIX) &&
                        file.name !in activeTemps
                    ) {
                        file.delete()
                    }
                }
            }
        }
    }

    private fun checkDownload(id: Long) {
        val record = synchronized(lock) { pending[id] } ?: return
        if (!processingIds.add(id)) return
        try {
            val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val info = queryDownload(dm, id)
            if (info == null) {
                fail(record, BookDownloadStatus.FAILED, "No se encontró la descarga")
                return
            }
            when (info.status) {
                DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED -> {
                    setState(record, BookDownloadUiState(BookDownloadStatus.DOWNLOADING))
                }
                DownloadManager.STATUS_SUCCESSFUL -> {
                    setState(record, BookDownloadUiState(BookDownloadStatus.COMPLETED))
                    validateAndPublish(record, info.mediaType)
                }
                DownloadManager.STATUS_FAILED -> {
                    val status = failureStatusForReason(info.reason)
                    fail(record, status, failureDetailForReason(info.reason))
                }
                else -> fail(record, BookDownloadStatus.FAILED, "Estado de descarga desconocido")
            }
        } catch (_: Exception) {
            fail(record, BookDownloadStatus.FAILED, "No se pudo verificar la descarga")
        } finally {
            processingIds.remove(id)
        }
    }

    private fun queryDownload(dm: DownloadManager, id: Long): DownloadInfo? {
        return dm.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            DownloadInfo(
                status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                mediaType = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE))
            )
        }
    }

    private fun validateAndPublish(record: PendingDownload, declaredContentType: String?) {
        val tempFile = File(downloadsDir, record.tempFileName)
        val result = runCatching { BookFileValidator.validate(tempFile, declaredContentType) }
            .getOrElse { BookValidationResult.Corrupted(null, CorruptionReason.TRUNCATED_OR_CORRUPT) }

        when (result) {
            is BookValidationResult.Valid -> {
                val desiredName = FileNameResolver.finalName(record.displayName, result.format)
                val publishedName = runCatching { publish(tempFile, desiredName, result.format) }.getOrNull()
                if (publishedName == null) {
                    fail(record, BookDownloadStatus.FAILED, "No se pudo guardar el archivo en Descargas")
                    return
                }
                finish(record)
                _states.update {
                    it + (record.url to BookDownloadUiState(
                        status = BookDownloadStatus.VALIDATED,
                        detail = result.format.displayName,
                        fileName = publishedName
                    ))
                }
                _events.tryEmit(BookDownloadEvent(
                    url = record.url,
                    status = BookDownloadStatus.VALIDATED,
                    detail = result.format.displayName,
                    fileName = publishedName
                ))
            }
            is BookValidationResult.InvalidServerResponse -> {
                fail(record, BookDownloadStatus.INVALID_SERVER_RESPONSE, result.payload.displayName)
            }
            is BookValidationResult.UnsupportedFormat -> {
                fail(record, BookDownloadStatus.UNSUPPORTED_FORMAT, result.detected.displayName)
            }
            is BookValidationResult.Corrupted -> {
                val detail = when (result.reason) {
                    CorruptionReason.EMPTY -> "archivo vacío"
                    CorruptionReason.TRUNCATED_OR_CORRUPT -> "archivo dañado o incompleto"
                }
                fail(record, BookDownloadStatus.FAILED, detail)
            }
        }
    }

    private fun failureStatusForReason(reason: Int): BookDownloadStatus {
        return when {
            reason == DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> BookDownloadStatus.INVALID_SERVER_RESPONSE
            reason == DownloadManager.ERROR_TOO_MANY_REDIRECTS -> BookDownloadStatus.INVALID_SERVER_RESPONSE
            reason in 400..599 -> BookDownloadStatus.INVALID_SERVER_RESPONSE
            else -> BookDownloadStatus.FAILED
        }
    }

    private fun failureDetailForReason(reason: Int): String {
        return when {
            reason in 400..599 -> "HTTP $reason"
            reason == DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "respuesta HTTP no manejada"
            reason == DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "demasiadas redirecciones"
            reason == DownloadManager.ERROR_FILE_ERROR -> "error al escribir el archivo"
            reason == DownloadManager.ERROR_HTTP_DATA_ERROR -> "error de datos HTTP"
            reason == DownloadManager.ERROR_INSUFFICIENT_SPACE -> "espacio insuficiente"
            reason == DownloadManager.ERROR_DEVICE_NOT_FOUND -> "almacenamiento no disponible"
            reason == DownloadManager.ERROR_CANNOT_RESUME -> "no se pudo reanudar la descarga"
            reason == DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "el archivo ya existe"
            else -> "error de red (${reason})"
        }
    }

    private fun setState(record: PendingDownload, state: BookDownloadUiState) {
        _states.update { it + (record.url to state) }
    }

    private fun fail(record: PendingDownload, status: BookDownloadStatus, detail: String?) {
        finish(record)
        val state = BookDownloadUiState(status = status, detail = detail)
        _states.update { it + (record.url to state) }
        _events.tryEmit(BookDownloadEvent(url = record.url, status = status, detail = detail))
    }

    private fun finish(record: PendingDownload) {
        synchronized(lock) {
            pending.remove(record.id)
            savePendingLocked()
        }
        val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        runCatching { dm.remove(record.id) }
        runCatching { File(downloadsDir, record.tempFileName).delete() }
    }

    private fun publish(tempFile: File, desiredName: String, format: BookFormat): String {
        return synchronized(publishLock) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                publishToMediaStore(tempFile, desiredName, format)
            } else {
                publishToLegacyDownloads(tempFile, desiredName)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publishToMediaStore(tempFile: File, desiredName: String, format: BookFormat): String {
        val resolver = appContext.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val existing = mediaStoreDownloadNames(collection) + rememberedPublishedNames()
        val finalName = FileNameResolver.uniqueName(desiredName, existing)

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, finalName)
            put(MediaStore.Downloads.MIME_TYPE, format.mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("No se pudo crear el archivo en Descargas")
        try {
            resolver.openOutputStream(uri)?.use { output ->
                tempFile.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("No se pudo abrir el archivo en Descargas")
            val completed = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            if (resolver.update(uri, completed, null, null) <= 0) {
                throw IOException("No se pudo finalizar el archivo en Descargas")
            }
            rememberPublishedName(finalName)
            return finalName
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreDownloadNames(collection: Uri): Set<String> {
        val names = mutableSetOf<String>()
        runCatching {
            appContext.contentResolver.query(
                collection,
                arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val index = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    cursor.getString(index)?.let { names.add(it) }
                }
            }
        }
        return names
    }

    @Suppress("DEPRECATION")
    private fun publishToLegacyDownloads(tempFile: File, desiredName: String): String {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!downloads.exists() && !downloads.mkdirs()) {
            throw IOException("No se pudo crear la carpeta Descargas")
        }
        val existing = buildSet {
            downloads.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith(".librerio-publish-") && file.name.endsWith(".tmp")) {
                    file.delete()
                } else {
                    add(file.name)
                }
            }
            addAll(rememberedPublishedNames())
        }
        val finalName = FileNameResolver.uniqueName(desiredName, existing)
        val destination = File(downloads, finalName)
        val staging = File(downloads, ".librerio-publish-${UUID.randomUUID()}.tmp")
        try {
            tempFile.inputStream().use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            }
            if (!staging.renameTo(destination)) {
                throw IOException("No se pudo mover el archivo a Descargas")
            }
            rememberPublishedName(finalName)
            return finalName
        } catch (e: Exception) {
            runCatching { staging.delete() }
            throw e
        }
    }

    private fun rememberedPublishedNames(): Set<String> {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_PUBLISHED, emptySet())?.toSet() ?: emptySet()
    }

    private fun rememberPublishedName(name: String) {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val names = (prefs.getStringSet(KEY_PUBLISHED, emptySet()) ?: emptySet()).toMutableSet()
        names.add(name)
        while (names.size > MAX_REMEMBERED_NAMES) {
            names.remove(names.first())
        }
        prefs.edit().putStringSet(KEY_PUBLISHED, names).apply()
    }

    private fun registerCompletionReceiver() {
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(receiver, filter)
        }
    }

    private fun loadPendingLocked() {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PENDING, null) ?: return
        runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val record = PendingDownload(
                    id = obj.getLong("id"),
                    url = obj.getString("url"),
                    displayName = obj.getString("displayName"),
                    tempFileName = obj.getString("tempFileName")
                )
                pending[record.id] = record
            }
        }.onFailure {
            pending.clear()
            prefs.edit().remove(KEY_PENDING).apply()
        }
    }

    private fun savePendingLocked() {
        if (!initialized) return
        val array = JSONArray()
        for (record in pending.values) {
            array.put(JSONObject().apply {
                put("id", record.id)
                put("url", record.url)
                put("displayName", record.displayName)
                put("tempFileName", record.tempFileName)
            })
        }
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING, array.toString())
            .apply()
    }
}
