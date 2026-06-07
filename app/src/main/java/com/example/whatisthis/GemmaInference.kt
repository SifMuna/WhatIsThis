package com.example.whatisthis

import android.graphics.Bitmap
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException

private const val TAG = "GemmaInference"
private const val MAX_IMAGE_PX = 768

class GemmaInference {
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var cachedSystemPrompt: String = ""
    private var cachedTemperature: Float = 1.0f
    private var cachedTopK: Int = 64
    private var cachedTopP: Float = 0.95f

    fun initialize(
        modelPath: String,
        temperature: Float,
        topK: Int,
        topP: Float,
        systemPrompt: String,
    ): Result<Unit> {
        return try {
            close()
            val newEngine = createEngine(modelPath)
            engine = newEngine

            cachedSystemPrompt = systemPrompt
            cachedTemperature = temperature
            cachedTopK = topK
            cachedTopP = topP

            conversation = newEngine.createConversation(
                ConversationConfig(
                    samplerConfig = SamplerConfig(
                        topK = topK,
                        topP = topP.toDouble(),
                        temperature = temperature.toDouble(),
                    ),
                    systemInstruction = Contents.of(systemPrompt),
                )
            )
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Engine initialization failed", e)
            Result.failure(e)
        }
    }

    // Tries GPU vision first; some devices don't support the required GL shared memory
    // API, in which case we fall back to CPU.
    private fun createEngine(modelPath: String): Engine {
        val visionBackends = listOf(Backend.GPU(), Backend.CPU())
        var lastException: Exception? = null
        for (visionBackend in visionBackends) {
            try {
                val config = EngineConfig(
                    modelPath = modelPath,
                    backend = Backend.CPU(),
                    visionBackend = visionBackend,
                    maxNumTokens = 4096,
                )
                val eng = Engine(config)
                eng.initialize()
                Log.i(TAG, "Engine ready (vision backend: $visionBackend)")
                return eng
            } catch (e: Exception) {
                Log.w(TAG, "Engine init failed with vision backend $visionBackend: ${e.message}")
                lastException = e
            }
        }
        throw lastException!!
    }

    fun analyze(
        bitmap: Bitmap,
        prompt: String,
        onToken: (String) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val conv = conversation ?: run {
            onError("Model not initialized")
            return
        }
        val contents = mutableListOf<Content>()
        contents.add(Content.ImageBytes(bitmap.resized().toPngByteArray()))
        // Gemma requires a text turn alongside the image even when a system prompt drives the task.
        contents.add(Content.Text(prompt.ifBlank { "Describe what you see." }))
        conv.sendMessageAsync(
            Contents.of(contents),
            object : MessageCallback {
                override fun onMessage(message: Message) {
                    onToken(message.toString())
                }
                override fun onDone() {
                    onDone()
                }
                override fun onError(throwable: Throwable) {
                    if (throwable is CancellationException) {
                        onDone()
                    } else {
                        Log.e(TAG, "Inference error", throwable)
                        onError(throwable.message ?: "Inference failed")
                    }
                }
            },
            emptyMap(),
        )
    }

    fun resetConversation() {
        val eng = engine ?: return
        conversation?.close()
        conversation = eng.createConversation(
            ConversationConfig(
                samplerConfig = SamplerConfig(
                    topK = cachedTopK,
                    topP = cachedTopP.toDouble(),
                    temperature = cachedTemperature.toDouble(),
                ),
                systemInstruction = Contents.of(listOf(Content.Text(cachedSystemPrompt))),
            )
        )
    }

    fun close() {
        conversation?.close()
        conversation = null
        engine?.close()
        engine = null
    }

    // Cap the longer side at MAX_IMAGE_PX to keep prefill memory manageable.
    private fun Bitmap.resized(): Bitmap {
        if (width <= MAX_IMAGE_PX && height <= MAX_IMAGE_PX) return this
        val scale = MAX_IMAGE_PX.toFloat() / maxOf(width, height)
        return Bitmap.createScaledBitmap(this, (width * scale).toInt(), (height * scale).toInt(), true)
    }

    private fun Bitmap.toPngByteArray(): ByteArray {
        val stream = ByteArrayOutputStream()
        compress(Bitmap.CompressFormat.PNG, 100, stream)
        return stream.toByteArray()
    }
}
