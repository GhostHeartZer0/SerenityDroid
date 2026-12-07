package com.example.serenitydroid.ui

import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.serenitydroid.ChatViewModel
import com.example.serenitydroid.model.ChatMessage
import com.example.serenitydroid.model.SenderType
import com.example.serenitydroid.ui.theme.SerenityAccent
import com.example.serenitydroid.ui.theme.SerenityBackground
import com.example.serenitydroid.ui.theme.SerenityError
import com.example.serenitydroid.ui.theme.SerenityInference
import com.example.serenitydroid.ui.theme.SerenitySurface
import com.example.serenitydroid.ui.theme.SerenityTextDim
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SerenityHomeScreen(
    viewModel: ChatViewModel,
    onOpenSettings: () -> Unit,
    onOpenParameters: () -> Unit = {},
    onOpenDocs: () -> Unit = {},
    onAttachFile: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val messages by viewModel.messages.collectAsState()
    val activePersona by viewModel.activePersona.collectAsState()
    var userInput by remember { mutableStateOf("") }
    var showInfoDialog by remember { mutableStateOf(false) }
    var showQuickCoreSheet by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val isImeVisible = WindowInsets.isImeVisible

    val lastMsgLength = remember(messages.lastOrNull()?.text?.length) {
        messages.lastOrNull()?.text?.length ?: 0
    }

    LaunchedEffect(messages.size, lastMsgLength) {
        if (uiState.isStickyBottomScroll && messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    LaunchedEffect(uiState.errorMessage, uiState.attachmentError) {
        val err = uiState.errorMessage ?: uiState.attachmentError
        if (!err.isNullOrBlank()) {
            snackbarHostState.showSnackbar(err)
            viewModel.dismissError()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = SerenitySurface,
                modifier = Modifier.width(320.dp)
            ) {
                Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "SESSION HISTORY",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = SerenityAccent
                            )
                        )
                        IconButton(onClick = { scope.launch { drawerState.close() } }) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = SerenityTextDim)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Button(
                        onClick = {
                            viewModel.createNewSession()
                            scope.launch { drawerState.close() }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = SerenityAccent)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = SerenityBackground)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("NEW CHAT", color = SerenityBackground, fontWeight = FontWeight.Bold)
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Filter sessions...", color = SerenityTextDim, fontSize = 12.sp) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SerenityAccent,
                            unfocusedBorderColor = SerenityBackground,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = SerenityBackground)
                    Spacer(modifier = Modifier.height(8.dp))

                    val filteredSessions = remember(uiState.sessions, searchQuery) {
                        if (searchQuery.isBlank()) uiState.sessions
                        else uiState.sessions.filter { it.title.contains(searchQuery, ignoreCase = true) }
                    }

                    if (filteredSessions.isEmpty()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("No sessions found", color = SerenityTextDim, style = MaterialTheme.typography.bodyMedium)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(filteredSessions) { session ->
                                val isSelected = session.id == uiState.currentSessionId
                                val formattedDate = remember(session.timestamp) {
                                    java.text.SimpleDateFormat("MMM dd, HH:mm", java.util.Locale.US).format(java.util.Date(session.timestamp))
                                }

                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (isSelected) SerenityAccent.copy(alpha = 0.15f) else SerenityBackground
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            viewModel.loadSession(session.id)
                                            scope.launch { drawerState.close() }
                                        },
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                session.title,
                                                color = if (isSelected) SerenityAccent else Color.White,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1
                                            )
                                            Text(
                                                "$formattedDate • ${session.messages.size} msgs",
                                                color = SerenityTextDim,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.deleteSession(session.id) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "Delete Session",
                                                tint = SerenityError,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = SerenityBackground)
                    Spacer(modifier = Modifier.height(8.dp))

                    TextButton(
                        onClick = { viewModel.clearAllSessions() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("CLEAR ALL HISTORY", color = SerenityError, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets.statusBars,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                activePersona.name,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = SerenityAccent
                                )
                            )
                            Surface(
                                color = if (uiState.isModelLoaded) SerenityAccent.copy(alpha = 0.2f) else SerenitySurface,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.clickable { showQuickCoreSheet = true }
                            ) {
                                Text(
                                    text = uiState.modelStatusText,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        color = if (uiState.isModelLoaded) SerenityAccent else SerenityInference,
                                        fontSize = 10.sp
                                    ),
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                    softWrap = true
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = "History Drawer", tint = SerenityAccent)
                        }
                    },
                    actions = {
                        IconButton(onClick = { showQuickCoreSheet = true }) {
                            Icon(Icons.Default.Memory, contentDescription = "Quick Core", tint = SerenityInference)
                        }
                        IconButton(onClick = onOpenParameters) {
                            Icon(Icons.Default.Build, contentDescription = "Parameters", tint = SerenityInference)
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = SerenityAccent)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = SerenityBackground)
                )
            },
            containerColor = SerenityBackground
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                if (uiState.isModelLoading || uiState.isGenerating || uiState.isMultimodalLoading) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = if (uiState.isGenerating) SerenityInference else SerenityAccent,
                        trackColor = SerenitySurface
                    )
                }

                Box(modifier = Modifier.weight(1f)) {
                    if (uiState.enablePersonaBackground && activePersona.imageResId != 0) {
                        Image(
                            painter = painterResource(id = activePersona.imageResId),
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = 0.12f },
                            contentScale = ContentScale.Fit
                        )
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(messages) { message ->
                            ChatMessageItem(message, uiState.chatTextSize, uiState.showThinkingProcess)
                        }
                    }

                    // Floating tools column
                    Column(
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (uiState.generationMetrics != null) {
                            if (uiState.showMetrics) {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = SerenitySurface.copy(alpha = 0.95f)),
                                    modifier = Modifier.widthIn(max = 240.dp),
                                    shape = RoundedCornerShape(8.dp),
                                    elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
                                ) {
                                    Text(
                                        uiState.generationMetrics!!,
                                        modifier = Modifier.padding(10.dp),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            color = SerenityAccent,
                                            fontSize = 10.sp
                                        )
                                    )
                                }
                            }
                            IconButton(
                                onClick = { viewModel.toggleMetrics() },
                                modifier = Modifier.background(SerenitySurface, CircleShape).size(36.dp)
                            ) {
                                Icon(Icons.Default.Speed, contentDescription = "Metrics", tint = SerenityInference, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }

                ChatInputArea(
                    value = userInput,
                    onValueChange = { userInput = it },
                    onSend = {
                        viewModel.sendMessage(userInput)
                        userInput = ""
                    },
                    onStop = { viewModel.stopGeneration() },
                    onAttachFile = onAttachFile,
                    attachedFileName = uiState.attachedFileName,
                    onClearAttachment = { viewModel.clearAttachedFile() },
                    isEnabled = uiState.isModelLoaded,
                    isGenerating = uiState.isGenerating,
                    isMultimodalLoading = uiState.isMultimodalLoading,
                    isMultimodalReady = uiState.isMultimodalReady,
                    multimodalStatusMessage = uiState.multimodalStatusMessage,
                    attachmentError = uiState.attachmentError
                )

                AnimatedVisibility(visible = !isImeVisible) {
                    SystemControlsRow(
                        selectedLevel = activePersona.level,
                        personaName = activePersona.name,
                        availableLevels = viewModel.getAvailableLevels(),
                        onApplyLevel = { viewModel.setSelectedLevel(it) }
                    )
                }
            }
        }
    }

    if (showQuickCoreSheet) {
        QuickCoreBottomSheet(
            viewModel = viewModel,
            uiState = uiState,
            onDismiss = { showQuickCoreSheet = false },
            onOpenInfo = { showInfoDialog = true }
        )
    }

    if (showInfoDialog) {
        AlertDialog(
            onDismissRequest = { showInfoDialog = false },
            title = { Text("HARDWARE & BACKEND INFO", color = SerenityAccent) },
            text = { Text(viewModel.getSystemMemoryStats(), color = Color.White) },
            confirmButton = { TextButton(onClick = { showInfoDialog = false }) { Text("OK") } },
            containerColor = SerenitySurface
        )
    }

    if (uiState.conversionOfferModel != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissConversionOffer() },
            title = { Text("REGISTER MODEL?", color = SerenityInference) },
            text = { Text("Model ${uiState.conversionOfferModel?.name} failed to load. Register it in catalog?", color = Color.White) },
            confirmButton = {
                Button(onClick = { viewModel.dismissConversionOffer(); onOpenSettings() }, colors = ButtonDefaults.buttonColors(containerColor = SerenityAccent)) {
                    Text("OPEN CATALOG", color = SerenityBackground)
                }
            },
            dismissButton = { TextButton(onClick = { viewModel.dismissConversionOffer() }) { Text("CANCEL") } },
            containerColor = SerenitySurface
        )
    }
}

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

            // 4. Quick Settings: KV Cache Quantization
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

@Composable
fun ChatMessageItem(message: ChatMessage, textSize: Float, showThinking: Boolean = true) {
    val alignment = if (message.senderType == SenderType.USER) Alignment.End else Alignment.Start
    val bgColor = when (message.senderType) {
        SenderType.USER -> SerenitySurface
        SenderType.BOT -> Color(0xFF252535)
        else -> Color.Transparent
    }
    val textColor = if (message.senderType == SenderType.SYSTEM) SerenityAccent else Color.White
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = alignment) {
        if (message.senderType != SenderType.SYSTEM) {
            Surface(
                color = bgColor,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .widthIn(max = 350.dp)
                    .clickable {
                        clipboardManager.setText(AnnotatedString(message.text))
                        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                    }
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    if (!message.attachmentUri.isNullOrBlank()) {
                        val attUri = runCatching { Uri.parse(message.attachmentUri) }.getOrNull()
                        if (attUri != null) {
                            if (message.attachmentType == "IMAGE") {
                                val bitmap = remember(message.attachmentUri) {
                                    runCatching {
                                        context.contentResolver.openInputStream(attUri)?.use {
                                            BitmapFactory.decodeStream(it)
                                        }
                                    }.getOrNull()
                                }
                                if (bitmap != null) {
                                    Image(
                                        bitmap = bitmap.asImageBitmap(),
                                        contentDescription = "Attachment",
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 200.dp)
                                            .padding(bottom = 6.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                    )
                                }
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 6.dp)
                                        .background(SerenityBackground.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                        .padding(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AttachFile,
                                        contentDescription = "Attachment",
                                        tint = SerenityAccent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = message.attachmentType ?: "FILE",
                                        color = SerenityAccent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    val fullText = message.text

                    // Thought tag parsing (<think>, <thought>, <|channel>thought)
                    val (startTag, endTag) = when {
                        fullText.contains("<think>", ignoreCase = true) -> "<think>" to "</think>"
                        fullText.contains("<thought>", ignoreCase = true) -> "<thought>" to "</thought>"
                        fullText.contains("<|channel>thought", ignoreCase = true) -> "<|channel>thought" to "<channel|>"
                        else -> null to null
                    }

                    val startIndex = if (startTag != null) fullText.indexOf(startTag, ignoreCase = true) else -1
                    val endIndex = if (endTag != null) fullText.indexOf(endTag, ignoreCase = true) else -1

                    if (startTag != null && startIndex != -1) {
                        val thought: String
                        val answer: String
                        val isThinking: Boolean

                        if (endIndex != -1 && endIndex > startIndex && endTag != null) {
                            thought = fullText.substring(startIndex + startTag.length, endIndex).trim()
                            val before = fullText.substring(0, startIndex).trim()
                            val after = fullText.substring(endIndex + endTag.length).trim()
                            answer = if (before.isNotEmpty() && after.isNotEmpty()) "$before\n\n$after" else "$before$after"
                            isThinking = false
                        } else {
                            thought = fullText.substring(startIndex + startTag.length).trim()
                            answer = fullText.substring(0, startIndex).trim()
                            isThinking = true
                        }

                        if (showThinking && (thought.isNotBlank() || isThinking)) {
                            var expanded by remember { mutableStateOf(true) }
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color.Black.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }
                                    ) {
                                        Icon(
                                            if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                            null, tint = SerenityTextDim, modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            if (isThinking) "Thinking Process..." else "Thought Process",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SerenityTextDim
                                        )
                                    }
                                    AnimatedVisibility(visible = expanded) {
                                        Text(
                                            text = if (thought.isEmpty() && isThinking) "..." else thought,
                                            color = SerenityTextDim,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontSize = (textSize * 0.85f).sp,
                                                fontStyle = FontStyle.Italic,
                                                lineHeight = (textSize * 1.1f).sp
                                            ),
                                            modifier = Modifier.padding(top = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (answer.isNotEmpty()) {
                            FormattedMessageBody(answer, textSize, textColor)
                        }
                    } else {
                        FormattedMessageBody(fullText, textSize, textColor)
                    }
                }
            }
        } else {
            Text(
                message.text,
                modifier = Modifier.padding(vertical = 2.dp),
                color = textColor,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                fontSize = 10.sp
            )
        }
    }
}

@Composable
fun FormattedMessageBody(text: String, textSize: Float, textColor: Color) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    val parts = remember(text) { text.split("```") }

    if (parts.size > 1) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            parts.forEachIndexed { index, part ->
                if (index % 2 == 1) {
                    // Code block segment
                    val lines = part.trim().lines()
                    val language = if (lines.firstOrNull()?.contains(" ") == false) lines.first() else ""
                    val codeContent = if (language.isNotEmpty()) lines.drop(1).joinToString("\n") else part.trim()

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF14141E)),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (language.isNotEmpty()) language.uppercase() else "CODE",
                                    color = SerenityAccent,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                                IconButton(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(codeContent))
                                        Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy Code", tint = SerenityAccent, modifier = Modifier.size(14.dp))
                                }
                            }
                            HorizontalDivider(color = SerenityBackground, modifier = Modifier.padding(vertical = 4.dp))
                            Text(
                                text = codeContent,
                                color = Color(0xFFD4D4D4),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = (textSize * 0.9f).sp
                                )
                            )
                        }
                    }
                } else if (part.isNotBlank()) {
                    Text(text = part.trim(), color = textColor, style = MaterialTheme.typography.bodyMedium.copy(fontSize = textSize.sp))
                }
            }
        }
    } else {
        Text(text = text, color = textColor, style = MaterialTheme.typography.bodyMedium.copy(fontSize = textSize.sp))
    }
}

@Composable
fun ChatInputArea(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onAttachFile: () -> Unit = {},
    attachedFileName: String? = null,
    onClearAttachment: () -> Unit = {},
    isEnabled: Boolean,
    isGenerating: Boolean,
    isMultimodalLoading: Boolean = false,
    isMultimodalReady: Boolean = false,
    multimodalStatusMessage: String? = null,
    attachmentError: String? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        if (!attachmentError.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .background(SerenityError.copy(alpha = 0.2f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Default.Close, contentDescription = null, tint = SerenityError, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(attachmentError, color = SerenityError, fontSize = 12.sp, modifier = Modifier.weight(1f))
                IconButton(onClick = onClearAttachment, modifier = Modifier.size(18.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Clear Error", tint = SerenityError, modifier = Modifier.size(14.dp))
                }
            }
        }

        if (!attachedFileName.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(bottom = 6.dp)
                    .background(
                        if (isMultimodalReady) SerenityAccent.copy(alpha = 0.15f) else SerenitySurface,
                        RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                if (isMultimodalLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = SerenityAccent,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        Icons.Default.AttachFile,
                        contentDescription = null,
                        tint = if (isMultimodalReady) SerenityAccent else Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(attachedFileName, color = Color.White, fontSize = 12.sp, maxLines = 1)
                    if (isMultimodalLoading && !multimodalStatusMessage.isNullOrBlank()) {
                        Text(multimodalStatusMessage, color = SerenityAccent, fontSize = 10.sp)
                    } else if (isMultimodalReady) {
                        Text("Multimodal Ready", color = SerenityAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(onClick = onClearAttachment, modifier = Modifier.size(18.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Clear", tint = SerenityError, modifier = Modifier.size(14.dp))
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom
        ) {
            IconButton(
                onClick = onAttachFile,
                enabled = true,
                modifier = Modifier
                    .padding(end = 4.dp, bottom = 4.dp)
                    .background(SerenitySurface, CircleShape)
                    .size(44.dp)
            ) {
                Icon(Icons.Default.AttachFile, contentDescription = "Attach File", tint = SerenityAccent)
            }

            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                placeholder = { Text("Command Serenity...", color = SerenityTextDim) },
                enabled = true,
                minLines = 1,
                maxLines = 5,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = SerenityAccent,
                    unfocusedBorderColor = SerenitySurface,
                    cursorColor = SerenityAccent,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                ),
                shape = MaterialTheme.shapes.medium
            )

            val showStop = isGenerating && value.isBlank() && attachedFileName.isNullOrBlank()
            val hasContent = value.isNotBlank() || !attachedFileName.isNullOrBlank()
            val canSend = hasContent && attachmentError == null

            IconButton(
                onClick = {
                    if (showStop) {
                        onStop()
                    } else if (canSend) {
                        onSend()
                    }
                },
                enabled = showStop || canSend,
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .background(
                        if (showStop) SerenityError
                        else if (canSend) SerenityAccent
                        else SerenitySurface,
                        CircleShape
                    )
                    .size(44.dp)
            ) {
                Icon(
                    imageVector = if (showStop) Icons.Default.Stop else Icons.AutoMirrored.Filled.Send,
                    contentDescription = if (showStop) "Stop Generation" else "Send",
                    tint = if (showStop) Color.White else SerenityBackground
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveModelSelector(viewModel: ChatViewModel, uiState: com.example.serenitydroid.UiState) {
    val availableModels by viewModel.availableModels.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val selectedModel = uiState.customModelPath ?: ""
    val selectedModelFileName = if (selectedModel.isBlank()) null else java.io.File(selectedModel).name
    val selectedModelName = selectedModelFileName ?: "Default (Assets)"
    val isDifferentFromLoaded = uiState.isModelLoaded && (
        (selectedModel.isBlank() && uiState.loadedModelName != null) ||
        (selectedModelFileName != null && selectedModelFileName != uiState.loadedModelName)
    )

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = it },
                modifier = Modifier.weight(1f)
            ) {
                OutlinedTextField(
                    value = selectedModelName,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("ACTIVE CORE", fontFamily = FontFamily.Monospace) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                    modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable, true).fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SerenityAccent,
                        unfocusedBorderColor = SerenitySurface,
                        disabledTextColor = Color.White
                    ),
                    singleLine = false,
                    maxLines = 3,
                    enabled = !uiState.isModelLoading && !uiState.isGenerating
                )
                ExposedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    modifier = Modifier
                        .background(SerenitySurface)
                        .heightIn(max = 280.dp)
                ) {
                    DropdownMenuItem(
                        text = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Default (Assets)",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = SerenityAccent.copy(alpha = 0.2f)
                                ) {
                                    Text(
                                        "BUILT-IN",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SerenityAccent,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        fontSize = 9.sp
                                    )
                                }
                            }
                        },
                        onClick = {
                            viewModel.setCustomModel("")
                            expanded = false
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    )

                    if (uiState.isRefreshingModels) {
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        color = SerenityAccent,
                                        strokeWidth = 2.dp
                                    )
                                    Text("Refreshing catalog...", color = SerenityAccent, fontSize = 12.sp)
                                }
                            },
                            onClick = {},
                            enabled = false
                        )
                    } else if (availableModels.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text("No custom models found in folder", color = SerenityTextDim, fontSize = 12.sp) },
                            onClick = {},
                            enabled = false
                        )
                    } else {
                        availableModels.forEachIndexed { index, modelFile ->
                            if (index > 0) {
                                HorizontalDivider(color = SerenityBackground.copy(alpha = 0.5f), thickness = 0.5.dp)
                            }
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text(
                                                text = modelFile.name,
                                                color = Color.White,
                                                fontSize = 12.sp,
                                                maxLines = 4,
                                                overflow = TextOverflow.Ellipsis,
                                                softWrap = true
                                            )
                                            if (modelFile.mmprojFile != null) {
                                                Text(
                                                    text = "paired: ${modelFile.mmprojFile.name}",
                                                    color = SerenityAccent,
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    maxLines = 3,
                                                    overflow = TextOverflow.Ellipsis,
                                                    softWrap = true
                                                )
                                            }
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = SerenityInference.copy(alpha = 0.2f)
                                        ) {
                                            Text(
                                                text = modelFile.getTopCompatibleEngine(LocalContext.current),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = SerenityInference,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                fontSize = 9.sp
                                            )
                                        }
                                    }
                                },
                                onClick = {
                                    viewModel.setCustomModel(modelFile.file.absolutePath)
                                    expanded = false
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            IconButton(
                onClick = { viewModel.updateAvailableModels(showToast = true) },
                enabled = !uiState.isRefreshingModels,
                modifier = Modifier.background(SerenitySurface, CircleShape).size(40.dp)
            ) {
                if (uiState.isRefreshingModels) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = SerenityAccent,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "Refresh Catalog",
                        tint = SerenityAccent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        if (isDifferentFromLoaded) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = SerenityInference.copy(alpha = 0.15f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Selected core differs from active loaded core",
                        color = SerenityInference,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { viewModel.loadModel() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SerenityInference),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(Icons.Default.SyncAlt, contentDescription = "Swap Core", tint = SerenityBackground, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("SWAP CORE", color = SerenityBackground, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun SystemControlsRow(
    selectedLevel: Int,
    personaName: String = "",
    availableLevels: List<Int>,
    onApplyLevel: (Int) -> Unit
) {
    if (availableLevels.isEmpty()) return
    val currentIndex = availableLevels.indexOf(selectedLevel).coerceAtLeast(0)
    val maxIndex = (availableLevels.size - 1).coerceAtLeast(1)
    val steps = if (availableLevels.size > 2) availableLevels.size - 2 else 0

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val cleanName = personaName.replace(Regex("^LVL \\d+:\\s*"), "").ifBlank { null }
            val levelText = if (cleanName != null) "Lvl $selectedLevel: $cleanName" else "Lvl $selectedLevel"
            Text(levelText, style = MaterialTheme.typography.labelSmall, color = SerenityAccent, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
        }
        Slider(
            value = currentIndex.toFloat(),
            onValueChange = { idx ->
                val targetIndex = idx.toInt().coerceIn(0, availableLevels.size - 1)
                onApplyLevel(availableLevels[targetIndex])
            },
            valueRange = 0f..maxIndex.toFloat(),
            steps = steps,
            modifier = Modifier.fillMaxWidth(),
            colors = SliderDefaults.colors(thumbColor = SerenityAccent, activeTrackColor = SerenityAccent)
        )
    }
}
