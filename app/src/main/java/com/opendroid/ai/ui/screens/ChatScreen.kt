package com.opendroid.ai.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.agent.AutoApprovalPolicy
import com.opendroid.ai.core.agent.ChatErrorPrimaryAction
import com.opendroid.ai.core.agent.ChatErrorUiState
import com.opendroid.ai.core.agent.PlanApprovalSummary
import com.opendroid.ai.core.agent.guidance
import com.opendroid.ai.core.agent.primaryAction
import com.opendroid.ai.core.agent.title
import com.opendroid.ai.core.voice.PreferredRecognizer
import com.opendroid.ai.core.voice.SpeechRecognitionEngine
import com.opendroid.ai.data.models.AutoMode
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.effectiveGrantedActions
import com.opendroid.ai.data.models.resolvedAutoMode
import com.opendroid.ai.data.repository.ChatSession
import com.opendroid.ai.ui.components.ContactPickerCard
import com.opendroid.ai.ui.theme.*
import androidx.hilt.navigation.compose.hiltViewModel
import com.opendroid.ai.ui.viewmodel.ChatViewModel
import com.opendroid.ai.ui.viewmodel.PersonaPresenceViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier,
    onOpenSettings: () -> Unit = {},
    presence: PersonaPresenceViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history by viewModel.conversationHistory.collectAsState()
    // Scoped to whichever chat is on screen right now - a task that's actually running
    // in a DIFFERENT chat (safe since the pinned-session fix: it keeps writing there,
    // not wherever the user has navigated to) must never be displayed as if it were
    // happening here. See ChatViewModel.visibleAgentState.
    val visibleAgentState by viewModel.visibleAgentState.collectAsState()
    val chatError by viewModel.chatError.collectAsState()
    val waitingForAnswer by viewModel.waitingForAnswer.collectAsState()
    // Id of whichever chat (if any) has a task actively running, regardless of which
    // chat is currently displayed - drives the chat-picker's "still running" indicator.
    val runningSessionId by viewModel.runningSessionId.collectAsState()
    val sessions by viewModel.sessions.collectAsState()
    val llmConfig by viewModel.llmConfig.collectAsState()
    // Whether she is the one who talks (the switch is on and a card exists), not the
    // switch alone: a build without a card reads like the stock app. Null until known.
    val personaActive by presence.active.collectAsState()
    val currentSessionId = sessions.firstOrNull { it.isCurrent }?.id
    val runningElsewhere = runningSessionId != null && runningSessionId != currentSessionId

    val listState = rememberLazyListState()
    var inputQuery by remember { mutableStateOf("") }
    var isListening by remember { mutableStateOf(false) }
    var transcriptionText by remember { mutableStateOf("") }
    var voiceError by remember { mutableStateOf<String?>(null) }
    var showChatMenu by remember { mutableStateOf(false) }
    var sessionPendingDelete by remember { mutableStateOf<ChatSession?>(null) }
    var sessionPendingRename by remember { mutableStateOf<ChatSession?>(null) }
    var renameText by remember { mutableStateOf("") }
    var editingMessageId by remember { mutableStateOf<String?>(null) }
    var textBeforeEdit by remember { mutableStateOf("") }

    // Merges a piece of dictated text into whatever the user already typed, so review/edit
    // never clobbers text entered before dictation started.
    fun mergeDictatedText(newText: String) {
        if (newText.isBlank()) return
        inputQuery = if (inputQuery.isBlank()) {
            newText
        } else {
            inputQuery.trimEnd() + " " + newText.trimStart()
        }
    }

    // Loads a previously sent user message into the input field for editing, remembering
    // whatever was already typed so cancelling the edit can restore it untouched.
    fun startEditingMessage(message: ChatMessage) {
        if (editingMessageId == null) {
            textBeforeEdit = inputQuery
        }
        editingMessageId = message.id
        inputQuery = message.text
    }

    // Restores the input to whatever it held before the edit started; the conversation
    // itself is never touched until a resend is actually submitted.
    fun cancelEditingMessage() {
        editingMessageId = null
        inputQuery = textBeforeEdit
        textBeforeEdit = ""
    }

    // A picture he picks for her goes with what he has typed, and the input empties.
    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            val text = inputQuery
            inputQuery = ""
            viewModel.sendPicture(text, uri, context) { problem -> voiceError = problem }
        }
    }

    // Single submit path for both a normal send and an edit-resend, wired to both the
    // keyboard "Send" action and the send button below.
    fun submitInput() {
        val text = inputQuery
        if (text.isBlank()) return
        val editing = editingMessageId
        if (editing != null) {
            viewModel.editAndResend(editing, text, context)
            editingMessageId = null
            textBeforeEdit = ""
        } else {
            viewModel.sendMessage(text, context)
        }
        inputQuery = ""
    }

    // Scroll to bottom on history change. Keyed on currentSessionId too: keying on
    // history.size alone left the scroll position from the PREVIOUS chat in place
    // whenever the newly switched-to chat happened to have the same message count -
    // including currentSessionId forces a re-anchor to the bottom on every chat switch.
    LaunchedEffect(currentSessionId, history.size, visibleAgentState, chatError) {
        val totalItems = history.size +
            (if (workShownInChat(visibleAgentState, personaActive)) 1 else 0) +
            (if (chatError != null) 1 else 0)
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    // The engine outlives a change of the privacy setting, so it asks for the setting as
    // it is each time: speech goes on to the online recogniser only where plain hosted
    // models are allowed, and otherwise the error under the input says why not.
    val configNow by rememberUpdatedState(llmConfig)
    val speechRecognizer = remember {
        SpeechRecognitionEngine(context, cloudAllowed = { PreferredRecognizer.cloudAllowed(configNow) })
    }
    
    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            isListening = true
            voiceError = null
            transcriptionText = ""
            speechRecognizer.startListening(
                onResult = { text ->
                    isListening = false
                    mergeDictatedText(text)
                    transcriptionText = ""
                },
                onPartialResult = { partial ->
                    transcriptionText = partial
                },
                onError = { err ->
                    isListening = false
                    mergeDictatedText(transcriptionText)
                    transcriptionText = ""
                    voiceError = err
                }
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            speechRecognizer.destroy()
        }
    }

    // Her ears take what is said while her chat is in front as said to her (EarsRouting).
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> com.opendroid.ai.core.life.ears.ChatInFront.shown(true)
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> com.opendroid.ai.core.life.ears.ChatInFront.shown(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            com.opendroid.ai.core.life.ears.ChatInFront.shown(false)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = chatTitle(personaActive),
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                            fontSize = 20.sp,
                            letterSpacing = 2.sp
                        )
                        AgentStatusSubtitle(visibleAgentState, runningElsewhere, personaActive)
                    }
                },
                actions = {
                    val autoMode = llmConfig.resolvedAutoMode()
                    val chipColor = when (autoMode) {
                        AutoMode.OFF -> TextSecondary
                        AutoMode.AUTO -> TextPrimary
                        AutoMode.YOLO -> AccentRed
                    }
                    OutlinedButton(
                        onClick = { viewModel.cycleAutoMode() },
                        border = BorderStroke(1.dp, chipColor.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = chipColor),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(
                            text = when (autoMode) {
                                AutoMode.OFF -> "MANUAL"
                                AutoMode.AUTO -> "AUTO"
                                AutoMode.YOLO -> "YOLO"
                            },
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(onClick = { viewModel.newChat() }) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "New chat",
                            tint = TextSecondary
                        )
                    }
                    Box {
                        IconButton(onClick = { showChatMenu = true }) {
                            Icon(
                                imageVector = Icons.Default.Forum,
                                contentDescription = "Chats",
                                tint = TextSecondary
                            )
                        }
                        DropdownMenu(
                            expanded = showChatMenu,
                            onDismissRequest = { showChatMenu = false },
                            modifier = Modifier.background(DarkSurface)
                        ) {
                            if (sessions.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("No chats yet", color = TextSecondary, fontSize = 13.sp) },
                                    onClick = {},
                                    enabled = false
                                )
                            }
                            sessions.forEach { session ->
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = session.title,
                                                color = if (session.isCurrent) TextPrimary else TextSecondary,
                                                fontWeight = if (session.isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                fontSize = 13.sp,
                                                maxLines = 1
                                            )
                                            // Small "still running" dot: a task can now keep
                                            // executing in a chat the user has switched away
                                            // from, so this is the only place that fact is
                                            // visible once its row scrolls out of the top bar.
                                            if (runningSessionId == session.id) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Box(
                                                    modifier = Modifier
                                                        .size(6.dp)
                                                        .clip(CircleShape)
                                                        .background(AccentCyan)
                                                )
                                            }
                                        }
                                    },
                                    leadingIcon = if (session.isCurrent) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = TextPrimary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else null,
                                    trailingIcon = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(
                                                onClick = {
                                                    renameText = session.title
                                                    sessionPendingRename = session
                                                    showChatMenu = false
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Edit,
                                                    contentDescription = "Rename chat",
                                                    tint = TextSecondary,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    sessionPendingDelete = session
                                                    showChatMenu = false
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Delete,
                                                    contentDescription = "Delete chat",
                                                    tint = AccentRed,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    },
                                    onClick = {
                                        showChatMenu = false
                                        viewModel.switchToSession(session.id)
                                    }
                                )
                            }
                        }
                    }
                    TextButton(onClick = {
                        viewModel.clearChat()
                        clearedChatNotice(personaActive)?.let {
                            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show()
                        }
                    }) {
                        Text("Clear", color = TextSecondary, fontSize = 12.sp)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground,
        modifier = modifier
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 80.dp)
            ) {
                // Messages List
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(top = 16.dp, bottom = 16.dp)
                ) {
                    items(history) { msg ->
                        ChatBubble(
                            message = msg,
                            personaActive = personaActive,
                            viewModel = viewModel,
                            context = context,
                            onEditRequested = { startEditingMessage(it) },
                            pictureThumbnail = presence::pictureThumbnail
                        )
                    }
                    
                    // Without her, a typing/thinking bubble while the app thinks - scoped to this chat, see
                    // visibleAgentState. With her on never: no bubble, dots or sign for her, ever; the phone at
                    // work on something shows its own plain line, and a reply of hers the old way shows nothing.
                    val thinking = visibleAgentState as? AgentState.Thinking
                    if (thinking != null && workShownInChat(thinking, personaActive)) {
                        item {
                            if (personaActive == true) PhoneWorkLine(thinking.work.shown.orEmpty()) else ThinkingBubble()
                        }
                    }

                    chatError?.let { error ->
                        item(key = "chat-error-${error.requestId}-${error.runId}") {
                            ChatErrorRecoveryCard(
                                error = error,
                                onPrimary = {
                                    when (error.primaryAction()) {
                                        ChatErrorPrimaryAction.RETRY ->
                                            viewModel.retryAfterChatError(context)
                                        ChatErrorPrimaryAction.EDIT_MESSAGE -> {
                                            // Edit the exact message the error is about;
                                            // fall back to the last user message only if
                                            // the requestId no longer resolves to one.
                                            val target = history.firstOrNull {
                                                it.id == error.requestId &&
                                                    it.sender == ChatMessage.Sender.USER
                                            } ?: history.lastOrNull {
                                                it.sender == ChatMessage.Sender.USER
                                            }
                                            target?.let { startEditingMessage(it) }
                                            viewModel.dismissChatError()
                                        }
                                        ChatErrorPrimaryAction.OPEN_SETTINGS -> {
                                            viewModel.dismissChatError()
                                            onOpenSettings()
                                        }
                                        else -> viewModel.dismissChatError()
                                    }
                                },
                                onDismiss = { viewModel.dismissChatError() }
                            )
                        }
                    }
                }

                // If agent proposed a plan for THIS chat, show a modal prompt to approve or
                // reject. A plan proposed for a different chat must never surface here - the
                // user could approve/reject the wrong chat's plan without realizing it.
                if (visibleAgentState is AgentState.PlanProposed) {
                    val proposed = visibleAgentState as AgentState.PlanProposed
                    val proposedPlan = proposed.plan
                    val blocked = if (llmConfig.resolvedAutoMode() == AutoMode.AUTO) {
                        AutoApprovalPolicy.blockedActions(
                            llmConfig.effectiveGrantedActions().keys, proposedPlan.steps
                        )
                    } else emptyList()
                    ProposedPlanPrompt(
                        planId = proposedPlan.planId,
                        goal = proposedPlan.goal,
                        stepCount = PlanApprovalSummary.stepCount(proposedPlan),
                        stepLines = PlanApprovalSummary.stepLines(proposedPlan),
                        // Worked out by the loop, which reads the words a macro of his stores.
                        outgoingTexts = proposed.outgoing ?: PlanApprovalSummary.outgoingTexts(proposedPlan),
                        herCommand = proposed.herCommand,
                        herWordsMayBeSomeoneElses = proposed.herWordsMayBeSomeoneElses,
                        blockedActions = blocked,
                        grantableActions = blocked.filter { AutoApprovalPolicy.isGrantable(it) }.toSet(),
                        onApprove = { grants -> viewModel.approvePlan(context, proposedPlan.planId, grants) },
                        onReject = { viewModel.rejectPlan() }
                    )
                }
            }

            // Bottom Input Section with Orb overlay
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, DarkBackground),
                            startY = 0f,
                            endY = 50f
                        )
                    )
                    .padding(16.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (editingMessageId != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                tint = AccentCyan,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Editing message",
                                fontSize = 11.sp,
                                color = AccentCyan,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Cancel edit",
                                tint = TextSecondary,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable { cancelEditingMessage() }
                            )
                        }
                    }
                    if (voiceError != null) {
                        Text(
                            text = voiceError.orEmpty(),
                            fontSize = 11.sp,
                            color = AccentRed,
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
                        )
                    }
                    if (waitingForAnswer) {
                        // The next message is taken as the answer to the question above.
                        Text(
                            text = "waiting for your answer",
                            fontSize = 11.sp,
                            color = AccentCyan,
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Floating Orb for Speech
                        FloatingOrb(
                            isListening = isListening,
                            agentState = visibleAgentState,
                            personaActive = personaActive == true,
                            onClick = {
                                if (isListening) {
                                    // True cancel: no final result will be delivered for this
                                    // session, so whatever partial transcript we already have is
                                    // handed back to the input field instead of being lost.
                                    speechRecognizer.cancel()
                                    isListening = false
                                    mergeDictatedText(transcriptionText)
                                    transcriptionText = ""
                                } else {
                                    val audioPerm = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    )
                                    if (audioPerm == PackageManager.PERMISSION_GRANTED) {
                                        isListening = true
                                        voiceError = null
                                        transcriptionText = ""
                                        speechRecognizer.startListening(
                                            onResult = { text ->
                                                isListening = false
                                                mergeDictatedText(text)
                                                transcriptionText = ""
                                            },
                                            onPartialResult = { partial ->
                                                transcriptionText = partial
                                            },
                                            onError = { err ->
                                                isListening = false
                                                mergeDictatedText(transcriptionText)
                                                transcriptionText = ""
                                                voiceError = err
                                            }
                                        )
                                    } else {
                                        recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                            }
                        )

                        // A picture for her: picked from the phone's photos, sent with what is typed.
                        if (personaActive == true && !isListening) {
                            Spacer(modifier = Modifier.width(4.dp))
                            IconButton(
                                onClick = {
                                    pickPicture.launch(
                                        androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AddPhotoAlternate,
                                    contentDescription = "Send her a picture",
                                    tint = TextSecondary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        // Text Input Field / Voice Waveform Area
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp, max = 120.dp)
                                .clip(RoundedCornerShape(28.dp))
                                .background(CardBackground)
                                .border(1.dp, BorderColor, RoundedCornerShape(28.dp))
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (isListening) {
                                VoiceWaveform(
                                    text = transcriptionText,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 12.dp)
                                )
                            } else {
                                TextField(
                                    value = inputQuery,
                                    onValueChange = { inputQuery = it; voiceError = null },
                                    placeholder = { Text(chatInputHint(personaActive), color = TextSecondary, fontSize = 14.sp) },
                                    colors = TextFieldDefaults.colors(
                                        focusedContainerColor = Color.Transparent,
                                        unfocusedContainerColor = Color.Transparent,
                                        disabledContainerColor = Color.Transparent,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                        focusedTextColor = TextPrimary,
                                        unfocusedTextColor = TextPrimary
                                    ),
                                    singleLine = false,
                                    maxLines = 4,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                    keyboardActions = KeyboardActions(onSend = { submitInput() }),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = !isListening && inputQuery.isNotBlank(),
                            enter = fadeIn(animationSpec = tween(150)) + scaleIn(initialScale = 0.8f),
                            exit = fadeOut(animationSpec = tween(150)) + scaleOut(targetScale = 0.8f)
                        ) {
                            Row {
                                Spacer(modifier = Modifier.width(8.dp))
                                IconButton(
                                    onClick = { submitInput() },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(TextPrimary)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Send,
                                        contentDescription = "Send",
                                        tint = DarkBackground
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    sessionPendingDelete?.let { session ->
        AlertDialog(
            onDismissRequest = { sessionPendingDelete = null },
            containerColor = DarkSurface,
            title = { Text("Delete chat?", color = TextPrimary) },
            text = {
                Text(deleteChatWarning(session.title, personaActive), color = TextSecondary)
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteChat(session.id)
                    sessionPendingDelete = null
                }) {
                    Text("Delete", color = AccentRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionPendingDelete = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    sessionPendingRename?.let { session ->
        AlertDialog(
            onDismissRequest = { sessionPendingRename = null },
            containerColor = DarkSurface,
            title = { Text("Rename chat", color = TextPrimary) },
            text = {
                TextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = AccentCyan,
                        unfocusedIndicatorColor = BorderColor,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.renameSession(session.id, renameText)
                    sessionPendingRename = null
                }) {
                    Text("Save", color = TextPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionPendingRename = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

/** The name over the chat: hers when she is the one who talks, the stock one otherwise, none until that is known. */
/**
 * What the question before a chat is deleted says. With her on, the part of the chat
 * her notebook has not read yet is kept for her notebook and let go of once a pass has
 * read it, so "permanently deleted" alone would not be the whole of it.
 */
internal fun deleteChatWarning(title: String, personaActive: Boolean?): String =
    "\"$title\" and its messages will be permanently deleted." +
        if (personaActive == true) " $NOTEBOOK_KEEPS_UNREAD" else ""

/**
 * What becomes of the talk in a chat whose rows go (PersonaEngine.keepUnread): what her
 * notebook has not read of it is kept for the next notebook pass. He is told wherever
 * rows go: deleting a chat, clearing it, wiping the chat history.
 */
internal const val NOTEBOOK_KEEPS_UNREAD =
    "What the two of you said in it that her notebook has not read yet is kept on this phone until a notebook pass of hers has read it."

/** Shown once the chat in front was cleared, or null when she is not the one who talks. */
internal fun clearedChatNotice(personaActive: Boolean?): String? =
    if (personaActive == true) "Chat cleared. $NOTEBOOK_KEEPS_UNREAD" else null

internal fun chatTitle(personaActive: Boolean?): String = when (personaActive) {
    true -> "YUME"
    false -> "OPENDROID"
    null -> ""
}

/**
 * The line under the chat title. The stock wording is an assistant reporting for duty
 * ("Online & Ready"). Under her name that would be put into her mouth, so with [plain]
 * the line only names the state the app is in.
 */
internal fun agentStatusText(state: AgentState, runningElsewhere: Boolean, plain: Boolean): String {
    // runningElsewhere means [state] has already been forced to Idle because the real
    // activity belongs to a different chat (see ChatViewModel.visibleAgentState) - say
    // so explicitly instead of showing a plain "Online & Ready" that would hide the
    // fact that a task is still going in the background.
    // With her on, only what the phone itself is doing, in its own words; nothing for her voice, her silence or her
    // reply the old way, and no presence mark of hers (HER_PRINCIPLES, "Nothing obliges her").
    if (plain) return com.opendroid.ai.core.agent.PhoneSignals.statusLine(state, runningElsewhere)
    if (runningElsewhere) return "Online & Ready · Task running in another chat"
    return when (state) {
        is AgentState.Idle -> "Online & Ready"
        is AgentState.Listening -> "Listening to voice input..."
        is AgentState.Thinking -> "Analyzing intent & planning..."
        is AgentState.PlanProposed -> "Requires Plan Approval"
        is AgentState.ExecutingPlan -> "Executing: ${state.currentStepDesc}"
        is AgentState.Speaking -> "Speaking: ${state.text.take(30)}..."
        is AgentState.Error -> "Execution Error"
    }
}

/**
 * The status line for what is known about who talks. Until that is known it says
 * nothing, like the title: her plain states over a build that turns out to run as stock
 * would be as wrong as "Online & Ready" under her name.
 */
internal fun chatStatusText(state: AgentState, runningElsewhere: Boolean, personaActive: Boolean?): String =
    if (personaActive == null) "" else agentStatusText(state, runningElsewhere, plain = personaActive)

/** The hint in the empty input field: hers, the stock one, or none until it is known which. */
internal fun chatInputHint(personaActive: Boolean?): String = when (personaActive) {
    true -> "Say something, or give a command..."
    false -> "Ask OpenDroid to run an autonomous task..."
    null -> ""
}

@Composable
fun AgentStatusSubtitle(state: AgentState, runningElsewhere: Boolean = false, personaActive: Boolean? = false) {
    val text = chatStatusText(state, runningElsewhere, personaActive)

    val color = if (runningElsewhere) {
        AccentPurple
    } else {
        when (state) {
            is AgentState.Idle -> TextSecondary
            is AgentState.Listening -> AccentRed
            // With her on, the phone's own work is shown in its own plain colour, never a thinking light.
            is AgentState.Thinking -> if (personaActive == true) TextSecondary else AccentPurple
            is AgentState.PlanProposed -> AccentCyan
            is AgentState.ExecutingPlan -> AccentCyan
            is AgentState.Speaking -> AccentCyan
            is AgentState.Error -> AccentRed
        }
    }

    Text(
        text = text,
        fontSize = 11.sp,
        color = color,
        fontFamily = FontFamily.SansSerif
    )
}

@Composable
fun ChatBubble(
    message: ChatMessage,
    personaActive: Boolean? = null,
    viewModel: ChatViewModel? = null,
    context: android.content.Context? = null,
    onEditRequested: ((ChatMessage) -> Unit)? = null,
    pictureThumbnail: (suspend (String) -> android.graphics.Bitmap?)? = null
) {
    val isAgent = message.sender == ChatMessage.Sender.AGENT
    // A row of the app's that says she made a picture of herself shows that picture.
    val madePictures = if (isAgent) com.opendroid.ai.actions.PersonaPictureActions.madePictureIds(message.text) else emptyList()
    val alignment = if (isAgent) Alignment.Start else Alignment.End
    val bubbleColor = if (isAgent) {
        CardBackground
    } else {
        if (AppTheme.colors.isDark) Color(0xFF1E1E22) else Color(0xFFF1F3F5)
    }
    val bubbleBorder = if (isAgent) {
        BorderColor
    } else {
        if (AppTheme.colors.isDark) Color(0xFF2E2E34) else Color(0xFFE2E8F0)
    }
    val textColor = TextPrimary
    val timeFormat = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }

    // If this is a contact picker message, render the ContactPickerCard instead
    if (isAgent && message.contactPickerData != null) {
        val matches: List<Map<String, String>> = try {
            Json { ignoreUnknownKeys = true }
                .decodeFromString<List<Map<String, String>>>(message.contactPickerData)
        } catch (_: Exception) {
            emptyList()
        }

        if (matches.isNotEmpty()) {
            // Extract query from text ("Which 'dad' do you mean?" ? "dad")
            val query = Regex("Which '(.*?)'").find(message.text)?.groupValues?.getOrNull(1) ?: "contact"

            // Only the picker the agent is waiting on takes taps; older cards stay visible
            // but inert, so they cannot answer a newer picker or start a new query.
            val pendingPickerId = viewModel?.pendingContactPickerMessageId?.collectAsState()?.value
            ContactPickerCard(
                query = query,
                matches = matches,
                enabled = pendingPickerId == message.id,
                onContactSelected = { selected ->
                    if (viewModel != null && context != null) {
                        viewModel.selectContact(message.id, selected, context)
                    }
                }
            )
            return
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (isAgent) Arrangement.Start else Arrangement.End
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 340.dp)
                    .clip(
                        RoundedCornerShape(
                            topStart = 18.dp,
                            topEnd = 18.dp,
                            bottomStart = if (isAgent) 4.dp else 18.dp,
                            bottomEnd = if (isAgent) 18.dp else 4.dp
                        )
                    )
                    .background(bubbleColor)
                    .border(
                        1.dp,
                        bubbleBorder,
                        RoundedCornerShape(
                            topStart = 18.dp,
                            topEnd = 18.dp,
                            bottomStart = if (isAgent) 4.dp else 18.dp,
                            bottomEnd = if (isAgent) 18.dp else 4.dp
                        )
                    )
                    .padding(14.dp)
            ) {
                if (isAgent && message.modelBadge != null) {
                    val displayName = rowLabel(message.modelBadge, personaActive)
                    Text(
                        text = displayName,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = AccentCyan,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }

                if (madePictures.isNotEmpty() && pictureThumbnail != null) {
                    madePictures.forEach { id -> MadePicture(id, pictureThumbnail) }
                }
                Text(
                    text = if (madePictures.isEmpty()) message.text
                    else com.opendroid.ai.actions.PersonaPictureActions.shownWithoutIds(message.text),
                    fontSize = 14.sp,
                    color = textColor,
                    lineHeight = 20.sp
                )
                
                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Edit affordance: user messages only, never on agent replies or the
                    // contact-picker card (which is always an agent message, so it's
                    // already excluded by the isAgent check above never reaching here).
                    if (!isAgent && onEditRequested != null) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Edit message",
                            tint = TextSecondary,
                            modifier = Modifier
                                .size(13.dp)
                                .clickable { onEditRequested(message) }
                        )
                    }
                    Text(
                        text = timeFormat.format(Date(message.timestamp)),
                        fontSize = 9.sp,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

/** A picture she made of herself, in the chat row that says so. Nothing while it loads or when its file is gone. */
@Composable
private fun MadePicture(id: String, load: suspend (String) -> android.graphics.Bitmap?) {
    val image by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, id) {
        value = load(id)?.asImageBitmap()
    }
    image?.let {
        androidx.compose.foundation.Image(
            bitmap = it,
            contentDescription = "A picture she made of herself",
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .clip(RoundedCornerShape(12.dp))
        )
    }
}

/**
 * The label over a row of the chat. With her on, the phone's own rows (what it did, its plan, its question,
 * its shortcut) say they are the phone's, so that nothing it writes stands under her name or reads as hers.
 */
internal fun rowLabel(badge: String, personaActive: Boolean?): String = when {
    personaActive == true && badge in PHONES_OWN_BADGES -> THE_PHONE_LABEL
    badge == "Gemma 4 (On-device)" -> "ON-DEVICE (AI CORE)"
    badge == "On-Device AI" -> "ON-DEVICE AI"
    badge == "LiteRT-LM (On-device)" -> "ON-DEVICE (LITERT)"
    else -> badge.uppercase(Locale.getDefault())
}

/** The label of the phone's own rows with her on. */
internal const val THE_PHONE_LABEL = "THE PHONE"

/** The badges the phone's own rows are kept under. */
private val PHONES_OWN_BADGES: Set<String> = listOf(
    "System",
    com.opendroid.ai.core.persona.PersonaActionRows.PLAN_BADGE,
    com.opendroid.ai.core.persona.PersonaPrompts.QUESTION_BADGE,
    "alias"
).flatMap { listOf(it, com.opendroid.ai.core.persona.PersonaPrompts.privateBadge(it)) }.toSet()

/** Whether the chat shows a line or a bubble for [state]: with her on only for the phone's own work, never for a reply of hers. */
internal fun workShownInChat(state: AgentState, personaActive: Boolean?): Boolean {
    val thinking = state as? AgentState.Thinking ?: return false
    return personaActive != true || thinking.work.shown != null
}

/** The phone at work, in its own plain words, as a small line of the app's: not a bubble of hers, no dots, no animation. */
@Composable
fun PhoneWorkLine(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        color = TextSecondary,
        fontFamily = FontFamily.SansSerif,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    )
}

@Composable
fun ThinkingBubble() {
    val transition = rememberInfiniteTransition(label = "thinking")
    val dot1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600, easing = EaseInOutSine), RepeatMode.Reverse),
        label = "dot1"
    )
    val dot2 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600, delayMillis = 200, easing = EaseInOutSine), RepeatMode.Reverse),
        label = "dot2"
    )
    val dot3 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600, delayMillis = 400, easing = EaseInOutSine), RepeatMode.Reverse),
        label = "dot3"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp))
                .background(CardBackground)
                .border(1.dp, BorderColor, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(TextPrimary.copy(alpha = dot1)))
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(TextPrimary.copy(alpha = dot2)))
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(TextPrimary.copy(alpha = dot3)))
            }
        }
    }
}

/** The app's plain label over her own command on the card that asks him, for a plan made from a command she wrote. */
internal const val HER_COMMAND_LABEL = "Her own command, as she wrote it:"

/** Under it, where the app could not take the words of the plan to be her own. */
internal const val HER_COMMAND_BORROWED_NOTE = "Shown to you first: the words in it may be someone else's."

/** Her command as the card shows it: her own line, with the mark she writes a command with. */
internal fun herCommandLine(command: String): String = ">> " + command.trim()

@Composable
fun ProposedPlanPrompt(
    planId: String,
    goal: String,
    stepCount: String,
    stepLines: List<String>,
    outgoingTexts: List<PlanApprovalSummary.OutgoingText> = emptyList(),
    /** For a plan made from a command of hers: her own `>>` line as she wrote it, shown under the app's plain label. */
    herCommand: String? = null,
    herWordsMayBeSomeoneElses: Boolean = false,
    blockedActions: List<String> = emptyList(),
    grantableActions: Set<String> = emptySet(),
    onApprove: (Set<String>) -> Unit,
    onReject: () -> Unit
) {
    // Keyed on both: `planId` because a new plan must not inherit the previous
    // plan's ticked grants even when the two happen to block the same actions,
    // and `blockedActions` because the checkboxes are drawn from that list, so a
    // change to it would otherwise leave ticks referring to rows that are gone.
    var checkedGrants by remember(planId, blockedActions) { mutableStateOf(setOf<String>()) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .border(1.dp, AccentCyan, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = "Plan Proposed",
                    tint = AccentCyan,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "AUTONOMOUS PLAN PROPOSED",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = AccentCyan
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            if (herCommand != null) {
                // Her own line, word for word, under the app's label: nothing here is worded in her manner by the app.
                Text(text = HER_COMMAND_LABEL, fontSize = 12.sp, color = TextSecondary)
                Text(
                    text = herCommandLine(herCommand),
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    color = TextPrimary
                )
                if (herWordsMayBeSomeoneElses) {
                    Text(text = HER_COMMAND_BORROWED_NOTE, fontSize = 12.sp, color = AccentRed)
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
            Text(
                text = "Goal: \"$goal\"",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            // The goal above is the model's own words; this list is what will actually run.
            Text(
                text = "Approving runs these $stepCount:",
                fontSize = 12.sp,
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(4.dp))
            // Bounded and scrollable: the card sits outside the messages list, so an
            // unbounded list of a long plan would push Reject/Approve off screen.
            Column(
                modifier = Modifier
                    .heightIn(max = if (outgoingTexts.isEmpty()) 160.dp else 240.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                stepLines.forEachIndexed { i, line ->
                    Text(
                        text = "${i + 1}. $line",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextPrimary
                    )
                }
                // The step lines name who it goes to. What is said to them is shown
                // here in full, so the approval is for the words as well.
                if (outgoingTexts.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Words that leave the phone, in full:",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                    outgoingTexts.forEach { outgoing ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${outgoing.place}, ${outgoing.param}:",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = AccentCyan
                        )
                        Text(
                            text = outgoing.text,
                            fontSize = 13.sp,
                            color = TextPrimary
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Review the steps in the PLAN tab or approve below to execute.",
                fontSize = 12.sp,
                color = TextSecondary
            )
            if (blockedActions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "BLOCKED AUTO-RUN — these steps aren't in your allowlist:",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = AccentRed
                )
                Spacer(modifier = Modifier.height(4.dp))
                blockedActions.forEach { action ->
                    if (action in grantableActions) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = action in checkedGrants,
                                onCheckedChange = { checked ->
                                    checkedGrants = if (checked) checkedGrants + action else checkedGrants - action
                                },
                                colors = CheckboxDefaults.colors(checkedColor = AccentCyan)
                            )
                            Text(
                                text = "Always allow $action",
                                fontSize = 13.sp,
                                color = TextPrimary
                            )
                        }
                    } else {
                        Text(
                            text = "• $action (always asks)",
                            fontSize = 13.sp,
                            color = TextSecondary,
                            modifier = Modifier.padding(start = 12.dp, top = 4.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = onReject,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AccentRed),
                    border = BorderStroke(1.dp, AccentRed.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Reject", fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = { onApprove(checkedGrants) },
                    colors = ButtonDefaults.buttonColors(containerColor = TextPrimary, contentColor = DarkBackground),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Approve & Run", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun FloatingOrb(
    isListening: Boolean,
    agentState: AgentState,
    personaActive: Boolean = false,
    onClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "orb")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    // With her on the orb lights only for the phone: red while a microphone of his is open, a steady cyan while the phone
    // runs a plan, and nothing for her voice or a reply of hers.
    val colorPulse by animateColorAsState(
        targetValue = when {
            isListening -> AccentRed
            agentState is AgentState.ExecutingPlan -> AccentCyan
            personaActive -> TextPrimary.copy(alpha = 0.25f)
            agentState is AgentState.Thinking -> AccentPurple
            agentState is AgentState.Speaking -> AccentCyan
            else -> TextPrimary.copy(alpha = 0.25f)
        },
        animationSpec = tween(500),
        label = "color"
    )

    val shadowSize = when {
        isListening -> pulseScale
        personaActive -> 1f
        agentState !is AgentState.Idle -> pulseScale
        else -> 1f
    }

    Box(
        modifier = Modifier
            .size(56.dp)
            .scale(shadowSize)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(colorPulse, Color.Transparent),
                    radius = 120f
                )
            )
            .clickable { onClick() }
            .padding(6.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(colorPulse, colorPulse.copy(alpha = 0.6f))
                    )
                )
                .border(2.dp, TextPrimary.copy(alpha = 0.2f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(DarkBackground)
            )
        }
    }
}

@Composable
fun VoiceWaveform(text: String, modifier: Modifier = Modifier) {
    val infiniteTransition = rememberInfiniteTransition(label = "waveform")
    val heightScale1 by infiniteTransition.animateFloat(
        initialValue = 4f,
        targetValue = 32f,
        animationSpec = infiniteRepeatable(
            animation = tween(400, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "h1"
    )
    val heightScale2 by infiniteTransition.animateFloat(
        initialValue = 6f,
        targetValue = 24f,
        animationSpec = infiniteRepeatable(
            animation = tween(500, delayMillis = 100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "h2"
    )
    val heightScale3 by infiniteTransition.animateFloat(
        initialValue = 8f,
        targetValue = 40f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, delayMillis = 50, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "h3"
    )

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Top
    ) {
        Row(
            modifier = Modifier.width(60.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.width(4.dp).height(heightScale1.dp).clip(CircleShape).background(AccentRed))
            Box(modifier = Modifier.width(4.dp).height(heightScale2.dp).clip(CircleShape).background(AccentRed))
            Box(modifier = Modifier.width(4.dp).height(heightScale3.dp).clip(CircleShape).background(AccentRed))
            Box(modifier = Modifier.width(4.dp).height(heightScale2.dp).clip(CircleShape).background(AccentRed))
            Box(modifier = Modifier.width(4.dp).height(heightScale1.dp).clip(CircleShape).background(AccentRed))
        }
        Spacer(modifier = Modifier.width(8.dp))
        // No maxLines cap - long dictation wraps across multiple lines and the container
        // (see the input Box in ChatScreen) scrolls once it exceeds its bounded max height.
        Text(
            text = text,
            fontSize = 13.sp,
            color = TextPrimary,
            fontFamily = FontFamily.SansSerif,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ChatErrorRecoveryCard(
    error: ChatErrorUiState,
    onPrimary: () -> Unit,
    onDismiss: () -> Unit
) {
    var detailsExpanded by remember { mutableStateOf(false) }
    // Countdown for rate-limited errors: while the provider's retry-after window is
    // open, the Retry button is disabled and the remaining seconds tick down here.
    val phase = error.phase
    var waitSecondsLeft by remember(phase) {
        mutableLongStateOf(
            if (phase is ChatErrorUiState.Phase.WaitingUntil) {
                ((phase.epochMillis - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            } else {
                0L
            }
        )
    }
    if (phase is ChatErrorUiState.Phase.WaitingUntil) {
        LaunchedEffect(phase) {
            while (true) {
                val remainingMillis = phase.epochMillis - System.currentTimeMillis()
                waitSecondsLeft = (remainingMillis / 1000L).coerceAtLeast(0L)
                if (remainingMillis <= 0L) break
                delay(1000L)
            }
        }
    }
    val retryHeld = phase is ChatErrorUiState.Phase.Retrying ||
        (phase is ChatErrorUiState.Phase.WaitingUntil && waitSecondsLeft > 0L)
    val actionLabel = when (error.primaryAction()) {
        ChatErrorPrimaryAction.OPEN_SETTINGS -> "Open Settings"
        ChatErrorPrimaryAction.CHOOSE_PROVIDER -> "Choose provider"
        ChatErrorPrimaryAction.CHOOSE_MODEL -> "Choose model"
        ChatErrorPrimaryAction.EDIT_MESSAGE -> "Edit message"
        ChatErrorPrimaryAction.RETRY -> "Retry"
        ChatErrorPrimaryAction.NONE -> null
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, AccentRed.copy(alpha = 0.5f), RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = CardBackground),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = AccentRed)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = error.title(),
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
            if (error.partialMessageId != null) {
                Text(
                    text = "Incomplete response",
                    color = AccentCyan,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(text = error.guidance(), color = TextSecondary, fontSize = 13.sp)
            if (phase is ChatErrorUiState.Phase.WaitingUntil && waitSecondsLeft > 0L) {
                Text(
                    text = "Retry available in ${waitSecondsLeft}s",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (actionLabel != null) {
                    Button(
                        onClick = onPrimary,
                        enabled = !(retryHeld && error.primaryAction() == ChatErrorPrimaryAction.RETRY),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TextPrimary,
                            contentColor = DarkBackground
                        ),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(actionLabel)
                    }
                }
                TextButton(onClick = { detailsExpanded = !detailsExpanded }) {
                    Text(if (detailsExpanded) "Hide details" else "Technical details")
                }
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }
            if (detailsExpanded) {
                val detail = buildString {
                    append(error.category.code)
                    append(" · ")
                    append(error.provider)
                    error.httpStatus?.let { append(" · HTTP "); append(it) }
                    error.model.takeIf { it.isNotBlank() }?.let { append(" · "); append(it) }
                    error.redactedDetail?.toString()?.takeIf { it.isNotBlank() }?.let {
                        append(" · ")
                        append(it)
                    }
                }
                Text(
                    text = detail,
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}
