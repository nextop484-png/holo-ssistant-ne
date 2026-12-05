package com.example.holoassistant

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

object GemmaModelManager {
    const val MODEL_NAME = "gemma-4-E2B-it.litertlm"
    const val MODEL_BYTES_APPROX = 2_590_000_000L
    private const val MODEL_URL =
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
    private const val EXPECTED_SHA256 =
        "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
    private const val MIN_MODEL_BYTES = 2_000_000_000L

    fun modelFile(context: Context) = File(context.filesDir, MODEL_NAME)

    fun isInstalled(context: Context): Boolean {
        val file = modelFile(context)
        val verified = context.getSharedPreferences("holo_settings", Context.MODE_PRIVATE)
            .getString("gemma_sha256", "") == EXPECTED_SHA256
        return file.isFile && file.length() > MIN_MODEL_BYTES && verified
    }

    /**
     * Downloads into a private temporary file. If Android kills the process or the
     * network drops, the partial file is retained and the next attempt resumes it
     * with an HTTP Range request. The final model is exposed only after SHA-256 passes.
     */
    fun download(
        context: Context,
        onProgress: (Int) -> Unit,
        onComplete: (Result<File>) -> Unit
    ) {
        Thread {
            val target = modelFile(context)
            val temp = File(context.filesDir, "$MODEL_NAME.partial")
            var connection: HttpURLConnection? = null
            try {
                var existing = if (temp.isFile) temp.length() else 0L
                if (existing >= MODEL_BYTES_APPROX || existing < 0L) {
                    temp.delete()
                    existing = 0L
                }

                // A resumed download needs space only for the remaining bytes,
                // not another full copy of the already-downloaded model.
                val available = StatFs(context.filesDir.absolutePath).availableBytes
                val required = (MODEL_BYTES_APPROX - existing).coerceAtLeast(0L) + 300_000_000L
                if (available < required) {
                    val remainingGb = required / 1_000_000_000.0
                    throw IllegalStateException(
                        "Недостаточно свободной памяти для продолжения загрузки. " +
                            "Освободи ещё примерно %.1f ГБ и повтори попытку.".format(Locale.US, remainingGb)
                    )
                }

                connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 90_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "HoloAssistant-Android/0.6.2")
                    if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
                }
                connection.connect()

                val code = connection.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("Сервер модели вернул HTTP $code. Частичная загрузка сохранена для повтора.")
                }

                // A server may ignore Range and return the complete file (200).
                // In that case restart from byte zero rather than appending duplicate data.
                val append = existing > 0L && code == HttpURLConnection.HTTP_PARTIAL
                val total = if (append) {
                    val contentRange = connection.getHeaderField("Content-Range").orEmpty()
                    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(contentRange)
                    val rangeStart = match?.groupValues?.get(1)?.toLongOrNull()
                    val rangeEnd = match?.groupValues?.get(2)?.toLongOrNull()
                    val completeLength = match?.groupValues?.get(3)?.toLongOrNull()
                    if (rangeStart != existing || rangeEnd == null || completeLength == null ||
                        rangeEnd < existing || completeLength <= rangeEnd
                    ) {
                        throw IllegalStateException(
                            "Сервер прислал неверный диапазон продолжения ($contentRange). Частичная загрузка сохранена."
                        )
                    }
                    val expectedRangeLength = rangeEnd - rangeStart + 1L
                    if (connection.contentLengthLong > 0L &&
                        connection.contentLengthLong != expectedRangeLength
                    ) {
                        throw IllegalStateException(
                            "Размер продолжения не совпадает с Content-Range. Частичная загрузка сохранена."
                        )
                    }
                    completeLength
                } else {
                    connection.contentLengthLong
                }
                if (total in 1 until MIN_MODEL_BYTES) {
                    temp.delete()
                    throw IllegalStateException("Размер файла модели меньше ожидаемого. Загрузка остановлена.")
                }

                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = if (append) existing else 0L
                if (append) {
                    temp.inputStream().use { input ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                    }
                }

                connection.inputStream.use { input ->
                    FileOutputStream(temp, append).use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            downloaded += count
                            if (total > 0L) {
                                onProgress(((downloaded * 100L) / total).toInt().coerceIn(0, 99))
                            }
                        }
                        output.fd.sync()
                    }
                }

                val actualLength = temp.length()
                if (total > 0L && actualLength != total) {
                    throw IllegalStateException("Загрузка прервалась: получено $actualLength из $total байт. Повтори загрузку — она продолжится с места остановки.")
                }
                if (actualLength < MIN_MODEL_BYTES) {
                    throw IllegalStateException("Файл модели получился слишком маленьким ($actualLength байт). Частичная загрузка сохранена.")
                }

                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualHash.equals(EXPECTED_SHA256, ignoreCase = true)) {
                    temp.delete()
                    throw IllegalStateException("Контрольная сумма модели не совпала. Повреждённая загрузка удалена; начни загрузку заново.")
                }

                if (target.exists() && !target.delete()) {
                    throw IllegalStateException("Не удалось заменить старый файл модели. Частичная загрузка сохранена.")
                }
                if (!temp.renameTo(target)) {
                    throw IllegalStateException("Не удалось сохранить загруженную модель. Повтори попытку.")
                }
                context.getSharedPreferences("holo_settings", Context.MODE_PRIVATE).edit()
                    .putString("gemma_sha256", EXPECTED_SHA256).apply()
                onProgress(100)
                onComplete(Result.success(target))
            } catch (error: Exception) {
                // Keep a valid partial file after network/HTTP interruptions so the
                // next user-initiated attempt can resume instead of downloading 2.6 GB again.
                onComplete(Result.failure(error))
            } finally {
                connection?.disconnect()
            }
        }.start()
    }
}
