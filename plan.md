# SerenityDroid Plan — Native llama.cpp Routing, LiteRT Removal, Hierarchical `mmproj` Matching, Non-Destructive Catalog & Folder Selector

Target device: **Galaxy S25+ (SM8750, Adreno 830, 12GB RAM, Android 15/16)**
Local model root: `/storage/emulated/0/Serenity Droid/Models` (`This PC\Ghz S25+\Internal storage\Serenity Droid\Models`)

---

## Scope Summary

| Area | Current Issue | Required Behavior |
| :--- | :--- | :--- |
| **Engine Routing** | `EngineSelection.LLAMA_CPP` and `AUTO` hijack `.gguf` loads into `loadGenieModel()` (`Genie X NPU`), breaking multimodal and leaking FastRPC handles. | Route `LLAMA_CPP` and `AUTO` (for `.gguf`) directly to native `loadLlamaModel()` (`OpenCL GPU -> CPU`). Keep `GENIE_X` opt-in only. |
| **LiteRT-LM** | `liblitert_dispatch.so` missing; fails on `.gguf`; clutters UI, enums, and APK size. | Remove LiteRT-LM completely from Gradle, `InferenceManager`, `EngineRegistry`, `ModelRefresher`, `RuntimeOption`, `ChatViewModel`, and `SettingsScreen`. |
| **Multimodal (`mmproj`)** | All 10 local models log `[mmproj: null]`; user has `mmproj-BF16` and `mmproj-F16` in nested `Doctored/E4B`, `QAT/E4B`, `QAT/E4B/mobile`, and `QAT/E2B` folders. | Recursive `mmproj` discovery + 4-tier hierarchical matcher with hard `E4B`/`E2B` size-tag guard and `F16 > BF16` precision tie-breaker. |
| **Purge & Refresh** | `clearModels()` deletes files from disk; duplicate concurrent scans run on launch/resume. | Neither **Purge** nor **Refresh** may delete files on disk. Both only clear/rebuild the app's catalog record; scans are single-flight deduplicated. |
| **Folder Selector** | `MODELS` tab has a `DOWNLOADS` button (`ModelInstallerActivity`). | Replace `DOWNLOADS` with `SELECT FOLDER` (`OpenDocumentTree`), persist chosen directory in `SettingsRepository`, display active path, and rescan on change. |
| **Persona Recovery** | Failed model load sets `_activePersona` to `LVL 0: ERROR` and never restores it on subsequent success. | Restore `_activePersona` to `_selectedLevel` on successful model load. |

---

## 1. Fix `LLAMA_CPP` Routing & Remove LiteRT-LM Completely

### 1.1 `app/build.gradle.kts`

1. Remove `noCompress += "litertlm"` from `androidResources`.
2. Remove LiteRT `pickFirsts` entries from `packaging.jniLibs`:
   - `**/liblitert_dispatch.so`
   - `**/liblitert_npu_compiler.so`
   - `**/libLiteRtDispatch_Qualcomm.so`
   - `**/liblitertlm_jni.so`
   - `**/liblitert_jni.so`
3. In `tasks.register("prepareNativeLibs")`:
   - Remove `jitV79LibsPath`, `jitV81LibsPath`, and the entire Step 4 block (`// 4. Copy and Rename LiteRT JIT Libraries ...`).
   - Remove `include("**/lib/aarch64-android/libQnnTFLiteDelegate.so")` from Step 3.
4. In `dependencies`:
   - Remove:
     ```kotlin
     implementation(libs.qnn.litert.delegate)
     implementation("com.google.ai.edge.litertlm:litertlm-android:0.15.0")
     implementation("com.google.ai.edge.litert:litert:2.1.6")
     implementation("com.google.ai.edge.litert:litert-gpu:1.4.2")
     ```

### 1.2 `app/src/main/java/com/example/serenitydroid/engine/EngineRegistry.kt`

Remove `liblitert_dispatch.so` probing so `isNpuSupported` reflects only GenieX/QNN:

```kotlin
isNpuSupported = (hasGenieXCore && hasLlamaPlugin) || hasQnnHtp
isInitialized = true
Log.i(TAG, "EngineRegistry initialized: NPU=$isNpuSupported (GenieCore=$hasGenieXCore, QNN=$hasQnnHtp)")
```

### 1.3 `app/src/main/java/com/example/serenitydroid/model/RuntimeOption.kt`

Remove the `TFLITE` enum entry (and `ONNX_RUNTIME` if still present) and strip `"tflite"`, `"litertlm"`, `"task"` from any remaining entries.

### 1.4 `app/src/main/java/com/example/serenitydroid/engine/InferenceManager.kt`

1. Delete all `import com.google.ai.edge.litertlm.*` imports and all LiteRT fields (`engine`, `conversation`, `loadLiteRtModel()`, `preloadLiteRtLibs`, `ThinkingConfig` reflection helper).
2. Remove `LITERT_LM` from both enums:
   ```kotlin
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
   ```
3. Remove `"litert_jni"`, `"litert_dispatch"`, `"litert_npu_compiler"`, `"litertlm_jni"` from the native library preload list.
4. Update `isModelLoaded`:
   ```kotlin
   val isModelLoaded: Boolean
       get() = (activeEngineType == EngineType.LLAMA_CPP && isLlamaLoaded) ||
               (activeEngineType == EngineType.GENIE_X && genieWrapper != null)
   ```
5. Replace the `loadModel()` engine dispatch block so `LLAMA_CPP` and `AUTO` (for `.gguf`) **always** use native `loadLlamaModel()` and never get hijacked by Genie X:
   ```kotlin
   val isGgufFile = ext == "gguf" || isGgufMagic(modelPath)

   return@withContext when {
       config.preferredEngine == EngineSelection.GENIE_X -> {
           Log.i(TAG, "Engine Override: GENIE_X explicitly requested.")
           loadGenieModel(modelPath, backendMode, config)
       }
       config.preferredEngine == EngineSelection.LLAMA_CPP || isGgufFile -> {
           Log.i(TAG, "Routing GGUF to native llama.cpp (target=$backendMode)")
           // Native llama.cpp uses OpenCL GPU when AUTO/GPU/NPU is selected, with CPU fallback
           val effectiveBackend = when (backendMode) {
               DeviceBackendMode.CPU -> DeviceBackendMode.CPU
               else -> DeviceBackendMode.GPU
           }
           val res = loadLlamaModel(modelPath, effectiveBackend, config)
           if (res == 0) {
               0
           } else if (effectiveBackend != DeviceBackendMode.CPU) {
               Log.w(TAG, "llama.cpp GPU load failed ($res), retrying on CPU...")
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
   ```
6. Remove all `EngineType.LITERT_LM` branches in `generateResponse()`, `resetConversation()`, `unloadModel()`, and `ensureMultimodalReady()`.
7. Update the multimodal unsupported-engine error message to remove LiteRT-LM:
   ```kotlin
   "Multimodal input is not supported on Genie X. Switch Preferred Engine to LLAMA (or AUTO) in Settings."
   ```

### 1.5 `app/src/main/java/com/example/serenitydroid/data/SettingsRepository.kt`

In `loadSettings()`, ensure any previously saved `"LITERT_LM"` value gracefully falls back to `EngineSelection.LLAMA_CPP` (or `AUTO`):

```kotlin
val engineStr = prefs.getString("preferred_engine", EngineSelection.AUTO.name) ?: EngineSelection.AUTO.name
val preferredEngine = runCatching { EngineSelection.valueOf(engineStr) }
    .getOrDefault(EngineSelection.LLAMA_CPP)
```

---

## 2. Hierarchical `mmproj` Discovery & Matching (`ModelRefresher.kt`)

### 2.1 User's Exact `mmproj` Layout on S25+

Your current projector paths under `/storage/emulated/0/Serenity Droid/Models`:

- `Doctored/E4B/mmproj-gemma-4-E4B-it-heretic-BF16.gguf` (also handle `Doctored/E4B mmproj-gemma-4-E4B-it-heretic-BF16.gguf` if flat/space-separated)
- `QAT/E4B/mmproj-BF16.gguf` and `QAT/E4B/mmproj-F16.gguf`
- `QAT/E4B/mobile/mmproj-BF16.gguf` and `QAT/E4B/mobile/mmproj-F16.gguf`
- `QAT/E2B/mmproj-BF16.gguf` and `QAT/E2B/mmproj-F16.gguf` (also handle `QAT/E2Bmmproj-BF16.gguf` / `QAT/E2Bmmproj-F16.gguf` if missing slash)

### 2.2 `ModelRefresher.kt` Changes

1. Restrict `DEFAULT_EXTENSIONS` to GGUF (and Genie binary formats only if Genie is kept):
   ```kotlin
   val DEFAULT_EXTENSIONS = setOf("gguf", "bin", "dlc")
   ```
   Remove `"litertlm"`, `"tflite"`, `"task"`, `"onnx"`, `"ort"`.
2. In `ModelFile.getTopCompatibleEngine()`, remove `EngineType.LITERT_LM` cases and return `"GPU"` (or `"CPU"` if RAM < 4GB) for `EngineType.LLAMA_CPP`.
3. Update `refreshAuxiliaryFiles(folder: File)` to scan recursively (`walkTopDown()`) for all `.gguf` files whose lowercase filename contains `"mmproj"` (this catches `mmproj-F16.gguf`, `mmproj-BF16.gguf`, `E2Bmmproj-BF16.gguf`, and `E4B mmproj-gemma-4-E4B-it-heretic-BF16.gguf`):
   ```kotlin
   fun refreshAuxiliaryFiles(folders: List<File>): List<File> {
       val seen = HashSet<String>()
       val results = mutableListOf<File>()
       for (folder in folders) {
           if (!folder.exists() || !folder.isDirectory) continue
           folder.walkTopDown()
               .filter { file ->
                   file.isFile &&
                       file.extension.equals("gguf", ignoreCase = true) &&
                       file.name.lowercase().contains("mmproj")
               }
               .forEach { file ->
                   val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                   if (seen.add(canonical)) results.add(file)
               }
       }
       return results
   }
   ```
4. Replace `findMatchingMmproj()` with a **4-tier hierarchical matcher** that:
   - Extracts **size tags** (`e4b`, `e2b`, `270m`, `1b`, `4b`, `12b`, `27b`) from both the filename AND parent directory names (so `QAT/E4B/mmproj-F16.gguf` knows it is `e4b` and `QAT/E2B/mmproj-F16.gguf` knows it is `e2b`).
   - Enforces a **hard size-tag guard**: if the model has a size tag (e.g. `e4b` or `e2b` or `270m`), any candidate `mmproj` with a *different* size tag is rejected immediately.
   - Uses a deterministic **precision tie-breaker** (`F16` > `BF16` > `Q8_0` > `F32` > other) when both `mmproj-F16.gguf` and `mmproj-BF16.gguf` exist in the same folder (F16 is faster and more reliable on Adreno OpenCL).
   - Evaluates tiers in order:
     1. **Tier 1 (Same directory)**: `mmproj` in `modelFile.parentFile`.
     2. **Tier 2 (Direct parent or direct child directory)**: e.g., model in `QAT/E4B/` and projector in `QAT/E4B/mobile/`, or vice versa.
     3. **Tier 3 (Cross-folder semantic scoring)**: combines filename + relative path tokens (`gemma`, `gemma-4`, `e4b`, `e2b`, `heretic`, `doctored`, `qat`, `mobile`) across all discovered `mmproj` files, requiring a size-tag match and `score >= 2`.
     4. **Tier 4 (No blind fallback)**: returns `null` instead of `mmprojFiles.firstOrNull()` so non-vision models like `gemma-3-270m` never load a mismatched projector.

```kotlin
private val SIZE_TAG_REGEX = Regex("""(?<![a-z0-9])(e4b|e2b|270m|1b|2b|4b|9b|12b|27b)(?![a-z0-9]|mmproj)""", RegexOption.IGNORE_CASE)
private val ATTACHED_SIZE_REGEX = Regex("""(e4b|e2b)(?=mmproj)""", RegexOption.IGNORE_CASE)

private fun extractSizeTag(file: File): String? {
    val nameLower = file.name.lowercase()
    ATTACHED_SIZE_REGEX.find(nameLower)?.let { return it.groupValues[1].lowercase() }
    SIZE_TAG_REGEX.find(nameLower)?.let { return it.groupValues[1].lowercase() }
    // Check up to 2 parent folder names (e.g. QAT/E4B/mmproj-F16.gguf or QAT/E4B/mobile/mmproj-F16.gguf)
    var parent = file.parentFile
    repeat(2) {
        val dirName = parent?.name?.lowercase() ?: return@repeat
        SIZE_TAG_REGEX.find(dirName)?.let { return it.groupValues[1].lowercase() }
        parent = parent?.parentFile
    }
    return null
}

private fun precisionRank(file: File): Int {
    val n = file.name.lowercase()
    return when {
        n.contains("bf16") -> 2      // BF16 second
        n.contains("f16") -> 3       // Prefer F16 on Adreno OpenCL
        n.contains("q8_0") -> 1
        else -> 0
    }
}

private fun extractTokens(file: File): Set<String> {
    val combined = listOfNotNull(
        file.parentFile?.parentFile?.name,
        file.parentFile?.name,
        file.nameWithoutExtension
    ).joinToString(" ").lowercase()
    return combined
        .replace(Regex("""(e4b|e2b)(mmproj)"""), "$1 $2")
        .split(Regex("""[^a-z0-9]+"""))
        .filter { it.length >= 2 && it !in setOf("gguf", "mmproj", "models", "it", "ud", "f16", "bf16", "q4", "q2", "q6", "q8", "xl", "km", "ks") }
        .toSet()
}

fun findMatchingMmproj(modelFile: File, allMmprojFiles: List<File>): File? {
    if (allMmprojFiles.isEmpty()) return null

    val modelSize = extractSizeTag(modelFile)
    val modelTokens = extractTokens(modelFile)
    val modelParent = runCatching { modelFile.parentFile?.canonicalPath }.getOrNull()
    val modelGrandParent = runCatching { modelFile.parentFile?.parentFile?.canonicalPath }.getOrNull()

    // Hard size-tag compatibility filter
    val compatible = allMmprojFiles.filter { candidate ->
        val candSize = extractSizeTag(candidate)
        when {
            modelSize == null -> true
            candSize == null -> true
            else -> modelSize == candSize
        }
    }
    if (compatible.isEmpty()) return null

    fun pickBest(candidates: List<File>): File? = candidates.maxWithOrNull(
        compareBy<File>(
            { extractTokens(it).intersect(modelTokens).size },
            { precisionRank(it) },
            { it.name.lowercase() }
        )
    )

    // Tier 1: Same directory
    val sameDir = compatible.filter {
        runCatching { it.parentFile?.canonicalPath }.getOrNull() == modelParent
    }
    if (sameDir.isNotEmpty()) return pickBest(sameDir)

    // Tier 2: Direct parent or direct child directory
    val adjacentDir = compatible.filter { cand ->
        val candParent = runCatching { cand.parentFile?.canonicalPath }.getOrNull()
        val candGrandParent = runCatching { cand.parentFile?.parentFile?.canonicalPath }.getOrNull()
        (candParent != null && candParent == modelGrandParent) ||
            (candGrandParent != null && candGrandParent == modelParent)
    }
    if (adjacentDir.isNotEmpty()) return pickBest(adjacentDir)

    // Tier 3: Global semantic match across Models tree (must share size tag + variant/family token)
    val scored = compatible.mapNotNull { cand ->
        val candSize = extractSizeTag(cand)
        if (modelSize != null && candSize != modelSize) return@mapNotNull null

        val candTokens = extractTokens(cand)
        var score = candTokens.intersect(modelTokens).size
        // Boost exact variant family alignment (doctored/heretic vs qat vs mobile)
        val modelHasDoctored = "doctored" in modelTokens || "heretic" in modelTokens
        val candHasDoctored = "doctored" in candTokens || "heretic" in candTokens
        if (modelHasDoctored && candHasDoctored) score += 3
        if ("qat" in modelTokens && "qat" in candTokens) score += 2
        if ("mobile" in modelTokens && "mobile" in candTokens) score += 2

        if (score >= 2) cand to score else null
    }

    return scored.maxWithOrNull(
        compareBy<Pair<File, Int>>(
            { it.second },
            { precisionRank(it.first) }
        )
    )?.first
}
```

### Expected Mapping on Your S25+ Models

| Local Model | Matched `mmproj` | Why |
| :--- | :--- | :--- |
| `gemma-4-E4B-it-heretic-QAT-UD-Q4_K_XL_GHZ-doctor.gguf` | `Doctored/E4B/mmproj-gemma-4-E4B-it-heretic-BF16.gguf` | `e4b` + `heretic`/`doctor` boost |
| `gemma-4-E4B-it-qat-UD-Q2_K_XL.gguf` | `QAT/E4B/mmproj-F16.gguf` | `e4b` + `qat` match, `F16` beats `BF16` |
| `gemma-4-E2B-it-qat-UD-Q2_K_XL.gguf` | `QAT/E2B/mmproj-F16.gguf` | `e2b` + `qat` match, `F16` beats `BF16` |
| `dr_zero_div2_gemma-3-270m-it-Doctored...gguf` | `null` | `270m` != `e4b`/`e2b` — safely rejected |

---

## 3. Non-Destructive Purge Catalog & Single-Flight Refresh

### 3.1 `ChatViewModel.kt` — `clearModels()` (Purge Catalog Record Only)

**Hard rule:** `clearModels()` must **NEVER** call `delete()` or `deleteRecursively()` on any model directory or file.

```kotlin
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
                availableModels = emptyList(),
                selectedModel = null,
                loadedModelName = null,
                isModelLoaded = false,
                isMultimodalLoaded = false,
                isMultimodalLoading = false,
                multimodalError = null,
                needsCoreReload = false
            )
        }
        Log.i(TAG, "Cleared in-app model catalog record (no files deleted from storage).")
    }
}
```

### 3.2 `ChatViewModel.kt` — `updateAvailableModels()` (Clean Re-Index, Single-Flight)

Replace overlapping scans with a single-flight `refreshJob` so startup + `onResume` never run duplicate concurrent walks, and clear stale catalog records before emitting the freshly scanned list:

```kotlin
private var refreshJob: Job? = null

fun updateAvailableModels() {
    refreshJob?.cancel()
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

        _uiState.update { it.copy(availableModels = discovered) }
        Log.i(TAG, "Catalog refreshed: ${discovered.size} models, ${allMmproj.size} mmproj files across ${searchDirs.map { it.absolutePath }}")
    }
}
```

### 3.3 `SettingsScreen.kt` — Update Purge Dialog & Button Copy

Update the Purge confirmation dialog and button so it accurately communicates that files on storage are untouched:

- Button text: `"CLEAR MODEL CATALOG"` (or `"PURGE CATALOG RECORD"`)
- Dialog title: `"CLEAR MODEL CATALOG?"`
- Dialog body: `"This unloads the active model and clears SerenityDroid's catalog record. Your model files on storage will NOT be deleted."`
- Confirm button: `"CLEAR RECORD"`

---

## 4. Replace `DOWNLOADS` with Folder Selector (`SELECT FOLDER`)

### 4.1 `SettingsRepository.kt`

Add `modelDirectoryPath` to `SettingsData`, `loadSettings()`, and `saveSettings()`:

```kotlin
companion object {
    const val DEFAULT_MODEL_DIRECTORY = "/storage/emulated/0/Serenity Droid/Models"
}

// Inside SettingsData:
val modelDirectoryPath: String = DEFAULT_MODEL_DIRECTORY,

// Inside loadSettings():
modelDirectoryPath = prefs.getString("model_directory_path", DEFAULT_MODEL_DIRECTORY)
    ?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL_DIRECTORY,

// Inside saveSettings():
putString("model_directory_path", data.modelDirectoryPath)
```

### 4.2 `ChatViewModel.kt`

1. Expose `val modelDirectoryPath: String = SettingsRepository.DEFAULT_MODEL_DIRECTORY` in `UiState` (collected from `settingsRepository.settingsFlow`).
2. Add `setModelDirectory(path: String)` and `resetModelDirectory()`:
   ```kotlin
   fun setModelDirectory(path: String) {
       val cleaned = path.trim().ifBlank { SettingsRepository.DEFAULT_MODEL_DIRECTORY }
       settingsRepository.updateSettings { it.copy(modelDirectoryPath = cleaned) }
       updateAvailableModels()
   }

   fun resetModelDirectory() {
       setModelDirectory(SettingsRepository.DEFAULT_MODEL_DIRECTORY)
   }
   ```
3. Update `getModelSearchDirs()` to scan the user-selected folder first, plus `filesDir/Models` for any manually imported models (deduplicated by `canonicalPath`):
   ```kotlin
   private fun getModelSearchDirs(): List<File> {
       val configured = File(settingsRepository.settingsFlow.value.modelDirectoryPath)
       val internal = File(context.filesDir, "Models")
       return listOf(configured, internal)
           .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
   }
   ```

### 4.3 `MainActivity.kt`

1. Replace `modelInstallerLauncher` with an `OpenDocumentTree` folder picker launcher:
   ```kotlin
   private val selectModelFolderLauncher = registerForActivityResult(
       ActivityResultContracts.OpenDocumentTree()
   ) { treeUri: Uri? ->
       treeUri?.let { uri ->
           try {
               contentResolver.takePersistableUriPermission(
                   uri,
                   Intent.FLAG_GRANT_READ_URI_PERMISSION
               )
           } catch (_: SecurityException) {
               // Ignore if provider does not grant persistable permission
           }
           val resolvedPath = resolveTreeUriToPath(uri)
           if (resolvedPath != null) {
               viewModel.setModelDirectory(resolvedPath)
               Toast.makeText(this, "Model folder: $resolvedPath", Toast.LENGTH_SHORT).show()
           } else {
               Toast.makeText(this, "Could not resolve folder path. Pick a folder on Internal Storage.", Toast.LENGTH_LONG).show()
           }
       }
   }

   private fun resolveTreeUriToPath(treeUri: Uri): String? {
       val docId = android.provider.DocumentsContract.getTreeDocumentId(treeUri) ?: return null
       val parts = docId.split(":", limit = 2)
       val volume = parts.getOrNull(0) ?: return null
       val relative = parts.getOrNull(1).orEmpty().trimStart('/')
       return when {
           volume.equals("primary", ignoreCase = true) ->
               if (relative.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/$relative"
           volume.equals("home", ignoreCase = true) ->
               if (relative.isEmpty()) "/storage/emulated/0/Documents" else "/storage/emulated/0/Documents/$relative"
           else ->
               if (relative.isEmpty()) "/storage/$volume" else "/storage/$volume/$relative"
       }
   }
   ```
2. In `setContent { ... }`, replace `onDownloadMore = { ... }` on `SettingsScreen(...)` with:
   ```kotlin
   onSelectModelFolder = {
       selectModelFolderLauncher.launch(null)
   }
   ```

### 4.4 `SettingsScreen.kt` (`ModelsAndDocsTab`)

1. Change parameter `onDownloadMore: () -> Unit = {}` -> `onSelectModelFolder: () -> Unit = {}`.
2. In `SettingsScreen` (`BACKEND` tab), remove `EngineSelection.LITERT_LM -> "LITERT"`.
3. In `ModelsAndDocsTab`:
   - Show the active folder path (`uiState.modelDirectoryPath`) with a small `RESET` text button when it differs from `SettingsRepository.DEFAULT_MODEL_DIRECTORY`.
   - Replace the `DOWNLOADS` button with `SELECT FOLDER` (`Icons.Default.FolderOpen`).
   - Update the import button label to `"IMPORT GGUF FROM STORAGE"`.

```kotlin
SettingsSectionTitle("MODEL CATALOG & FOLDER")
Card(colors = CardDefaults.cardColors(containerColor = SerenitySurface)) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("ACTIVE MODEL FOLDER", style = MaterialTheme.typography.labelSmall, color = SerenityTextDim)
                Text(
                    text = uiState.modelDirectoryPath,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2
                )
            }
            if (uiState.modelDirectoryPath != SettingsRepository.DEFAULT_MODEL_DIRECTORY) {
                TextButton(onClick = { viewModel.resetModelDirectory() }) {
                    Text("DEFAULT", color = SerenityAccent, fontSize = 11.sp)
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { viewModel.updateAvailableModels() },
                colors = ButtonDefaults.buttonColors(containerColor = SerenityBackground),
                modifier = Modifier.weight(1f)
            ) {
                Text("REFRESH", color = SerenityAccent, fontWeight = FontWeight.Bold)
            }
            Button(
                onClick = onSelectModelFolder,
                colors = ButtonDefaults.buttonColors(containerColor = SerenityAccent),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, tint = SerenityBackground, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("SELECT FOLDER", color = SerenityBackground, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
        OutlinedButton(
            onClick = onBrowseFileExplorer,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = SerenityAccent)
        ) {
            Text("IMPORT GGUF FROM STORAGE", fontWeight = FontWeight.Bold)
        }
    }
}
```

---

## 5. Fix `LVL 0: ERROR` Stuck Persona & Remove `.litertlm` Defaults (`ChatViewModel.kt`)

1. In `personaMap` (levels 1–7), replace `"gemma-3-1b-it.litertlm"` with `""` so persona switching never tries to load a nonexistent `.litertlm` file.
2. In `loadModel()` fallback model resolution, replace `.extension == "litertlm"` with `.extension.equals("gguf", ignoreCase = true)`.
3. On successful model load (`result == 0`), restore `_activePersona.value`:
   ```kotlin
   val restoredPersona = personaMap[_selectedLevel.value] ?: personaMap.getValue(1)
   _activePersona.value = restoredPersona
   ```

---

## 6. Verification Checklist

1. **Gradle Build**: Run `./gradlew :app:assembleDebug` — confirm zero LiteRT references remain and clean compilation.
2. **Engine Routing**: On S25+, set `Preferred Engine = AUTO` or `LLAMA`, load any Gemma-4 `.gguf`, and verify `Settings -> BACKEND` shows `Active: llama.cpp (OpenCL GPU)` (or `CPU`) — never `Genie X`.
3. **Hierarchical `mmproj` Matching**: Tap `REFRESH` in `Settings -> MODELS`, check logcat for `ModelRefresher`:
   - `E4B` Doctored/Heretic models pair with `Doctored/E4B/mmproj-gemma-4-E4B-it-heretic-BF16.gguf`.
   - `E4B` QAT models pair with `QAT/E4B/mmproj-F16.gguf` (preferring `F16` over `BF16`).
   - `E2B` QAT models pair with `QAT/E2B/mmproj-F16.gguf`.
   - `gemma-3-270m` stays `[mmproj: null]`.
4. **Multimodal End-to-End**: Attach a photo on an `E4B` or `E2B` model, confirm green multimodal ready badge appears, and verify vision response succeeds without Genie X error.
5. **Non-Destructive Purge & Refresh**: Tap `CLEAR MODEL CATALOG`, confirm the dropdown empties and active model unloads while all `.gguf` files remain intact in `/storage/emulated/0/Serenity Droid/Models`; tap `REFRESH` and confirm all models reappear.
6. **Folder Selector**: Tap `SELECT FOLDER`, pick a subfolder (e.g., `Serenity Droid/Models/QAT/E4B`), confirm only that folder's models appear, then tap `DEFAULT` to restore `/storage/emulated/0/Serenity Droid/Models`.
7. **Persona Header**: Confirm top bar displays the active persona level (e.g. `LVL 1: Fast`) instead of `LVL 0: ERROR` after model load.
