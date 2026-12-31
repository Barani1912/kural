package com.kural.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kural.mobile.asr.ModelManager
import com.kural.mobile.asr.TinyAsrEngine
import com.kural.mobile.data.KuralStore
import com.kural.mobile.service.FloatingBubbleService
import com.kural.mobile.ui.AudioWaveformView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

private val BgObsidian = Color(0xFF07090E)
private val SurfaceCard = Color(0xFF10141D)
private val SurfaceElevated = Color(0xFF171C28)
private val BorderSubtle = Color(0xFF222938)
private val TextPrimary = Color(0xFFF8FAFC)
private val TextSecondary = Color(0xFF94A3B8)
private val AccentRed = Color(0xFFEF4444)
private val AccentGreen = Color(0xFF22C55E)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KuralStore.init(applicationContext)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color.White,
                    onPrimary = BgObsidian,
                    background = BgObsidian,
                    surface = SurfaceCard,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary
                )
            ) {
                KuralScreen()
            }
        }
    }
}

private fun isKuralImeEnabled(context: Context): Boolean {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    return imm.enabledInputMethodList.any { it.packageName == context.packageName }
}

private fun copyToClipboard(context: Context, text: String) {
    if (text.isBlank()) return
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Kural", text))
    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
}

private fun shareText(context: Context, text: String) {
    if (text.isBlank()) return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "Share dictation"))
}

@Composable
fun KuralScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val modelState by ModelManager.state.collectAsState()
    val modelStatus by ModelManager.statusMessage.collectAsState()
    val languageMode by ModelManager.languageMode.collectAsState()
    val bubbleRunning by FloatingBubbleService.isRunning.collectAsState()
    val history by KuralStore.history.collectAsState()
    val dictionary by KuralStore.dictionary.collectAsState()
    val autoCopy by KuralStore.autoCopy.collectAsState()
    val removeFillers by KuralStore.removeFillers.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var imeEnabled by remember { mutableStateOf(isKuralImeEnabled(context)) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasOverlayPermission by remember {
        mutableStateOf(Settings.canDrawOverlays(context))
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasMicPermission = granted }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                hasOverlayPermission = Settings.canDrawOverlays(context)
                imeEnabled = isKuralImeEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        ModelManager.ensureLoaded(context.applicationContext)
    }

    // In-app dictation studio state
    var scratchpadText by remember { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
    var isRefining by remember { mutableStateOf(false) }
    var recordingSeconds by remember { mutableIntStateOf(0) }
    var currentAmplitude by remember { mutableFloatStateOf(0.14f) }
    var copiedFlash by remember { mutableStateOf(false) }
    var recordingJob by remember { mutableStateOf<Job?>(null) }
    var timerJob by remember { mutableStateOf<Job?>(null) }
    var activeSession by remember { mutableStateOf<TinyAsrEngine.BilingualSession?>(null) }
    var recordingStartMs by remember { mutableStateOf(0L) }

    val totalWords = remember(history) { history.sumOf { it.wordCount } }

    Scaffold(
        containerColor = BgObsidian,
        bottomBar = {
            NavigationBar(
                containerColor = SurfaceCard,
                contentColor = TextPrimary
            ) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Mic, contentDescription = "Dictate") },
                    label = { Text("Dictate") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = BgObsidian,
                        selectedTextColor = Color.White,
                        indicatorColor = Color.White,
                        unselectedIconColor = TextSecondary,
                        unselectedTextColor = TextSecondary
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.History, contentDescription = "History") },
                    label = { Text("History") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = BgObsidian,
                        selectedTextColor = Color.White,
                        indicatorColor = Color.White,
                        unselectedIconColor = TextSecondary,
                        unselectedTextColor = TextSecondary
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Tune, contentDescription = "Tools") },
                    label = { Text("Tools") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = BgObsidian,
                        selectedTextColor = Color.White,
                        indicatorColor = Color.White,
                        unselectedIconColor = TextSecondary,
                        unselectedTextColor = TextSecondary
                    )
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Sleek Brand Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = "Kural",
                            tint = BgObsidian,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Kural",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "$totalWords words · 100% Offline",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }

                // Engine Status Pill
                Card(
                    colors = CardDefaults.cardColors(containerColor = SurfaceElevated),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (modelState == ModelManager.State.EXTRACTING || modelState == ModelManager.State.LOADING) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (modelState == ModelManager.State.READY) AccentGreen else AccentRed
                                    )
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when (modelState) {
                                ModelManager.State.READY -> "Ready"
                                ModelManager.State.ERROR -> "Error"
                                else -> "Loading"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = TextPrimary
                        )
                    }
                }
            }

            when (selectedTab) {
                0 -> DictateTab(
                    modelReady = modelState == ModelManager.State.READY,
                    modelStatus = modelStatus,
                    languageMode = languageMode,
                    onSelectLanguage = { if (!isRecording) ModelManager.setLanguageMode(it) },
                    isRecording = isRecording,
                    isRefining = isRefining,
                    recordingSeconds = recordingSeconds,
                    currentAmplitude = currentAmplitude,
                    scratchpadText = scratchpadText,
                    onScratchpadChange = { scratchpadText = it },
                    copiedFlash = copiedFlash,
                    onCopy = {
                        copyToClipboard(context, scratchpadText)
                        copiedFlash = true
                        scope.launch {
                            delay(1500)
                            copiedFlash = false
                        }
                    },
                    onShare = { shareText(context, scratchpadText) },
                    onClear = { scratchpadText = "" },
                    bubbleRunning = bubbleRunning,
                    canStartBubble = hasMicPermission && hasOverlayPermission && modelState == ModelManager.State.READY,
                    onToggleBubble = {
                        val svcIntent = Intent(context, FloatingBubbleService::class.java)
                        if (bubbleRunning) {
                            context.stopService(svcIntent)
                        } else {
                            ContextCompat.startForegroundService(context, svcIntent)
                        }
                    },
                    onNeedPermissions = { selectedTab = 2 },
                    onToggleRecord = {
                        if (!isRecording) {
                            if (!hasMicPermission) {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                return@DictateTab
                            }
                            val session = ModelManager.engine.startBilingualSession(languageMode) ?: return@DictateTab
                            activeSession = session
                            isRecording = true
                            recordingSeconds = 0
                            recordingStartMs = System.currentTimeMillis()

                            timerJob?.cancel()
                            timerJob = scope.launch {
                                while (isActive && isRecording) {
                                    recordingSeconds = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt()
                                    delay(250)
                                }
                            }

                            recordingJob = scope.launch(Dispatchers.IO) {
                                val chunkSamples = 1600
                                val minBuf = AudioRecord.getMinBufferSize(
                                    16000,
                                    AudioFormat.CHANNEL_IN_MONO,
                                    AudioFormat.ENCODING_PCM_16BIT
                                ).coerceAtLeast(chunkSamples * 4)

                                @SuppressLint("MissingPermission")
                                val rec = AudioRecord(
                                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                                    16000,
                                    AudioFormat.CHANNEL_IN_MONO,
                                    AudioFormat.ENCODING_PCM_16BIT,
                                    minBuf
                                )
                                val sBuf = ShortArray(chunkSamples)
                                val fBuf = FloatArray(chunkSamples)
                                rec.startRecording()
                                try {
                                    while (isActive && isRecording) {
                                        val n = rec.read(sBuf, 0, chunkSamples)
                                        if (n > 0) {
                                            var sumSq = 0.0
                                            val chunk = if (n == chunkSamples) fBuf else FloatArray(n)
                                            for (i in 0 until n) {
                                                val v = sBuf[i] / 32768.0f
                                                chunk[i] = v
                                                sumSq += (v * v)
                                            }
                                            val rms = sqrt(sumSq / n).toFloat()
                                            currentAmplitude = (rms * 7.5f).coerceIn(0.08f, 1.0f)
                                            session.push(chunk)
                                        }
                                    }
                                } finally {
                                    runCatching { rec.stop() }
                                    rec.release()
                                }
                            }
                        } else {
                            isRecording = false
                            isRefining = true
                            timerJob?.cancel()
                            val durationSec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt().coerceAtLeast(1)

                            scope.launch {
                                recordingJob?.join()
                                recordingJob = null
                                val (raw, detectedLang) = withContext(Dispatchers.IO) {
                                    activeSession?.finish() ?: ("" to null)
                                }
                                activeSession = null
                                isRefining = false

                                val final = KuralStore.applyPostProcessing(context, raw)
                                if (final.isNotBlank()) {
                                    KuralStore.addHistory(context, final, detectedLang, durationSec)
                                    scratchpadText = if (scratchpadText.isBlank()) final else "$scratchpadText $final"
                                    if (autoCopy) {
                                        copyToClipboard(context, scratchpadText)
                                        copiedFlash = true
                                        delay(1500)
                                        copiedFlash = false
                                    }
                                }
                            }
                        }
                    }
                )

                1 -> HistoryTab(
                    history = history,
                    onCopy = { copyToClipboard(context, it) },
                    onShare = { shareText(context, it) },
                    onDelete = { KuralStore.deleteHistory(context, it) },
                    onClearAll = { KuralStore.clearHistory(context) }
                )

                2 -> ToolsTab(
                    autoCopy = autoCopy,
                    onAutoCopyChange = { KuralStore.setAutoCopy(context, it) },
                    removeFillers = removeFillers,
                    onRemoveFillersChange = { KuralStore.setRemoveFillers(context, it) },
                    dictionary = dictionary,
                    onAddRule = { t, r -> KuralStore.addDictionaryRule(context, t, r) },
                    onDeleteRule = { KuralStore.deleteDictionaryRule(context, it) },
                    hasMicPermission = hasMicPermission,
                    hasOverlayPermission = hasOverlayPermission,
                    imeEnabled = imeEnabled,
                    onRequestMic = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onRequestOverlay = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    },
                    onRequestIme = {
                        context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                    }
                )
            }
        }
    }
}

@Composable
private fun DictateTab(
    modelReady: Boolean,
    modelStatus: String,
    languageMode: TinyAsrEngine.LanguageMode,
    onSelectLanguage: (TinyAsrEngine.LanguageMode) -> Unit,
    isRecording: Boolean,
    isRefining: Boolean,
    recordingSeconds: Int,
    currentAmplitude: Float,
    scratchpadText: String,
    onScratchpadChange: (String) -> Unit,
    copiedFlash: Boolean,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onClear: () -> Unit,
    bubbleRunning: Boolean,
    canStartBubble: Boolean,
    onToggleBubble: () -> Unit,
    onNeedPermissions: () -> Unit,
    onToggleRecord: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Segmented Language Mode Selector
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceCard),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TinyAsrEngine.LanguageMode.entries.forEach { mode ->
                        val selected = languageMode == mode
                        Button(
                            onClick = { onSelectLanguage(mode) },
                            modifier = Modifier.weight(1f).height(40.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selected) Color.White else SurfaceElevated,
                                contentColor = if (selected) BgObsidian else TextSecondary
                            )
                        ) {
                            Text(
                                text = mode.shortLabel,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
                Text(
                    text = when (languageMode) {
                        TinyAsrEngine.LanguageMode.AUTO -> "Auto-detects English or தமிழ் when you speak"
                        TinyAsrEngine.LanguageMode.ENGLISH -> "Locked to English (fastest)"
                        TinyAsrEngine.LanguageMode.TAMIL -> "Locked to Tamil (தமிழ் script)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }

        // Recorder Waveform & Mic Hero Card
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceCard),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, if (isRecording) AccentRed else BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (isRecording) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(AccentRed)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Recording",
                                style = MaterialTheme.typography.labelLarge,
                                color = AccentRed,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = String.format("%d:%02d", recordingSeconds / 60, recordingSeconds % 60),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelLarge,
                            color = TextPrimary
                        )
                    }

                    AndroidView(
                        factory = { ctx ->
                            AudioWaveformView(ctx).apply {
                                setBarColor(android.graphics.Color.WHITE)
                                setRecording(true)
                            }
                        },
                        update = { view ->
                            view.setRecording(true)
                            view.pushAmplitude(currentAmplitude)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    )
                } else {
                    Text(
                        text = if (isRefining) "Refining transcript..." else if (modelReady) "Tap below to start dictating" else modelStatus,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }

                Button(
                    onClick = onToggleRecord,
                    enabled = modelReady && !isRefining,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(27.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRecording) AccentRed else Color.White,
                        contentColor = if (isRecording) Color.White else BgObsidian
                    )
                ) {
                    Icon(
                        imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isRecording) "Stop & Transcribe" else if (isRefining) "Refining..." else "Tap to Speak",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Scratchpad Output Card with Copy / Share / Clear
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceCard),
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Transcript", fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = onCopy,
                            enabled = scratchpadText.isNotBlank()
                        ) {
                            Icon(
                                imageVector = if (copiedFlash) Icons.Default.Check else Icons.Default.ContentCopy,
                                contentDescription = "Copy",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (copiedFlash) "Copied" else "Copy")
                        }
                        IconButton(onClick = onShare, enabled = scratchpadText.isNotBlank()) {
                            Icon(Icons.Default.Share, contentDescription = "Share", modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onClear, enabled = scratchpadText.isNotBlank()) {
                            Icon(Icons.Default.Delete, contentDescription = "Clear", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                OutlinedTextField(
                    value = scratchpadText,
                    onValueChange = onScratchpadChange,
                    placeholder = { Text("Your dictated English or Tamil text appears here...", color = TextSecondary) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.White,
                        unfocusedBorderColor = BorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                )
            }
        }

        // Floating Bubble Launcher Card
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceElevated),
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Floating Mic Pill (Anywhere)", fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Use Kural over WhatsApp, Gmail, or any app. Drag the pill down to ✕ anytime to close.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                if (canStartBubble) {
                    Button(
                        onClick = onToggleBubble,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (bubbleRunning) AccentRed else Color.White,
                            contentColor = if (bubbleRunning) Color.White else BgObsidian
                        )
                    ) {
                        Text(
                            text = if (bubbleRunning) "Hide Floating Bubble" else "Launch Floating Bubble",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = onNeedPermissions,
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Complete Permissions in Tools Tab")
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryTab(
    history: List<KuralStore.DictationEntry>,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onDelete: (String) -> Unit,
    onClearAll: () -> Unit
) {
    val formatter = remember { SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Dictation History", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (history.isNotEmpty()) {
                TextButton(onClick = onClearAll) {
                    Text("Clear All", color = AccentRed)
                }
            }
        }

        if (history.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No dictations yet. Speak in Dictate or Floating Bubble!", color = TextSecondary)
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(history, key = { it.id }) { item ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${item.lang} · ${item.wordCount} words · ${item.durationSec}s",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                                Text(
                                    text = formatter.format(Date(item.timestampMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                            Text(
                                text = item.text,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { onCopy(item.text) }) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Copy")
                                }
                                TextButton(onClick = { onShare(item.text) }) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Share")
                                }
                                Spacer(Modifier.weight(1f))
                                IconButton(onClick = { onDelete(item.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = TextSecondary, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolsTab(
    autoCopy: Boolean,
    onAutoCopyChange: (Boolean) -> Unit,
    removeFillers: Boolean,
    onRemoveFillersChange: (Boolean) -> Unit,
    dictionary: List<KuralStore.DictionaryRule>,
    onAddRule: (String, String) -> Unit,
    onDeleteRule: (String) -> Unit,
    hasMicPermission: Boolean,
    hasOverlayPermission: Boolean,
    imeEnabled: Boolean,
    onRequestMic: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestIme: () -> Unit
) {
    var triggerInput by remember { mutableStateOf("") }
    var replacementInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // System Permissions
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceCard),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("System Permissions", fontWeight = FontWeight.SemiBold)
                PermissionRow("1. Microphone Access", "Capture your voice offline", hasMicPermission, "Allow", onRequestMic)
                PermissionRow("2. Floating Mic Bubble", "Draw mic pill over other apps", hasOverlayPermission, "Enable", onRequestOverlay)
                PermissionRow("3. Kural Voice Keyboard", "Type directly into any app", imeEnabled, "Enable", onRequestIme)
            }
        }

        // Smart Formatting Toggles
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceCard),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Smart Cleanup", fontWeight = FontWeight.SemiBold)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-copy after speaking", style = MaterialTheme.typography.bodyMedium)
                        Text("Copies final text to clipboard automatically", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    }
                    Switch(
                        checked = autoCopy,
                        onCheckedChange = onAutoCopyChange,
                        colors = SwitchDefaults.colors(checkedThumbColor = BgObsidian, checkedTrackColor = Color.White)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Remove filler words", style = MaterialTheme.typography.bodyMedium)
                        Text("Strips \"um\", \"uh\", \"erm\" automatically", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    }
                    Switch(
                        checked = removeFillers,
                        onCheckedChange = onRemoveFillersChange,
                        colors = SwitchDefaults.colors(checkedThumbColor = BgObsidian, checkedTrackColor = Color.White)
                    )
                }
            }
        }

        // Personal Dictionary / Voice Snippets
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceCard),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Personal Dictionary & Snippets", fontWeight = FontWeight.SemiBold)
                Text(
                    "Auto-replace spoken phrases (e.g. \"my email\" -> \"you@gmail.com\")",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = triggerInput,
                        onValueChange = { triggerInput = it },
                        placeholder = { Text("Spoken word", color = TextSecondary) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = replacementInput,
                        onValueChange = { replacementInput = it },
                        placeholder = { Text("Replace with", color = TextSecondary) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Button(
                    onClick = {
                        if (triggerInput.isNotBlank() && replacementInput.isNotBlank()) {
                            onAddRule(triggerInput, replacementInput)
                            triggerInput = ""
                            replacementInput = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = BgObsidian)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Rule", fontWeight = FontWeight.SemiBold)
                }

                dictionary.forEach { rule ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SurfaceElevated, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "\"${rule.trigger}\" -> \"${rule.replacement}\"",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { onDeleteRule(rule.id) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = TextSecondary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    buttonLabel: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (granted) AccentGreen else TextSecondary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
        if (!granted) {
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onClick) {
                Text(buttonLabel)
            }
        }
    }
}
