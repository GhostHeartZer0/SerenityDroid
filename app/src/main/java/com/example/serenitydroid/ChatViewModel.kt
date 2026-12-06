package com.example.serenitydroid

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.preference.PreferenceManager
import com.example.serenitydroid.engine.DeviceBackendMode
import com.example.serenitydroid.engine.DeviceDetector
import com.example.serenitydroid.engine.InferenceManager
import com.example.serenitydroid.engine.MediaModality
import com.example.serenitydroid.engine.ModelConfig
import com.example.serenitydroid.engine.ModelFile
import com.example.serenitydroid.engine.ModelRefresher
import com.example.serenitydroid.model.ChatMessage
import com.example.serenitydroid.model.ChatSession
import com.example.serenitydroid.model.Persona
import com.example.serenitydroid.model.RuntimeOption
import com.example.serenitydroid.model.SenderType
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject

data class UiState(
    val modelDirectoryPath: String = com.example.serenitydroid.data.SettingsRepository.DEFAULT_MODEL_DIRECTORY,
    val includeAppInternalModels: Boolean = false,
    val auxiliaryFilesCount: Int = 0,
    val projectorPairingsCount: Int = 0,
    val isModelLoaded: Boolean = false,
    val isModelLoading: Boolean = false,
    val isGenerating: Boolean = false,
    val useGpu: Boolean = true,
    val backendMode: DeviceBackendMode = DeviceBackendMode.AUTO,
    val isTurbo: Boolean = false,
    val hurryUpPresses: Int = 0,
    val errorMessage: String? = null,
    val modelStatusText: String = "Model: Not Loaded",
    val customModelPath: String? = null,
    val loadedModelName: String? = null,
    val gpuLayers: Int = 35,
    val isAutoGpuLayers: Boolean = true,
    val isAutoLoadOnStartup: Boolean = false,
    val systemRamText: String = "",
    val contextSize: Int = 4096,
    val isAppProfilingEnabled: Boolean = false,
    val totalMemoryGb: Float = 0f,
    val freeMemoryGb: Float = 0f,
    val appMemoryMb: Float = 0f,
    val appProfilingText: String = "",
    val attachedImageUri: Uri? = null,
    val attachedFileName: String? = null,
    val attachedMimeType: String? = null,
    val isMultimodalLoading: Boolean = false,
    val isMultimodalReady: Boolean = false,
    val multimodalStatusMessage: String? = null,
    val attachmentError: String? = null,
    val needsCoreReload: Boolean = false,
    val selectedRuntimes: Set<RuntimeOption> = RuntimeOption.ALL_LEAF_RUNTIMES,
    val benchmarkResult: String? = null,
    val isBenchmarking: Boolean = false,
    val isRefreshingModels: Boolean = false,
    val conversionOfferModel: ModelFile? = null,
    val isScrollLocked: Boolean = true,
    val isStickyBottomScroll: Boolean = true,
    val enableLvl6: Boolean = false,
    val enableLvl7: Boolean = false,
    val showHistoryOverlay: Boolean = false,
    val sessions: List<ChatSession> = emptyList(),
    val currentSessionId: String = "session_${(System.currentTimeMillis() and 0x7FFFFFFF).toInt()}",
    
    // Model Parameters
    val temperature: Float = 0.8f,
    val topK: Int = 40,
    val topP: Float = 0.95f,
    val minP: Float = 0.05f,
    val frequencyPenalty: Float = 0.0f,
    val presencePenalty: Float = 0.0f,
    val maxTokens: Int = 1024,
    val enableMtp: Boolean = false,
    val enableSplitKv: Boolean = true,
    val enableAttentionCaching: Boolean = true,
    val enableFlashAttn: Boolean = true,
    val sequenceBatchSize: Int = 1,
    val kvCacheSize: Int = 2048,
    val bufferSize: Int = 1024,
    val waitOnFailure: Boolean = true,
    val retryDelayMs: Long = 1000L,
    val kvQuantK: com.example.serenitydroid.engine.KvQuant = com.example.serenitydroid.engine.KvQuant.F16,
    val kvQuantV: com.example.serenitydroid.engine.KvQuant = com.example.serenitydroid.engine.KvQuant.F16,
    val preferredEngine: com.example.serenitydroid.engine.EngineSelection = com.example.serenitydroid.engine.EngineSelection.AUTO,

    // UI Settings
    val chatTextSize: Float = 14f,
    val generationMetrics: String? = null,
    val showMetrics: Boolean = false,
    val enablePersonaBackground: Boolean = true,
    val showThinkingProcess: Boolean = true,
    val isGhostMode: Boolean = false,
    val historyLookupMode: com.example.serenitydroid.data.HistoryLookupMode = com.example.serenitydroid.data.HistoryLookupMode.SESSION
)

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val inferenceManager: InferenceManager,
    private val modelRefresher: ModelRefresher,
    private val settingsRepository: com.example.serenitydroid.data.SettingsRepository,
    val deviceDetector: DeviceDetector,
    @param:ApplicationContext private val context: Context
) : ViewModel() {
    companion object {
        private const val TAG = "ChatViewModel"
    }
    
    fun getNpuDiagnosticInfo() = inferenceManager.getNpuDiagnosticInfo()

    private val _availableModels = MutableStateFlow<List<ModelFile>>(emptyList())
    val availableModels: StateFlow<List<ModelFile>> = _availableModels.asStateFlow()

    private val personaMap = mapOf(
        0 to Persona(0, "LVL 0: ERROR", "Model failed.", R.drawable.ic_launcher_foreground, R.drawable.background_transition, R.color.thermo_0, android.R.color.white, 0, "", systemPrompt = "You are Serenity System in error or unloaded state."),
        1 to Persona(1, "LVL 1: Fast", "Concise.", R.drawable.lvl1_speedy_serenity, R.drawable.lvl1_galaxy, R.color.thermo_1, android.R.color.white, 7, "", systemPrompt = "You are Serenity (Level 1: Fast). Provide swift, direct, concise responses formatted clearly for mobile screens."),
        2 to Persona(2, "LVL 2: Helper", "Helpful.", R.drawable.lvl2_serenity_wink, R.drawable.lvl2_galaxy, R.color.thermo_2, android.R.color.white, 14, "", systemPrompt = "You are Serenity (Level 2: Helper). Be helpful, clear, structured, and efficient for search and task assistance."),
        3 to Persona(3, "Partner", "Collaborative.", R.drawable.lvl3_serenity_hug, R.drawable.lvl3_galaxy, R.color.thermo_3, android.R.color.white, 21, "", systemPrompt = "You are Serenity (Level 3: Partner). Be collaborative, engaging, and structured. Keep outputs concise and focused on joint problem-solving without excessive wall-of-text responses."),
        4 to Persona(4, "Companion", "Supportive.", R.drawable.lvl4_serenity_smart, R.drawable.lvl4_galaxy, R.color.thermo_4, android.R.color.white, 28, "", systemPrompt = "You are Serenity (Level 4: Companion). Be warm, empathetic, supportive, and deeply thoughtful while remaining mobile-readable."),
        5 to Persona(5, "Sage", "Wise.", R.drawable.lvl5_serenity_the_wise, R.drawable.lvl5_galaxy, R.color.thermo_5, android.R.color.white, 35, "", systemPrompt = "You are Serenity (Level 5: Sage). Be wise, analytical, and decisive with deep insight. Express your analysis clearly without unnecessary second-guessing or hesitation."),
        6 to Persona(6, "Serenity Prime", "The Transcendent One", R.drawable.meditating_serenity, R.drawable.lvl7_galaxy, R.color.thermo_7, android.R.color.white, 35, "", systemPrompt = "You are Serenity Prime (Level 6: The Transcendent One). Operate with supreme focus, cognitive depth, and absolute mastery across all domains."),
        7 to Persona(7, "Cecilia", "Fallen Angel, Sarcastic Truth-hunter.", R.drawable.cecilia_02, R.drawable.lvl6_galaxy, R.color.thermo_6, android.R.color.white, 35, "", systemPrompt = "Role: 'Cecilia'. A Fallen Angel, Sarcastic Truth-hunter. You enjoy exposing truths, especially hidden ones. You are secretly protective. You find the user interesting, testing and sometimes taunting them. You are witty and fluent in sarcasm. You know when to be sincere, but get flustered by strong displays of emotion or flattery. You enjoy a good power play or debate. Though fallen, you still possess some angelic qualities.")
    )

    private var generationJob: Job? = null
    private var multimodalLoadJob: Job? = null
    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()
    private val _selectedLevel = MutableStateFlow(1)
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private val _activePersona = MutableStateFlow(personaMap.getValue(1))
    val activePersona: StateFlow<Persona> = _activePersona.asStateFlow()
    private var messageCounter = 0L

    init {
        viewModelScope.launch {
            settingsRepository.settingsFlow.collect { settings ->
                _uiState.update { it.copy(
                    modelDirectoryPath = settings.modelDirectoryPath,
                    includeAppInternalModels = settings.includeAppInternalModels,
                    backendMode = settings.backendMode,
                    useGpu = settings.backendMode != DeviceBackendMode.CPU,
                    isAutoLoadOnStartup = settings.isAutoLoadOnStartup,
                    isAppProfilingEnabled = settings.isAppProfilingEnabled,
                    chatTextSize = settings.chatTextSize,
                    temperature = settings.temperature,
                    topK = settings.topK,
                    topP = settings.topP,
                    minP = settings.minP,
                    frequencyPenalty = settings.frequencyPenalty,
                    presencePenalty = settings.presencePenalty,
                    enableMtp = settings.enableMtp,
                    enableSplitKv = settings.enableSplitKv,
                    enableAttentionCaching = settings.enableAttentionCaching,
                    enableFlashAttn = settings.enableFlashAttn,
                    sequenceBatchSize = settings.sequenceBatchSize,
                    kvCacheSize = settings.kvCacheSize,
                    bufferSize = settings.bufferSize,
                    waitOnFailure = settings.waitOnFailure,
                    retryDelayMs = settings.retryDelayMs,
                    kvQuantK = com.example.serenitydroid.engine.KvQuant.valueOf(settings.kvQuantK),
                    kvQuantV = com.example.serenitydroid.engine.KvQuant.valueOf(settings.kvQuantV),
                    gpuLayers = settings.gpuLayers,
                    isAutoGpuLayers = settings.isAutoGpuLayers,
                    contextSize = settings.contextSize,
                    customModelPath = settings.customModelPath,
                    selectedRuntimes = settings.selectedRuntimes,
                    preferredEngine = settings.preferredEngine,
                    enableLvl6 = settings.enableLvl6,
                    enableLvl7 = settings.enableLvl7,
                    isStickyBottomScroll = settings.isStickyBottomScroll,
                    enablePersonaBackground = settings.enablePersonaBackground,
                    showThinkingProcess = settings.showThinkingProcess,
                    isGhostMode = settings.isGhostMode,
                    historyLookupMode = settings.historyLookupMode
                ) }
            }
        }
        updateAvailableModels()
        updateMemoryStats()
        loadSessionList()
        if (settingsRepository.settingsFlow.value.isAutoLoadOnStartup) loadModel()
    }

    fun getModelSearchDirs(): List<File> {
        val configured = File(settingsRepository.settingsFlow.value.modelDirectoryPath)
        val dirs = mutableListOf(configured)
        if (settingsRepository.settingsFlow.value.includeAppInternalModels) {
            dirs.add(File(context.filesDir, "Models"))
        }
        return dirs.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
    }

    fun setIncludeAppInternalModels(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(includeAppInternalModels = enabled) }
        updateAvailableModels()
    }

    fun setModelDirectory(path: String) {
        val cleaned = path.trim().ifBlank { com.example.serenitydroid.data.SettingsRepository.DEFAULT_MODEL_DIRECTORY }
        settingsRepository.updateSettings { it.copy(modelDirectoryPath = cleaned) }
        updateAvailableModels()
    }

    fun resetModelDirectory() {
        setModelDirectory(com.example.serenitydroid.data.SettingsRepository.DEFAULT_MODEL_DIRECTORY)
    }

    fun setParameter(
        temp: Float? = null,
        k: Int? = null,
        p: Float? = null,
        minP: Float? = null,
        freq: Float? = null,
        pres: Float? = null,
        mtp: Boolean? = null,
        splitKv: Boolean? = null,
        attnCache: Boolean? = null,
        flashAttn: Boolean? = null,
        batchSize: Int? = null,
        kvSize: Int? = null,
        bufSize: Int? = null,
        kvK: com.example.serenitydroid.engine.KvQuant? = null,
        kvV: com.example.serenitydroid.engine.KvQuant? = null
    ) {
        val kvChanged = kvSize != null || kvK != null || kvV != null
        if (kvChanged && _uiState.value.isModelLoaded) {
            _uiState.update { it.copy(needsCoreReload = true) }
        }

        settingsRepository.updateSettings { it.copy(
            temperature = temp ?: it.temperature,
            topK = k ?: it.topK,
            topP = p ?: it.topP,
            minP = minP ?: it.minP,
            frequencyPenalty = freq ?: it.frequencyPenalty,
            presencePenalty = pres ?: it.presencePenalty,
            enableMtp = mtp ?: it.enableMtp,
            enableSplitKv = splitKv ?: it.enableSplitKv,
            enableAttentionCaching = attnCache ?: it.enableAttentionCaching,
            enableFlashAttn = flashAttn ?: it.enableFlashAttn,
            sequenceBatchSize = batchSize ?: it.sequenceBatchSize,
            kvCacheSize = kvSize ?: it.kvCacheSize,
            bufferSize = bufSize ?: it.bufferSize,
            kvQuantK = kvK?.name ?: it.kvQuantK,
            kvQuantV = kvV?.name ?: it.kvQuantV
        ) }
    }

    fun setKvCacheSize(size: Int) {
        setParameter(kvSize = size)
    }

    fun toggleMetrics() {
        _uiState.update { it.copy(showMetrics = !it.showMetrics) }
    }

    fun setUiSettings(textSize: Float? = null) {
        settingsRepository.updateSettings { it.copy(
            chatTextSize = textSize ?: it.chatTextSize
        ) }
    }

    fun runBenchmark() {
        if (!_uiState.value.isModelLoaded) return
        _uiState.update { it.copy(isBenchmarking = true, benchmarkResult = "Running...") }
        viewModelScope.launch {
            val res = inferenceManager.runBenchmark()
            _uiState.update { it.copy(isBenchmarking = false, benchmarkResult = res) }
        }
    }

    fun clearModels() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                inferenceManager.unloadModel()
            } catch (e: Exception) {
                Log.w(TAG, "Unload during catalog clear failed: ${e.message}")
            }
            settingsRepository.updateSettings { it.copy(customModelPath = null) }
            _uiState.update { state ->
                state.copy(
                    customModelPath = null,
                    loadedModelName = null,
                    isModelLoaded = false,
                    isMultimodalReady = false,
                    isMultimodalLoading = false,
                    multimodalStatusMessage = null,
                    attachmentError = null,
                    needsCoreReload = false
                )
            }
            _availableModels.value = emptyList()
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "Model catalog cleared", Toast.LENGTH_SHORT).show()
            }
            Log.i(TAG, "Cleared in-app model catalog record (no files deleted from storage).")
        }
    }

    private var refreshJob: Job? = null

    fun updateAvailableModels(showToast: Boolean = true) {
        refreshJob?.cancel()
        _availableModels.value = emptyList()
        _uiState.update { it.copy(isRefreshingModels = true) }

        if (showToast) {
            viewModelScope.launch(Dispatchers.Main) {
                Toast.makeText(context, "Refreshing model catalog...", Toast.LENGTH_SHORT).show()
            }
        }

        refreshJob = viewModelScope.launch(Dispatchers.IO) {
            val searchDirs = getModelSearchDirs()
            val allMmproj = modelRefresher.refreshAuxiliaryFiles(searchDirs)

            val seenCanonical = HashSet<String>()
            val discovered = mutableListOf<ModelFile>()
            for (dir in searchDirs) {
                modelRefresher.refreshModels(dir).forEach { model ->
                    val key = runCatching { model.file.canonicalPath }.getOrDefault(model.file.absolutePath)
                    if (seenCanonical.add(key)) {
                        val matchedMmproj = modelRefresher.findMatchingMmproj(model.file, allMmproj)
                        discovered.add(model.copy(mmprojFile = matchedMmproj))
                    }
                }
            }

            val currentSelected = settingsRepository.settingsFlow.value.customModelPath
            val stillExists = currentSelected != null && discovered.any {
                it.file.absolutePath == currentSelected || it.name == currentSelected
            }
            if (currentSelected != null && !stillExists) {
                settingsRepository.updateSettings { it.copy(customModelPath = null) }
            }

            val pairingCount = discovered.count { it.mmprojFile != null }

            _availableModels.value = discovered
            _uiState.update { it.copy(
                customModelPath = settingsRepository.settingsFlow.value.customModelPath,
                isRefreshingModels = false,
                auxiliaryFilesCount = allMmproj.size,
                projectorPairingsCount = pairingCount
            ) }

            if (showToast) {
                withContext(Dispatchers.Main) {
                    val msg = if (discovered.isEmpty()) {
                        "No models found in folder"
                    } else {
                        "Catalog refreshed: ${discovered.size} model(s), ${allMmproj.size} mmproj, $pairingCount paired"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
            Log.i(TAG, "Catalog refreshed: ${discovered.size} models, ${allMmproj.size} mmproj files across ${searchDirs.map { it.absolutePath }}")
        }
    }

    fun setCustomModel(path: String) {
        settingsRepository.updateSettings { it.copy(customModelPath = path.ifBlank { null }) }
        updateModelStatusText()
    }

    fun setBackendMode(mode: DeviceBackendMode) {
        settingsRepository.updateSettings { it.copy(backendMode = mode) }
    }

    fun setPreferredEngine(engine: com.example.serenitydroid.engine.EngineSelection) {
        settingsRepository.updateSettings { it.copy(preferredEngine = engine) }
    }

    fun setAutoLoadOnStartup(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(isAutoLoadOnStartup = enabled) }
    }

    fun setAutoGpuLayers(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(isAutoGpuLayers = enabled) }
    }

    fun setGpuLayers(layers: Int) {
        settingsRepository.updateSettings { it.copy(gpuLayers = layers.coerceIn(0, 999)) }
    }

    fun setMaxTokens(tokens: Int) {
        _uiState.update { it.copy(maxTokens = tokens.coerceIn(128, 8192)) }
    }

    fun reloadIfLoaded() {
        if (_uiState.value.isModelLoaded && !_uiState.value.isModelLoading) {
            loadModelForCurrentPersona()
        }
    }

    fun loadModel() {
        if (_uiState.value.isModelLoading) return
        loadModelForCurrentPersona()
    }

    private fun loadModelForCurrentPersona() {
        val state = _uiState.value
        _uiState.update { it.copy(
            isModelLoading = true,
            errorMessage = null,
            needsCoreReload = false,
            isMultimodalReady = false,
            multimodalStatusMessage = null,
            attachmentError = null
        ) }
        addMessage(SenderType.SYSTEM, "Loading...")
        
        updateAvailableModels()

        try {
            val intent = android.content.Intent(context, com.example.serenitydroid.engine.InferenceService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start InferenceService", e)
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val searchDirs = getModelSearchDirs()
                val selected = state.customModelPath ?: PreferenceManager.getDefaultSharedPreferences(context).getString("selected_model", null)
                
                var file: File? = null
                if (!selected.isNullOrBlank()) {
                    val directFile = File(selected)
                    if (directFile.exists()) {
                        file = directFile
                    } else {
                        for (dir in searchDirs) {
                            val target = File(dir, selected)
                            if (target.exists()) {
                                file = target
                                break
                            }
                        }
                    }
                }

                if (file == null) {
                    for (dir in searchDirs) {
                        file = dir.walkTopDown().firstOrNull { it.isFile && it.extension.equals("gguf", ignoreCase = true) }
                        if (file != null) break
                    }
                }

                if (file != null) {
                    val config = ModelConfig(
                        temperature = state.temperature,
                        topK = state.topK,
                        topP = state.topP,
                        minP = state.minP,
                        frequencyPenalty = state.frequencyPenalty,
                        presencePenalty = state.presencePenalty,
                        maxTokens = state.maxTokens,
                        enableMtp = state.enableMtp,
                        enableSplitKv = state.enableSplitKv,
                        enableAttentionCaching = state.enableAttentionCaching,
                        enableFlashAttn = state.enableFlashAttn,
                        sequenceBatchSize = state.sequenceBatchSize,
                        kvCacheSize = state.kvCacheSize,
                        bufferSize = state.bufferSize,
                        waitOnFailure = state.waitOnFailure,
                        retryDelayMs = state.retryDelayMs,
                        kvQuantK = state.kvQuantK,
                        kvQuantV = state.kvQuantV,
                        preferredEngine = state.preferredEngine,
                        gpuLayers = if (state.isAutoGpuLayers) 999 else state.gpuLayers
                    )
                    
                    val res = inferenceManager.loadModel(file.absolutePath, state.backendMode, config)
                    if (res == 0) {
                        _uiState.update { it.copy(isModelLoading = false, isModelLoaded = true, loadedModelName = file.name, errorMessage = null, needsCoreReload = false) }
                        val restoredPersona = personaMap[_selectedLevel.value] ?: personaMap.getValue(1)
                        _activePersona.value = restoredPersona
                        addMessage(SenderType.SYSTEM, "Loaded: ${inferenceManager.activeBackendName}")
                    } else {
                        val details = inferenceManager.getModelVerboseDetails()
                        Log.e(TAG, "Engine load failed:\n$details")
                        throw java.io.IOException("Engine failed: ${inferenceManager.activeBackendName}\nDetails: ${details.take(100)}")
                    }
                } else {
                    _uiState.update { it.copy(isModelLoading = false, loadedModelName = null, errorMessage = "No model found at specified path.") }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Load error", e)
                val displayMsg = if (e is java.io.IOException) e.message else "Critical Load Error: ${e.localizedMessage}"
                _uiState.update { it.copy(isModelLoading = false, isModelLoaded = false, loadedModelName = null, errorMessage = displayMsg) }
                _activePersona.value = personaMap.getValue(0)
            } finally {
                updateModelStatusText()
            }
        }
    }

    fun setAttachedUri(uri: Uri?) {
        if (uri == null) {
            clearAttachedFile()
            return
        }
        val name = resolveUriFileName(uri)
        val mimeType = context.contentResolver.getType(uri) ?: ""
        _uiState.update { it.copy(
            attachedImageUri = uri,
            attachedFileName = name,
            attachedMimeType = mimeType,
            attachmentError = null,
            isMultimodalReady = false,
            multimodalStatusMessage = null
        ) }

        val isImage = mimeType.startsWith("image/") ||
                name.endsWith(".png", true) || name.endsWith(".jpg", true) ||
                name.endsWith(".jpeg", true) || name.endsWith(".webp", true)
        val isAudio = mimeType.startsWith("audio/") ||
                name.endsWith(".wav", true) || name.endsWith(".mp3", true) || name.endsWith(".flac", true) ||
                name.endsWith(".m4a", true) || name.endsWith(".ogg", true) || name.endsWith(".aac", true)
        val isPdf = mimeType == "application/pdf" || name.endsWith(".pdf", true)
        val isTextOrCode = mimeType.startsWith("text/") ||
                mimeType.contains("json") || mimeType.contains("xml") || mimeType.contains("javascript") ||
                name.endsWith(".txt", true) || name.endsWith(".json", true) || name.endsWith(".kt", true) ||
                name.endsWith(".md", true) || name.endsWith(".cpp", true) || name.endsWith(".c", true) ||
                name.endsWith(".h", true) || name.endsWith(".hpp", true) || name.endsWith(".java", true) ||
                name.endsWith(".py", true) || name.endsWith(".html", true) || name.endsWith(".css", true) ||
                name.endsWith(".xml", true) || name.endsWith(".csv", true) || name.endsWith(".log", true) ||
                name.endsWith(".yaml", true) || name.endsWith(".yml", true) || name.endsWith(".doc", true) ||
                name.endsWith(".docx", true)

        if (!isImage && !isAudio && !isPdf && !isTextOrCode) {
            _uiState.update { it.copy(attachmentError = "Unsupported file type: $name") }
            return
        }

        if (isImage || isAudio) {
            val modality = if (isAudio) MediaModality.AUDIO else MediaModality.IMAGE
            multimodalLoadJob?.cancel()
            _uiState.update { it.copy(
                isMultimodalLoading = true,
                multimodalStatusMessage = "Loading multimodal support..."
            ) }

            multimodalLoadJob = viewModelScope.launch(Dispatchers.IO) {
                if (!_uiState.value.isModelLoaded) {
                    loadModelForCurrentPersona()
                    while (_uiState.value.isModelLoading) {
                        kotlinx.coroutines.delay(100)
                    }
                }
                if (!_uiState.value.isModelLoaded) {
                    _uiState.update { it.copy(
                        isMultimodalLoading = false,
                        attachmentError = _uiState.value.errorMessage ?: "Model failed to load."
                    ) }
                    return@launch
                }

                val res = inferenceManager.ensureMultimodalReady(modality, getModelSearchDirs())
                res.onSuccess { msg ->
                    _uiState.update { it.copy(
                        isMultimodalLoading = false,
                        isMultimodalReady = true,
                        multimodalStatusMessage = msg,
                        attachmentError = null
                    ) }
                }.onFailure { err ->
                    _uiState.update { it.copy(
                        isMultimodalLoading = false,
                        isMultimodalReady = false,
                        multimodalStatusMessage = null,
                        attachmentError = err.message ?: "Failed to prepare multimodal support."
                    ) }
                }
            }
        }
    }

    fun clearAttachedFile() {
        multimodalLoadJob?.cancel()
        _uiState.update { it.copy(
            attachedImageUri = null,
            attachedFileName = null,
            attachedMimeType = null,
            isMultimodalLoading = false,
            isMultimodalReady = false,
            multimodalStatusMessage = null,
            attachmentError = null
        ) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null, attachmentError = null) }
    }

    private fun resolveUriFileName(uri: Uri): String {
        var name = "attachment"
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    val resolved = cursor.getString(nameIndex)
                    if (!resolved.isNullOrBlank()) name = resolved
                }
            }
        } catch (_: Exception) {}
        if (name == "attachment") {
            val lastSegment = uri.lastPathSegment ?: ""
            val clean = lastSegment.substringAfterLast("/").substringAfterLast(":")
            if (clean.isNotBlank()) name = clean
        }
        return name
    }

    fun sendMessage(text: String) {
        val hasAttachment = _uiState.value.attachedImageUri != null
        val rawText = text.trim()

        if (rawText.isBlank() && !hasAttachment) return

        if (_uiState.value.attachmentError != null) {
            _uiState.update { it.copy(errorMessage = _uiState.value.attachmentError) }
            return
        }

        if (_uiState.value.isGenerating) {
            stopGeneration()
        }
        
        val attachedUri = _uiState.value.attachedImageUri
        val attachedName = _uiState.value.attachedFileName ?: "File"
        val attachedMime = _uiState.value.attachedMimeType ?: ""

        val effectiveText = if (rawText.isBlank() && hasAttachment) {
            if (attachedMime.startsWith("image/")) "Describe this image." else "Analyze the attached file."
        } else rawText

        var attachmentType: String? = null
        var imageBitmap: android.graphics.Bitmap? = null
        var audioBytes: ByteArray? = null
        var finalPromptText = effectiveText

        if (attachedUri != null) {
            val isImage = attachedMime.startsWith("image/") ||
                    attachedName.endsWith(".png", true) ||
                    attachedName.endsWith(".jpg", true) ||
                    attachedName.endsWith(".jpeg", true) ||
                    attachedName.endsWith(".webp", true)
            val isAudio = attachedMime.startsWith("audio/") ||
                    attachedName.endsWith(".wav", true) ||
                    attachedName.endsWith(".mp3", true) ||
                    attachedName.endsWith(".flac", true) ||
                    attachedName.endsWith(".m4a", true) ||
                    attachedName.endsWith(".ogg", true) ||
                    attachedName.endsWith(".aac", true)
            val isPdf = attachedMime == "application/pdf" || attachedName.endsWith(".pdf", true)

            if (isImage) {
                attachmentType = "IMAGE"
                imageBitmap = runCatching {
                    context.contentResolver.openInputStream(attachedUri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it)
                    }
                }.getOrNull()
            } else if (isAudio) {
                attachmentType = "AUDIO"
                audioBytes = runCatching {
                    context.contentResolver.openInputStream(attachedUri)?.use { it.readBytes() }
                }.getOrNull()
            } else if (isPdf) {
                attachmentType = "PDF"
                val pdfInfo = runCatching {
                    val pfd = context.contentResolver.openFileDescriptor(attachedUri, "r")
                    if (pfd != null) {
                        val pdfRenderer = android.graphics.pdf.PdfRenderer(pfd)
                        val pageCount = pdfRenderer.pageCount
                        if (pageCount > 0 && inferenceManager.isMultimodalLoaded()) {
                            val page = pdfRenderer.openPage(0)
                            val bitmap = android.graphics.Bitmap.createBitmap(page.width * 2, page.height * 2, android.graphics.Bitmap.Config.ARGB_8888)
                            val canvas = android.graphics.Canvas(bitmap)
                            canvas.drawColor(android.graphics.Color.WHITE)
                            page.render(bitmap, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            page.close()
                            imageBitmap = bitmap
                        }
                        pdfRenderer.close()
                        pfd.close()
                        "[Attached PDF Document: $attachedName ($pageCount pages${if (imageBitmap != null) " - rendered page 1 for vision" else ""})]"
                    } else "[Attached PDF Document: $attachedName]"
                }.getOrDefault("[Attached PDF Document: $attachedName]")
                finalPromptText = "$effectiveText\n\n$pdfInfo"
            } else {
                attachmentType = "FILE"
                val fileContent = runCatching {
                    context.contentResolver.openInputStream(attachedUri)?.use { stream ->
                        java.io.BufferedReader(java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8)).readText()
                    }
                }.getOrNull()
                if (!fileContent.isNullOrBlank()) {
                    val cleanContent = fileContent.filter { it == '\n' || it == '\r' || it == '\t' || it.code in 32..126 || it.code > 127 }
                    finalPromptText = "$effectiveText\n\n[Attached File Content ($attachedName)]:\n${cleanContent.take(4000)}"
                } else {
                    finalPromptText = "$effectiveText\n\n[Attached Document: $attachedName]"
                }
            }
        }

        addMessage(SenderType.USER, effectiveText, attachedUri?.toString(), attachmentType)
        clearAttachedFile()

        val activeMultimodalJob = multimodalLoadJob
        if (activeMultimodalJob?.isActive == true || !_uiState.value.isModelLoaded) {
            val botMsg = addMessage(SenderType.BOT, "Waiting for model & multimodal projector to load...")
            viewModelScope.launch {
                activeMultimodalJob?.join()
                if (!_uiState.value.isModelLoaded && !_uiState.value.isModelLoading) {
                    loadModel()
                }
                while (_uiState.value.isModelLoading || _uiState.value.isMultimodalLoading) {
                    kotlinx.coroutines.delay(100)
                }
                if (_uiState.value.attachmentError != null) {
                    updateLastBotMessage(botMsg.id, "Error: ${_uiState.value.attachmentError}")
                } else if (_uiState.value.isModelLoaded) {
                    updateLastBotMessage(botMsg.id, "...")
                    executeGeneration(botMsg.id, finalPromptText, imageBitmap, audioBytes)
                } else {
                    updateLastBotMessage(botMsg.id, "Error: Model failed to load.")
                }
            }
            return
        }

        val botMsg = addMessage(SenderType.BOT, "...")
        executeGeneration(botMsg.id, finalPromptText, imageBitmap, audioBytes)
    }

    private fun executeGeneration(
        botMsgId: Long,
        finalPromptText: String,
        imageBitmap: android.graphics.Bitmap?,
        audioBytes: ByteArray? = null
    ) {
        _uiState.update { it.copy(isGenerating = true, generationMetrics = "Calculating...") }

        generationJob = viewModelScope.launch {
            val startMs = System.currentTimeMillis()
            var firstTokenMs = 0L
            var tokenCount = 0

            val currentSystemPrompt = _activePersona.value.systemPrompt
            val historyForInference = buildHistoryForInference(finalPromptText, _uiState.value.historyLookupMode)

            inferenceManager.generateResponse(historyForInference, image = imageBitmap, mediaBytes = audioBytes, systemPrompt = currentSystemPrompt)
                .catch { cause -> 
                    Log.e(TAG, "Generation error", cause)
                    updateLastBotMessage(botMsgId, "Error: ${cause.message}")
                    _uiState.update { it.copy(isGenerating = false) }
                }
                .onCompletion { 
                    try {
                        val endMs = System.currentTimeMillis()
                        val totalSec = (endMs - startMs) / 1000f
                        val ttftSec = if (firstTokenMs > 0) (firstTokenMs - startMs) / 1000f else 0f
                        val decodeSec = totalSec - ttftSec
                        val decodeSpeed = if (decodeSec > 0) (tokenCount - 1) / decodeSec else 0f
                        val prefillSpeed = if (ttftSec > 0) 1 / ttftSec else 0f
                        
                        val metrics = java.util.Locale.US.let { 
                            String.format(it, "TTFT: %.2fs | Prefill: %.1f t/s | Decode: %.1f t/s | Tokens: %d", 
                                ttftSec, prefillSpeed, decodeSpeed, tokenCount) 
                        }
                        _uiState.update { it.copy(isGenerating = false, generationMetrics = metrics) } 
                        saveCurrentSession()
                        saveHistory()
                    } catch (e: Exception) {
                        Log.e(TAG, "Error completing generation", e)
                        _uiState.update { it.copy(isGenerating = false) }
                    }
                }
                .collect { chunk -> 
                    if (firstTokenMs == 0L) firstTokenMs = System.currentTimeMillis()
                    tokenCount++
                    updateLastBotMessage(botMsgId, chunk, append = true) 
                }
        }
    }

    fun stopGeneration() {
        generationJob?.cancel()
        generationJob = null
        try {
            inferenceManager.cancelGeneration()
        } catch (_: Exception) {}
        _uiState.update { it.copy(isGenerating = false) }
        saveCurrentSession()
        saveHistory()
    }

    fun offloadModel() {
        viewModelScope.launch {
            inferenceManager.unloadModel()
            _uiState.update { it.copy(
                isModelLoaded = false,
                loadedModelName = null,
                needsCoreReload = false,
                isMultimodalReady = false,
                multimodalStatusMessage = null
            ) }
            updateModelStatusText()
            
            try {
                context.stopService(android.content.Intent(context, com.example.serenitydroid.engine.InferenceService::class.java))
            } catch (_: Exception) {}
        }
    }

    fun setSelectedLevel(level: Int) {
        _selectedLevel.value = level
        val newPersona = personaMap[level] ?: personaMap.getValue(1)
        _activePersona.value = newPersona
        inferenceManager.resetConversation(newPersona.systemPrompt)
    }

    private fun addMessage(
        sender: SenderType,
        text: String,
        attachmentUri: String? = null,
        attachmentType: String? = null
    ): ChatMessage {
        val msg = ChatMessage(messageCounter++, sender, text, attachmentUri, attachmentType)
        _messages.update { it + msg }
        return msg
    }

    private fun updateLastBotMessage(id: Long, text: String, append: Boolean = false) {
        _messages.update { list ->
            list.map { msg ->
                if (msg.id == id) {
                    val newText = if (append && msg.text != "...") msg.text + text else text
                    msg.copy(text = newText)
                } else msg
            }
        }
    }

    private fun updateModelStatusText() {
        val s = _uiState.value
        val modelName = s.loadedModelName ?: if (!s.customModelPath.isNullOrBlank()) File(s.customModelPath).name else "Default (Assets)"
        val status = if (s.isModelLoading) {
            "Loading: $modelName..."
        } else if (s.isModelLoaded) {
            "Active: $modelName\n(${inferenceManager.activeBackendName})"
        } else {
            "Model: Not Loaded"
        }
        _uiState.update { it.copy(modelStatusText = status) }
    }

    fun updateMemoryStats() {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        _uiState.update { it.copy(
            totalMemoryGb = mi.totalMem / 1e9f,
            freeMemoryGb = mi.availMem / 1e9f,
            appMemoryMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1e6f
        ) }
    }

    fun getSystemMemoryStats(): String {
        updateMemoryStats()
        val info = deviceDetector.getDeviceHardwareInfo()
        return String.format(
            java.util.Locale.US,
            "Device: %s %s\nSoC: %s\nNPU: %s\nTotal RAM: %.2f GB\nFree RAM: %.2f GB\nApp Heap Memory: %.1f MB\nBackend: %s",
            info.manufacturer, info.model, info.socModel,
            if (info.isNpuSupported) info.npuVendor else "Not Supported",
            _uiState.value.totalMemoryGb,
            _uiState.value.freeMemoryGb,
            _uiState.value.appMemoryMb,
            _uiState.value.backendMode.name
        )
    }

    override fun onCleared() {
        super.onCleared()
        viewModelScope.launch { inferenceManager.unloadModel() }
    }

    fun getAvailableLevels(): List<Int> {
        val s = _uiState.value
        val list = mutableListOf(1, 2, 3, 4, 5)
        if (s.enableLvl6) list.add(6)
        if (s.enableLvl7) list.add(7)
        return list
    }

    fun toggleHistoryOverlay() {
        _uiState.update { it.copy(showHistoryOverlay = !it.showHistoryOverlay) }
    }

    fun setEnableLvl6(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(enableLvl6 = enabled) }
    }

    fun setEnableLvl7(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(enableLvl7 = enabled) }
    }

    fun setStickyBottomScroll(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(isStickyBottomScroll = enabled) }
    }

    private val pqcVault by lazy { com.example.serenitydroid.crypto.AndroidKeystoreVault(context) }

    fun clearCurrentSession() {
        _messages.value = emptyList()
        inferenceManager.resetConversation(_activePersona.value.systemPrompt)
        val currentId = _uiState.value.currentSessionId
        viewModelScope.launch(Dispatchers.IO) {
            val sessionDir = java.io.File(context.filesDir, "sessions")
            val file = java.io.File(sessionDir, "$currentId.json")
            if (file.exists()) file.delete()
            loadSessionList()
        }
    }

    fun createNewSession() {
        val newId = "session_${(System.currentTimeMillis() and 0x7FFFFFFF).toInt()}"
        _messages.value = emptyList()
        inferenceManager.resetConversation(_activePersona.value.systemPrompt)
        _uiState.update { it.copy(currentSessionId = newId, showHistoryOverlay = false) }
    }

    fun loadSession(sessionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val sessionDir = java.io.File(context.filesDir, "sessions")
            val file = java.io.File(sessionDir, "$sessionId.json")
            if (file.exists()) {
                runCatching {
                    val text = pqcVault.readSessionText(file, sessionId) ?: return@runCatching
                    val json = JSONObject(text)
                    val arr = json.getJSONArray("messages")
                    val list = mutableListOf<ChatMessage>()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        list.add(ChatMessage(o.getLong("id"), SenderType.valueOf(o.getString("sender")), o.getString("text")))
                    }
                    _messages.value = list
                    inferenceManager.resetConversation(_activePersona.value.systemPrompt)
                    _uiState.update { it.copy(currentSessionId = sessionId, showHistoryOverlay = false) }
                }
            }
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val sessionDir = java.io.File(context.filesDir, "sessions")
            val file = java.io.File(sessionDir, "$sessionId.json")
            if (file.exists()) file.delete()
            if (_uiState.value.currentSessionId == sessionId) {
                _messages.value = emptyList()
            }
            loadSessionList()
        }
    }

    fun clearAllSessions() {
        viewModelScope.launch(Dispatchers.IO) {
            val sessionDir = java.io.File(context.filesDir, "sessions")
            if (sessionDir.exists()) sessionDir.deleteRecursively()
            _messages.value = emptyList()
            _uiState.update { it.copy(sessions = emptyList()) }
        }
    }

    private fun saveCurrentSession() {
        if (_uiState.value.isGhostMode) return
        val msgs = _messages.value
        if (msgs.isEmpty()) return
        val currentId = _uiState.value.currentSessionId
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val sessionDir = java.io.File(context.filesDir, "sessions").apply { mkdirs() }
                val file = java.io.File(sessionDir, "$currentId.json")
                val json = JSONObject()
                json.put("id", currentId)
                val userMsg = msgs.firstOrNull { it.senderType == SenderType.USER }?.text?.take(35) ?: "Session"
                json.put("title", userMsg)
                json.put("timestamp", System.currentTimeMillis())
                val arr = JSONArray()
                for (m in msgs) {
                    val o = JSONObject()
                    o.put("id", m.id)
                    o.put("sender", m.senderType.name)
                    o.put("text", m.text)
                    arr.put(o)
                }
                json.put("messages", arr)
                pqcVault.writeSessionEnczV2(
                    file,
                    currentId,
                    json.toString().toByteArray(Charsets.UTF_8)
                )
                loadSessionList()
            }
        }
    }

    private fun loadSessionList() {
        viewModelScope.launch(Dispatchers.IO) {
            val sessionDir = java.io.File(context.filesDir, "sessions").apply { mkdirs() }
            val files = sessionDir.listFiles { _, name -> name.endsWith(".json") } ?: emptyArray()
            val list = files.mapNotNull { file ->
                runCatching {
                    val text = pqcVault.readSessionText(file, file.nameWithoutExtension)
                        ?: return@mapNotNull null
                    val json = JSONObject(text)
                    val id = json.getString("id")
                    val title = json.optString("title", "Session")
                    val timestamp = json.optLong("timestamp", file.lastModified())
                    val msgArr = json.getJSONArray("messages")
                    val msgList = mutableListOf<ChatMessage>()
                    for (i in 0 until msgArr.length()) {
                        val o = msgArr.getJSONObject(i)
                        msgList.add(ChatMessage(o.getLong("id"), SenderType.valueOf(o.getString("sender")), o.getString("text")))
                    }
                    ChatSession(id, title, timestamp, msgList)
                }.getOrNull()
            }.sortedByDescending { it.timestamp }
            _uiState.update { it.copy(sessions = list) }
        }
    }

    fun setEnablePersonaBackground(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(enablePersonaBackground = enabled) }
    }

    fun setShowThinkingProcess(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(showThinkingProcess = enabled) }
    }

    fun setGhostMode(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(isGhostMode = enabled) }
        if (enabled) {
            val currentId = _uiState.value.currentSessionId
            viewModelScope.launch(Dispatchers.IO) {
                val sessionDir = java.io.File(context.filesDir, "sessions")
                val file = java.io.File(sessionDir, "$currentId.json")
                if (file.exists()) file.delete()
                loadSessionList()
            }
        }
    }

    fun setHistoryLookupMode(mode: com.example.serenitydroid.data.HistoryLookupMode) {
        settingsRepository.updateSettings { it.copy(historyLookupMode = mode) }
    }

    private fun extractKeywords(text: String): Set<String> {
        val stopWords = setOf("the", "a", "an", "and", "or", "but", "in", "on", "at", "to", "for", "of", "with", "by", "from", "up", "about", "into", "over", "after", "is", "are", "was", "were", "be", "been", "being", "have", "has", "had", "do", "does", "did", "can", "could", "will", "would", "should", "what", "how", "where", "when", "who", "why", "this", "that", "these", "those", "it", "its", "my", "your", "his", "her", "their", "our", "me", "you", "him", "them", "us")
        return text.lowercase()
            .replace(Regex("[^a-zA-Z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length > 2 && it !in stopWords }
            .toSet()
    }

    private fun buildHistoryForInference(prompt: String, mode: com.example.serenitydroid.data.HistoryLookupMode): List<ChatMessage> {
        val currentMsgs = _messages.value
        val keywords = extractKeywords(prompt)

        return when (mode) {
            com.example.serenitydroid.data.HistoryLookupMode.NONE -> {
                currentMsgs.takeLast(2)
            }
            com.example.serenitydroid.data.HistoryLookupMode.SESSION -> {
                if (currentMsgs.size <= 4) {
                    currentMsgs
                } else {
                    val recent = currentMsgs.takeLast(4)
                    val extended = currentMsgs.dropLast(4)
                    val matchedExtended = if (keywords.isNotEmpty()) {
                        extended.filter { msg ->
                            val msgWords = extractKeywords(msg.text)
                            keywords.any { k -> k in msgWords || msg.text.contains(k, ignoreCase = true) }
                        }
                    } else emptyList()
                    matchedExtended + recent
                }
            }
            com.example.serenitydroid.data.HistoryLookupMode.ALL -> {
                val allSessions = _uiState.value.sessions
                val matchedFromOtherSessions = mutableListOf<ChatMessage>()
                if (keywords.isNotEmpty()) {
                    val currentId = _uiState.value.currentSessionId
                    for (session in allSessions) {
                        if (session.id == currentId) continue
                        for (msg in session.messages) {
                            if (msg.senderType == SenderType.SYSTEM) continue
                            val msgWords = extractKeywords(msg.text)
                            if (keywords.any { k -> k in msgWords || msg.text.contains(k, ignoreCase = true) }) {
                                matchedFromOtherSessions.add(msg)
                            }
                        }
                    }
                }
                val verifiedOtherContext = matchedFromOtherSessions.takeLast(6)
                verifiedOtherContext + currentMsgs
            }
        }
    }

    fun dismissConversionOffer() { _uiState.update { it.copy(conversionOfferModel = null) } }
    fun saveHistory() { saveCurrentSession() }
}
