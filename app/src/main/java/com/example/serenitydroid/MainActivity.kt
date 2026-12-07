package com.example.serenitydroid

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.serenitydroid.ui.ModelParametersScreen
import com.example.serenitydroid.ui.SerenityHomeScreen
import com.example.serenitydroid.ui.SettingsScreen
import com.example.serenitydroid.ui.theme.SerenityDroidTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: ChatViewModel by viewModels()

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

    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { handleFilePickerUri(it) }
    }

    private val pickAttachmentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { viewModel.setAttachedUri(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        
        setContent {
            var currentScreen by remember { mutableStateOf("Home") }
            
            BackHandler(enabled = currentScreen != "Home") {
                currentScreen = "Home"
            }

            SerenityDroidTheme {
                when (currentScreen) {
                    "Home" -> {
                        SerenityHomeScreen(
                            viewModel = viewModel,
                            onOpenSettings = { currentScreen = "Settings" },
                            onOpenParameters = { currentScreen = "Parameters" },
                            onOpenDocs = {
                                startActivity(Intent(this, com.example.serenity_md_viewer.MdViewerActivity::class.java))
                            },
                            onAttachFile = {
                                pickAttachmentLauncher.launch(arrayOf("*/*"))
                            }
                        )
                    }
                    "Settings" -> {
                        SettingsScreen(
                            viewModel = viewModel,
                            onBack = {
                                viewModel.reloadIfLoaded()
                                currentScreen = "Home"
                            },
                            onOpenParameters = { currentScreen = "Parameters" },
                            onOpenDocs = {
                                startActivity(Intent(this, com.example.serenity_md_viewer.MdViewerActivity::class.java))
                            },
                            onSelectModelFolder = {
                                selectModelFolderLauncher.launch(null)
                            },
                            onBrowseFileExplorer = {
                                openDocument.launch(arrayOf("*/*"))
                            }
                        )
                    }
                    "Parameters" -> {
                        ModelParametersScreen(
                            viewModel = viewModel,
                            onBack = { currentScreen = "Home" }
                        )
                    }
                }
            }
        }
    }

    private fun handleFilePickerUri(uri: Uri) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val displayName = resolveFileName(uri).substringAfterLast(":")
                val modelsDir = File(filesDir, "Models")
                val outFile = File(modelsDir, displayName)
                outFile.parentFile?.mkdirs()
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                }
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Imported model: ${outFile.name}", Toast.LENGTH_LONG).show()
                    viewModel.updateAvailableModels()
                    viewModel.setCustomModel(outFile.name)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Failed to import file: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun resolveFileName(uri: Uri): String {
        var name = "custom_model.bin"
        try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    val resolved = cursor.getString(nameIndex)
                    if (!resolved.isNullOrBlank()) name = resolved
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        if (name == "custom_model.bin") {
            val lastSegment = uri.lastPathSegment ?: ""
            val clean = lastSegment.substringAfterLast("/").substringAfterLast(":")
            if (clean.isNotBlank()) name = clean
        }
        return name
    }

    override fun onResume() {
        super.onResume()
        viewModel.updateAvailableModels(showToast = false)
    }

    override fun onPause() {
        super.onPause()
        viewModel.saveHistory()
    }
}
