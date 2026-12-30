package com.whisperflow.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.whisperflow.mobile.asr.ModelManager
import com.whisperflow.mobile.asr.TinyAsrEngine
import android.content.Context
import android.view.inputmethod.InputMethodManager
import com.whisperflow.mobile.service.FloatingBubbleService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF6366F1),
                    background = Color(0xFF0B0E14),
                    surface = Color(0xFF151923),
                    onBackground = Color(0xFFF1F5F9),
                    onSurface = Color(0xFFF1F5F9)
                )
            ) {
                WhisperFlowScreen()
            }
        }
    }
}

private fun isWhisperFlowImeEnabled(context: Context): Boolean {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    return imm.enabledInputMethodList.any { it.packageName == context.packageName }
}

@Composable
fun WhisperFlowScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val modelState by ModelManager.state.collectAsState()
    val modelStatus by ModelManager.statusMessage.collectAsState()
    val bubbleRunning by FloatingBubbleService.isRunning.collectAsState()
    var imeEnabled by remember { mutableStateOf(isWhisperFlowImeEnabled(context)) }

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
    ) { granted ->
        hasMicPermission = granted
    }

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
                imeEnabled = isWhisperFlowImeEnabled(context)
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

    val languageMode by ModelManager.languageMode.collectAsState()

    // In-app scratchpad test state
    var scratchpadText by remember { mutableStateOf("") }
    var inAppRecording by remember { mutableStateOf(false) }
    var inAppLiveText by remember { mutableStateOf("") }
    var inAppJob by remember { mutableStateOf<Job?>(null) }
    var inAppSession by remember { mutableStateOf<TinyAsrEngine.BilingualSession?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "WhisperFlow Mobile",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Offline English + Tamil (தமிழ்) voice-to-text with auto-detection",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFF94A3B8)
            )

            // Model Status Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (modelState == ModelManager.State.EXTRACTING || modelState == ModelManager.State.LOADING) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    } else {
                        Icon(
                            imageVector = if (modelState == ModelManager.State.READY)
                                Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (modelState == ModelManager.State.READY)
                                Color(0xFF22C55E) else Color(0xFFF59E0B)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Engine Status", fontWeight = FontWeight.SemiBold)
                        Text(modelStatus, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                    }
                }
            }

            // Language Mode Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Language Mode", fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TinyAsrEngine.LanguageMode.entries.forEach { mode ->
                            val selected = languageMode == mode
                            Button(
                                onClick = { if (!inAppRecording) ModelManager.setLanguageMode(mode) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF1E293B),
                                    contentColor = Color.White
                                )
                            ) {
                                Text(
                                    text = mode.shortLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                    Text(
                        text = when (languageMode) {
                            TinyAsrEngine.LanguageMode.AUTO -> "Auto-detects English or தமிழ் when you start speaking"
                            TinyAsrEngine.LanguageMode.ENGLISH -> "Locked to English (fastest response)"
                            TinyAsrEngine.LanguageMode.TAMIL -> "Locked to Tamil (தமிழ் script output)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8)
                    )
                }
            }

            // Permissions Setup Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("System-Wide Setup", fontWeight = FontWeight.SemiBold)

                    PermissionRow(
                        title = "1. Microphone Access",
                        subtitle = "Required to capture your voice offline",
                        granted = hasMicPermission,
                        buttonLabel = "Allow",
                        onClick = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                    )

                    PermissionRow(
                        title = "2. Floating Mic Bubble",
                        subtitle = "Draw the dictation pill over other apps",
                        granted = hasOverlayPermission,
                        buttonLabel = "Enable",
                        onClick = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        }
                    )

                    PermissionRow(
                        title = "3. Voice Keyboard (Any App)",
                        subtitle = "Enable WhisperFlow Voice Keyboard to dictate directly into any app",
                        granted = imeEnabled,
                        buttonLabel = "Enable",
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                        }
                    )
                }
            }

            // Floating Bubble Toggle Button
            Button(
                onClick = {
                    val svcIntent = Intent(context, FloatingBubbleService::class.java)
                    if (bubbleRunning) {
                        context.stopService(svcIntent)
                    } else {
                        ContextCompat.startForegroundService(context, svcIntent)
                    }
                },
                enabled = hasMicPermission && hasOverlayPermission && modelState == ModelManager.State.READY,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (bubbleRunning) Color(0xFFEF4444) else MaterialTheme.colorScheme.primary
                )
            ) {
                Icon(
                    imageVector = if (bubbleRunning) Icons.Default.Stop else Icons.Default.Mic,
                    contentDescription = null
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (bubbleRunning) "Stop Floating Bubble" else "Start Floating Bubble",
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Built-in Scratchpad to test TinyASR immediately
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Test Scratchpad", fontWeight = FontWeight.SemiBold)
                        Button(
                            onClick = {
                                if (!inAppRecording) {
                                    if (!hasMicPermission) {
                                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        return@Button
                                    }
                                    val session = ModelManager.engine.startBilingualSession(languageMode) ?: return@Button
                                    inAppSession = session
                                    inAppRecording = true
                                    inAppLiveText = if (languageMode == TinyAsrEngine.LanguageMode.AUTO) {
                                        "Listening (Auto EN / TA)..."
                                    } else {
                                        "Listening (${languageMode.shortLabel})..."
                                    }
                                    inAppJob = scope.launch(Dispatchers.IO) {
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
                                            while (isActive && inAppRecording) {
                                                val n = rec.read(sBuf, 0, chunkSamples)
                                                if (n > 0) {
                                                    val chunk = if (n == chunkSamples) fBuf else FloatArray(n)
                                                    for (i in 0 until n) chunk[i] = sBuf[i] / 32768.0f
                                                    val snap = session.push(chunk)
                                                    val tag = snap.detectedLang?.uppercase()?.let { "[$it] " } ?: ""
                                                    withContext(Dispatchers.Main) {
                                                        if (inAppRecording) {
                                                            inAppLiveText = tag + snap.fullText.ifBlank { "Listening..." }
                                                        }
                                                    }
                                                }
                                            }
                                        } finally {
                                            runCatching { rec.stop() }
                                            rec.release()
                                        }
                                    }
                                } else {
                                    inAppRecording = false
                                    scope.launch {
                                        inAppJob?.join()
                                        inAppJob = null
                                        val (final, _) = withContext(Dispatchers.IO) {
                                            inAppSession?.finish() ?: ("" to null)
                                        }
                                        inAppSession = null
                                        inAppLiveText = ""
                                        if (final.isNotBlank()) {
                                            scratchpadText = if (scratchpadText.isBlank()) final else "$scratchpadText $final"
                                        }
                                    }
                                }
                            },
                            enabled = modelState == ModelManager.State.READY,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (inAppRecording) Color(0xFFEF4444) else MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Icon(
                                imageVector = if (inAppRecording) Icons.Default.Stop else Icons.Default.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (inAppRecording) "Stop" else "Dictate")
                        }
                    }

                    if (inAppLiveText.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1E293B), RoundedCornerShape(10.dp))
                                .padding(12.dp)
                        ) {
                            Text(inAppLiveText, color = Color(0xFFC7D2FE), style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    OutlinedTextField(
                        value = scratchpadText,
                        onValueChange = { scratchpadText = it },
                        placeholder = { Text("Tap Dictate above and speak in English...") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                    )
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
                tint = if (granted) Color(0xFF22C55E) else Color(0xFF64748B),
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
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
