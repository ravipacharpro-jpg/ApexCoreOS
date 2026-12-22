package com.apexcore.os

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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

enum class ProviderFilter(val label: String) {
    NO_KEY_FREE("No-Key Free"),
    FREE_TIER_KEY("Free Tier (Key Needed)"),
    ALL("All (350+)")
}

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

    var themeMode by remember { mutableStateOf(store.themeMode) }
    var activeProviderName by remember { mutableStateOf(store.activeProviderName) }
    var activeModelId by remember { mutableStateOf(store.activeModelId) }
    var enabledAgents by remember { mutableStateOf(store.enabledAgents) }
    var ttsEnabled by remember { mutableStateOf(store.ttsEnabled) }

    var providers by remember { mutableStateOf(ProviderCatalog.builtInProviders) }
    var loadingCatalog by remember { mutableStateOf(false) }

    var currentTab by remember { mutableIntStateOf(0) }
    var feed by remember { mutableStateOf<List<FeedEntry>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var swarmMode by remember { mutableStateOf(SwarmMode.UNIFIED) }
    var runningJob by remember { mutableStateOf<Job?>(null) }

    var pendingRiskPrompt by remember { mutableStateOf<String?>(null) }
    var pendingRiskReason by remember { mutableStateOf("") }
    var hasStorage by remember { mutableStateOf(FileWorkspaceManager.hasStorageAccess(context)) }
    var a11yConnected by remember { mutableStateOf(ApexAccessibilityService.isConnected()) }

    var ghSession by remember { mutableStateOf(authManager.getSession()) }
    var ghRepos by remember { mutableStateOf<List<String>>(emptyList()) }
    var showGitHubDialog by remember { mutableStateOf(false) }
    var selectedProviderDialog by remember { mutableStateOf<CatalogProvider?>(null) }
    var isListening by remember { mutableStateOf(false) }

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
        if (ghSession.connected) {
            ghRepos = authManager.fetchRepos().getOrDefault(emptyList())
        }
        loadingCatalog = true
        ProviderCatalog.fetchAllProviders().onSuccess { list ->
            providers = list
        }
        loadingCatalog = false
    }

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
                                "$activeProviderName · $activeModelId",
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
                        label = { Text("Providers") }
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
                    1 -> ProvidersAndAgentsTab(
                        store = store,
                        providers = providers,
                        loadingCatalog = loadingCatalog,
                        activeProviderId = store.activeProviderId,
                        activeModelId = activeModelId,
                        enabledAgents = enabledAgents,
                        onToggleAgent = { role ->
                            val next = if (role in enabledAgents && enabledAgents.size > 1) {
                                enabledAgents - role
                            } else {
                                enabledAgents + role
                            }
                            enabledAgents = next
                            store.enabledAgents = next
                        },
                        onSelectProvider = { selectedProviderDialog = it },
                        onRefreshCatalog = {
                            scope.launch {
                                loadingCatalog = true
                                ProviderCatalog.fetchAllProviders(forceRefresh = true).onSuccess { providers = it }
                                loadingCatalog = false
                            }
                        }
                    )
                    2 -> SettingsTab(
                        store = store,
                        themeMode = themeMode,
                        onThemeChange = {
                            themeMode = it
                            store.themeMode = it
                        },
                        ttsEnabled = ttsEnabled,
                        onToggleTts = {
                            ttsEnabled = it
                            store.ttsEnabled = it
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

        selectedProviderDialog?.let { provider ->
            ProviderConfigDialog(
                provider = provider,
                initialKey = store.getApiKey(provider.id),
                currentModelId = if (store.activeProviderId == provider.id) activeModelId else provider.models.first().id,
                onDismiss = { selectedProviderDialog = null },
                onOpenDocs = {
                    if (provider.docUrl.isNotBlank()) {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(provider.docUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                onSave = { key, model ->
                    store.setApiKey(provider.id, key)
                    store.selectProvider(provider, model)
                    activeProviderName = store.activeProviderName
                    activeModelId = store.activeModelId
                    selectedProviderDialog = null
                }
            )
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
                            "Built-in Free (No API Key) is active by default. You can also add free keys for Gemini, OpenRouter, or Groq in Providers.",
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
private fun ProvidersAndAgentsTab(
    store: AppSettingsStore,
    providers: List<CatalogProvider>,
    loadingCatalog: Boolean,
    activeProviderId: String,
    activeModelId: String,
    enabledAgents: Set<AgentRole>,
    onToggleAgent: (AgentRole) -> Unit,
    onSelectProvider: (CatalogProvider) -> Unit,
    onRefreshCatalog: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ProviderFilter.NO_KEY_FREE) }

    val filtered = remember(providers, query, filter) {
        providers.filter { p ->
            val matchesFilter = when (filter) {
                ProviderFilter.NO_KEY_FREE -> p.noKeyRequired
                ProviderFilter.FREE_TIER_KEY -> p.hasFreeTier && !p.noKeyRequired
                ProviderFilter.ALL -> true
            }
            val matchesQuery = query.isBlank() ||
                p.name.contains(query, ignoreCase = true) ||
                p.id.contains(query, ignoreCase = true) ||
                p.models.any { it.name.contains(query, ignoreCase = true) }
            matchesFilter && matchesQuery
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("Parallel Agents", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AgentRole.entries) { role ->
                    FilterChip(
                        selected = role in enabledAgents,
                        onClick = { onToggleAgent(role) },
                        label = { Text(role.title) }
                    )
                }
            }
        }

        item {
            HorizontalDivider()
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Providers (${providers.size})", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onRefreshCatalog) {
                    Text(if (loadingCatalog) "Loading..." else "Refresh")
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search 350+ providers or models...") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ProviderFilter.entries) { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = { filter = f },
                        label = { Text(f.label) }
                    )
                }
            }
        }

        items(filtered, key = { it.id }) { provider ->
            val isCurrent = provider.id == activeProviderId
            val hasKey = store.getApiKey(provider.id).isNotBlank()
            val badge = when {
                provider.noKeyRequired -> "NO-KEY FREE"
                provider.hasFreeTier -> "FREE TIER (KEY)"
                else -> "KEY REQUIRED"
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, if (isCurrent) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectProvider(provider) }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(provider.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
                            Text(badge, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                        }
                        Text(
                            if (isCurrent) "Active: $activeModelId"
                            else if (provider.noKeyRequired) "${provider.models.size} ready-to-use models"
                            else "${provider.models.size} models · ${if (hasKey) "Key saved ✓" else "Tap to add API key"}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.Outlined.ChevronRight, contentDescription = null)
                }
            }
        }
    }
}

@Composable
private fun ProviderConfigDialog(
    provider: CatalogProvider,
    initialKey: String,
    currentModelId: String,
    onDismiss: () -> Unit,
    onOpenDocs: () -> Unit,
    onSave: (String, CatalogModel) -> Unit
) {
    val scope = rememberCoroutineScope()
    var apiKey by remember { mutableStateOf(initialKey) }
    var showOptionalKey by remember { mutableStateOf(!provider.noKeyRequired || initialKey.isNotBlank()) }
    var selectedModel by remember {
        mutableStateOf(provider.models.firstOrNull { it.id == currentModelId } ?: provider.models.first())
    }
    var testStatus by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(provider.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (provider.noKeyRequired && !showOptionalKey) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Built-in Free · No API Key Needed", fontWeight = FontWeight.SemiBold)
                            Text("Ready to use right away.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    TextButton(onClick = { showOptionalKey = true }, contentPadding = PaddingValues(0.dp)) {
                        Text("Add Optional Custom Key")
                    }
                } else {
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it; testStatus = "" },
                        label = { Text(if (provider.keyHint.isNotBlank()) "API Key (${provider.keyHint})" else "API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (provider.docUrl.isNotBlank()) {
                            TextButton(onClick = onOpenDocs, contentPadding = PaddingValues(0.dp)) {
                                Text("Get Free Key ↗")
                            }
                        }
                        TextButton(
                            onClick = {
                                testing = true
                                testStatus = "Testing..."
                                scope.launch {
                                    LiveBrainClient.testConnection(provider, apiKey, selectedModel.id).fold(
                                        onSuccess = { testing = false; testStatus = "Connected ✓" },
                                        onFailure = { e -> testing = false; testStatus = e.message ?: "Failed" }
                                    )
                                }
                            },
                            enabled = !testing,
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("Test Key")
                        }
                    }
                }

                if (testStatus.isNotBlank()) {
                    Text(testStatus, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                }

                Text("Select Model:", fontWeight = FontWeight.SemiBold)
                LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                    items(provider.models, key = { it.id }) { m ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedModel = m }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selectedModel.id == m.id, onClick = { selectedModel = m })
                            Column(modifier = Modifier.weight(1f)) {
                                Text(m.name, style = MaterialTheme.typography.bodyMedium)
                                if (m.isFreeTier) {
                                    Text(
                                        if (provider.noKeyRequired) "NO-KEY FREE" else "FREE TIER",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(apiKey, selectedModel) }) { Text("Use Model") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun SettingsTab(
    store: AppSettingsStore,
    themeMode: AppThemeMode,
    onThemeChange: (AppThemeMode) -> Unit,
    ttsEnabled: Boolean,
    onToggleTts: (Boolean) -> Unit,
    hasStorage: Boolean,
    onOpenStorage: () -> Unit,
    a11yConnected: Boolean,
    onOpenAccessibility: () -> Unit,
    ghConnected: Boolean,
    ghLabel: String,
    ghRepos: List<String>,
    onOpenGitHub: () -> Unit
) {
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
            Text("Workspace", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = workspacePath,
                        onValueChange = { workspacePath = it; savedBanner = false },
                        label = { Text("File Workspace Folder") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            store.workspacePath = workspacePath
                            savedBanner = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (savedBanner) "Saved ✓" else "Save Workspace")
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
