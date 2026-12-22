package com.apexcore.os

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.apexcore.os.auth.DeviceCodeState
import com.apexcore.os.auth.GitHubAuthManager
import com.apexcore.os.core.*
import com.apexcore.os.phone.AdbBridge
import com.apexcore.os.phone.ApexAccessibilityService
import com.apexcore.os.phone.FileWorkspaceManager
import com.apexcore.os.ui.theme.ApexCoreTheme
import com.apexcore.os.ui.theme.AppThemeMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

data class FeedEntry(
    val id: Long,
    val prompt: String,
    val mode: SwarmMode,
    val workers: List<WorkerResult>,
    val reply: String? = null,
    val actionLogs: List<String> = emptyList()
)

class MainActivity : ComponentActivity() {
    private lateinit var authManager: GitHubAuthManager
    private lateinit var settingsStore: AppSettingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authManager = GitHubAuthManager(this)
        settingsStore = AppSettingsStore(this)

        setContent {
            ApexCoreApp(authManager = authManager, store = settingsStore)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApexCoreApp(authManager: GitHubAuthManager, store: AppSettingsStore) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val orchestrator = remember { AgentOrchestrator() }

    // Persistent states backed by AppSettingsStore
    var themeMode by remember { mutableStateOf(store.themeMode) }
    var activeProvider by remember { mutableStateOf(store.activeProvider) }
    var enabledAgents by remember { mutableStateOf(store.enabledAgents) }
    var adbEnabled by remember { mutableStateOf(store.adbEnabled) }
    var ttsEnabled by remember { mutableStateOf(store.ttsEnabled) }

    var currentTab by remember { mutableIntStateOf(0) }
    var feed by remember { mutableStateOf<List<FeedEntry>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var swarmMode by remember { mutableStateOf(SwarmMode.UNIFIED) }
    var runningJob by remember { mutableStateOf<Job?>(null) }

    var pendingRiskPrompt by remember { mutableStateOf<String?>(null) }
    var pendingRiskReason by remember { mutableStateOf("") }
    var adbAvailable by remember { mutableStateOf(false) }
    var hasStorage by remember { mutableStateOf(FileWorkspaceManager.hasStorageAccess(context)) }
    var a11yConnected by remember { mutableStateOf(ApexAccessibilityService.isConnected()) }

    var ghSession by remember { mutableStateOf(authManager.getSession()) }
    var ghRepos by remember { mutableStateOf<List<String>>(emptyList()) }
    var showGitHubDialog by remember { mutableStateOf(false) }
    var isListening by remember { mutableStateOf(false) }

    // TextToSpeech engine
    val tts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                engine?.language = Locale.US
            }
        }
        engine
    }
    DisposableEffect(Unit) {
        onDispose { tts?.shutdown() }
    }

    LaunchedEffect(Unit) {
        adbAvailable = AdbBridge.checkAvailability()
        if (ghSession.connected) {
            ghRepos = authManager.fetchRepos().getOrDefault(emptyList())
        }
    }

    // Refresh permission badges whenever user switches to Settings or Home
    LaunchedEffect(currentTab) {
        hasStorage = FileWorkspaceManager.hasStorageAccess(context)
        a11yConnected = ApexAccessibilityService.isConnected()
    }

    fun speakIfEnabled(text: String) {
        if (ttsEnabled && text.isNotBlank()) {
            tts?.speak(text.take(350), TextToSpeech.QUEUE_FLUSH, null, "apex_reply")
        }
    }

    fun executePrompt(prompt: String, bypassRisk: Boolean = false) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return

        val fast = FastCommands.match(clean)
        if (fast != null) {
            val svc = ApexAccessibilityService.instance
            val ok = when (fast) {
                FastCommand.GoHome -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) ?: false
                FastCommand.GoBack -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: false
                FastCommand.OpenRecents -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) ?: false
                FastCommand.OpenNotifications -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) ?: false
                is FastCommand.Scroll -> svc?.scroll(fast.down) ?: false
                is FastCommand.OpenApp -> svc?.launchAppByName(fast.query) ?: false
            }
            val msg = if (ok) "Executed via local fast-path." else "Enable Accessibility Service in Settings to run device actions."
            feed = feed + FeedEntry(
                id = System.nanoTime(),
                prompt = clean,
                mode = SwarmMode.MORPHED,
                workers = emptyList(),
                reply = msg
            )
            speakIfEnabled(msg)
            return
        }

        if (!bypassRisk) {
            val risk = RiskGuard.evaluate(clean)
            if (risk.requiresApproval) {
                pendingRiskPrompt = clean
                pendingRiskReason = risk.reason
                return
            }
        }

        val targetMode = orchestrator.classifyMode(clean, enabledAgents)
        swarmMode = targetMode
        val entryId = System.nanoTime()
        val initialWorkers = enabledAgents.map { WorkerResult(it, "Queued", "Waiting...") }
        val historySnippet = feed.takeLast(3).joinToString("\n") { "User: ${it.prompt}\nAssistant: ${it.reply.orEmpty()}" }
        feed = feed + FeedEntry(entryId, clean, targetMode, initialWorkers)

        runningJob?.cancel()
        runningJob = scope.launch {
            try {
                val outcome = orchestrator.execute(
                    context = context,
                    store = store,
                    prompt = clean,
                    historySnippet = historySnippet,
                    enabledAgents = enabledAgents
                ) { updated ->
                    feed = feed.map { item ->
                        if (item.id == entryId) {
                            item.copy(workers = item.workers.map { if (it.role == updated.role) updated else it })
                        } else item
                    }
                }
                feed = feed.map { item ->
                    if (item.id == entryId) {
                        item.copy(
                            workers = outcome.workers,
                            reply = outcome.reply,
                            actionLogs = outcome.actionLogs
                        )
                    } else item
                }
                speakIfEnabled(outcome.reply)
            } finally {
                swarmMode = SwarmMode.UNIFIED
                runningJob = null
            }
        }
    }

    fun launchSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.ENGLISH.toLanguageTag())
        }
        isListening = true
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { isListening = false }
            override fun onError(error: Int) { isListening = false; recognizer.destroy() }
            override fun onResults(results: Bundle?) {
                isListening = false
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!spoken.isNullOrBlank()) executePrompt(spoken)
                recognizer.destroy()
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        recognizer.startListening(intent)
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchSpeechRecognizer()
    }

    fun onMicClicked() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchSpeechRecognizer()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    ApexCoreTheme(mode = themeMode) {
        val bgColor = MaterialTheme.colorScheme.background
        val isDark = themeMode == AppThemeMode.MATTE_CHARCOAL || themeMode == AppThemeMode.SOFT_SLATE
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            window.statusBarColor = bgColor.toArgb()
            window.navigationBarColor = bgColor.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !isDark
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Apex Core OS", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "${activeProvider.label} · ${store.currentModelName()}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        AssistChip(
                            onClick = { showGitHubDialog = true },
                            label = { Text(if (ghSession.connected) ghSession.username else "GitHub") },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (ghSession.connected) Icons.Outlined.CheckCircle else Icons.Outlined.Link,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentTab == 0,
                        onClick = { currentTab = 0 },
                        icon = { Icon(Icons.Outlined.Home, contentDescription = null) },
                        label = { Text("Home") }
                    )
                    NavigationBarItem(
                        selected = currentTab == 1,
                        onClick = { currentTab = 1 },
                        icon = { Icon(Icons.Outlined.Hub, contentDescription = null) },
                        label = { Text("Agents") }
                    )
                    NavigationBarItem(
                        selected = currentTab == 2,
                        onClick = { currentTab = 2 },
                        icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                        label = { Text("Settings") }
                    )
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                when (currentTab) {
                    0 -> HomeTab(
                        swarmMode = swarmMode,
                        isRunning = runningJob != null,
                        onStop = {
                            runningJob?.cancel()
                            runningJob = null
                            swarmMode = SwarmMode.UNIFIED
                        },
                        enabledAgents = enabledAgents,
                        feed = feed,
                        pendingRiskReason = pendingRiskReason,
                        showRiskCard = pendingRiskPrompt != null,
                        onApproveRisk = {
                            val p = pendingRiskPrompt
                            pendingRiskPrompt = null
                            if (p != null) executePrompt(p, bypassRisk = true)
                        },
                        onDenyRisk = { pendingRiskPrompt = null },
                        onToggleAgent = { role ->
                            val next = if (role in enabledAgents && enabledAgents.size > 1) {
                                enabledAgents - role
                            } else {
                                enabledAgents + role
                            }
                            enabledAgents = next
                            store.enabledAgents = next
                        },
                        inputText = inputText,
                        onInputChange = { inputText = it },
                        isListening = isListening,
                        onSend = {
                            executePrompt(inputText)
                            inputText = ""
                        },
                        onMicClick = { onMicClicked() }
                    )
                    1 -> AgentsTab(
                        enabledAgents = enabledAgents,
                        activeProvider = activeProvider,
                        activeModel = store.currentModelName(),
                        onToggle = { role ->
                            val next = if (role in enabledAgents && enabledAgents.size > 1) {
                                enabledAgents - role
                            } else {
                                enabledAgents + role
                            }
                            enabledAgents = next
                            store.enabledAgents = next
                        }
                    )
                    2 -> SettingsTab(
                        store = store,
                        themeMode = themeMode,
                        onThemeChange = {
                            themeMode = it
                            store.themeMode = it
                        },
                        activeProvider = activeProvider,
                        onProviderChange = {
                            activeProvider = it
                            store.activeProvider = it
                        },
                        ttsEnabled = ttsEnabled,
                        onToggleTts = {
                            ttsEnabled = it
                            store.ttsEnabled = it
                        },
                        adbEnabled = adbEnabled,
                        adbAvailable = adbAvailable,
                        onToggleAdb = {
                            adbEnabled = it
                            store.adbEnabled = it
                        },
                        hasStorage = hasStorage,
                        onOpenStorage = {
                            context.startActivity(FileWorkspaceManager.buildManageStorageIntent(context))
                        },
                        a11yConnected = a11yConnected,
                        onOpenAccessibility = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        ghConnected = ghSession.connected,
                        ghLabel = if (ghSession.connected) "${ghSession.username} (${ghSession.method.name})" else "Not connected",
                        ghRepos = ghRepos,
                        onOpenGitHub = { showGitHubDialog = true }
                    )
                }
            }
        }

        if (showGitHubDialog) {
            GitHubConnectDialog(
                authManager = authManager,
                session = ghSession,
                onDismiss = { showGitHubDialog = false },
                onConnected = { updated ->
                    ghSession = updated
                    scope.launch {
                        ghRepos = authManager.fetchRepos().getOrDefault(emptyList())
                    }
                    showGitHubDialog = false
                },
                onDisconnect = {
                    authManager.disconnect()
                    ghSession = authManager.getSession()
                    ghRepos = emptyList()
                    showGitHubDialog = false
                }
            )
        }
    }
}

@Composable
private fun ColumnScope.HomeTab(
    swarmMode: SwarmMode,
    isRunning: Boolean,
    onStop: () -> Unit,
    enabledAgents: Set<AgentRole>,
    feed: List<FeedEntry>,
    pendingRiskReason: String,
    showRiskCard: Boolean,
    onApproveRisk: () -> Unit,
    onDenyRisk: () -> Unit,
    onToggleAgent: (AgentRole) -> Unit,
    inputText: String,
    onInputChange: (String) -> Unit,
    isListening: Boolean,
    onSend: () -> Unit,
    onMicClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .animateContentSize(spring(dampingRatio = Spring.DampingRatioMediumBouncy)),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AnimatedContent(targetState = swarmMode, label = "swarm_mode") { mode ->
                    val headline = when (mode) {
                        SwarmMode.UNIFIED -> "Unified Agent Ready"
                        SwarmMode.MORPHED -> "Morphed to Specialist"
                        SwarmMode.SPLIT_PARALLEL -> "Split into ${enabledAgents.size} Parallel Agents"
                    }
                    Text(headline, style = MaterialTheme.typography.titleMedium)
                }
                if (isRunning) {
                    TextButton(onClick = onStop) {
                        Text("Stop", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AgentRole.entries) { role ->
                    val active = role in enabledAgents
                    FilterChip(
                        selected = active,
                        onClick = { onToggleAgent(role) },
                        label = { Text(role.title) }
                    )
                }
            }
        }
    }

    if (showRiskCard) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("Risk Guard Confirmation", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(pendingRiskReason, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDenyRisk, modifier = Modifier.weight(1f)) { Text("Cancel") }
                    Button(onClick = onApproveRisk, modifier = Modifier.weight(1f)) { Text("Approve") }
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        if (feed.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Ready when you are", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Add your Gemini, OpenRouter, or OpenCode key in Settings → AI & API Keys, or test fast commands like 'open Chrome' and 'scroll down'.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        items(feed, key = { it.id }) { entry ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(
                        entry.prompt,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (entry.reply != null) {
                            Text(entry.reply, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (entry.actionLogs.isNotEmpty()) {
                            HorizontalDivider()
                            entry.actionLogs.forEach { log ->
                                Text("• $log", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                            }
                        }
                        if (entry.workers.isNotEmpty()) {
                            HorizontalDivider()
                            entry.workers.forEach { w ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("${w.role.title} · ${w.summary}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                                    Spacer(Modifier.width(8.dp))
                                    Text(w.status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = onInputChange,
                placeholder = { Text("Ask Apex Core OS...") },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = if (inputText.isBlank()) onMicClick else onSend,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            ) {
                Icon(
                    imageVector = if (inputText.isBlank()) Icons.Outlined.Mic else Icons.Outlined.Send,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
    }
    if (isListening) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun AgentsTab(
    enabledAgents: Set<AgentRole>,
    activeProvider: AiProvider,
    activeModel: String,
    onToggle: (AgentRole) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("Active Brain: ${activeProvider.label}", fontWeight = FontWeight.SemiBold)
                    Text("Model: $activeModel", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        items(AgentRole.entries) { role ->
            val enabled = role in enabledAgents
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggle(role) }
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(role.title, style = MaterialTheme.typography.titleMedium)
                        Text(role.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = enabled, onCheckedChange = { onToggle(role) })
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    store: AppSettingsStore,
    themeMode: AppThemeMode,
    onThemeChange: (AppThemeMode) -> Unit,
    activeProvider: AiProvider,
    onProviderChange: (AiProvider) -> Unit,
    ttsEnabled: Boolean,
    onToggleTts: (Boolean) -> Unit,
    adbEnabled: Boolean,
    adbAvailable: Boolean,
    onToggleAdb: (Boolean) -> Unit,
    hasStorage: Boolean,
    onOpenStorage: () -> Unit,
    a11yConnected: Boolean,
    onOpenAccessibility: () -> Unit,
    ghConnected: Boolean,
    ghLabel: String,
    ghRepos: List<String>,
    onOpenGitHub: () -> Unit
) {
    var geminiKey by remember { mutableStateOf(store.geminiApiKey) }
    var geminiModel by remember { mutableStateOf(store.geminiModel) }
    var openRouterKey by remember { mutableStateOf(store.openRouterApiKey) }
    var openRouterModel by remember { mutableStateOf(store.openRouterModel) }
    var openCodeKey by remember { mutableStateOf(store.openCodeApiKey) }
    var openCodeEndpoint by remember { mutableStateOf(store.openCodeEndpoint) }
    var openCodeModel by remember { mutableStateOf(store.openCodeModel) }
    var openClawUrl by remember { mutableStateOf(store.openClawUrl) }
    var workspacePath by remember { mutableStateOf(store.workspacePath) }
    var savedBanner by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Themes", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AppThemeMode.entries) { mode ->
                    FilterChip(
                        selected = themeMode == mode,
                        onClick = { onThemeChange(mode) },
                        label = { Text(mode.label) }
                    )
                }
            }
        }

        item {
            Text("AI & API Keys", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AiProvider.entries) { p ->
                    FilterChip(
                        selected = activeProvider == p,
                        onClick = { onProviderChange(p) },
                        label = { Text(p.label) }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (activeProvider) {
                        AiProvider.GEMINI -> {
                            OutlinedTextField(
                                value = geminiKey,
                                onValueChange = { geminiKey = it; savedBanner = false },
                                label = { Text("Gemini API Key") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = geminiModel,
                                onValueChange = { geminiModel = it; savedBanner = false },
                                label = { Text("Gemini Model") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        AiProvider.OPENROUTER -> {
                            OutlinedTextField(
                                value = openRouterKey,
                                onValueChange = { openRouterKey = it; savedBanner = false },
                                label = { Text("OpenRouter API Key") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = openRouterModel,
                                onValueChange = { openRouterModel = it; savedBanner = false },
                                label = { Text("OpenRouter Model") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        AiProvider.OPENCODE -> {
                            OutlinedTextField(
                                value = openCodeKey,
                                onValueChange = { openCodeKey = it; savedBanner = false },
                                label = { Text("OpenCode / Custom API Key") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = openCodeEndpoint,
                                onValueChange = { openCodeEndpoint = it; savedBanner = false },
                                label = { Text("Endpoint URL") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = openCodeModel,
                                onValueChange = { openCodeModel = it; savedBanner = false },
                                label = { Text("Model ID") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        AiProvider.OPENCLAW -> {
                            OutlinedTextField(
                                value = openClawUrl,
                                onValueChange = { openClawUrl = it; savedBanner = false },
                                label = { Text("OpenClaw Gateway URL") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    OutlinedTextField(
                        value = workspacePath,
                        onValueChange = { workspacePath = it; savedBanner = false },
                        label = { Text("File Workspace Folder") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            store.geminiApiKey = geminiKey
                            store.geminiModel = geminiModel
                            store.openRouterApiKey = openRouterKey
                            store.openRouterModel = openRouterModel
                            store.openCodeApiKey = openCodeKey
                            store.openCodeEndpoint = openCodeEndpoint
                            store.openCodeModel = openCodeModel
                            store.openClawUrl = openClawUrl
                            store.workspacePath = workspacePath
                            savedBanner = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (savedBanner) "Saved ✓" else "Save API Settings")
                    }
                }
            }
        }

        item {
            Text("Permissions & Connections", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenGitHub() },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("GitHub Account", fontWeight = FontWeight.SemiBold)
                            Text(ghLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(if (ghConnected) "Manage" else "Connect", color = MaterialTheme.colorScheme.secondary)
                    }
                    if (ghRepos.isNotEmpty()) {
                        Text(
                            "Recent repos: ${ghRepos.take(4).joinToString(", ")}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenStorage() },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("All Files Access (Read/Edit Files)", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (hasStorage) "Granted ✓" else "Tap to allow file read/write",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(Icons.Outlined.ChevronRight, contentDescription = null)
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenAccessibility() },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Accessibility Service", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (a11yConnected) "Active ✓" else "Tap to enable screen control",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(Icons.Outlined.ChevronRight, contentDescription = null)
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Voice Replies (TTS)", fontWeight = FontWeight.SemiBold)
                            Text("Speak answers aloud", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = ttsEnabled, onCheckedChange = onToggleTts)
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("ADB Bridge", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (adbAvailable) "ADB detected" else "Optional wireless/USB debug",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = adbEnabled, onCheckedChange = onToggleAdb)
                    }
                }
            }
        }
    }
}

@Composable
private fun GitHubConnectDialog(
    authManager: GitHubAuthManager,
    session: com.apexcore.os.auth.GitHubSession,
    onDismiss: () -> Unit,
    onConnected: (com.apexcore.os.auth.GitHubSession) -> Unit,
    onDisconnect: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var pat by remember { mutableStateOf("") }
    var deviceState by remember { mutableStateOf<DeviceCodeState?>(null) }
    var statusText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect GitHub") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (session.connected) {
                    Text("Signed in as ${session.username} (${session.method.name})")
                }
                if (deviceState != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Code copied: ${deviceState!!.userCode}", fontWeight = FontWeight.Bold)
                            Text("Paste it in the browser and tap Authorize.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Button(
                    onClick = {
                        busy = true
                        statusText = "Requesting GitHub code..."
                        scope.launch {
                            authManager.startDeviceFlow().fold(
                                onSuccess = { state ->
                                    deviceState = state
                                    authManager.copyAndOpenBrowser(state)
                                    statusText = "Waiting for browser authorization..."
                                    authManager.pollDeviceToken(state).fold(
                                        onSuccess = { s -> busy = false; onConnected(s) },
                                        onFailure = { e -> busy = false; statusText = e.message ?: "Failed" }
                                    )
                                },
                                onFailure = { e ->
                                    busy = false
                                    statusText = e.message ?: "Device flow failed"
                                }
                            )
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("1-Tap Authorize in Browser")
                }
                HorizontalDivider()
                OutlinedTextField(
                    value = pat,
                    onValueChange = { pat = it },
                    label = { Text("Or Personal Access Token (PAT)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        busy = true
                        statusText = "Verifying token..."
                        scope.launch {
                            authManager.verifyAndSavePersonalToken(pat).fold(
                                onSuccess = { s -> busy = false; onConnected(s) },
                                onFailure = { e -> busy = false; statusText = e.message ?: "Invalid token" }
                            )
                        }
                    },
                    enabled = pat.isNotBlank() && !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Verify & Save Token")
                }
                if (statusText.isNotBlank()) {
                    Text(statusText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                }
            }
        },
        confirmButton = {
            if (session.connected) {
                TextButton(onClick = onDisconnect) { Text("Disconnect") }
            }
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
