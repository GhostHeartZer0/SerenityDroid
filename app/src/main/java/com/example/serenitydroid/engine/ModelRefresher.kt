package com.example.serenitydroid.engine

import android.util.Log
import com.example.serenitydroid.model.RuntimeOption
import java.io.File

data class ModelFile(
    val name: String,
    val file: File,
    val type: EngineType,
    val mmprojFile: File? = null
) {
    fun getTopCompatibleEngine(context: android.content.Context): String {
        val info = DeviceDetector(context).getDeviceHardwareInfo()
        val nameLower = name.lowercase()
        val isExplicitNpuModel = nameLower.contains("npu") || nameLower.contains("sm8") || nameLower.contains("sm7") || nameLower.contains("qnn")
        
        return when {
            type == EngineType.LLAMA_CPP && info.isNpuSupported -> "NPU"
            type == EngineType.LLAMA_CPP -> if (info.totalRamGb < 4f) "CPU" else "GPU"
            type == EngineType.GENIE_X && info.isNpuSupported -> "NPU"
            info.isNpuSupported && isExplicitNpuModel -> "NPU"
            info.totalRamGb >= 4f -> "GPU"
            else -> "CPU"
        }
    }
}

/**
 * Utility component that scans and refreshes available AI model files from specified directories.
 */
class ModelRefresher {

    companion object {
        private const val TAG = "ModelRefresher"
        val DEFAULT_EXTENSIONS = setOf("gguf", "bin", "dlc")

        fun extensionsForRuntimes(runtimes: Set<RuntimeOption>): Set<String> {
            if (runtimes.isEmpty()) return DEFAULT_EXTENSIONS
            return runtimes.flatMap { it.extensions }.toSet()
        }

        private val SIZE_TAG_REGEX = Regex("""(?<![a-z0-9])(e4b|e2b|270m|1b|2b|3b|4b|7b|8b|9b|12b|27b)(?![a-z0-9]|mmproj|mproj)""", RegexOption.IGNORE_CASE)
        private val ATTACHED_SIZE_REGEX = Regex("""(e4b|e2b)(?=(mmproj|mproj))""", RegexOption.IGNORE_CASE)

        fun isAuxiliaryFile(file: File): Boolean {
            val nameLower = file.name.lowercase()
            return nameLower.contains("mmproj") ||
                   nameLower.contains("mproj") ||
                   nameLower.contains("projector") ||
                   nameLower.contains("clip") ||
                   nameLower.contains("vision") ||
                   nameLower.contains("adapter") ||
                   nameLower.contains("lora") ||
                   nameLower.contains("mtp") ||
                   nameLower.contains("assistant") ||
                   nameLower.contains("draft")
        }

        private fun extractSizeTag(file: File): String? {
            val nameLower = file.name.lowercase()
            ATTACHED_SIZE_REGEX.find(nameLower)?.let { return it.groupValues[1].lowercase() }
            SIZE_TAG_REGEX.find(nameLower)?.let { return it.groupValues[1].lowercase() }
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
                n.contains("f16") && !n.contains("bf16") -> 3  // Prefer F16 on Adreno OpenCL
                n.contains("bf16") -> 2                         // BF16 second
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
                .replace(Regex("""(e4b|e2b)(mmproj|mproj)"""), "$1 $2")
                .split(Regex("""[^a-z0-9]+"""))
                .filter { it.length >= 2 && it !in setOf("gguf", "mmproj", "mproj", "projector", "models", "it", "ud", "f16", "bf16", "q4", "q2", "q6", "q8", "xl", "km", "ks") }
                .toSet()
        }
    }

    /**
     * Scans multiple [folders] recursively and returns all matching model [File] objects.
     */
    fun refreshModels(
        folders: List<File>,
        supportedExtensions: Set<String> = DEFAULT_EXTENSIONS
    ): List<ModelFile> {
        val resultList = mutableListOf<ModelFile>()
        val seenPaths = mutableSetOf<String>()
        val allAuxFiles = refreshAuxiliaryFiles(folders)

        for (folder in folders) {
            Log.d(TAG, "Scanning folder: ${folder.absolutePath} for extensions: $supportedExtensions")
            if (!folder.exists()) {
                folder.mkdirs()
            }
            if (!folder.isDirectory) {
                Log.w(TAG, "Path is not a directory: ${folder.absolutePath}")
                continue
            }
            folder.walkTopDown()
                .filter { file ->
                    val isSupported = supportedExtensions.contains(file.extension.lowercase())
                    val isAuxiliary = isAuxiliaryFile(file)

                    file.isFile && isSupported && !isAuxiliary
                }
                .forEach { file ->
                    val canonicalPath = try { file.canonicalPath } catch (_: Exception) { file.absolutePath }
                    if (seenPaths.add(canonicalPath)) {
                        var type = when (file.extension.lowercase()) {
                            "gguf" -> EngineType.LLAMA_CPP
                            "bin", "dlc" -> EngineType.GENIE_X
                            else -> EngineType.UNKNOWN
                        }

                        if (type == EngineType.UNKNOWN && isGguf(file)) {
                            type = EngineType.LLAMA_CPP
                        }

                        val matchingMmproj = findMatchingMmproj(file, allAuxFiles)
                        resultList.add(ModelFile(file.name, file, type, matchingMmproj))
                    }
                }
        }
        Log.i(TAG, "Catalog Scan Complete: Found ${resultList.size} models across ${folders.size} folders")
        resultList.forEach { Log.v(TAG, "  -> ${it.name} (${it.type}) [mmproj: ${it.mmprojFile?.name}]") }
        return resultList
    }

    fun refreshModels(
        folder: File,
        supportedExtensions: Set<String> = DEFAULT_EXTENSIONS
    ): List<ModelFile> {
        return refreshModels(listOf(folder), supportedExtensions)
    }

    fun refreshAuxiliaryFiles(folders: List<File>): List<File> {
        val seen = HashSet<String>()
        val results = mutableListOf<File>()
        for (folder in folders) {
            if (!folder.exists() || !folder.isDirectory) continue
            folder.walkTopDown()
                .filter { file ->
                    file.isFile &&
                        file.extension.equals("gguf", ignoreCase = true) &&
                        isAuxiliaryFile(file)
                }
                .forEach { file ->
                    val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                    if (seen.add(canonical)) results.add(file)
                }
        }
        return results
    }

    fun refreshAuxiliaryFiles(folder: File): List<File> {
        return refreshAuxiliaryFiles(listOf(folder))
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
            val modelHasDoctored = "doctored" in modelTokens || "heretic" in modelTokens || "doctor" in modelTokens
            val candHasDoctored = "doctored" in candTokens || "heretic" in candTokens || "doctor" in candTokens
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

    private fun isGguf(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        try {
            file.inputStream().use { 
                val buffer = ByteArray(4)
                if (it.read(buffer) == 4) {
                    return String(buffer) == "GGUF"
                }
            }
        } catch (_: Exception) {
            // Ignore
        }
        return false
    }

    /**
     * Scans [folder] recursively and returns relative path strings from [folder].
     */
    fun refreshModelRelativePaths(
        folder: File,
        supportedExtensions: Set<String> = DEFAULT_EXTENSIONS
    ): List<String> {
        return refreshModels(folder, supportedExtensions)
            .map { it.file.relativeTo(folder).path }
    }
}
