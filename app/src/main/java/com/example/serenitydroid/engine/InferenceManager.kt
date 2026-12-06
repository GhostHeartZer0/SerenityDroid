package com.example.serenitydroid.engine

import android.content.Context
import android.graphics.Bitmap
import android.system.Os
import android.util.Log
import com.example.serenitydroid.jni.LlamaAndroid
import com.example.serenitydroid.model.ChatMessage
import com.example.serenitydroid.model.SenderType
import com.geniex.sdk.GenieXSdk
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.bean.ComputeUnitValue
import com.geniex.sdk.bean.LlmCreateInput
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.resume
import com.geniex.sdk.bean.LlmStreamResult as GenieStreamResult
import com.geniex.sdk.bean.ModelConfig as GenieModelConfig

enum class MediaModality {
    IMAGE,
    AUDIO
}

enum class KvQuant(val value: Int) {
    F16(1),
    Q8_0(8),
    Q4_0(2),
    Q4_1(3),
    Q5_0(6),
    Q5_1(7)
}

enum class DeviceBackendMode {
    AUTO,
    NPU,
    GPU,
    CPU
}

enum class EngineSelection {
    AUTO,
    LLAMA_CPP,
    GENIE_X
}

enum class EngineType {
    LLAMA_CPP,
    GENIE_X,
    UNKNOWN
}

data class ModelConfig(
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
    val kvCacheSize: Int = 4096,
    val bufferSize: Int = 1024,
    val waitOnFailure: Boolean = true,
    val retryDelayMs: Long = 1000L,
    val kvQuantK: KvQuant = KvQuant.F16,
    val kvQuantV: KvQuant = KvQuant.F16,
    val preferredEngine: EngineSelection = EngineSelection.AUTO,
    val gpuLayers: Int = 999,
    val nThreads: Int = 0,
    val repeatPenalty: Float = 1.1f
)

class InferenceManager(
    private val context: Context
) {
    init {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        try {
            Os.setenv("ADSP_LIBRARY_PATH", "$nativeLibDir;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp", true)
            Log.i(TAG, "Successfully set native ADSP_LIBRARY_PATH to $nativeLibDir")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set ADSP_LIBRARY_PATH: ${e.message}")
        }
        EngineRegistry.initializeOnce(context)
    }

    companion object {
        private const val TAG = "InferenceManager"

        const val LOGCAT_RECOMMENDED_FILTER = "adb logcat -s InferenceManager:V GenieXSdk:V LlamaNative:V *:S"

        private val CONTROL_TAG_REGEX = Regex(
            "(?i)</?(?:start_of_turn|end_of_turn|user_turn|model_turn|system_turn|bos|eos|eot_id|eom_id|start_header_id|end_header_id|im_start|im_end|pause|tool|tool_response|turn)(?:\\s*|:)?(?:user|model|system|assistant|tool)?/?>?|</s>|<s>|<\\|im_start\\|>|<\\|im_end\\|>",
            RegexOption.IGNORE_CASE
        )

        private val STOP_TAG_REGEX = Regex(
            "(?i)<end_of_turn>|<start_of_turn>|start_of_turn|<turn\\||</s>|<\\|eot_id\\|>|<\\|eom_id\\|>|<\\|im_end\\|>|<\\|start_header_id\\|>|<model>|<user>|<assistant>|user_turn|model_turn",
            RegexOption.IGNORE_CASE
        )

        private val TRAILING_PARTIAL_TAG_REGEX = Regex("<[/a-zA-Z0-9_\\-|]*$")

        fun stripControlTags(text: String): String {
            val stripped = CONTROL_TAG_REGEX.replace(text, "")
            return stripped
                .replace(Regex("(?i)^(?:user|model|system|assistant)\\s*\n"), "")
                .replace(Regex("(?i)\n(?:user|model|system|assistant)\\s*$"), "")
        }

        private var librariesLoaded = false

        fun ensureLibrariesLoaded() {
            if (librariesLoaded) return
            synchronized(this) {
                if (librariesLoaded) return
                Log.w(TAG, "==== SERENITY INFERENCE MANAGER PRE-LOADING RUNTIMES ====")
                Log.i(TAG, "Logcat filter command: $LOGCAT_RECOMMENDED_FILTER")
                listOf(
                    "omp",
                    "c++_shared", 
                    "ggml-base", 
                    "ggml", 
                    "llama", 
                    "serenity_llama",
                    "QnnHtp", 
                    "QnnSystem",
                    "geniex_core",
                    "geniex-proc",
                    "geniex_vlm",
                    "geniex",
                    "geniex_plugin_llama_cpp",
                    "geniex_plugin_qairt"
                ).forEach { lib ->
                    try {
                        System.loadLibrary(lib)
                        Log.i(TAG, "Successfully pre-loaded lib$lib.so")
                    } catch (e: Throwable) {
                        Log.v(TAG, "Pre-load lib$lib.so note: ${e.message}")
                    }
                }
                librariesLoaded = true
            }
        }
    }

    private var llmWrapper: LlmWrapper? = null
    private var currentModelPath: String? = null
    private var currentSystemPrompt: String? = null
    private var activeEngineType: EngineType = EngineType.UNKNOWN
    private var currentConfig: ModelConfig = ModelConfig()
    private var loadedMmprojPath: String? = null
    private var internalIsModelLoaded: Boolean = false
    private var internalIsMmprojLoaded: Boolean = false

    var activeBackendName: String = "NOT LOADED"
        private set

    val isModelLoaded: Boolean
        get() = internalIsModelLoaded && (
            (activeEngineType == EngineType.LLAMA_CPP) ||
            (activeEngineType == EngineType.GENIE_X && llmWrapper != null)
        )

    private fun isNpuSupported(): Boolean {
        return EngineRegistry.isNpuSupported
    }

    fun isGguf(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        try {
            file.inputStream().use { 
                val buffer = ByteArray(4)
                if (it.read(buffer) == 4) {
                    return String(buffer) == "GGUF"
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking magic number: ${e.message}")
        }
        return false
    }

    suspend fun ensureMultimodalReady(modality: MediaModality, searchDirs: List<File>): Result<String> = withContext(Dispatchers.IO) {
        when (activeEngineType) {
            EngineType.LLAMA_CPP -> {
                if (isMultimodalLoaded()) {
                    if (modality == MediaModality.AUDIO && !LlamaAndroid.supportsAudio()) {
                        return@withContext Result.failure(IllegalStateException("Loaded mmproj does not support audio."))
                    }
                    return@withContext Result.success("Multimodal ready (${File(loadedMmprojPath ?: "mmproj").name})")
                }
                val modelPath = currentModelPath ?: return@withContext Result.failure(IllegalStateException("No model loaded."))
                val modelFile = File(modelPath)
                val auxFiles = ModelRefresher().refreshAuxiliaryFiles(searchDirs)
                val mmproj = ModelRefresher().findMatchingMmproj(modelFile, auxFiles)
                    ?: return@withContext Result.failure(IllegalStateException("No matching mmproj-*.gguf found for ${modelFile.name}. Place the companion mmproj file in your Models folder."))

                var res = LlamaAndroid.loadMmproj(mmproj.absolutePath, useGpu = currentConfig.gpuLayers > 0)
                if (res != 0 && currentConfig.gpuLayers > 0) {
                    Log.w(TAG, "GPU loadMmproj failed, retrying with CPU fallback (useGpu = false)")
                    res = LlamaAndroid.loadMmproj(mmproj.absolutePath, useGpu = false)
                }
                if (res != 0) {
                    internalIsMmprojLoaded = false
                    return@withContext Result.failure(IllegalStateException("Failed to load ${mmproj.name}: ${LlamaAndroid.getLastError()}"))
                }
                internalIsMmprojLoaded = true
                loadedMmprojPath = mmproj.absolutePath
                Result.success("Loaded ${mmproj.name}")
            }
            EngineType.GENIE_X -> {
                Result.failure(UnsupportedOperationException("Multimodal input is not supported on Genie X. Switch Preferred Engine to LLAMA (or AUTO) in Settings."))
            }
            else -> Result.failure(IllegalStateException("No active engine."))
        }
    }

    fun isMultimodalLoaded(): Boolean = internalIsMmprojLoaded && (activeEngineType == EngineType.LLAMA_CPP)

    suspend fun loadModel(
        modelPath: String, 
        backendMode: DeviceBackendMode = DeviceBackendMode.AUTO,
        config: ModelConfig = ModelConfig(),
        systemPrompt: String? = null
    ): Int = withContext(Dispatchers.IO) {
        ensureLibrariesLoaded()
        unloadModelInternal()

        val modelFile = File(modelPath)
        if (!modelFile.exists() || !modelFile.canRead() || modelFile.length() == 0L) {
            Log.e(TAG, "Model file invalid or missing: $modelPath")
            activeBackendName = "INVALID FILE"
            return@withContext -1
        }

        currentModelPath = modelPath
        currentConfig = config
        currentSystemPrompt = systemPrompt
        val ext = modelFile.extension.lowercase()
        val isGgufFile = ext == "gguf" || isGguf(modelFile)

        Log.d(TAG, "Loading model: $modelPath (ext: $ext, isGguf: $isGgufFile, preferredEngine: ${config.preferredEngine})")

        return@withContext when {
            config.preferredEngine == EngineSelection.GENIE_X -> {
                Log.i(TAG, "Engine Override: GENIE_X explicitly requested.")
                loadGenieModel(modelPath, backendMode, config)
            }
            config.preferredEngine == EngineSelection.LLAMA_CPP || isGgufFile -> {
                Log.i(TAG, "Routing GGUF to native llama.cpp (target=$backendMode)")
                val effectiveBackend = when (backendMode) {
                    DeviceBackendMode.CPU -> DeviceBackendMode.CPU
                    DeviceBackendMode.NPU -> DeviceBackendMode.NPU
                    else -> DeviceBackendMode.GPU
                }
                val res = loadLlamaModel(modelPath, effectiveBackend, config)
                if (res == 0) {
                    0
                } else if (effectiveBackend != DeviceBackendMode.CPU) {
                    Log.w(TAG, "llama.cpp GPU/NPU load failed ($res), retrying on CPU...")
                    loadLlamaModel(modelPath, DeviceBackendMode.CPU, config)
                } else {
                    res
                }
            }
            else -> {
                Log.w(TAG, "Unsupported model format for native llama.cpp: $modelPath")
                activeBackendName = "UNSUPPORTED FORMAT ($ext)"
                -1
            }
        }
    }

    private suspend fun loadGenieModel(
        modelPath: String,
        backendMode: DeviceBackendMode = DeviceBackendMode.AUTO,
        config: ModelConfig = ModelConfig()
    ): Int {
        Log.d(TAG, "Loading model via Qualcomm Genie X: $modelPath (Mode: $backendMode)")
        activeEngineType = EngineType.GENIE_X
        try {
            val sdk = GenieXSdk.getInstance()
            
            val initResult = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                sdk.init(context, object : GenieXSdk.InitCallback {
                    override fun onSuccess() {
                        Log.i(TAG, "GenieX SDK initialized successfully")
                        continuation.resume(true)
                    }
                    override fun onFailure(reason: String) {
                        Log.e(TAG, "GenieX SDK initialization failed: $reason")
                        continuation.resume(false)
                    }
                })
            }

            if (!initResult) {
                activeBackendName = "GENIE_X INIT FAILED"
                return -1
            }

            val backendsToTry = when (backendMode) {
                DeviceBackendMode.NPU -> listOf(ComputeUnitValue.NPU)
                DeviceBackendMode.GPU -> listOf(ComputeUnitValue.GPU)
                DeviceBackendMode.CPU -> listOf(ComputeUnitValue.CPU)
                DeviceBackendMode.AUTO -> listOf(ComputeUnitValue.NPU, ComputeUnitValue.GPU, ComputeUnitValue.CPU)
            }

            val modelName = File(modelPath).nameWithoutExtension
            val ext = File(modelPath).extension.lowercase()
            val isQairt = ext == "bin" || ext == "dlc" || ext == "zip"
            val pluginId = if (isQairt) {
                try { GenieXSdk.PLUGIN_ID_QAIRT } catch (_: Throwable) { "qairt" }
            } else {
                GenieXSdk.PLUGIN_ID_LLAMA_CPP
            }

            val modelDir = File(modelPath).parentFile
            val tokenizerFile = File(modelDir, "tokenizer.model").takeIf { it.exists() }
                ?: File(modelDir, "tokenizer.json").takeIf { it.exists() }
            val tokenizerPath = tokenizerFile?.absolutePath ?: modelPath
            Log.i(TAG, "Genie X tokenizer path set to: $tokenizerPath, pluginId=$pluginId, isQairt=$isQairt")

            for (computeUnit in backendsToTry) {
                Log.d(TAG, "Attempting Genie X build on ${computeUnit.name} (Code: ${computeUnit.value}) using pluginId=$pluginId")
                
                val layers = if (computeUnit == ComputeUnitValue.CPU || isQairt) 0 else {
                    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                    val memInfo = android.app.ActivityManager.MemoryInfo()
                    am?.getMemoryInfo(memInfo)
                    val availGb = memInfo.availMem / (1024.0 * 1024.0 * 1024.0)
                    when {
                        availGb >= 6.0 -> 999
                        availGb >= 4.0 -> 32
                        else -> 16
                    }
                }
                val nCtxVal = if (isQairt) 0 else config.kvCacheSize
                Log.d(TAG, "Genie X config: dynamic layers=$layers, nCtx=$nCtxVal")
                
                val genieConfig = GenieModelConfig(
                    nCtx = nCtxVal, 
                    nGpuLayers = layers,
                    nThreads = 0
                )

                try {
                    val genieMethods = genieConfig::class.java.methods
                    genieMethods.find { it.name == "setLogLevel" }?.invoke(genieConfig, 3)
                    val mmapSetter = genieMethods.find { it.name.lowercase().contains("mmap") && it.parameterTypes.size == 1 }
                    val faSetter = genieMethods.find { it.name.lowercase().contains("flash") && it.parameterTypes.size == 1 }
                    mmapSetter?.invoke(genieConfig, true)
                    faSetter?.invoke(genieConfig, true)
                } catch (e: Exception) {
                    Log.w(TAG, "GenieConfig discovery failed: ${e.message}")
                }

                val input = LlmCreateInput(
                    model_name = modelName,
                    model_path = modelPath,
                    tokenizer_path = tokenizerPath, 
                    config = genieConfig,
                    runtime_id = pluginId,
                    compute_unit = computeUnit.value
                )

                val result = LlmWrapper.builder().llmCreateInput(input).build()
                
                if (result.isSuccess) {
                    this.llmWrapper = result.getOrNull()
                    activeEngineType = EngineType.GENIE_X
                    internalIsModelLoaded = true
                    activeBackendName = "Genie X (${computeUnit.name} / $pluginId)"
                    Log.i(TAG, "Successfully initialized Genie X LlmWrapper for $modelName on ${computeUnit.name} ($pluginId)")
                    delay(300)
                    return 0
                } else {
                    val err = result.exceptionOrNull()?.message ?: "Unknown error"
                    Log.w(TAG, "Genie X build failed on ${computeUnit.name}: $err")
                }
            }

            internalIsModelLoaded = false
            activeBackendName = "GENIE_X ALL BACKENDS FAILED"
            return -1
        } catch (e: Exception) {
            Log.e(TAG, "Genie X loading failed: ${e.message}", e)
            internalIsModelLoaded = false
            activeBackendName = "GENIE_X EXCEPTION"
            return -1
        }
    }

    private fun loadLlamaModel(modelPath: String, backendMode: DeviceBackendMode, config: ModelConfig): Int {
        Log.d(TAG, "Loading model using llama.cpp engine: $modelPath (Backend: $backendMode)")
        activeEngineType = EngineType.LLAMA_CPP
        
        val threadCount = if (config.nThreads > 0) {
            config.nThreads
        } else {
            maxOf(2, Runtime.getRuntime().availableProcessors() / 2)
        }
        
        val hintsToTry = when (backendMode) {
            DeviceBackendMode.NPU -> listOf("HTP", "CPU")
            DeviceBackendMode.GPU -> listOf("OpenCL", "CPU")
            DeviceBackendMode.CPU -> listOf("CPU")
            DeviceBackendMode.AUTO -> listOf("HTP", "OpenCL", "CPU")
        }

        var res = -1
        for (backendHint in hintsToTry) {
            val requestedLayers = if (backendHint == "CPU") 0 else config.gpuLayers
            Log.d(TAG, "Attempting llama.cpp load with backendHint=$backendHint, requestedLayers=$requestedLayers")
            res = LlamaAndroid.loadModel(
                modelPath, 
                requestedLayers, 
                config.kvCacheSize, 
                threadCount, 
                null,
                config.kvQuantK.value,
                config.kvQuantV.value,
                if (config.enableFlashAttn) 1 else 0,
                backendHint
            )
            if (res == 0) break
        }

        if (res == 0) {
            activeEngineType = EngineType.LLAMA_CPP
            internalIsModelLoaded = true
            activeBackendName = LlamaAndroid.getBackendName()
            if (backendMode == DeviceBackendMode.CPU || (backendMode == DeviceBackendMode.AUTO && activeBackendName.contains("CPU"))) {
                Log.w(TAG, "Running in SEVERE COMPATIBILITY MODE: CPU only. Performance will be limited.")
            }
            Log.i(TAG, "Successfully loaded llama.cpp model ($activeBackendName)")
            return 0
        } else {
            Log.e(TAG, "Failed to load llama.cpp model: $res")
            internalIsModelLoaded = false
            activeBackendName = "LLAMA_CPP FAILED ($res)"
            return -1
        }
    }

    fun generateResponse(
        history: List<ChatMessage>,
        image: Bitmap? = null,
        mediaBytes: ByteArray? = null,
        systemPrompt: String? = null
    ): Flow<String> = flow {
        if (!isModelLoaded) throw IllegalStateException("Model is not loaded.")
        val prompt = history.lastOrNull { it.senderType == SenderType.USER }?.text ?: ""
        Log.d(TAG, "Generating response for prompt: ${prompt.take(50)}...")
        
        if (activeEngineType == EngineType.GENIE_X) {
            if (image != null || mediaBytes != null) {
                throw UnsupportedOperationException("Multimodal input is not supported on Genie X. Switch Preferred Engine to LLAMA (or AUTO) in Settings.")
            }
            llmWrapper?.let { wrapper ->
                val formattedPrompt = applyChatTemplate(history, systemPrompt)
                val genConfig = com.geniex.sdk.bean.GenerationConfig(
                    maxTokens = currentConfig.maxTokens,
                    stopWords = arrayOf(
                        "<end_of_turn>", "<start_of_turn>", "<turn|>", "</s>", 
                        "\nuser", "\nmodel", "<model>", "<user>", "<assistant>",
                        "user\n", "model\n", "assistant\n", "### User:", "### Assistant:"
                    )
                )
                
                val fullResponseRaw = StringBuilder()
                var lastCleanLength = 0
                var stopTriggered = false

                wrapper.generateStreamFlow(formattedPrompt, genConfig).collect { result ->
                    if (stopTriggered || (result as Any?) == null) return@collect
                    
                    when (result) {
                        is GenieStreamResult.Token -> {
                            val tokenText = result.text
                            if (tokenText.isEmpty()) return@collect
                            
                            fullResponseRaw.append(tokenText)
                            val currentRaw = fullResponseRaw.toString()
                            
                            val stopMatch = STOP_TAG_REGEX.find(currentRaw)
                            if (stopMatch != null) {
                                val textBeforeStop = currentRaw.substring(0, stopMatch.range.first)
                                val cleanBefore = stripControlTags(textBeforeStop)
                                val safeBefore = cleanBefore.replace(TRAILING_PARTIAL_TAG_REGEX, "")
                                if (safeBefore.length > lastCleanLength) {
                                    emit(safeBefore.substring(lastCleanLength))
                                    lastCleanLength = safeBefore.length
                                }
                                stopTriggered = true
                                return@collect
                            }

                            val cleanFull = stripControlTags(currentRaw)
                            val safeFull = cleanFull.replace(TRAILING_PARTIAL_TAG_REGEX, "")
                            if (safeFull.length > lastCleanLength) {
                                val newText = safeFull.substring(lastCleanLength)
                                emit(newText)
                                lastCleanLength = safeFull.length
                            }
                            kotlinx.coroutines.yield()
                        }
                        is GenieStreamResult.Completed -> {
                            Log.d(TAG, "GenieX stream completed successfully")
                            stopTriggered = true
                        }
                        is GenieStreamResult.Error -> {
                            val reason = result.throwable.message ?: result.throwable.toString()
                            Log.e(TAG, "GenieX stream error: $reason")
                            stopTriggered = true
                        }
                    }
                }

                val finalClean = stripControlTags(fullResponseRaw.toString()).replace(TRAILING_PARTIAL_TAG_REGEX, "").trimEnd()
                if (finalClean.length > lastCleanLength) {
                    val remaining = finalClean.substring(lastCleanLength)
                    if (remaining.isNotEmpty()) emit(remaining)
                }
            }
        } else if (activeEngineType == EngineType.LLAMA_CPP) {
            val formattedPrompt = applyChatTemplate(history, systemPrompt)
            val mediaBufferList = mutableListOf<ByteArray>()
            if (mediaBytes != null && mediaBytes.isNotEmpty()) {
                mediaBufferList.add(mediaBytes)
            } else if (image != null) {
                val resizedBitmap = if (image.width > 1024 || image.height > 1024) {
                    val maxDim = maxOf(image.width, image.height)
                    val scale = 1024f / maxDim
                    Bitmap.createScaledBitmap(image, (image.width * scale).toInt(), (image.height * scale).toInt(), true)
                } else image

                val baos = ByteArrayOutputStream()
                resizedBitmap.compress(Bitmap.CompressFormat.JPEG, 90, baos)
                mediaBufferList.add(baos.toByteArray())
            }

            val res = if (mediaBufferList.isNotEmpty()) {
                if (!isMultimodalLoaded()) {
                    throw IllegalStateException("Multimodal projector (mmproj) is not loaded.")
                }
                val promptWithMedia = "<__media__>\n$formattedPrompt"
                LlamaAndroid.completion_init_multimodal(
                    prompt = promptWithMedia,
                    mediaBuffers = mediaBufferList.toTypedArray(),
                    temp = currentConfig.temperature,
                    topK = currentConfig.topK,
                    topP = currentConfig.topP,
                    minP = currentConfig.minP,
                    penaltyRepeat = currentConfig.repeatPenalty,
                    penaltyFreq = currentConfig.frequencyPenalty,
                    penaltyPresent = currentConfig.presencePenalty
                )
            } else {
                LlamaAndroid.completion_init(
                    prompt = formattedPrompt,
                    temp = currentConfig.temperature,
                    topK = currentConfig.topK,
                    topP = currentConfig.topP,
                    minP = currentConfig.minP,
                    penaltyRepeat = currentConfig.repeatPenalty,
                    penaltyFreq = currentConfig.frequencyPenalty,
                    penaltyPresent = currentConfig.presencePenalty
                )
            }

            if (res != 0) {
                val err = LlamaAndroid.getLastError()
                val msg = if (err.isNotBlank()) err else "Generation init failed (code $res)."
                throw IllegalStateException(msg)
            }

            val fullResponseRaw = StringBuilder()
            var lastCleanLength = 0
            var generatedTokens = 0
            val maxGenTokens = currentConfig.maxTokens.coerceAtLeast(1)
            
            while (generatedTokens < maxGenTokens) {
                val token = LlamaAndroid.completion_loop()
                if (token == "[EOS]" || token.isEmpty()) break
                generatedTokens++
                
                fullResponseRaw.append(token)
                val currentRaw = fullResponseRaw.toString()
                
                val stopMatch = STOP_TAG_REGEX.find(currentRaw)
                if (stopMatch != null) {
                    val textBeforeStop = currentRaw.substring(0, stopMatch.range.first)
                    val cleanBefore = stripControlTags(textBeforeStop)
                    val safeBefore = cleanBefore.replace(TRAILING_PARTIAL_TAG_REGEX, "")
                    if (safeBefore.length > lastCleanLength) {
                        emit(safeBefore.substring(lastCleanLength))
                        lastCleanLength = safeBefore.length
                    }
                    break
                }

                val cleanFull = stripControlTags(currentRaw)
                val safeFull = cleanFull.replace(TRAILING_PARTIAL_TAG_REGEX, "")
                if (safeFull.length > lastCleanLength) {
                    val newText = safeFull.substring(lastCleanLength)
                    emit(newText)
                    lastCleanLength = safeFull.length
                }
                
                currentCoroutineContext().ensureActive()
                kotlinx.coroutines.yield()
            }

            val finalClean = stripControlTags(fullResponseRaw.toString()).replace(TRAILING_PARTIAL_TAG_REGEX, "").trimEnd()
            if (finalClean.length > lastCleanLength) {
                val remaining = finalClean.substring(lastCleanLength)
                if (remaining.isNotEmpty()) emit(remaining)
            }
        }
    }.flowOn(Dispatchers.IO)

    fun stripControlTags(text: String): String = Companion.stripControlTags(text)

    fun cancelGeneration() {
        try {
            LlamaAndroid.cancelGeneration()
        } catch (_: Exception) {}
    }

    fun resetConversation(systemPrompt: String? = currentSystemPrompt) {
        currentSystemPrompt = systemPrompt
        if (activeEngineType == EngineType.LLAMA_CPP) {
            try {
                LlamaAndroid.clearKvCache()
                Log.i(TAG, "Cleared llama.cpp KV cache.")
            } catch (_: Exception) {}
        }
    }

    fun stripThoughtBlocks(text: String): String {
        return text
            .replace(Regex("(?s)<\\|channel>thought.*?<channel\\|>"), "")
            .replace(Regex("(?s)<\\|channel>thought.*$"), "")
            .replace(Regex("(?s)^.*?<channel\\|>"), "")
            .replace(Regex("(?s)<think>.*?</think>"), "")
            .replace(Regex("(?s)<thought>.*?</thought>"), "")
            .replace(Regex("(?is)<think>.*$"), "")
            .replace(Regex("(?is)<thought>.*$"), "")
            .replace(Regex("(?is)^.*?</think>"), "")
            .replace(Regex("(?is)^.*?</thought>"), "")
            .trim()
    }

    private fun applyChatTemplate(history: List<ChatMessage>, systemPrompt: String? = null): String {
        val roles = mutableListOf<String>()
        val contents = mutableListOf<String>()

        if (!systemPrompt.isNullOrBlank()) {
            roles.add("system")
            contents.add(systemPrompt.trim())
        }

        val contextHistory = history.filter { it.text != "..." }.takeLast(10)
        for (msg in contextHistory) {
            var cleanText = stripControlTags(msg.text).trim()
            if (cleanText.isEmpty()) continue

            cleanText = cleanText.replace(Regex("(?i)^(?:user|model|system|assistant)\\n+"), "").trim()
            if (cleanText.isEmpty()) continue

            if (msg.senderType == SenderType.BOT) {
                cleanText = stripThoughtBlocks(cleanText)
                if (cleanText.isEmpty()) continue
            }

            when (msg.senderType) {
                SenderType.USER -> {
                    roles.add("user")
                    contents.add(cleanText)
                }
                SenderType.BOT -> {
                    roles.add("assistant")
                    contents.add(cleanText)
                }
                else -> {}
            }
        }

        if (activeEngineType == EngineType.LLAMA_CPP && roles.isNotEmpty()) {
            try {
                val nativePrompt = LlamaAndroid.applyChatTemplate(
                    roles.toTypedArray(),
                    contents.toTypedArray(),
                    true
                )
                if (nativePrompt.isNotBlank()) {
                    return nativePrompt
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Native GGUF chat template failed, using Gemma fallback: ${e.message}")
            }
        }

        val sb = StringBuilder()
        sb.append("<bos>")
        for (i in roles.indices) {
            val mappedRole = if (roles[i] == "assistant") "model" else roles[i]
            sb.append("<start_of_turn>$mappedRole\n${contents[i]}<end_of_turn>\n")
        }
        sb.append("<start_of_turn>model\n")
        return sb.toString()
    }

    suspend fun runBenchmark(): String = withContext(Dispatchers.IO) {
        if (!isModelLoaded) return@withContext "Error: Model not loaded"
        
        val start = System.currentTimeMillis()
        var tokens = 0
        try {
            if (activeEngineType == EngineType.LLAMA_CPP) {
                val initRes = LlamaAndroid.completion_init("Why is the sky blue?")
                if (initRes != 0) return@withContext "Error: Benchmark init failed (${LlamaAndroid.getLastError()})"
                repeat(30) {
                    val t = LlamaAndroid.completion_loop()
                    if (t == "[EOS]" || t.isEmpty()) return@repeat
                    tokens++
                }
            }
            val end = System.currentTimeMillis()
            val seconds = (end - start) / 1000f
            val tps = if (seconds > 0) tokens / seconds else 0f
            return@withContext java.util.Locale.US.let { String.format(it, "%.2f tokens/sec", tps) }
        } catch (e: Exception) {
            return@withContext "Error: ${e.message}"
        }
    }

    suspend fun unloadModel() = withContext(Dispatchers.IO) {
        unloadModelInternal()
    }

    private fun unloadModelInternal() {
        try {
            LlamaAndroid.unloadMmproj()
        } catch (_: Exception) {}
        try {
            when (activeEngineType) {
                EngineType.GENIE_X -> {
                    llmWrapper?.destroy()
                    Thread.sleep(100)
                }
                EngineType.LLAMA_CPP -> {
                    LlamaAndroid.unloadModel()
                    Thread.sleep(100)
                }
                else -> {}
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            internalIsModelLoaded = false
            internalIsMmprojLoaded = false
            llmWrapper = null
            loadedMmprojPath = null
            activeEngineType = EngineType.UNKNOWN
            activeBackendName = "NOT LOADED"
        }
    }

    fun getModelVerboseDetails(): String {
        val path = currentModelPath ?: return "No model loaded."
        val file = File(path)
        if (!file.exists()) return "Model file missing: $path"
        val sizeMb = file.length() / (1024f * 1024f)
        return String.format(
            java.util.Locale.US,
            "File: %s\nEngine: %s\nSize: %.2f MB\nBackend: %s\nState: %s",
            file.name,
            activeEngineType.name,
            sizeMb,
            activeBackendName,
            if (isModelLoaded) "READY" else "NOT READY"
        )
    }

    fun getNpuDiagnosticInfo(): NpuDiagnosticStatus {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val libDirFile = File(nativeLibDir)
        val splitManager = SplitInstallManagerFactory.create(context)
        
        val isModuleInstalled = splitManager.installedModules.contains("serenity_npu")
        val hasGenieXSo = File(libDirFile, "libgeniex.so").exists()
        val hasLlamaPluginSo = File(libDirFile, "libgeniex_plugin_llama_cpp.so").exists()
        val hasQairtPluginSo = File(libDirFile, "libgeniex_plugin_qairt.so").exists()
        val hasQnnHtpSo = File(libDirFile, "libQnnHtp.so").exists()
        val hasOmpSo = File(libDirFile, "libomp.so").exists()

        return NpuDiagnosticStatus(
            isNpuCapable = isNpuSupported() || hasQnnHtpSo,
            genieXModuleInstalled = isModuleInstalled,
            hasGenieXCore = hasGenieXSo,
            hasLlamaPlugin = hasLlamaPluginSo,
            hasQairtPlugin = hasQairtPluginSo,
            hasQnnHtp = hasQnnHtpSo,
            hasOpenMp = hasOmpSo,
            nativeLibDir = nativeLibDir
        )
    }
}

data class NpuDiagnosticStatus(
    val isNpuCapable: Boolean,
    val genieXModuleInstalled: Boolean,
    val hasGenieXCore: Boolean,
    val hasLlamaPlugin: Boolean,
    val hasQairtPlugin: Boolean,
    val hasQnnHtp: Boolean,
    val hasOpenMp: Boolean,
    val nativeLibDir: String
)
