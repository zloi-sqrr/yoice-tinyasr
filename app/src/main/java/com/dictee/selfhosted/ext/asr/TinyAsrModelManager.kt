package com.dictee.selfhosted.ext.asr

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext

class TinyAsrModelManager(private val context: Context) {

    companion object {
        private const val TAG = "TinyAsrModelManager"
        private const val MODEL_DIR_NAME = "tinyasr-model"
        private const val MANIFEST_FILE_NAME = "models-manifest.json"
        private const val BUFFER_SIZE = 64 * 1024
    }

    data class ManifestFile(
        val remoteName: String,
        val localName: String,
        val compressed: Boolean,
        val sizeBytes: Long,
        val sha256Compressed: String,
        val sha256Uncompressed: String,
        val required: Boolean
    )

    data class ManifestInfo(
        val manifestVersion: Int,
        val updatedAt: String,
        val id: String,
        val version: String,
        val displayName: String,
        val baseUrl: String,
        val files: List<ManifestFile>
    )

    sealed class ModelDownloadState {
        object NotStarted : ModelDownloadState()
        data class Downloading(val progress: Int, val fileName: String) : ModelDownloadState()
        data class Extracting(val fileName: String) : ModelDownloadState()
        data class Copying(val progress: Int) : ModelDownloadState()
        object Ready : ModelDownloadState()
        data class Error(val message: String) : ModelDownloadState()
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _downloadState = MutableStateFlow<ModelDownloadState>(ModelDownloadState.NotStarted)
    val downloadState: StateFlow<ModelDownloadState> = _downloadState.asStateFlow()

    @Volatile
    private var cachedManifest: ManifestInfo? = null

    init {
        checkModelStatus()
    }

    fun getModelDir(): File = File(context.filesDir, MODEL_DIR_NAME)

    fun getModelInfo(): ManifestInfo {
        cachedManifest?.let { return it }
        return synchronized(this) {
            cachedManifest ?: loadManifest().also { cachedManifest = it }
        }
    }

    fun checkModelStatus() {
        val current = _downloadState.value
        if (current is ModelDownloadState.Downloading ||
            current is ModelDownloadState.Extracting ||
            current is ModelDownloadState.Copying
        ) {
            return
        }
        _downloadState.value = if (isModelReady()) {
            ModelDownloadState.Ready
        } else {
            ModelDownloadState.NotStarted
        }
    }

    fun isModelReady(): Boolean {
        val modelDir = getModelDir()
        if (!modelDir.isDirectory) return false
        val manifest = runCatching { getModelInfo() }.getOrNull() ?: return false
        val requiredFiles = manifest.files.filter { it.required }
        if (requiredFiles.isEmpty()) return false
        return requiredFiles.all { spec ->
            val file = File(modelDir, spec.localName)
            file.isFile && file.length() > 0L
        }
    }

    fun getTotalInstalledSizeBytes(): Long {
        val modelDir = getModelDir()
        if (!modelDir.isDirectory) return 0L
        return modelDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sumOf { it.length() }
            ?: 0L
    }

    suspend fun downloadModel() = withContext(Dispatchers.IO) {
        val modelDir = getModelDir()
        if (!modelDir.exists() && !modelDir.mkdirs()) {
            _downloadState.value = ModelDownloadState.Error("Не удалось создать папку для модели TinyASR")
            return@withContext
        }

        val manifest = try {
            loadManifest().also { cachedManifest = it }
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка чтения манифеста моделей", e)
            _downloadState.value = ModelDownloadState.Error("Не удалось прочитать манифест моделей")
            return@withContext
        }

        val baseUrl = manifest.baseUrl.trimEnd('/')
        var currentFileName = ""

        try {
            for (spec in manifest.files) {
                coroutineContext.ensureActive()
                currentFileName = spec.remoteName
                val finalFile = File(modelDir, spec.localName)

                if (finalFile.isFile && finalFile.length() > 0L &&
                    (spec.sha256Uncompressed.isBlank() || verifySha256(finalFile, spec.sha256Uncompressed))
                ) {
                    Log.i(TAG, "Файл ${spec.localName} уже загружен и проверен")
                    continue
                }

                val url = "$baseUrl/${spec.remoteName}"
                val downloadTemp = File(modelDir, "${spec.localName}.download.tmp")
                val extractTemp = File(modelDir, "${spec.localName}.tmp")
                try {
                    _downloadState.value = ModelDownloadState.Downloading(0, spec.remoteName)
                    downloadFile(url, downloadTemp, spec)

                    if (spec.compressed) {
                        if (spec.sha256Compressed.isNotBlank() &&
                            !verifySha256(downloadTemp, spec.sha256Compressed)
                        ) {
                            throw ChecksumException("Не совпала контрольная сумма архива ${spec.remoteName}")
                        }

                        _downloadState.value = ModelDownloadState.Extracting(spec.localName)
                        decompressGzip(downloadTemp, extractTemp)

                        if (spec.sha256Uncompressed.isNotBlank() &&
                            !verifySha256(extractTemp, spec.sha256Uncompressed)
                        ) {
                            throw ChecksumException("Не совпала контрольная сумма файла ${spec.localName}")
                        }

                        replaceFile(extractTemp, finalFile)
                    } else {
                        if (spec.sha256Uncompressed.isNotBlank() &&
                            !verifySha256(downloadTemp, spec.sha256Uncompressed)
                        ) {
                            throw ChecksumException("Не совпала контрольная сумма файла ${spec.localName}")
                        }

                        replaceFile(downloadTemp, finalFile)
                    }
                } catch (e: CancellationException) {
                    downloadTemp.delete()
                    extractTemp.delete()
                    throw e
                } catch (e: Exception) {
                    downloadTemp.delete()
                    extractTemp.delete()
                    if (!spec.required) {
                        Log.w(TAG, "Не удалось загрузить необязательный файл ${spec.remoteName}: ${e.message}")
                        continue
                    }
                    throw e
                } finally {
                    downloadTemp.delete()
                    extractTemp.delete()
                }
            }

            if (isModelReady()) {
                _downloadState.value = ModelDownloadState.Ready
            } else {
                _downloadState.value = ModelDownloadState.Error("После загрузки отсутствуют обязательные файлы модели")
            }
        } catch (e: CancellationException) {
            checkModelStatus()
            throw e
        } catch (e: ChecksumException) {
            Log.e(TAG, "Ошибка контрольной суммы", e)
            _downloadState.value = ModelDownloadState.Error(e.message ?: "Ошибка проверки контрольной суммы")
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка загрузки файла $currentFileName", e)
            val msg = if (e.message.isNullOrBlank()) {
                "Ошибка загрузки файла $currentFileName"
            } else {
                "Ошибка загрузки ($currentFileName): ${e.message}"
            }
            _downloadState.value = ModelDownloadState.Error(msg)
        }
    }

    suspend fun importFromFolder(uri: Uri) = withContext(Dispatchers.IO) {
        val folder = DocumentFile.fromTreeUri(context, uri)
        if (folder == null || !folder.isDirectory || !folder.canRead()) {
            _downloadState.value = ModelDownloadState.Error("Нет доступа к выбранной папке")
            return@withContext
        }

        val modelDir = getModelDir()
        if (!modelDir.exists() && !modelDir.mkdirs()) {
            _downloadState.value = ModelDownloadState.Error("Не удалось создать папку для модели TinyASR")
            return@withContext
        }

        val manifest = try {
            loadManifest().also { cachedManifest = it }
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка чтения манифеста моделей", e)
            _downloadState.value = ModelDownloadState.Error("Не удалось прочитать манифест моделей")
            return@withContext
        }

        val children = folder.listFiles()
            .filter { it.isFile && it.name != null }
            .associateBy { it.name!!.lowercase() }

        val matched = mutableListOf<Pair<ManifestFile, Pair<DocumentFile, Boolean>>>()
        val missingRequired = mutableListOf<String>()

        for (spec in manifest.files) {
            val uncompressedDoc = children[spec.localName.lowercase()]
            val compressedDoc = children[spec.remoteName.lowercase()]
            when {
                uncompressedDoc != null -> matched.add(spec to (uncompressedDoc to false))
                spec.compressed && compressedDoc != null -> matched.add(spec to (compressedDoc to true))
                spec.required -> missingRequired.add("${spec.localName} / ${spec.remoteName}")
            }
        }

        if (missingRequired.isNotEmpty()) {
            _downloadState.value = ModelDownloadState.Error(
                "В выбранной папке не найдены обязательные файлы: ${missingRequired.joinToString(", ")}"
            )
            return@withContext
        }

        val totalBytes = matched.sumOf { (spec, pair) ->
            pair.first.length().takeIf { it > 0L } ?: spec.sizeBytes
        }.coerceAtLeast(1L)
        var copiedSoFar = 0L

        try {
            _downloadState.value = ModelDownloadState.Copying(0)
            for ((spec, pair) in matched) {
                coroutineContext.ensureActive()
                val (doc, isCompressed) = pair
                val finalFile = File(modelDir, spec.localName)
                val copyTemp = File(modelDir, "${spec.localName}.copy.tmp")
                val extractTemp = File(modelDir, "${spec.localName}.tmp")

                try {
                    val input = context.contentResolver.openInputStream(doc.uri)
                        ?: throw IllegalStateException("Не удалось открыть файл ${doc.name ?: spec.localName}")
                    input.use { stream ->
                        copyStreamWithProgress(stream, copyTemp) { delta ->
                            copiedSoFar += delta
                            val pct = ((copiedSoFar * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            _downloadState.value = ModelDownloadState.Copying(pct)
                        }
                    }

                    if (isCompressed) {
                        if (spec.sha256Compressed.isNotBlank() &&
                            !verifySha256(copyTemp, spec.sha256Compressed)
                        ) {
                            throw ChecksumException("Не совпала контрольная сумма архива ${doc.name ?: spec.remoteName}")
                        }

                        _downloadState.value = ModelDownloadState.Extracting(spec.localName)
                        decompressGzip(copyTemp, extractTemp)

                        if (spec.sha256Uncompressed.isNotBlank() &&
                            !verifySha256(extractTemp, spec.sha256Uncompressed)
                        ) {
                            throw ChecksumException("Не совпала контрольная сумма файла ${spec.localName}")
                        }

                        replaceFile(extractTemp, finalFile)
                    } else {
                        if (spec.sha256Uncompressed.isNotBlank() &&
                            !verifySha256(copyTemp, spec.sha256Uncompressed)
                        ) {
                            throw ChecksumException("Не совпала контрольная сумма файла ${spec.localName}")
                        }

                        replaceFile(copyTemp, finalFile)
                    }
                } catch (e: CancellationException) {
                    copyTemp.delete()
                    extractTemp.delete()
                    throw e
                } catch (e: Exception) {
                    copyTemp.delete()
                    extractTemp.delete()
                    if (!spec.required) {
                        Log.w(TAG, "Не удалось импортировать необязательный файл ${spec.localName}: ${e.message}")
                        continue
                    }
                    throw e
                } finally {
                    copyTemp.delete()
                    extractTemp.delete()
                }
            }

            if (isModelReady()) {
                _downloadState.value = ModelDownloadState.Ready
            } else {
                _downloadState.value = ModelDownloadState.Error("После импорта отсутствуют обязательные файлы модели")
            }
        } catch (e: CancellationException) {
            checkModelStatus()
            throw e
        } catch (e: ChecksumException) {
            Log.e(TAG, "Ошибка контрольной суммы при импорте", e)
            _downloadState.value = ModelDownloadState.Error(e.message ?: "Ошибка проверки контрольной суммы")
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка импорта модели из папки", e)
            _downloadState.value = ModelDownloadState.Error(
                "Ошибка импорта: ${e.message ?: "неизвестная ошибка"}"
            )
        }
    }

    fun deleteModel() {
        val modelDir = getModelDir()
        if (modelDir.exists()) {
            modelDir.deleteRecursively()
        }
        _downloadState.value = ModelDownloadState.NotStarted
    }

    private suspend fun downloadFile(url: String, target: File, spec: ManifestFile) {
        val request = Request.Builder()
            .url(url)
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("Пустой ответ сервера")
            val expectedTotal = body.contentLength().takeIf { it > 0L } ?: spec.sizeBytes

            body.byteStream().use { input ->
                var downloaded = 0L
                var lastPct = -1
                copyStreamWithProgress(input, target) { delta ->
                    downloaded += delta
                    if (expectedTotal > 0L) {
                        val pct = ((downloaded * 100L) / expectedTotal).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            _downloadState.value = ModelDownloadState.Downloading(pct, spec.remoteName)
                        }
                    }
                }
            }
        }
    }

    private suspend fun copyStreamWithProgress(
        input: InputStream,
        target: File,
        onBytes: (Long) -> Unit
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        BufferedInputStream(input, BUFFER_SIZE).use { bis ->
            FileOutputStream(target).use { out ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = bis.read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                    onBytes(read.toLong())
                }
                out.flush()
            }
        }
    }

    private suspend fun decompressGzip(source: File, destination: File) {
        val buffer = ByteArray(BUFFER_SIZE)
        GZIPInputStream(BufferedInputStream(FileInputStream(source), BUFFER_SIZE), BUFFER_SIZE).use { gis ->
            FileOutputStream(destination).use { out ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = gis.read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
        }
    }

    private fun replaceFile(source: File, destination: File) {
        if (destination.exists() && !destination.delete()) {
            throw IllegalStateException("Не удалось заменить файл ${destination.name}")
        }
        if (!source.renameTo(destination)) {
            source.copyTo(destination, overwrite = true)
            source.delete()
        }
    }

    private suspend fun verifySha256(file: File, expectedHex: String): Boolean {
        if (!file.isFile) return false
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        FileInputStream(file).use { fis ->
            while (true) {
                coroutineContext.ensureActive()
                val read = fis.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
        return actualHex.equals(expectedHex.trim(), ignoreCase = true)
    }

    private fun loadManifest(): ManifestInfo {
        val overrideFile = File(context.filesDir, MANIFEST_FILE_NAME)
        if (overrideFile.isFile && overrideFile.length() > 0L) {
            try {
                return parseManifest(overrideFile.readText(Charsets.UTF_8))
            } catch (e: Exception) {
                Log.w(TAG, "Ошибка чтения пользовательского манифеста, используется встроенный", e)
            }
        }
        val jsonText = context.assets.open(MANIFEST_FILE_NAME).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        return parseManifest(jsonText)
    }

    private fun parseManifest(jsonText: String): ManifestInfo {
        val root = JSONObject(jsonText)
        val tiny = root.getJSONObject("tinyasr")
        val filesJson = tiny.getJSONArray("files")
        val files = ArrayList<ManifestFile>(filesJson.length())

        for (i in 0 until filesJson.length()) {
            val obj = filesJson.getJSONObject(i)
            files.add(
                ManifestFile(
                    remoteName = obj.getString("remoteName"),
                    localName = obj.getString("localName"),
                    compressed = obj.optBoolean("compressed", false),
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    sha256Compressed = obj.optString("sha256Compressed", ""),
                    sha256Uncompressed = obj.optString("sha256Uncompressed", ""),
                    required = obj.optBoolean("required", true)
                )
            )
        }

        return ManifestInfo(
            manifestVersion = root.optInt("manifestVersion", 1),
            updatedAt = root.optString("updatedAt", ""),
            id = tiny.getString("id"),
            version = tiny.optString("version", ""),
            displayName = tiny.optString("displayName", "TinyASR"),
            baseUrl = tiny.getString("baseUrl"),
            files = files
        )
    }

    private class ChecksumException(message: String) : Exception(message)
}
