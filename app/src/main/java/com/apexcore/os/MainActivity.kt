package com.apexcore.os

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.apexcore.os.auth.GitHubAuthManager
import com.apexcore.os.core.*
import com.apexcore.os.phone.AdbBridge
import com.apexcore.os.phone.ApexAccessibilityService
import com.apexcore.os.ui.theme.ApexCoreTheme
import com.apexcore.os.ui.theme.AppThemeMode
import kotlinx.coroutines.launch
import java.util.Locale

data class FeedEntry(
    val id: Long,
    val prompt: String,
    val mode: SwarmMode,
    val workers: List<WorkerResult>,
    val note: String? = null
)

class MainActivity : ComponentActivity() {
    private lateinit var authManager: GitHubAuthManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authManager = GitHubAuthManager(this)
        intent?.data?.let { authManager.handleOAuthCallback(it) }

        setContent {
            ApexCoreApp(authManager = authManager)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { authManager.handleOAuthCallback(it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApexCoreApp(authManager: GitHubAuthManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val orchestrator = remember { AgentOrchestrator() }

    var themeMode by remember { mutableStateOf(AppThemeMode.MINIMAL_LIGHT) }
    var currentTab by remember { mutableIntStateOf(0) }
    var enabledAgents by remember { mutableStateOf(AgentRole.entries.toSet()) }
    var feed by remember { mutableStateOf<List<FeedEntry>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var swarmMode by remember { mutableStateOf(SwarmMode.UNIFIED) }
    var pendingRiskPrompt by remember { mutableStateOf<String?>(null) }
    var pendingRiskReason by remember { mutableStateOf("") }
    var adbEnabled by remember { mutableStateOf(false) }
    var adbAvailable by remember { mutableStateOf(false) }
    var ghSession by remember { mutableStateOf(authManager.getSession()) }
    var showGitHubDialog by remember { mutableStateOf(false) }
    var isListening by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        adbAvailable = AdbBridge.checkAvailability()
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
            feed = feed + FeedEntry(
                id = System.nanoTime(),
                prompt = clean,
                mode = SwarmMode.MORPHED,
                workers = emptyList(),
                note = if (ok) "Executed via local fast-path." else "Enable Accessibility Service in Settings to run device actions."
            )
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
        feed = feed + FeedEntry(entryId, clean, targetMode, initialWorkers)

        scope.launch {
            val results = orchestrator.runParallel(clean, enabledAgents) { updated ->
                feed = feed.map { item ->
                    if (item.id == entryId) {
                        item.copy(workers = item.workers.map { if (it.role == updated.role) updated else it })
                    } else item
                }
            }
            feed = feed.map { item ->
                if (item.id == entryId) item.copy(workers = results) else item
            }
            swarmMode = SwarmMode.UNIFIED
        }
    }

    fun startVoiceInput() {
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

    ApexCoreTheme(mode = themeMode) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Apex Core OS", style = MaterialTheme.typography.titleLarge) },
                    actions = {
                        AssistChip(
                            onClick = { showGitHubDialog = true },
                            label = { Text(if (ghSession.connected) "GitHub" else "Connect GitHub") },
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
                            enabledAgents = if (role in enabledAgents) enabledAgents - role else enabledAgents + role
                        },
                        inputText = inputText,
                        onInputChange = { inputText = it },
                        isListening = isListening,
                        onSend = {
                            executePrompt(inputText)
                            inputText = ""
                        },
                        onMicClick = { startVoiceInput() }
                    )
                    1 -> AgentsTab(enabledAgents = enabledAgents, onToggle = { role ->
                        enabledAgents = if (role in enabledAgents) enabledAgents - role else enabledAgents + role
                    })
                    2 -> SettingsTab(
                        themeMode = themeMode,
                        onThemeChange = { themeMode = it },
                        adbEnabled = adbEnabled,
                        adbAvailable = adbAvailable,
                        onToggleAdb = { adbEnabled = it },
                        a11yConnected = ApexAccessibilityService.isConnected(),
                        onOpenAccessibility = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        ghConnected = ghSession.connected,
                        ghLabel = if (ghSession.connected) "${ghSession.username} (${ghSession.method.name})" else "Not connected",
                        onOpenGitHub = { showGitHubDialog = true }
                    )
                }
            }
        }

        if (showGitHubDialog) {
            GitHubConnectDialog(
                session = ghSession,
                onDismiss = { showGitHubDialog = false },
                onWebAuthorize = { clientId ->
                    context.startActivity(authManager.buildWebAuthorizeIntent(clientId))
                    showGitHubDialog = false
                },
                onSaveToken = { token ->
                    if (authManager.savePersonalToken(token)) {
                        ghSession = authManager.getSession()
                        showGitHubDialog = false
                    }
                },
                onDisconnect = {
                    authManager.disconnect()
                    ghSession = authManager.getSession()
                    showGitHubDialog = false
                }
            )
        }
    }
}

@Composable
private fun ColumnScope.HomeTab(
    swarmMode: SwarmMode,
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
    // Jellico-inspired Morph & Split status card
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
            AnimatedContent(targetState = swarmMode, label = "swarm_mode") { mode ->
                val headline = when (mode) {
                    SwarmMode.UNIFIED -> "Unified Agent Ready"
                    SwarmMode.MORPHED -> "Morphed to Specialist"
                    SwarmMode.SPLIT_PARALLEL -> "Split into ${enabledAgents.size} Parallel Agents"
                }
                Text(headline, style = MaterialTheme.typography.titleMedium)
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
                            "Type or speak a command. Simple actions run locally; complex tasks split across OpenClaw, OpenCode, Antigravity, and SkySurf.",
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
                        if (entry.note != null) {
                            Text(entry.note, style = MaterialTheme.typography.bodyMedium)
                        }
                        entry.workers.forEach { w ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${w.role.title} · ${w.summary}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Spacer(Modifier.width(8.dp))
                                Text(w.status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                            }
                        }
                    }
                }
            }
        }
    }

    // Bottom Command Dock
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
private fun AgentsTab(enabledAgents: Set<AgentRole>, onToggle: (AgentRole) -> Unit) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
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
    themeMode: AppThemeMode,
    onThemeChange: (AppThemeMode) -> Unit,
    adbEnabled: Boolean,
    adbAvailable: Boolean,
    onToggleAdb: (Boolean) -> Unit,
    a11yConnected: Boolean,
    onOpenAccessibility: () -> Unit,
    ghConnected: Boolean,
    ghLabel: String,
    onOpenGitHub: () -> Unit
) {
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
                        Column {
                            Text("GitHub Account", fontWeight = FontWeight.SemiBold)
                            Text(ghLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(if (ghConnected) "Manage" else "Connect", color = MaterialTheme.colorScheme.secondary)
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenAccessibility() },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Accessibility Service", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (a11yConnected) "Active" else "Tap to enable screen control",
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
                            Text("ADB Bridge", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (adbAvailable) "ADB binary detected" else "Enable USB/Wireless debugging",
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
    session: com.apexcore.os.auth.GitHubSession,
    onDismiss: () -> Unit,
    onWebAuthorize: (String) -> Unit,
    onSaveToken: (String) -> Unit,
    onDisconnect: () -> Unit
) {
    var clientId by remember { mutableStateOf("") }
    var pat by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect GitHub") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (session.connected) {
                    Text("Signed in via ${session.method.name}: ${session.username}")
                }
                OutlinedTextField(
                    value = clientId,
                    onValueChange = { clientId = it },
                    label = { Text("OAuth App Client ID (Web Flow)") },
                    singleLine = true
                )
                Button(
                    onClick = { if (clientId.isNotBlank()) onWebAuthorize(clientId.trim()) },
                    enabled = clientId.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Authorize App via Browser")
                }
                HorizontalDivider()
                OutlinedTextField(
                    value = pat,
                    onValueChange = { pat = it },
                    label = { Text("Or Personal Access Token (PAT)") },
                    singleLine = true
                )
                OutlinedButton(
                    onClick = { onSaveToken(pat) },
                    enabled = pat.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Token")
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
