package com.example.serenitydroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.example.serenitydroid.ui.theme.SerenityAccent
import com.example.serenitydroid.ui.theme.SerenityBackground
import com.example.serenitydroid.ui.theme.SerenityError
import com.example.serenitydroid.ui.theme.SerenityInference
import com.example.serenitydroid.ui.theme.SerenitySurface
import com.example.serenitydroid.ui.theme.SerenityTextDim

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelParametersScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("CORE PARAMETERS", fontFamily = FontFamily.Monospace, color = SerenityAccent) },
                navigationIcon = {
                    IconButton(onClick = {
                        viewModel.reloadIfLoaded()
                        onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = SerenityAccent)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SerenityBackground)
            )
        },
        containerColor = SerenityBackground
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            SecondaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = SerenitySurface,
                contentColor = SerenityAccent,
                indicator = {
                    TabRowDefaults.SecondaryIndicator(
                        Modifier.tabIndicatorOffset(selectedTab),
                        color = SerenityAccent
                    )
                }
            ) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("SAMPLING") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("HARDWARE") })
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                if (selectedTab == 0) {
                    SamplingTab(viewModel, uiState)
                } else {
                    HardwareTab(viewModel, uiState)
                }
            }
        }
    }
}

@Composable
fun SamplingTab(viewModel: ChatViewModel, state: com.example.serenitydroid.UiState) {
    ParameterSlider(
        label = "Temperature",
        value = state.temperature,
        range = 0f..2f,
        onValueChange = { viewModel.setParameter(temp = it) },
        description = "Higher = more creative, Lower = more factual"
    )

    ParameterSlider(
        label = "Top-K",
        value = state.topK.toFloat(),
        range = 1f..100f,
        steps = 100,
        onValueChange = { viewModel.setParameter(k = it.toInt()) },
        description = "Sample from the top K most likely tokens"
    )

    ParameterSlider(
        label = "Top-P (Nucleus)",
        value = state.topP,
        range = 0f..1f,
        onValueChange = { viewModel.setParameter(p = it) },
        description = "Cumulative probability threshold for sampling"
    )

    ParameterSlider(
        label = "Min-P",
        value = state.minP,
        range = 0f..1f,
        onValueChange = { viewModel.setParameter(minP = it) },
        description = "Minimum probability relative to the most likely token"
    )

    ParameterSlider(
        label = "Frequency Penalty",
        value = state.frequencyPenalty,
        range = 0f..2f,
        onValueChange = { viewModel.setParameter(freq = it) },
        description = "Penalize tokens based on their frequency in text so far"
    )

    ParameterSlider(
        label = "Presence Penalty",
        value = state.presencePenalty,
        range = 0f..2f,
        onValueChange = { viewModel.setParameter(pres = it) },
        description = "Penalize tokens based on whether they have appeared at all"
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HardwareTab(viewModel: ChatViewModel, state: com.example.serenitydroid.UiState) {
    Text("ENGINE OPTIMIZATION", color = SerenityAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Multi-Token Prediction (MTP)", color = Color.White)
            Text("Accelerates decoding on supported hardware", style = MaterialTheme.typography.bodySmall, color = SerenityInference)
        }
        Switch(
            checked = state.enableMtp,
            onCheckedChange = { viewModel.setParameter(mtp = it) },
            colors = SwitchDefaults.colors(checkedTrackColor = SerenityAccent)
        )
    }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Split KV Cache", color = Color.White)
            Text("Optimizes memory usage for long contexts", style = MaterialTheme.typography.bodySmall, color = SerenityInference)
        }
        Switch(
            checked = state.enableSplitKv,
            onCheckedChange = { viewModel.setParameter(splitKv = it) },
            colors = SwitchDefaults.colors(checkedTrackColor = SerenityAccent)
        )
    }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Attention Caching", color = Color.White)
            Text("Enables faster multi-turn conversations", style = MaterialTheme.typography.bodySmall, color = SerenityInference)
        }
        Switch(
            checked = state.enableAttentionCaching,
            onCheckedChange = { viewModel.setParameter(attnCache = it) },
            colors = SwitchDefaults.colors(checkedTrackColor = SerenityAccent)
        )
    }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Flash Attention", color = Color.White)
            Text("Reduces memory usage during generation", style = MaterialTheme.typography.bodySmall, color = SerenityInference)
        }
        Switch(
            checked = state.enableFlashAttn,
            onCheckedChange = { viewModel.setParameter(flashAttn = it) },
            colors = SwitchDefaults.colors(checkedTrackColor = SerenityAccent)
        )
    }

    ParameterSlider(
        label = "KV Cache Size",
        value = state.kvCacheSize.toFloat(),
        range = 2048f..65536f,
        steps = 30,
        onValueChange = { raw ->
            val snapped = (kotlin.math.round(raw / 2048f) * 2048f).toInt()
            viewModel.setParameter(kvSize = snapped)
        },
        description = "Total context memory allocation in steps of 2048 (tokens)"
    )

    ParameterSlider(
        label = "Internal Buffer Size",
        value = state.bufferSize.toFloat(),
        range = 256f..8192f,
        steps = 31,
        onValueChange = { viewModel.setParameter(bufSize = it.toInt()) },
        description = "Engine scratchpad size for prefill/decode"
    )

    ParameterSlider(
        label = "Sequence Batch Size",
        value = state.sequenceBatchSize.toFloat(),
        range = 1f..16f,
        steps = 15,
        onValueChange = { viewModel.setParameter(batchSize = it.toInt()) },
        description = "Parallel token processing density"
    )

    HorizontalDivider(color = SerenitySurface, modifier = Modifier.padding(vertical = 8.dp))

    Text("COMPATIBILITY VERIFICATION", color = SerenityAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
    
    val hwInfo = viewModel.deviceDetector.getDeviceHardwareInfo()
    Card(colors = CardDefaults.cardColors(containerColor = SerenitySurface)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CompatibilityItem("NPU Support", hwInfo.isNpuSupported)
            CompatibilityItem("High RAM Available", hwInfo.availableRamGb > 4f)
            CompatibilityItem("GPU Acceleration", state.useGpu)
        }
    }

    HorizontalDivider(color = SerenitySurface, modifier = Modifier.padding(vertical = 12.dp))

    Text("ADDITIONAL LEVELS", color = SerenityAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
    
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Enable Level 6 (Serenity Prime)", color = Color.White)
            Text("Unlocks Serenity Prime persona on performance slider", style = MaterialTheme.typography.bodySmall, color = SerenityInference)
        }
        Switch(
            checked = state.enableLvl6,
            onCheckedChange = { viewModel.setEnableLvl6(it) },
            colors = SwitchDefaults.colors(checkedTrackColor = SerenityAccent)
        )
    }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Enable Level 7 (Cecilia)", color = Color.White)
            Text("Unlocks Cecilia persona on performance slider", style = MaterialTheme.typography.bodySmall, color = SerenityInference)
        }
        Switch(
            checked = state.enableLvl7,
            onCheckedChange = { viewModel.setEnableLvl7(it) },
            colors = SwitchDefaults.colors(checkedTrackColor = SerenityAccent)
        )
    }
}

@Composable
fun KvQuantSelector(
    label: String,
    selected: com.example.serenitydroid.engine.KvQuant,
    onSelect: (com.example.serenitydroid.engine.KvQuant) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color.White, fontWeight = FontWeight.Medium)
        
        Box {
            TextButton(
                onClick = { expanded = true },
                colors = ButtonDefaults.textButtonColors(contentColor = SerenityAccent)
            ) {
                Text(selected.name, fontFamily = FontFamily.Monospace)
            }
            
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(SerenitySurface)
            ) {
                com.example.serenitydroid.engine.KvQuant.entries.forEach { quant ->
                    DropdownMenuItem(
                        text = { Text(quant.name, color = Color.White) },
                        onClick = {
                            onSelect(quant)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun ParameterSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChange: (Float) -> Unit,
    description: String
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = Color.White, fontWeight = FontWeight.Medium)
            val formattedValue = if (value % 1.0f == 0.0f) value.toInt().toString() else String.format(java.util.Locale.US, "%.2f", value)
            Text(formattedValue, color = SerenityAccent, fontFamily = FontFamily.Monospace)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(thumbColor = SerenityAccent, activeTrackColor = SerenityAccent)
        )
        Text(description, style = MaterialTheme.typography.bodySmall, color = SerenityTextDim)
    }
}

@Composable
fun CompatibilityItem(label: String, isOk: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Icon(
            if (isOk) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = if (isOk) SerenityAccent else SerenityError,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(label, color = Color.White, fontSize = 12.sp)
    }
}
