package com.example.holoassistant

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object GemmaModelManager {
    const val MODEL_NAME = "gemma-4-E2B-it.litertlm"
    const val MODEL_BYTES_APPROX = 2_590_000_000L
    private const val MODEL_URL =
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
    private const val EXPECTED_SHA256 =
        "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"

    fun modelFile(context: Context) = File(context.filesDir, MODEL_NAME)

    fun isInstalled(context: Context): Boolean {
        val file = modelFile(context)
        val verified = context.getSharedPreferences("holo_settings", Context.MODE_PRIVATE)
            .getString("gemma_sha256", "") == EXPECTED_SHA256
        return file.isFile && file.length() > 2_000_000_000L && verified
    }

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
                val available = StatFs(context.filesDir.absolutePath).availableBytes
                if (available < MODEL_BYTES_APPROX + 300_000_000L) {
                    throw IllegalStateException("Недостаточно свободной памяти. Освободи не менее 2,9 ГБ и повтори загрузку.")
                }
                connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 90_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "HoloAssistant-Android/0.6")
                }
                connection.connect()
                if (connection.responseCode !in 200..299) {
                    throw IllegalStateException("Сервер модели вернул HTTP ${connection.responseCode}")
                }
                val total = connection.contentLengthLong
                if (total > 0 && total < 2_000_000_000L) {
                    throw IllegalStateException("Размер загруженного файла меньше ожидаемого. Загрузка остановлена.")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                connection.inputStream.use { input ->
                    FileOutputStream(temp, false).use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            downloaded += count
                            if (total > 0) onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 99))
                        }
                        output.fd.sync()
                    }
                }
                if (total > 0 && downloaded != total) {
                    throw IllegalStateException("Загрузка прервалась: получено $downloaded из $total байт.")
                }
                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualHash.equals(EXPECTED_SHA256, ignoreCase = true)) {
                    throw IllegalStateException("Контрольная сумма модели не совпала. Повреждённый файл удалён.")
                }
                if (target.exists() && !target.delete()) {
                    throw IllegalStateException("Не удалось заменить старый файл модели.")
                }
                if (!temp.renameTo(target)) {
                    throw IllegalStateException("Не удалось сохранить загруженную модель.")
                }
                context.getSharedPreferences("holo_settings", Context.MODE_PRIVATE).edit()
                    .putString("gemma_sha256", EXPECTED_SHA256).apply()
                onProgress(100)
                onComplete(Result.success(target))
            } catch (error: Exception) {
                temp.delete()
                onComplete(Result.failure(error))
            } finally {
                connection?.disconnect()
            }
        }.start()
    }
}
