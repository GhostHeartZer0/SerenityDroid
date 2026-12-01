# SerenityDroid Code Changes Plan

Source baseline: `SerenityDroid.zip` (Google Drive `Buncakes`, modified `2026-11-29T23:52:18Z`).

This document specifies every file, line range, and code change required to resolve four items:
1. Keyboard / IME dead-space bug on the chat screen.
2. Replacing **AI Core & Backend Controls** with **AI Core & Quick Settings** (History, KV Cache Size, KV Cache Quant, Ghost Mode).
3. End-to-end multimodal file selection, on-demand projector loading, wait states, and visible error handling.
4. Direct local model scanning and compatibility for `Internal storage/Serenity Droid/Models` on Galaxy S25+ (Android 15/16, `targetSdk = 36`).

## Change Summary by File

| File | Scope | Key Changes |
| :--- | :--- | :--- |
| `app/src/main/AndroidManifest.xml` | IME + Storage | Add `android:windowSoftInputMode="adjustResize"` on `.MainActivity`; add `MANAGE_EXTERNAL_STORAGE` permission. |
| `app/src/main/java/com/example/serenitydroid/MainActivity.kt` | Edge-to-Edge | Call `enableEdgeToEdge()` in `onCreate()` before `setContent`. |
| `app/src/main/java/com/example/serenitydroid/ui/SerenityHomeScreen.kt` | IME + Quick Settings + Errors | Fix double insets & `imePadding()` placement; rebuild `QuickCoreBottomSheet`; add `SnackbarHost`, error banner, and multimodal loading/ready/error chip states. |
| `app/src/main/java/com/example/serenitydroid/ChatViewModel.kt` | State + Multimodal + Storage | Add `needsCoreReload`, `isMultimodalLoading`, `isMultimodalReady`, `multimodalStatusMessage`, `attachmentError`; allow attachment-only sends; await multimodal load on send; scan external `Serenity Droid/Models` + `filesDir/Models`. |
| `app/src/main/java/com/example/serenitydroid/engine/ModelRefresher.kt` | Storage + Pairing | Support scanning multiple model directories; add `findMatchingMmproj()`; expose paired `mmprojFile` on `ModelFile`; remove unsupported extensions (`onnx`, `ort`). |
| `app/src/main/java/com/example/serenitydroid/engine/InferenceManager.kt` | Multimodal Engine | Add `ensureMultimodalReady()`; wire `LlamaAndroid.loadMmproj()` + `completion_init_multimodal()`; fix LiteRT-LM `visionBackend` + `Contents.of(Content.ImageBytes(...))`; return explicit error on Genie X multimodal. |
| `app/src/main/java/com/example/serenitydroid/jni/LlamaAndroid.kt` | JNI Bindings | Add `loadMmproj`, `unloadMmproj`, `isMultimodalLoaded`, `supportsAudio`, `getLastError`, and `completion_init_multimodal`. |
| `app/src/main/cpp/CMakeLists.txt` | Native Build | Build and link `llama.cpp`'s `mtmd` static target into `serenity_llama` and add `llama.cpp/tools/mtmd` include path. |
| `app/src/main/cpp/llama-android.cpp` | Native Multimodal | Integrate `mtmd_context` lifecycle, on-demand `mtmd_init_from_file`, bitmap buffer ingestion, `mtmd_tokenize`, `mtmd_helper_eval_chunks`, and native error reporting. |
| `app/src/main/java/com/example/serenitydroid/ui/SettingsScreen.kt` | Storage Permission UI | Add storage access status & one-tap `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` grant button in the `MODELS` tab. |

---

## 1. Fix Keyboard / IME Dead-Space Bug

### Root Cause
- `app/build.gradle.kts:16` sets `targetSdk = 36` (Android 15/16 enforces edge-to-edge), but `MainActivity.kt:47` never calls `enableEdgeToEdge()` and `AndroidManifest.xml:22-26` omits `android:windowSoftInputMode="adjustResize"`.
- `SerenityHomeScreen.kt:340-426` applies `Scaffold` `padding` to the outer `Column`, and `ChatInputArea` (`lines 774–779`) applies `.navigationBarsPadding().imePadding()` **above** `SystemControlsRow`. When the soft keyboard opens, ~300dp of bottom padding is inserted *between* `ChatInputArea` and `SystemControlsRow` on top of system/Scaffold insets.

### 1.1 `app/src/main/AndroidManifest.xml` (lines 22–26)
Add `android:windowSoftInputMode="adjustResize"` to `.MainActivity`:

```xml
<activity
    android:name=".MainActivity"
    android:exported="true"
    android:label="@string/app_name"
    android:theme="@style/Theme.SerenityDroid"
    android:windowSoftInputMode="adjustResize">
```

### 1.2 `app/src/main/java/com/example/serenitydroid/MainActivity.kt` (lines 47–51)
Import `androidx.activity.enableEdgeToEdge` and call it in `onCreate()`:

```kotlin
override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    ...
}
```

### 1.3 `app/src/main/java/com/example/serenitydroid/ui/SerenityHomeScreen.kt` (lines 290–428, 774–780)
1. Pass `contentWindowInsets = WindowInsets.statusBars` to `Scaffold` so `Scaffold` handles only the top bar inset and does not double-count bottom navigation bar padding.
2. Remove `.navigationBarsPadding()` and `.imePadding()` from `ChatInputArea` (`lines 777–778`).
3. Wrap `ChatInputArea` and `SystemControlsRow` in a single bottom dock `Column` with `.navigationBarsPadding().imePadding()` applied **once** at the bottom of the screen.
4. Optionally collapse `SystemControlsRow` while the keyboard is visible using `WindowInsets.isImeVisible` so the input field sits flush above the keyboard:

```kotlin
val isImeVisible = WindowInsets.isImeVisible

Scaffold(
    snackbarHost = { SnackbarHost(snackbarHostState) },
    contentWindowInsets = WindowInsets.statusBars,
    topBar = { /* existing CenterAlignedTopAppBar */ },
    containerColor = SerenityBackground
) { padding ->
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .navigationBarsPadding()
            .imePadding()
    ) {
        // LinearProgressIndicator + Box(weight(1f)) chat list ...

        ChatInputArea(
            // Remove .navigationBarsPadding().imePadding() inside ChatInputArea!
            ...
        )

        AnimatedVisibility(visible = !isImeVisible) {
            SystemControlsRow(
                selectedLevel = activePersona.level,
                availableLevels = viewModel.getAvailableLevels(),
                onApplyLevel = { viewModel.setSelectedLevel(it) }
            )
        }
    }
}
```

---

## 2. Replace "AI Core & Backend Controls" with "AI Core & Quick Settings"

### 2.1 `app/src/main/java/com/example/serenitydroid/ui/SerenityHomeScreen.kt` (`QuickCoreBottomSheet`, lines 467–533)
Replace the backend buttons with a scrollable **Quick Settings** section exposing History Mode, KV Cache Size, KV Cache Quant (K/V), and Ghost Mode:

```kotlin
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickCoreBottomSheet(
    viewModel: ChatViewModel,
    uiState: com.example.serenitydroid.UiState,
    onDismiss: () -> Unit,
    onOpenInfo: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SerenitySurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "AI CORE & QUICK SETTINGS",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = SerenityAccent
                )
            )

            // 1. AI Core Selector + Load/Unload + Hardware Info
            ActiveModelSelector(viewModel, uiState)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!uiState.isModelLoaded) {
                    Button(
                        onClick = { viewModel.loadModel(); onDismiss() },
                        modifier = Modifier.weight(1f),
                        enabled = !uiState.isModelLoading,
                        colors = ButtonDefaults.buttonColors(containerColor = SerenityAccent)
                    ) {
                        Text(
                            if (uiState.isModelLoading) "INITIALIZING..." else "LOAD CORE",
                            color = SerenityBackground,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    Button(
                        onClick = { viewModel.offloadModel(); onDismiss() },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = SerenityError)
                    ) {
                        Text("UNLOAD CORE", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
                IconButton(
                    onClick = { onDismiss(); onOpenInfo() },
                    modifier = Modifier.background(SerenityBackground, CircleShape).size(40.dp)
                ) {
                    Icon(Icons.Default.Info, contentDescription = "Hardware Info", tint = SerenityAccent)
                }
            }

            if (uiState.needsCoreReload && uiState.isModelLoaded) {
                Button(
                    onClick = { viewModel.reloadIfLoaded(); onDismiss() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = SerenityInference)
                ) {
                    Text("APPLY KV CHANGES & RELOAD CORE", color = SerenityBackground, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }

            HorizontalDivider(color = SerenityBackground)

            // 2. Quick Settings: History Context Mode
            Text("HISTORY CONTEXT", style = MaterialTheme.typography.labelSmall, color = SerenityTextDim, fontFamily = FontFamily.Monospace)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                com.example.serenitydroid.data.HistoryLookupMode.entries.forEach { mode ->
                    FilterChip(
                        selected = uiState.historyLookupMode == mode,
                        onClick = { viewModel.setHistoryLookupMode(mode) },
                        label = { Text(mode.name, fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                        modifier = Modifier.weight(1f),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SerenityAccent,
                            selectedLabelColor = SerenityBackground,
                            containerColor = SerenityBackground,
                            labelColor = Color.White
                        )
                    )
                }
            }

            // 3. Quick Settings: KV Cache Size
            Text("KV CACHE SIZE", style = MaterialTheme.typography.labelSmall, color = SerenityTextDim, fontFamily = FontFamily.Monospace)
            val kvOptions = listOf(2048, 4096, 8192, 16384, 32768)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                kvOptions.forEach { size ->
                    val isSelected = uiState.kvCacheSize == size
                    Button(
                        onClick = { viewModel.setKvCacheSize(size) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isSelected) SerenityAccent else SerenityBackground
                        ),
                        modifier = Modifier.weight(1f).height(36.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp)
                    ) {
                        Text(
                            "${size / 1024}K",
                            color = if (isSelected) SerenityBackground else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // 4. Quick Settings: KV Cache Quantization (reusing KvQuantSelector from ModelParametersScreen.kt)
            Text("KV CACHE QUANTIZATION", style = MaterialTheme.typography.labelSmall, color = SerenityTextDim, fontFamily = FontFamily.Monospace)
            Card(colors = CardDefaults.cardColors(containerColor = SerenityBackground)) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    KvQuantSelector("K Cache", uiState.kvQuantK) { viewModel.setParameter(kvK = it) }
                    HorizontalDivider(color = SerenitySurface)
                    KvQuantSelector("V Cache", uiState.kvQuantV) { viewModel.setParameter(kvV = it) }
                }
            }

            // 5. Quick Settings: Ghost Mode
            Card(colors = CardDefaults.cardColors(containerColor = SerenityBackground)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Ghost Mode (Ephemeral)", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        Text("RAM-only chat; sessions are not written to disk", color = SerenityTextDim, fontSize = 11.sp)
                    }
                    Switch(
                        checked = uiState.isGhostMode,
                        onCheckedChange = { viewModel.setGhostMode(it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = SerenityAccent)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
```

### 2.2 `app/src/main/java/com/example/serenitydroid/ChatViewModel.kt`
- Add `val needsCoreReload: Boolean = false` to `UiState`.
- Inside `setParameter(...)` (`lines 196–230`), if `kvSize != null || kvK != null || kvV != null` and `_uiState.value.isModelLoaded`, set `needsCoreReload = true`.
- Reset `needsCoreReload = false` on successful `loadModelForCurrentPersona()` and `offloadModel()`.

---

## 3. End-to-End Multimodal Support, Waiting States & Error Surfacing

### 3.1 `app/src/main/cpp/CMakeLists.txt` (lines 58–93)
Enable and link `llama.cpp`'s multimodal library (`mtmd`) into `serenity_llama`:

```cmake
set(LLAMA_BUILD_TOOLS ON CACHE BOOL "" FORCE)
# If your llama.cpp checkout exposes a dedicated mtmd option or subdir:
add_subdirectory(llama.cpp)
if (NOT TARGET mtmd AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/tools/mtmd/CMakeLists.txt")
    add_subdirectory(llama.cpp/tools/mtmd)
endif()

target_link_libraries(serenity_llama PRIVATE
    llama
    mtmd
    android
    log
)

target_include_directories(serenity_llama PRIVATE
    llama.cpp/include
    llama.cpp/common
    llama.cpp/ggml/include
    llama.cpp/tools/mtmd
)
```

*(Note: Because `llama.cpp` is not bundled inside `SerenityDroid.zip`, verify your local `llama.cpp` submodule contains `tools/mtmd/mtmd.h` and `mtmd-helper.h`.)*

### 3.2 `app/src/main/cpp/llama-android.cpp`
1. Include `"mtmd.h"` and `"mtmd-helper.h"`.
2. Add static state alongside `g_model`/`g_ctx`:
   ```cpp
   static mtmd_context *g_mtmd_ctx = nullptr;
   static std::string g_last_error;
   ```
3. Free `g_mtmd_ctx` inside `unload_model_internal()`:
   ```cpp
   if (g_mtmd_ctx != nullptr) {
       mtmd_free(g_mtmd_ctx);
       g_mtmd_ctx = nullptr;
   }
   ```
4. Add native JNI exports:
   - `Java_com_example_serenitydroid_jni_LlamaAndroid_loadMmproj(env, obj, mmproj_path_jni, use_gpu)`:
     - Checks `g_model != nullptr`, frees existing `g_mtmd_ctx`.
     - Initializes `mtmd_context_params mparams = mtmd_context_params_default(); mparams.use_gpu = (bool)use_gpu; mparams.n_threads = ...;`.
     - Calls `g_mtmd_ctx = mtmd_init_from_file(path, g_model, mparams);`.
     - On failure, sets `g_last_error = "mtmd_init_from_file failed for " + path` and returns `-1`.
   - `Java_com_example_serenitydroid_jni_LlamaAndroid_unloadMmproj`: frees `g_mtmd_ctx`.
   - `Java_com_example_serenitydroid_jni_LlamaAndroid_isMultimodalLoaded`: returns `(jboolean)(g_mtmd_ctx != nullptr)`.
   - `Java_com_example_serenitydroid_jni_LlamaAndroid_supportsAudio`: returns `(jboolean)(g_mtmd_ctx != nullptr && mtmd_support_audio(g_mtmd_ctx))`.
   - `Java_com_example_serenitydroid_jni_LlamaAndroid_getLastError`: returns `g_last_error`.
   - `Java_com_example_serenitydroid_jni_LlamaAndroid_completion_1init_1multimodal(env, obj, prompt_jni, media_buffers_jni, temp, top_k, top_p, min_p, penalty_repeat, penalty_freq, penalty_present)`:
     - Validates `g_model && g_ctx && g_mtmd_ctx`.
     - Decodes each `jbyteArray` into `mtmd_bitmap*` using `mtmd_helper_bitmap_init_from_buf(g_mtmd_ctx, bytes, len)`.
     - Calls `mtmd_tokenize(g_mtmd_ctx, chunks, &text, bitmaps.data(), bitmaps.size())`.
     - Clears KV cache + `g_last_tokens` (`llama_memory_clear(llama_get_memory(g_ctx), true); g_last_tokens.clear();`) to prevent stale text-only prefix reuse from colliding with image embeddings.
     - Evaluates chunks with `mtmd_helper_eval_chunks(g_mtmd_ctx, g_ctx, chunks, /*n_past=*/0, /*seq_id=*/0, /*n_batch=*/512, /*logits_last=*/true, &new_n_past)`.
     - Initializes `g_sampler` identically to `completion_init` and sets `g_is_done = false`, returning `0` on success or `-1` with `g_last_error` populated on failure.

### 3.3 `app/src/main/java/com/example/serenitydroid/jni/LlamaAndroid.kt`
Add the matching `external fun` declarations:

```kotlin
external fun loadMmproj(mmprojPath: String, useGpu: Boolean = true): Int
external fun unloadMmproj()
external fun isMultimodalLoaded(): Boolean
external fun supportsAudio(): Boolean
external fun getLastError(): String

external fun completion_init_multimodal(
    prompt: String,
    mediaBuffers: Array<ByteArray>,
    temp: Float = 0.7f,
    topK: Int = 40,
    topP: Float = 0.9f,
    minP: Float = 0.05f,
    penaltyRepeat: Float = 1.1f,
    penaltyFreq: Float = 0.0f,
    penaltyPresent: Float = 0.0f
): Int
```

### 3.4 `app/src/main/java/com/example/serenitydroid/engine/InferenceManager.kt`
1. Add `enum class MediaModality { IMAGE, AUDIO }`.
2. Add `private var liteRtVisionEnabled = false` and `private var loadedMmprojPath: String? = null` (reset both in `unloadModelInternal()`).
3. Add `suspend fun ensureMultimodalReady(modality: MediaModality, searchDirs: List<File>): Result<String>`:
   - **`EngineType.LLAMA_CPP`**:
     - If `LlamaAndroid.isMultimodalLoaded()`:
       - If `modality == MediaModality.AUDIO && !LlamaAndroid.supportsAudio()`, return `Result.failure(IllegalStateException("Loaded mmproj does not support audio."))`.
       - Return `Result.success("Multimodal ready (${File(loadedMmprojPath ?: "mmproj").name})")`.
     - Locate `mmproj` via `ModelRefresher().findMatchingMmproj(File(currentModelPath!!), searchDirs)`.
     - If `null`, return `Result.failure(IllegalStateException("No matching mmproj-*.gguf found for ${File(currentModelPath!!).name}. Place the companion mmproj file in your Models folder."))`.
     - Call `LlamaAndroid.loadMmproj(mmproj.absolutePath, useGpu = currentConfig.gpuLayers > 0)`.
     - If `res != 0`, return `Result.failure(IllegalStateException("Failed to load ${mmproj.name}: ${LlamaAndroid.getLastError()}"))`.
     - Store `loadedMmprojPath = mmproj.absolutePath` and return `Result.success("Loaded ${mmproj.name}")`.
   - **`EngineType.LITERT_LM`**:
     - Update `loadLiteRtModel(...)` to accept `enableVision: Boolean = false` and pass `visionBackend = if (enableVision) Backend.GPU() else null` (falling back to `Backend.CPU()`) in `EngineConfig`.
     - In `ensureMultimodalReady()`, if `!liteRtVisionEnabled`, reload LiteRT-LM with `enableVision = true`; return `Result.failure(...)` if the `.litertlm` archive lacks a vision subgraph.
   - **`EngineType.GENIE_X`**:
     - Return `Result.failure(UnsupportedOperationException("Multimodal input is not supported on Genie X. Switch to llama.cpp or LiteRT-LM in Settings."))`.
4. Update `generateResponse(...)`:
   - **`LITERT_LM` (`lines 722–735`)**: Replace reflection `addImage` with proper `litertlm-android:0.15.0` multimodal `Contents`:
     ```kotlin
     val messageContents = if (image != null) {
         val baos = java.io.ByteArrayOutputStream()
         image.compress(Bitmap.CompressFormat.PNG, 90, baos)
         Contents.of(
             com.google.ai.edge.litertlm.Content.ImageBytes(baos.toByteArray()),
             com.google.ai.edge.litertlm.Content.Text(prompt)
         )
     } else {
         Contents.of(prompt)
     }
     activeConversation.sendMessageAsync(messageContents).collect { ... }
     ```
   - **`LLAMA_CPP` (`lines 836–848`)**: When `image != null` (or audio bytes provided):
     - Ensure `LlamaAndroid.isMultimodalLoaded()` is true (else throw `IllegalStateException("Vision projector is not loaded.")`).
     - Compress `Bitmap` to PNG/JPEG `ByteArray` (downscale to max `1024px` on the long edge first to avoid mobile OOM).
     - Prepend `<__media__>\n` to the latest user message before `applyChatTemplate(...)`.
     - Call `LlamaAndroid.completion_init_multimodal(formattedPrompt, arrayOf(imageBytes), ...)` and throw on non-zero return with `LlamaAndroid.getLastError()`.

### 3.5 `app/src/main/java/com/example/serenitydroid/ChatViewModel.kt`
1. Add fields to `UiState`:
   ```kotlin
   val isMultimodalLoading: Boolean = false,
   val isMultimodalReady: Boolean = false,
   val multimodalStatusMessage: String? = null,
   val attachmentError: String? = null,
   val needsCoreReload: Boolean = false,
   ```
2. Hold `private var multimodalLoadJob: Job? = null`.
3. Upgrade `setAttachedUri(uri: Uri?)` (`lines 390–398`):
   - Classify the file (`IMAGE`, `AUDIO`, `PDF`, `TEXT_CODE`, `UNSUPPORTED`).
   - If `UNSUPPORTED`, set `attachmentError = "Unsupported binary file: $name"` and return.
   - If `IMAGE` or `AUDIO`, set `isMultimodalLoading = true`, `attachmentError = null`, `multimodalStatusMessage = "Loading multimodal support..."`, and launch `multimodalLoadJob`:
     - If `!_uiState.value.isModelLoaded`, trigger `loadModel()` and wait until `!_uiState.value.isModelLoading`.
     - If model load failed, set `isMultimodalLoading = false`, `attachmentError = _uiState.value.errorMessage ?: "Model failed to load."`.
     - Otherwise call `inferenceManager.ensureMultimodalReady(modality, getModelSearchDirs())`.
     - On success: set `isMultimodalLoading = false, isMultimodalReady = true, multimodalStatusMessage = msg`.
     - On failure: set `isMultimodalLoading = false, isMultimodalReady = false, attachmentError = err.message`.
4. Upgrade `sendMessage(text: String)` (`lines 423–502`):
   - Change line 424 from `if (text.isBlank()) return` to:
     ```kotlin
     val hasAttachment = _uiState.value.attachedImageUri != null
     if (text.isBlank() && !hasAttachment) return
     ```
   - If `_uiState.value.attachmentError != null`, surface it via `errorMessage` and abort send cleanly instead of sending broken input.
   - If `text.isBlank() && hasAttachment`, default `effectiveText` to `"Describe this image."` (or `"Analyze the attached file."`).
   - If `multimodalLoadJob?.isActive == true`, create the bot bubble with `"Waiting for multimodal support to load..."`, `multimodalLoadJob?.join()`, re-check `_uiState.value.attachmentError` / `isMultimodalReady`, and either report the error in the bot bubble + error banner or proceed to `executeGeneration(...)`.
   - For PDFs: render page 1 (or first N pages within token budget) via `PdfRenderer` into `Bitmap`s when vision is ready, or explicitly warn the user if text extraction isn't available for scanned PDFs.
5. Add `fun dismissError()` clearing `errorMessage` and `attachmentError`.

### 3.6 `app/src/main/java/com/example/serenitydroid/ui/SerenityHomeScreen.kt`
1. Add `val snackbarHostState = remember { SnackbarHostState() }` and a `LaunchedEffect(uiState.errorMessage, uiState.attachmentError)` that displays errors immediately and calls `viewModel.dismissError()`.
2. Upgrade the attachment chip in `ChatInputArea` (`lines 781–797`):
   - Show a `14.dp` `CircularProgressIndicator` + `uiState.multimodalStatusMessage` while `uiState.isMultimodalLoading`.
   - Show a green accent border/badge when `uiState.isMultimodalReady`.
   - Show a red error tint + `uiState.attachmentError` banner directly above the input field when `uiState.attachmentError != null`.
   - Disable the Send button only when both input and attachment are empty, or when `uiState.attachmentError != null` (allow tapping Send while `isMultimodalLoading` so the ViewModel queues and waits with visible status).

---

## 4. Local Storage Access & Compatibility (`Internal storage/Serenity Droid/Models`)

### Root Cause
All model discovery and loading (`ChatViewModel.kt:265, 333`, `MainActivity.kt:106`, `ModelInstallerActivity.kt:119`) currently only checks `File(context.filesDir, "Models")`, which is private app storage (`/data/user/0/com.example.serenitydroid/files/Models`). It never scans `/storage/emulated/0/Serenity Droid/Models` (`This PC\Ghz S25+\Internal storage\Serenity Droid\Models`).

### 4.1 `app/src/main/AndroidManifest.xml`
Add `MANAGE_EXTERNAL_STORAGE` (for direct zero-copy `mmap` on sideloaded/local builds):

```xml
<uses-permission
    android:name="android.permission.MANAGE_EXTERNAL_STORAGE"
    tools:ignore="ScopedStorage" />
```

### 4.2 `app/src/main/java/com/example/serenitydroid/engine/ModelRefresher.kt`
1. Update `DEFAULT_EXTENSIONS` (`line 37`) to remove engines not implemented in `InferenceManager` (`onnx`, `ort`) or mark them clearly so users don't get silent failures:
   ```kotlin
   val DEFAULT_EXTENSIONS = setOf("litertlm", "tflite", "gguf", "bin", "dlc", "task")
   ```
2. Add multi-directory scanning (`refreshModels(folders: List<File>)`) with deduplication by canonical path, and attach `val mmprojFile: File? = null` to `ModelFile`.
3. Implement `findMatchingMmproj(modelFile: File, searchDirs: List<File>): File?`:
   - Collect all `*mmproj*.gguf` files in `modelFile.parentFile` first, then across `searchDirs`.
   - Score candidates by longest shared case-insensitive token prefix with `modelFile.nameWithoutExtension` (e.g., `gemma-4`, `gemma-3`, `qwen2.5-vl`, `llava`, `minicpm`).
   - If only one `mmproj*.gguf` exists in the same folder and no token conflict exists, return it; if multiple exist with no match, return `null` (avoiding silent architecture mismatches).

### 4.3 `app/src/main/java/com/example/serenitydroid/ChatViewModel.kt`
1. Add helper `getModelSearchDirs()`:
   ```kotlin
   fun getModelSearchDirs(): List<File> {
       val dirs = mutableListOf<File>()
       val externalModels = File(android.os.Environment.getExternalStorageDirectory(), "Serenity Droid/Models")
       if (externalModels.exists() && externalModels.canRead()) {
           dirs.add(externalModels)
       }
       dirs.add(File(context.filesDir, "Models"))
       return dirs
   }
   ```
2. Update `updateAvailableModels()` (`line 265`) to call `modelRefresher.refreshModels(getModelSearchDirs())`.
3. Store `modelFile.file.absolutePath` (not just `modelFile.file.name`) in `setCustomModel(...)` and resolve against all `getModelSearchDirs()` in `loadModelForCurrentPersona()` (`lines 333–340`).

### 4.4 `app/src/main/java/com/example/serenitydroid/ui/SettingsScreen.kt` (`ModelsAndDocsTab`, lines 467–519)
Add a storage access status card at the top of the `MODELS` tab:
- Check `Environment.isExternalStorageManager()`.
- Display the resolved path `/storage/emulated/0/Serenity Droid/Models` and whether access is **Granted** or **Denied**.
- When denied, show a button launching `Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))` and refresh models on resume.

### 4.5 Verifying Local Files on Galaxy S25+
Run from Windows with USB debugging enabled to inspect the current files in that folder:

```powershell
adb shell ls -lh "/sdcard/Serenity Droid/Models"
```

Verify each file against these compatibility rules:
- **GGUF + Multimodal**: Keep `model.gguf` and its matching `*mmproj*.gguf` in the same folder with a shared model-family prefix (for example `gemma-4-e4b-it-Q4_K_M.gguf` + `mmproj-gemma-4-e4b-f16.gguf`).
- **LiteRT-LM**: `.litertlm` / `.tflite` bundles load via LiteRT-LM; vision requires a multimodal-exported bundle.
- **QAIRT / Genie X**: `.bin` / `.dlc` bundles require `tokenizer.json` or `tokenizer.model` in the same folder and Hexagon v81 (Snapdragon 8 Elite / SM8750) compilation; text-only.
- **Unsupported**: `.safetensors`, `.pt`, `.pth`, `.onnx`, and `.ort` files cannot be loaded by the current engines.
