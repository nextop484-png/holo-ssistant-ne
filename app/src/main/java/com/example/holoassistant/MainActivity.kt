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
import android.widget.EditText
import android.widget.TextView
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

    // Set only to your own HTTPS backend. Never embed provider secrets in an APK.
    private val aiEndpoint = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        video = findViewById(R.id.avatarVideo)
        answer = findViewById(R.id.answerText)
        state = findViewById(R.id.stateLabel)
        input = findViewById(R.id.messageInput)
        tts = TextToSpeech(this, this)
        conversationStore = ConversationStore(this)

        val videoUri = Uri.parse("android.resource://$packageName/${R.raw.avatar}")
        video.setVideoURI(videoUri)
        video.setOnPreparedListener { player ->
            player.isLooping = true
            player.setVolume(0f, 0f)
            video.start()
        }
        video.setOnCompletionListener { video.start() }

        findViewById<Button>(R.id.sendButton).setOnClickListener {
            val msg = input.text.toString().trim()
            if (msg.isNotEmpty()) { input.setText(""); respond(msg) }
        }
        findViewById<Button>(R.id.micButton).setOnClickListener { listen() }
        findViewById<Button>(R.id.historyButton).setOnClickListener { showHistory() }
        findViewById<Button>(R.id.overlayButton).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                show("Разреши показ поверх других приложений. Затем вернись сюда и нажми кнопку ещё раз.")
            } else {
                startService(Intent(this, HoloOverlayService::class.java))
                show("Голограмма запущена. Перетаскивай её за верхнюю панель, закрывай крестиком.")
            }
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
                    runOnUiThread { show("Не удалось связаться с ИИ-сервером. Проверь интернет и адрес сервера.") }
                }
            }.start()
            return
        }

        val m = message.lowercase(Locale("ru", "RU"))
        val reply = when {
            listOf("привет", "здравствуй", "добрый день").any { m.contains(it) } -> "Привет! Я рядом. О чём поговорим?"
            m.contains("как дела") -> "У меня всё хорошо! Рада тебя слышать. А у тебя как?"
            m.contains("как тебя зовут") -> "Можешь звать меня Холо."
            else -> "Я услышала: $message. Сейчас включён автономный демонстрационный режим. Чтобы отвечать свободно на любые вопросы, подключи HTTPS ИИ-сервер и укажи его адрес в MainActivity.kt."
        }
        conversationStore.addMessage("assistant", reply)
        show(reply)
        tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "holo_reply")
    }

    private fun show(text: String) { answer.text = text }

    override fun onDestroy() {
        speech?.destroy()
        tts.stop(); tts.shutdown()
        if (::conversationStore.isInitialized) conversationStore.close()
        super.onDestroy()
    }
}
