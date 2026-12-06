package com.example.holoassistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Build
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.EditText
import android.widget.TextView
import android.text.InputType
import android.widget.VideoView
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat
import java.util.Locale
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private lateinit var video: VideoView
    private lateinit var answer: TextView
    private lateinit var state: TextView
    private lateinit var input: EditText
    private lateinit var tts: TextToSpeech
    private lateinit var conversationStore: ConversationStore
    private var speech: SpeechRecognizer? = null
    private var gemmaRuntime: GemmaRuntime? = null

    // Configure your own HTTPS backend in the app settings.
    // Never put an AI-provider secret key inside an Android APK.
    private val aiEndpoint: String
        get() = getSharedPreferences("holo_settings", MODE_PRIVATE).getString("ai_endpoint", "") ?: ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        video = findViewById(R.id.avatarVideo)
        answer = findViewById(R.id.answerText)
        state = findViewById(R.id.stateLabel)
        input = findViewById(R.id.messageInput)
        tts = TextToSpeech(this, this)
        conversationStore = ConversationStore(this)

        val previewClips = R.raw::class.java.fields
            .filter { it.name.matches(Regex("holo_\\d{2}")) }
            .sortedBy { it.name }
            .mapNotNull { field -> runCatching { field.getInt(null) }.getOrNull() }
            .ifEmpty { listOf(R.raw.avatar) }
        var previewIndex = 0
        fun playPreviewClip() {
            video.setVideoURI(Uri.parse("android.resource://$packageName/${previewClips[previewIndex]}"))
        }
        video.setOnPreparedListener { player ->
            player.isLooping = previewClips.size == 1
            player.setVolume(0f, 0f)
            video.start()
        }
        video.setOnCompletionListener {
            previewIndex = (previewIndex + 1) % previewClips.size
            playPreviewClip()
        }
        playPreviewClip()

        findViewById<Button>(R.id.sendButton).setOnClickListener {
            val msg = input.text.toString().trim()
            if (msg.isNotEmpty()) { input.setText(""); respond(msg) }
        }
        findViewById<Button>(R.id.micButton).setOnClickListener { listen() }
        findViewById<Button>(R.id.historyButton).setOnClickListener { showHistory() }
        val wakeButton = findViewById<Button>(R.id.wakeWordButton)
        updateWakeButton(wakeButton)
        wakeButton.setOnClickListener { toggleWakeWord(wakeButton) }
        findViewById<Button>(R.id.settingsButton).setOnClickListener { showConnectionSettings() }
        findViewById<Button>(R.id.gemmaButton).setOnClickListener { manageGemma() }
        findViewById<Button>(R.id.overlayButton).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                show("Разреши показ поверх других приложений. Затем вернись сюда и нажми кнопку ещё раз.")
            } else {
                startService(Intent(this, HoloOverlayService::class.java))
                show("Полноразмерный аватар запущен поверх приложений. Перетаскивай его пальцем.")
            }
        }
        handleWakeIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWakeIntent(intent)
    }

    private fun handleWakeIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(WakeWordService.EXTRA_WAKE_DETECTED, false) == true) {
            intent.removeExtra(WakeWordService.EXTRA_WAKE_DETECTED)
            state.text = "● ХОЛО УСЛЫШАЛА ТЕБЯ"
            window.decorView.postDelayed({
                if (!isFinishing) listen()
            }, 600)
        }
    }

    private fun updateWakeButton(button: Button) {
        val enabled = getSharedPreferences("holo_settings", MODE_PRIVATE).getBoolean("wake_word_enabled", false)
        button.text = if (enabled) "■ ВЫКЛЮЧИТЬ «ХОЛО, ПРОСНИСЬ!»" else "◉ ВКЛЮЧИТЬ «ХОЛО, ПРОСНИСЬ!»"
    }

    private fun toggleWakeWord(button: Button) {
        val prefs = getSharedPreferences("holo_settings", MODE_PRIVATE)
        if (prefs.getBoolean("wake_word_enabled", false)) {
            stopService(Intent(this, WakeWordService::class.java))
            prefs.edit().putBoolean("wake_word_enabled", false).apply()
            updateWakeButton(button)
            show("Голосовое пробуждение выключено.")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 42)
            return
        }
        startWakeWordService(button)
    }

    private fun startWakeWordService(button: Button) {
        val intent = Intent(this, WakeWordService::class.java).apply { action = WakeWordService.ACTION_START }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        getSharedPreferences("holo_settings", MODE_PRIVATE).edit().putBoolean("wake_word_enabled", true).apply()
        updateWakeButton(button)
        show("Холо ожидает фразу «Холо, проснись!». Для отключения нажми кнопку ещё раз.")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 42 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startWakeWordService(findViewById(R.id.wakeWordButton))
        } else if (requestCode == 42) {
            show("Для голосового пробуждения нужно разрешить доступ к микрофону.")
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) tts.language = Locale("ru", "RU")
    }

    private fun listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            show("На этом телефоне недоступно распознавание речи."); return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 41); return
        }
        speech?.destroy()
        speech = SpeechRecognizer.createSpeechRecognizer(this)
        speech?.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { state.text = "● СЛУШАЮ ТЕБЯ" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { state.text = "● ДУМАЮ" }
            override fun onError(error: Int) { state.text = "● ГОТОВА К ОБЩЕНИЮ"; show("Не расслышала. Попробуй ещё раз.") }
            override fun onResults(results: Bundle?) {
                val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                state.text = "● ГОТОВА К ОБЩЕНИЮ"
                if (!words.isNullOrBlank()) respond(words)
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажи что-нибудь")
        }
        speech?.startListening(intent)
    }

    private fun manageGemma() {
        if (GemmaModelManager.isInstalled(this)) {
            loadLocalGemma()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Локальная Gemma 4 E2B")
            .setMessage("Модель занимает около 2,6 ГБ. Для загрузки нужно стабильное подключение и примерно 2,9 ГБ свободной памяти. После загрузки файл будет проверен по SHA-256 и останется на телефоне. Продолжить?")
            .setNegativeButton("Позже", null)
            .setPositiveButton("Загрузить") { _, _ -> downloadGemma() }
            .show()
    }

    private fun downloadGemma() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val label = TextView(this).apply { text = "Подготовка загрузки…"; setTextColor(0xFFFFFFFF.toInt()) }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        panel.addView(label)
        panel.addView(progress)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Загрузка Gemma — 2,6 ГБ")
            .setView(panel)
            .setCancelable(false)
            .setNegativeButton("Скрыть", null)
            .create()
        dialog.show()
        GemmaModelManager.download(
            this,
            onProgress = { value ->
                runOnUiThread {
                    if (!isFinishing) {
                        progress.progress = value
                        label.text = if (value >= 100) "Проверяю контрольную сумму…" else "Загружено: $value%"
                    }
                }
            },
            onComplete = { result ->
                runOnUiThread {
                    if (!isFinishing) {
                        dialog.dismiss()
                        result.onSuccess {
                            AlertDialog.Builder(this)
                                .setTitle("Gemma загружена")
                                .setMessage("Файл модели проверен и сохранён в памяти приложения. Сейчас загружу модель для работы.")
                                .setPositiveButton("Продолжить") { _, _ -> loadLocalGemma() }
                                .show()
                        }.onFailure {
                            show("Не удалось загрузить Gemma: ${it.message ?: "неизвестная ошибка"}")
                        }
                    }
                }
            }
        )
    }

    private fun loadLocalGemma() {
        if (!GemmaModelManager.isInstalled(this)) {
            show("Модель Gemma ещё не загружена или не прошла проверку.")
            return
        }
        answer.text = "Загружаю Gemma в память телефона… Первый запуск может занять некоторое время."
        val runtime = gemmaRuntime ?: GemmaRuntime(this).also { gemmaRuntime = it }
        runtime.load(GemmaModelManager.modelFile(this)) { result ->
            result.onSuccess {
                state.text = "● ЛОКАЛЬНАЯ GEMMA ГОТОВА"
                show("Локальная Gemma готова. Теперь можно общаться без отправки сообщений в облако.")
            }.onFailure {
                state.text = "● GEMMA НЕ ЗАГРУЖЕНА"
                show("Не удалось запустить Gemma: ${it.message ?: "проверь свободную память и совместимость телефона"}")
            }
        }
    }

    private fun showConnectionSettings() {
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            hint = "https://your-server.example/chat"
            setText(aiEndpoint)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Подключение облачного ИИ")
            .setMessage("Укажи HTTPS-адрес своего backend. Секретные API-ключи нельзя хранить в приложении. Если оставить поле пустым, Холо будет работать в автономном демонстрационном режиме.")
            .setView(field)
            .setNegativeButton("Отмена", null)
            .setNeutralButton("Отключить") { _, _ ->
                getSharedPreferences("holo_settings", MODE_PRIVATE).edit().remove("ai_endpoint").apply()
                show("Облачный ИИ отключён. Используется автономный режим.")
            }
            .setPositiveButton("Сохранить") { _, _ ->
                val value = field.text.toString().trim()
                if (value.isEmpty()) {
                    getSharedPreferences("holo_settings", MODE_PRIVATE).edit().remove("ai_endpoint").apply()
                    show("Адрес удалён. Используется автономный режим.")
                } else {
                    val parsed = runCatching { URL(value) }.getOrNull()
                    if (parsed?.protocol != "https" || parsed.host.isNullOrBlank()) {
                        show("Нужен корректный HTTPS-адрес. Обычный HTTP не поддерживается.")
                    } else {
                        getSharedPreferences("holo_settings", MODE_PRIVATE).edit().putString("ai_endpoint", value).apply()
                        show("Адрес облачного ИИ сохранён. Следующее сообщение будет отправлено на сервер.")
                    }
                }
            }
            .show()
    }

    private fun showHistory() {
        val messages = conversationStore.getRecentMessages()
        val content = if (messages.isEmpty()) "История пока пуста." else messages.joinToString("\n\n")
        AlertDialog.Builder(this)
            .setTitle("История разговоров")
            .setMessage(content)
            .setPositiveButton("Закрыть", null)
            .setNeutralButton("Очистить историю") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("Очистить историю?")
                    .setMessage("Все сохранённые на этом телефоне сообщения будут удалены.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Очистить") { _, _ ->
                        conversationStore.clearHistory()
                        show("История разговоров очищена.")
                    }
                    .show()
            }
            .show()
    }

    private fun respond(message: String) {
        conversationStore.addMessage("user", message)
        if (aiEndpoint.isNotBlank()) {
            answer.text = "Думаю…"
            Thread {
                try {
                    val connection = (URL(aiEndpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 15000
                        readTimeout = 30000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                    val payload = JSONObject().put("message", message)
                    connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    connection.disconnect()
                    val reply = JSONObject(body).optString("reply", "Сервер не вернул поле reply.")
                    conversationStore.addMessage("assistant", reply)
                    runOnUiThread { show(reply); tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "holo_reply") }
                } catch (e: Exception) {
                    runOnUiThread {
                        if (gemmaRuntime?.ready == true) {
                            state.text = "● ЛОКАЛЬНЫЙ РЕЖИМ"
                            answer.text = "Облачный ИИ недоступен. Переключаюсь на Gemma…"
                            respondLocally(message)
                        } else {
                            show("Не удалось связаться с ИИ-сервером. Проверь интернет и адрес сервера.")
                        }
                    }
                }
            }.start()
            return
        }

        if (gemmaRuntime?.ready == true) {
            respondLocally(message)
            return
        }

        val m = message.lowercase(Locale("ru", "RU"))
        val reply = when {
            listOf("привет", "здравствуй", "добрый день").any { m.contains(it) } -> "Привет! Я рядом. О чём поговорим?"
            m.contains("как дела") -> "У меня всё хорошо! Рада тебя слышать. А у тебя как?"
            m.contains("как тебя зовут") -> "Можешь звать меня Холо."
            else -> "Я услышала: $message. Сейчас включён автономный демонстрационный режим. Чтобы отвечать свободно на любые вопросы, подключи HTTPS ИИ-сервер в настройках приложения."
        }
        conversationStore.addMessage("assistant", reply)
        show(reply)
        tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "holo_reply")
    }

    private fun respondLocally(message: String) {
        val runtime = gemmaRuntime
        if (runtime?.ready != true) {
            show("Локальная Gemma ещё не загружена.")
            return
        }
        answer.text = "Холо думает локально…"
        runtime.send(
            message,
            onUpdate = { partial -> answer.text = partial },
            onComplete = { result ->
                result.onSuccess { reply ->
                    conversationStore.addMessage("assistant", reply)
                    state.text = "● ЛОКАЛЬНАЯ GEMMA"
                    show(reply)
                    tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "holo_local_reply")
                }.onFailure {
                    show("Ошибка локальной Gemma: ${it.message ?: "не удалось получить ответ"}")
                }
            }
        )
    }

    private fun show(text: String) { answer.text = text }

    override fun onDestroy() {
        speech?.destroy()
        gemmaRuntime?.close()
        tts.stop(); tts.shutdown()
        if (::conversationStore.isInitialized) conversationStore.close()
        super.onDestroy()
    }
}
