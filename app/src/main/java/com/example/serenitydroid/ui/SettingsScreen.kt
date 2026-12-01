package com.example.serenitydroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.serenitydroid.ChatViewModel
import com.example.serenitydroid.data.HistoryLookupMode
import com.example.serenitydroid.engine.DeviceBackendMode
import com.example.serenitydroid.engine.EngineSelection
import com.example.serenitydroid.jni.LlamaAndroid
import com.example.serenitydroid.ui.theme.SerenityAccent
import com.example.serenitydroid.ui.theme.SerenityBackground
import com.example.serenitydroid.ui.theme.SerenityError
import com.example.serenitydroid.ui.theme.SerenityInference
import com.example.serenitydroid.ui.theme.SerenitySurface
import com.example.serenitydroid.ui.theme.SerenityTextDim

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    onOpenParameters: () -> Unit,
    onOpenDocs: () -> Unit = {},
    onSelectModelFolder: () -> Unit = {},
    onBrowseFileExplorer: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    var showDiagDialog by remember { mutableStateOf(false) }
    var showPurgeConfirm by remember { mutableStateOf(false) }

    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        viewModel.updateAvailableModels(showToast = false)
    }

    val tabs = listOf("BACKEND", "CONTEXT", "UI", "MODELS")

    if (showDiagDialog) {
        val diag = viewModel.getNpuDiagnosticInfo()
        val liveLlamaBackend = runCatching { LlamaAndroid.getBackendName() }.getOrDefault("Unavailable")
        AlertDialog(
            onDismissRequest = { showDiagDialog = false },
            title = { Text("HARDWARE & BACKEND DIAGNOSTICS", color = SerenityAccent, fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(viewModel.getSystemMemoryStats(), color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    HorizontalDivider(color = SerenityBackground)
                    Text("Live llama.cpp Backend: $liveLlamaBackend", color = SerenityInference, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text("NPU Capable: ${if (diag.isNpuCapable) "YES" else "NO"}", color = if (diag.isNpuCapable) SerenityAccent else SerenityError, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text("• Dynamic NPU Feature: ${diag.genieXModuleInstalled}", color = Color.White, fontSize = 11.sp)
                    Text("• libgeniex.so / llama / qairt: ${diag.hasGenieXCore} / ${diag.hasLlamaPlugin} / ${diag.hasQairtPlugin}", color = Color.White, fontSize = 11.sp)
                    Text("• libQnnHtp.so / libomp.so: ${diag.hasQnnHtp} / ${diag.hasOpenMp}", color = Color.White, fontSize = 11.sp)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text("Native Lib Dir: ${diag.nativeLibDir}", fontSize = 10.sp, color = SerenityTextDim, fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = {
                TextButton(onClick = { showDiagDialog = false }) { Text("CLOSE", color = SerenityAccent) }
            },
            containerColor = SerenitySurface
        )
    }

    if (showPurgeConfirm) {
        AlertDialog(
            onDismissRequest = { showPurgeConfirm = false },
            title = { Text("CLEAR MODEL CATALOG?", color = SerenityError, fontWeight = FontWeight.Bold) },
            text = { Text("This unloads the active model and clears SerenityDroid's catalog record. Your model files on storage will NOT be deleted.", color = Color.White) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearModels()
                        showPurgeConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SerenityError)
                ) { Text("CLEAR RECORD", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { showPurgeConfirm = false }) { Text("CANCEL", color = SerenityAccent) }
            },
            containerColor = SerenitySurface
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SYSTEM SETTINGS", fontFamily = FontFamily.Monospace, color = SerenityAccent) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = SerenityAccent)
                    }
                },
                actions = {
                    IconButton(onClick = onOpenParameters) {
                        Icon(Icons.Default.Build, "Sampling Parameters", tint = SerenityInference)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SerenityBackground)
            )
        },
        containerColor = SerenityBackground
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            SecondaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = SerenityBackground,
                contentColor = SerenityAccent,
                indicator = {
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(selectedTab),
                        color = SerenityAccent
                    )
                }
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = {
                            Text(
                                title,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = if (selectedTab == index) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (selectedTab) {
                    0 -> BackendSettingsTab(
                        viewModel = viewModel,
                        uiState = uiState,
                        onOpenDiagnostics = { showDiagDialog = true }
                    )
                    1 -> ContextSettingsTab(
                        viewModel = viewModel,
                        uiState = uiState,
                        onOpenParameters = onOpenParameters
                    )
                    2 -> InterfaceSettingsTab(
                        viewModel = viewModel,
                        uiState = uiState
                    )
                    3 -> ModelsAndDocsTab(
                        viewModel = viewModel,
                        onOpenDocs = onOpenDocs,
                        onSelectModelFolder = onSelectModelFolder,
                        onBrowseFileExplorer = onBrowseFileExplorer,
                        onRequestPurge = { showPurgeConfirm = true }
                    )
                }
            }
        }
    }
}

@Composable
private fun BackendSettingsTab(
    viewModel: ChatViewModel,
    uiState: com.example.serenitydroid.UiState,
    onOpenDiagnostics: () -> Unit
) {
    SettingsSectionTitle("ACTIVE RUNTIME STATUS")
    Card(colors = CardDefaults.cardColors(containerColor = SerenitySurface)) {
        Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(uiState.modelStatusText, color = SerenityAccent, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(
                "Target: ${uiState.backendMode.name}  •  Engine: ${uiState.preferredEngine.name}",
                color = SerenityTextDim,
                fontSize = 11.sp
            )
        }
    }

    SettingsSectionTitle("HARDWARE ACCELERATOR")
    Text("Select preferred compute unit. AUTO prioritizes NPU -> GPU -> CPU with verified fallback.", style = MaterialTheme.typography.bodySmall, color = SerenityTextDim)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DeviceBackendMode.entries.forEach { mode ->
            val isSelected = uiState.backendMode == mode
            Button(
                onClick = { viewModel.setBackendMode(mode) },
                colors = ButtonDefaults.buttonColors(containerColor = if (isSelected) SerenityAccent else SerenitySurface),
                modifier = Modifier.weight(1f).height(38.dp),
                contentPadding = PaddingValues(horizontal = 4.dp)
            ) {
                Text(mode.name, color = if (isSelected) SerenityBackground else SerenityAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    SettingsSectionTitle("PREFERRED INFERENCE ENGINE")
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        EngineSelection.entries.forEach { engine ->
            val isSelected = uiState.preferredEngine == engine
            val shortLabel = when (engine) {
                EngineSelection.AUTO -> "AUTO"
                EngineSelection.LLAMA_CPP -> "LLAMA"
                EngineSelection.GENIE_X -> "GENIE"
            }
            Button(
                onClick = { viewModel.setPreferredEngine(engine) },
                colors = ButtonDefaults.buttonColors(containerColor = if (isSelected) SerenityInference else SerenitySurface),
                modifier = Modifier.weight(1f).height(38.dp),
                contentPadding = PaddingValues(horizontal = 4.dp)
            ) {
                Text(shortLabel, color = if (isSelected) SerenityBackground else Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    Card(colors = CardDefaults.cardColors(containerColor = SerenitySurface)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsToggleRow(
                title = "Auto-Load Model on Startup",
                subtitle = "Load the last selected model automatically when opening SerenityDroid",
                checked = uiState.isAutoLoadOnStartup,
                onCheckedChange = { viewModel.setAutoLoadOnStartup(it) }
            )
            HorizontalDivider(color = SerenityBackground)
            SettingsToggleRow(
                title = "Auto GPU Layer Offload",
                subtitle = "Offload all supported layers (999) when GPU/NPU is active",
                checked = uiState.isAutoGpuLayers,
                onCheckedChange = { viewModel.setAutoGpuLayers(it) }
            )
            if (!uiState.isAutoGpuLayers) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Manual GPU Layers", color = Color.White, fontSize = 13.sp)
                    Text("${uiState.gpuLayers}", color = SerenityAccent, fontFamily = FontFamily.Monospace)
                }
                Slider(
                    value = uiState.gpuLayers.toFloat(),
                    onValueChange = { viewModel.setGpuLayers(it.toInt()) },
                    valueRange = 0f..99f,
                    colors = SliderDefaults.colors(thumbColor = SerenityAccent, activeTrackColor = SerenityAccent)
                )
            }
        }
    }

    OutlinedButton(
        onClick = onOpenDiagnostics,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = SerenityAccent)
    ) {
        Icon(Icons.Default.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text("HARDWARE & BACKEND DIAGNOSTICS", fontWeight = FontWeight.Bold)
    }

    SettingsSectionTitle("PERFORMANCE BENCHMARK")
    Card(colors = CardDefaults.cardColors(containerColor = SerenitySurface)) {
        Row(
            modifier = Modifier.padding(14.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Active Engine Speed", style = MaterialTheme.typography.labelSmall, color = SerenityInference)
                Text(uiState.benchmarkResult ?: "No result", color = Color.White, style = MaterialTheme.typography.titleMedium)
            }
            Button(
                onClick = { viewModel.runBenchmark() },
                enabled = uiState.isModelLoaded && !uiState.isBenchmarking,
                colors = ButtonDefaults.buttonColors(containerColor = SerenityInference)
            ) {
                Text(if (uiState.isBenchmarking) "RUNNING..." else "START BENCH", color = SerenityBackground, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ContextSettingsTab(
    viewModel: ChatViewModel,
    uiState: com.example.serenitydroid.UiState,
    onOpenParameters: () -> Unit
) {
    SettingsSectionTitle("CONTEXT WINDOW (KV CACHE)")
    Text("Controls max tokens kept in active memory. 2K–4K is fastest on mobile; 8K–16K needs more free RAM.", style = MaterialTheme.typography.bodySmall, color = SerenityTextDim)
    val kvOptions = listOf(2048, 4096, 8192, 16384, 32768)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        kvOptions.forEach { size ->
            val isSelected = uiState.kvCacheSize == size
            Button(
                onClick = { viewModel.setKvCacheSize(size) },
                colors = ButtonDefaults.buttonColors(containerColor = if (isSelected) SerenityAccent else SerenitySurface),
                modifier = Modifier.weight(1f).height(38.dp),
                contentPadding = PaddingValues(horizontal = 2.dp)
            ) {
                Text("${size / 1024}K", color = if (isSelected) SerenityBackground else SerenityAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    Card(colors = CardDefaults.cardColors(containerColor = SerenitySurface)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Max Output Tokens", color = Color.White, fontWeight = FontWeight.Medium)
                Text("${uiState.maxTokens}", color = SerenityAccent, fontFamily = FontFamily.Monospace)
            }
            Slider(
                value = uiState.maxTokens.toFloat(),
                onValueChange = { viewModel.setMaxTokens((it.toInt() / 128).coerceAtLeast(1) * 128) },
                valueRange = 256f..4096f,
                colors = SliderDefaults.colors(thumbColor = SerenityAccent, activeTrackColor = SerenityAccent)
            )
            HorizontalDivider(color = SerenityBackground)
            SettingsToggleRow(
                title = "Flash Attention",
                subtitle = "Reduces KV memory overhead and speeds up long context prefill",
                checked = uiState.enableFlashAttn,
                onCheckedChange = { viewModel.setParameter(flashAttn = it) }
            )
            HorizontalDivider(color = SerenityBackground)
            KvQuantSelector("K Cache Precision", uiState.kvQuantK) { viewModel.setParameter(kvK = it) }
            KvQuantSelector("V Cache Precision", uiState.kvQuantV) { viewModel.setParameter(kvV = it) }
        }
    }

    Button(
        onClick = onOpenParameters,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = SerenityInference)
    ) {
        Icon(Icons.Default.Build, contentDescription = null, tint = SerenityBackground, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text("OPEN SAMPLING & HARDWARE PARAMETERS", color = SerenityBackground, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun InterfaceSettingsTab(
    viewModel: ChatViewModel,
    uiState: com.example.serenitydroid.UiState
) {
    SettingsSectionTitle("CHAT & DISPLAY")
    Card(colors = CardDefaults.cardColors(containerColor = SerenitySurface)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsToggleRow(
                title = "Sticky Bottom Scroll",
                subtitle = "Auto-scroll to newest tokens while streaming",
                checked = uiState.isStickyBottomScroll,
                onCheckedChange = { viewModel.setStickyBottomScroll(it) }
            )
            HorizontalDivider(color = SerenityBackground)
            SettingsToggleRow(
                title = "Faded Persona Background",
                subtitle = "Show active level artwork subtly behind chat",
                checked = uiState.enablePersonaBackground,
                onCheckedChange = { viewModel.setEnablePersonaBackground(it) }
            )
            HorizontalDivider(color = SerenityBackground)
            SettingsToggleRow(
                title = "Show Thinking Process",
                subtitle = "Display collapsible thought cards (<think>, <thought>, <|channel>thought)",
                checked = uiState.showThinkingProcess,
                onCheckedChange = { viewModel.setShowThinkingProcess(it) }
            )
            HorizontalDivider(color = SerenityBackground)
            SettingsToggleRow(
                title = "Ghost Mode (Ephemeral)",
                subtitle = "Keep chats in RAM only—do not save sessions to disk",
                checked = uiState.isGhostMode,
                onCheckedChange = { viewModel.setGhostMode(it) }
            )
            HorizontalDivider(color = SerenityBackground)
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("History Context Mode", color = Color.White, fontWeight = FontWeight.Medium)
                Text("How much prior conversation is injected into prompts", style = MaterialTheme.typography.bodySmall, color = SerenityTextDim)
                Spacer(modifier = Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HistoryLookupMode.entries.forEach { mode ->
                        FilterChip(
                            selected = uiState.historyLookupMode == mode,
                            onClick = { viewModel.setHistoryLookupMode(mode) },
                            label = { Text(mode.name, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SerenityAccent,
                                selectedLabelColor = SerenityBackground,
                                containerColor = SerenityBackground,
                                labelColor = Color.White
                            )
                        )
                    }
                }
            }
            HorizontalDivider(color = SerenityBackground)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Chat Text Size", color = Color.White, fontWeight = FontWeight.Medium)
                Text("${uiState.chatTextSize.toInt()}sp", color = SerenityAccent, fontFamily = FontFamily.Monospace)
            }
            Slider(
                value = uiState.chatTextSize,
                onValueChange = { viewModel.setUiSettings(textSize = it) },
                valueRange = 10f..24f,
                steps = 13,
                colors = SliderDefaults.colors(thumbColor = SerenityAccent, activeTrackColor = SerenityAccent)
            )
        }
    }
}

@Composable
private fun ModelsAndDocsTab(
    viewModel: ChatViewModel,
    onOpenDocs: () -> Unit,
    onSelectModelFolder: () -> Unit,
    onBrowseFileExplorer: () -> Unit,
    onRequestPurge: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val availableModels by viewModel.availableModels.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val hasStorageAccess = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        android.os.Environment.isExternalStorageManager()
    } else {
        true
    }

    SettingsSectionTitle("EXTERNAL STORAGE ACCESS")
    Card(colors = CardDefaults.cardColors(containerColor = SerenitySurface)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (hasStorageAccess) "Status: ACCESS GRANTED" else "Status: ACCESS DENIED",
                    color = if (hasStorageAccess) SerenityAccent else SerenityError,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
                if (!hasStorageAccess && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    Button(
                        onClick = {
                            try {
                                val intent = android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    android.net.Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            } catch (e: Exception) {
                                val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                                context.startActivity(intent)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SerenityAccent)
                    ) {
                        Text("GRANT ACCESS", color = SerenityBackground, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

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
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (uiState.isRefreshingModels) {
                            "Catalog Models: Scanning..."
                        } else {
                            "Catalog: ${availableModels.size} model(s) | ${uiState.auxiliaryFilesCount} mmproj filtered | ${uiState.projectorPairingsCount} paired"
                        },
                        color = SerenityAccent,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium
                    )
                }
                if (uiState.modelDirectoryPath != com.example.serenitydroid.data.SettingsRepository.DEFAULT_MODEL_DIRECTORY) {
                    TextButton(onClick = { viewModel.resetModelDirectory() }) {
                        Text("DEFAULT", color = SerenityAccent, fontSize = 11.sp)
                    }
                }
            }
            HorizontalDivider(color = SerenityBackground.copy(alpha = 0.5f), thickness = 0.5.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Include App-Internal Models", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("Also scan filesDir/Models (legacy imports)", color = SerenityTextDim, fontSize = 11.sp)
                }
                Switch(
                    checked = uiState.includeAppInternalModels,
                    onCheckedChange = { viewModel.setIncludeAppInternalModels(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = SerenityAccent,
                        checkedTrackColor = SerenityAccent.copy(alpha = 0.3f),
                        uncheckedThumbColor = SerenityTextDim,
                        uncheckedTrackColor = SerenityBackground
                    )
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.updateAvailableModels(showToast = true) },
                    enabled = !uiState.isRefreshingModels,
                    colors = ButtonDefaults.buttonColors(containerColor = SerenityBackground),
                    modifier = Modifier.weight(1f)
                ) {
                    if (uiState.isRefreshingModels) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = SerenityAccent, strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("REFRESHING...", color = SerenityAccent, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    } else {
                        Text("REFRESH", color = SerenityAccent, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                }
                Button(
                    onClick = onSelectModelFolder,
                    colors = ButtonDefaults.buttonColors(containerColor = SerenityAccent),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, tint = SerenityBackground, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("SELECT FOLDER", color = SerenityBackground, fontWeight = FontWeight.Bold, fontSize = 11.sp, maxLines = 1, softWrap = false)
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

    SettingsSectionTitle("DOCUMENTATION")
    Card(colors = CardDefaults.cardColors(containerColor = SerenitySurface)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Inspect release notes, architecture guides, and local Markdown/PDF files.", color = SerenityTextDim, style = MaterialTheme.typography.bodySmall)
            Button(
                onClick = onOpenDocs,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = SerenityInference)
            ) {
                Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = SerenityBackground, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("OPEN MARKDOWN VIEWER", color = SerenityBackground, fontWeight = FontWeight.Bold)
            }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))
    Button(
        onClick = onRequestPurge,
        colors = ButtonDefaults.buttonColors(containerColor = SerenityError),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text("CLEAR MODEL CATALOG", color = Color.White, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SettingsSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = SerenityAccent,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold
    )
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = SerenityTextDim)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedTrackColor = SerenityAccent)
        )
    }
}