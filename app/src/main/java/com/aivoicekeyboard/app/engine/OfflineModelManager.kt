package com.aivoicekeyboard.app.engine

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Manages 1-click download, storage checks, safe tar.bz2 extraction (with Zip-Slip protection),
 * integrity checks, and deletion for sherpa-onnx offline ASR models and Silero VAD.
 */
class OfflineModelManager(context: Context) {

    private val modelsRoot = File(context.applicationContext.filesDir, "models")
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getSileroVadFile(): File = File(modelsRoot, OfflineModelSpec.SILERO_VAD_FILENAME)

    fun isSileroVadReady(): Boolean = getSileroVadFile().let { it.exists() && it.length() > 100_000L }

    fun getModelDir(spec: OfflineModelSpec): File = File(modelsRoot, spec.id)

    fun isModelReady(spec: OfflineModelSpec): Boolean = resolveModelFiles(spec) != null

    fun resolveModelFiles(spec: OfflineModelSpec): ResolvedOfflineModel? {
        val dir = getModelDir(spec)
        if (!dir.exists() || !dir.isDirectory) return null
        val allFiles = dir.walkTopDown().filter { it.isFile && it.length() > 0L }.toList()

        return if (spec.isDolphin) {
            val model = allFiles.firstOrNull { it.name.endsWith("model.int8.onnx") }
                ?: allFiles.firstOrNull { it.name.endsWith(".onnx") }
            val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
            if (model != null && tokens != null) {
                ResolvedOfflineModel(
                    spec = spec,
                    dolphinModelPath = model.absolutePath,
                    tokensPath = tokens.absolutePath
                )
            } else null
        } else {
            val encoder = allFiles.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".int8.onnx") }
                ?: allFiles.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".onnx") }
            val decoder = allFiles.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".int8.onnx") }
                ?: allFiles.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".onnx") }
            val tokens = allFiles.firstOrNull { it.name.endsWith("tokens.txt") }
            if (encoder != null && decoder != null && tokens != null) {
                ResolvedOfflineModel(
                    spec = spec,
                    encoderPath = encoder.absolutePath,
                    decoderPath = decoder.absolutePath,
                    tokensPath = tokens.absolutePath
                )
            } else null
        }
    }

    fun deleteModel(spec: OfflineModelSpec): Boolean {
        val dir = getModelDir(spec)
        return if (dir.exists()) dir.deleteRecursively() else true
    }

    fun getAvailableMb(): Long {
        if (!modelsRoot.exists()) modelsRoot.mkdirs()
        return try {
            val stat = StatFs(modelsRoot.absolutePath)
            stat.availableBytes / (1024L * 1024L)
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }
    }

    suspend fun downloadAndInstall(
        spec: OfflineModelSpec,
        onProgress: (DownloadState.Progress) -> Unit
    ): DownloadState = withContext(Dispatchers.IO) {
        if (!modelsRoot.exists()) modelsRoot.mkdirs()

        // Need ~3x archive size temporarily while downloading + extracting safely.
        val neededMb = spec.approxSizeMb * 3L
        val availableMb = getAvailableMb()
        if (availableMb < neededMb) {
            return@withContext DownloadState.Failed(
                "स्टोरेज कम है: कम से कम ${neededMb} MB खाली जगह चाहिए (उपलब्ध: ${availableMb} MB)"
            )
        }

        val archivePart = File(modelsRoot, "${spec.id}.tar.bz2.part")
        val targetDir = getModelDir(spec)
        val tempExtractDir = File(modelsRoot, "${spec.id}_tmp")

        try {
            // 1. Download lightweight Silero VAD model first (~213 KB) if missing.
            if (!isSileroVadReady()) {
                onProgress(DownloadState.Progress(1, "VAD डाउनलोड हो रहा है…"))
                downloadSingleFile(
                    OfflineModelSpec.SILERO_VAD_URL,
                    getSileroVadFile()
                ) { }
            }

            // 2. Download ASR model archive
            onProgress(DownloadState.Progress(2, "${spec.displayName} डाउनलोड हो रहा है…"))
            downloadSingleFile(spec.downloadUrl, archivePart) { pct ->
                // Map download to 2%..82%
                val scaled = 2 + (pct * 80 / 100)
                onProgress(DownloadState.Progress(scaled, "डाउनलोड: $pct%"))
            }

            coroutineContext.ensureActive()

            // 3. Extract safely to temp directory
            onProgress(DownloadState.Progress(85, "फ़ाइलें अनज़िप हो रही हैं…"))
            if (tempExtractDir.exists()) tempExtractDir.deleteRecursively()
            tempExtractDir.mkdirs()
            extractTarBz2Safely(archivePart, tempExtractDir)

            coroutineContext.ensureActive()

            // 4. Verify & swap atomically
            onProgress(DownloadState.Progress(96, "मॉडल वेरिफ़ाई हो रहा है…"))
            if (targetDir.exists()) targetDir.deleteRecursively()
            if (!tempExtractDir.renameTo(targetDir)) {
                tempExtractDir.copyRecursively(targetDir, overwrite = true)
                tempExtractDir.deleteRecursively()
            }

            val resolved = resolveModelFiles(spec)
            if (resolved == null) {
                targetDir.deleteRecursively()
                return@withContext DownloadState.Failed("मॉडल फ़ाइलें अधूरी हैं, कृपया दोबारा प्रयास करें")
            }

            onProgress(DownloadState.Progress(100, "Offline तैयार है!"))
            DownloadState.Completed(spec)
        } catch (ce: CancellationException) {
            tempExtractDir.deleteRecursively()
            throw ce
        } catch (t: Throwable) {
            tempExtractDir.deleteRecursively()
            DownloadState.Failed(t.message ?: "डाउनलोड विफल रहा")
        } finally {
            if (archivePart.exists()) archivePart.delete()
        }
    }

    private suspend fun downloadSingleFile(
        url: String,
        dest: File,
        onPercent: (Int) -> Unit
    ) {
        val partFile = File(dest.parentFile, "${dest.name}.dl")
        if (partFile.exists()) partFile.delete()

        val request = Request.Builder().url(url).build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("Empty download body")
            val totalBytes = body.contentLength()
            var downloaded = 0L
            var lastReported = -1

            body.byteStream().use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastReported) {
                                lastReported = pct
                                onPercent(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
        }

        if (dest.exists()) dest.delete()
        if (!partFile.renameTo(dest)) {
            partFile.copyTo(dest, overwrite = true)
            partFile.delete()
        }
    }

    private suspend fun extractTarBz2Safely(archive: File, destDir: File) {
        val canonicalRoot = destDir.canonicalPath + File.separator
        BufferedInputStream(FileInputStream(archive), 64 * 1024).use { fin ->
            BZip2CompressorInputStream(fin).use { bzIn ->
                TarArchiveInputStream(bzIn).use { tarIn ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val entry = tarIn.nextEntry ?: break
                        val outFile = File(destDir, entry.name)
                        // Prevent Zip-Slip path traversal attacks
                        if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                            throw SecurityException("Invalid archive entry path")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val len = tarIn.read(buffer)
                                    if (len <= 0) break
                                    fos.write(buffer, 0, len)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
