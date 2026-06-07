package com.example.whatisthis

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val android.content.Context.dataStore: DataStore<Preferences>
        by preferencesDataStore(name = "settings")

private const val TAG = "MainViewModel"
private const val MODEL_FILE_NAME = "gemma-4-E2B-it.litertlm"

private val KEY_TEMPERATURE = floatPreferencesKey("temperature")
private val KEY_TOP_K = intPreferencesKey("top_k")
private val KEY_TOP_P = floatPreferencesKey("top_p")
private val KEY_SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
private val KEY_TTS_ENABLED = booleanPreferencesKey("tts_enabled")

data class Settings(
    val temperature: Float = 1.0f,
    val topK: Int = 64,
    val topP: Float = 0.95f,
    val systemPrompt: String = "Describe what you see in this image concisely.",
    val ttsEnabled: Boolean = true,
)

sealed class UiState {
    object Idle : UiState()
    object Loading : UiState()
    data class Streaming(val text: String) : UiState()
    data class Done(val text: String) : UiState()
    data class Error(val message: String) : UiState()
    object NoModel : UiState()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val inference = GemmaInference()
    private val ttsManager = TtsManager(application)

    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _settings = MutableStateFlow(Settings())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private val _modelReady = MutableStateFlow(false)
    val modelReady: StateFlow<Boolean> = _modelReady.asStateFlow()

    private val modelPath: String
        get() = File(getApplication<Application>().getExternalFilesDir(null), MODEL_FILE_NAME).absolutePath

    init {
        viewModelScope.launch {
            loadSettings()
            initializeModel()
        }
    }

    private suspend fun loadSettings() {
        val prefs = getApplication<Application>().dataStore.data.first()
        val loaded = Settings(
            temperature = prefs[KEY_TEMPERATURE] ?: 1.0f,
            topK = prefs[KEY_TOP_K] ?: 64,
            topP = prefs[KEY_TOP_P] ?: 0.95f,
            systemPrompt = prefs[KEY_SYSTEM_PROMPT] ?: "Describe what you see in this image concisely.",
            ttsEnabled = prefs[KEY_TTS_ENABLED] ?: true,
        )
        _settings.value = loaded
        ttsManager.enabled = loaded.ttsEnabled
    }

    private suspend fun initializeModel() {
        if (!File(modelPath).exists()) {
            _uiState.value = UiState.NoModel
            return
        }
        val s = _settings.value
        withContext(Dispatchers.IO) {
            val result = inference.initialize(
                modelPath = modelPath,
                temperature = s.temperature,
                topK = s.topK,
                topP = s.topP,
                systemPrompt = s.systemPrompt,
            )
            result.fold(
                onSuccess = {
                    _modelReady.value = true
                    _uiState.value = UiState.Idle
                },
                onFailure = { e ->
                    Log.e(TAG, "Model init failed", e)
                    _uiState.value = UiState.Error("Model failed to load: ${e.message}")
                }
            )
        }
    }

    fun onImageCaptured(bitmap: Bitmap) {
        if (_uiState.value is UiState.Loading || _uiState.value is UiState.Streaming) return
        if (!_modelReady.value) return

        _uiState.value = UiState.Loading
        ttsManager.stop()

        val accumulator = StringBuilder()

        viewModelScope.launch(Dispatchers.IO) {
            inference.resetConversation()
            inference.analyze(
                bitmap = bitmap,
                prompt = "",
                onToken = { token ->
                    accumulator.append(token)
                    _uiState.value = UiState.Streaming(accumulator.toString())
                },
                onDone = {
                    val fullText = accumulator.toString()
                    _uiState.value = UiState.Done(fullText)
                    ttsManager.speak(fullText)
                },
                onError = { msg ->
                    _uiState.value = UiState.Error(msg)
                },
            )
        }
    }

    fun updateSettings(newSettings: Settings) {
        val old = _settings.value
        _settings.value = newSettings
        ttsManager.enabled = newSettings.ttsEnabled

        viewModelScope.launch {
            saveSettings(newSettings)
            val needsReinit = old.temperature != newSettings.temperature ||
                old.topK != newSettings.topK ||
                old.topP != newSettings.topP ||
                old.systemPrompt != newSettings.systemPrompt
            if (needsReinit && _modelReady.value) {
                _modelReady.value = false
                _uiState.value = UiState.Loading
                withContext(Dispatchers.IO) {
                    val result = inference.initialize(
                        modelPath = modelPath,
                        temperature = newSettings.temperature,
                        topK = newSettings.topK,
                        topP = newSettings.topP,
                        systemPrompt = newSettings.systemPrompt,
                    )
                    result.fold(
                        onSuccess = {
                            _modelReady.value = true
                            _uiState.value = UiState.Idle
                        },
                        onFailure = { e ->
                            _uiState.value = UiState.Error("Reinit failed: ${e.message}")
                        }
                    )
                }
            }
        }
    }

    private suspend fun saveSettings(s: Settings) {
        getApplication<Application>().dataStore.edit { prefs ->
            prefs[KEY_TEMPERATURE] = s.temperature
            prefs[KEY_TOP_K] = s.topK
            prefs[KEY_TOP_P] = s.topP
            prefs[KEY_SYSTEM_PROMPT] = s.systemPrompt
            prefs[KEY_TTS_ENABLED] = s.ttsEnabled
        }
    }

    override fun onCleared() {
        super.onCleared()
        inference.close()
        ttsManager.shutdown()
    }
}
