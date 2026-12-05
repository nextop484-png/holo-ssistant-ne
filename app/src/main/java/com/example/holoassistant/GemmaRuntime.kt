package com.example.holoassistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.Executors

/**
 * Owns LiteRT-LM engine and conversation on one worker thread.
 * The large model is initialized away from the Android UI thread.
 */
class GemmaRuntime(context: Context) {
    private val appContext = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    @Volatile var ready: Boolean = false
        private set

    fun load(model: File, onResult: (Result<Unit>) -> Unit) {
        worker.execute {
            try {
                if (engine == null) {
                    val created = Engine(
                        EngineConfig(
                            modelPath = model.absolutePath,
                            backend = Backend.CPU(),
                            cacheDir = appContext.cacheDir.absolutePath
                        )
                    )
                    created.initialize()
                    engine = created
                    conversation = created.createConversation(
                        ConversationConfig(
                            systemInstruction = Contents.of(
                                "Ты Холо, дружелюбный русскоязычный персональный помощник. Отвечай ясно, естественно и по делу."
                            )
                        )
                    )
                }
                ready = true
                main.post { onResult(Result.success(Unit)) }
            } catch (error: Exception) {
                ready = false
                main.post { onResult(Result.failure(error)) }
            }
        }
    }

    fun send(message: String, onUpdate: (String) -> Unit, onComplete: (Result<String>) -> Unit) {
        worker.execute {
            if (!ready || conversation == null) {
                main.post { onComplete(Result.failure(IllegalStateException("Локальная Gemma ещё не загружена."))) }
                return@execute
            }
            try {
                val full = StringBuilder()
                runBlocking {
                    conversation!!.sendMessageAsync(message).collect { chunk ->
                        val part = chunk.toString()
                        full.append(part)
                        main.post { onUpdate(full.toString()) }
                    }
                }
                main.post { onComplete(Result.success(full.toString())) }
            } catch (error: Exception) {
                main.post { onComplete(Result.failure(error)) }
            }
        }
    }

    fun close() {
        worker.execute {
            ready = false
            try { conversation?.close() } catch (_: Exception) { }
            conversation = null
            try { engine?.close() } catch (_: Exception) { }
            engine = null
            worker.shutdown()
        }
    }
}
