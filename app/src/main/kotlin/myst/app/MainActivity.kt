package myst.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.delay
import myst.core.FloorControl
import myst.crypto.MystIdentity

class MainActivity : ComponentActivity() {
    private val app get() = application as MystApplication
    private var micGranted by mutableStateOf(false)
    /** An invite that arrived from a camera scan or a tapped link. Never joined automatically: the user confirms first. */
    private var pendingInvite by mutableStateOf<String?>(null)

    private fun takeInvite(i: Intent?) {
        val u = i?.data?.toString() ?: return
        if (u.startsWith("myst://join/") && u.length < 600) pendingInvite = u
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeInvite(intent)
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Locked on: no screenshots, no screen recording, blank recents thumbnail.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(null) // never restore saved UI state
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        takeInvite(intent)
        startForegroundService(Intent(this, MystService::class.java))
        if (!micGranted) permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                MystApp(app.state, app.runtime, micGranted, pendingInvite, { pendingInvite = null }) { permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
            }
        }
    }
}

// Dialogs and sheets are separate windows and do NOT inherit FLAG_SECURE: set it on each one.
private val SecureDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun MystApp(state: MystState, runtime: MystRuntime, micGranted: Boolean, invite: String?, clearInvite: () -> Unit, requestMic: () -> Unit) {
    var showChat by remember { mutableStateOf(false) }
    var showPeople by remember { mutableStateOf(false) }
    var showInvite by remember { mutableStateOf(false) }
    var showJoin by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }

    // Sweep expired messages and refresh floor/unread state without user action.
    LaunchedEffect(Unit) { while (true) { delay(500); state.store.sweep(); tick++ } }
    val unread = remember(tick) { state.store.size() }
    val floorState = remember(tick) { state.floor.state() }
    val nearby = remember(tick) { state.nearby() }

        if (state.relayMode) { RelayScreen(state, runtime); return }

    Surface(Modifier.fillMaxSize(), color = Color.Black) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // Header: channel + identity
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(state.channelName, color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Text("ID " + MystIdentity.pretty(state.fingerprint).take(19) + "  ·  " + nearby + " nearby", color = Color.Gray,
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                }
                BadgedBox(badge = { if (state.joinRequests.isNotEmpty()) Badge { Text("${state.joinRequests.size}") } }) {
                    TextButton(onClick = { showPeople = true }) { Text("PEOPLE") }
                }
                TextButton(onClick = { showInvite = true }) { Text("INVITE") }
                TextButton(onClick = { showJoin = true }) { Text("JOIN") }
            }

            // Main screen: push to talk
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                PushToTalk(state, floorState, micGranted, requestMic)
            }

            // Chat opens from here; badge shows unread count
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BadgedBox(badge = { if (unread > 0) Badge { Text("$unread") } }) {
                    OutlinedButton(onClick = { showChat = true }) { Text("CHAT") }
                }
                Spacer(Modifier.weight(1f))
                WipeButton(state)
            }
        }
    }

    if (showChat) {
        ModalBottomSheet(
            onDismissRequest = { showChat = false },
            properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
            containerColor = Color(0xFF101010),
        ) { ChatSheet(state) }
    }
    if (showPeople) {
        ModalBottomSheet(
            onDismissRequest = { showPeople = false },
            properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
            containerColor = Color(0xFF101010),
        ) { PeopleSheet(state) }
    }
    if (invite != null) {
        AlertDialog(
            onDismissRequest = clearInvite,
            properties = SecureDialog,
            title = { Text("Join this channel?") },
            text = { Text("This replaces your current channel. Only continue if you trust where this link or code came from.") },
            confirmButton = { TextButton(onClick = { state.joinInvite(invite); clearInvite() }) { Text("Join") } },
            dismissButton = { TextButton(onClick = clearInvite) { Text("Cancel") } },
        )
    }
    if (showInvite) InviteDialog(state) { showInvite = false }
    if (showJoin) JoinDialog(state) { showJoin = false }
}

@Composable
private fun PushToTalk(state: MystState, floor: FloorControl.State, micGranted: Boolean, requestMic: () -> Unit) {
    var talking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val speaking = floor.kind == FloorControl.Kind.RECEIVING
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            when {
                speaking -> "● someone is speaking"
                problem != null -> problem!!
                else -> " "
            },
            color = if (speaking) Color.Green else Color.Yellow,
        )
        Spacer(Modifier.height(24.dp))
        if (!micGranted) {
            Button(onClick = requestMic) { Text("Allow microphone") }
        } else {
            Box(
                Modifier.size(240.dp)
                    .background(if (talking) Color(0xFFB00020) else Color(0xFF2A2A2A), CircleShape)
                    .pointerInput(Unit) {
                        detectTapGestures(onPress = {
                            if (state.startTalking()) {
                                problem = null; talking = true
                                tryAwaitRelease()
                                talking = false
                                state.stopTalking()
                            } else {
                                problem = "Channel busy"
                                tryAwaitRelease()
                                problem = null
                            }
                        })
                    },
                contentAlignment = Alignment.Center,
            ) { Text(if (talking) "TALKING" else "HOLD TO TALK", color = Color.White, style = MaterialTheme.typography.titleLarge) }
        }
        Spacer(Modifier.height(24.dp))
        var heardBy by remember { mutableStateOf("") }
        LaunchedEffect(talking) {
            while (true) {
                val d = state.lastBurstId()?.let { state.deliveryOf(it) }
                heardBy = if (d != null && d.heard > 0) "Heard by ${d.heard}" else ""
                delay(500)
            }
        }
        Text(if (heardBy.isNotEmpty()) heardBy else "Heard once, never stored.", color = Color.Gray, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun ChatSheet(state: MystState) {
    var tick by remember { mutableIntStateOf(0) }
    var draft by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { while (true) { delay(500); state.store.sweep(); tick++ } }
    val msgs = remember(tick) { state.store.snapshot() }
    Column(Modifier.fillMaxWidth().heightIn(min = 320.dp).padding(16.dp).navigationBarsPadding().imePadding()) {
        Text("Messages vanish 30 seconds after you read them, and at 15 minutes at the latest.", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(8.dp))
        Column(Modifier.weight(1f, fill = false)) {
            if (msgs.isEmpty()) Text("Nothing here.", color = Color.Gray)
            msgs.forEach { m ->
                val left = state.store.msUntilDeleted(m.id)
                val d = if (m.from == "me") state.deliveryOf(m.id) else null
                val ticks = when {
                    d == null -> ""
                    d.read > 0 -> "  ✓✓ read ${d.read}"
                    d.received > 0 -> "  ✓✓ received ${d.received}"
                    else -> "  ✓ sent"
                }
                Text("${m.from}: ${m.text}$ticks" + if (left >= 0) "  (${(left + 999) / 1000}s)" else "",
                    color = Color(0xFF7CFC00), fontFamily = FontFamily.Monospace)
                // Shown on screen = read; the 30 s countdown starts now (and the sender is told, if receipts are on).
                LaunchedEffect(m.id) { state.markRead(m.id) }
            }
        }
        if (note.isNotEmpty()) Text(note, color = Color.Yellow, style = MaterialTheme.typography.labelSmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(draft, { draft = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Message") })
            Spacer(Modifier.width(8.dp))
            Button(enabled = draft.isNotBlank(), onClick = {
                val text = draft.trim()
                val nearby = state.sendChat(text)
                note = if (nearby > 0) "Sent to $nearby nearby" else "Nobody in range: not delivered"
                draft = ""
            }) { Text("Send") }
        }
    }
}

@Composable
private fun InviteDialog(state: MystState, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        properties = SecureDialog,
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
        title = { Text("Invite to ${state.channelName}") },
        text = {
            Column {
                Text("Anyone with this link can read and talk on the channel. Share it only in person.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                // Scanning another phone's code needs a camera pipeline (TODO); until then the link is typed/pasted.
                QrCode(state.inviteUri())
                Spacer(Modifier.height(8.dp))
                SelectionContainer { Text(state.inviteUri(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall) }
            }
        },
    )
}

@Composable
private fun JoinDialog(state: MystState, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        properties = SecureDialog,
        confirmButton = { TextButton(onClick = { if (state.joinInvite(text)) onClose() else error = true }) { Text("Join") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
        title = { Text("Join a channel") },
        text = {
            Column {
                OutlinedTextField(text, { text = it; error = false }, placeholder = { Text("myst://join/...") }, isError = error)
                if (error) Text("Not a valid invite.", color = Color.Red, style = MaterialTheme.typography.labelSmall)
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WipeButton(state: MystState) {
    var done by remember { mutableStateOf(false) }
    Text(
        if (done) "WIPED" else "HOLD TO WIPE",
        color = Color(0xFFFF6B6B),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { state.panicWipe(); done = true }).padding(12.dp),
    )
    LaunchedEffect(done) { if (done) { delay(2_000); done = false } }
}

@Composable
private fun PeopleSheet(state: MystState) {
    var confirmRemove by remember { mutableStateOf<Person?>(null) }
    var receipts by remember { mutableStateOf(state.sendReadReceipts) }
    Column(Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding()) {
        Text(state.channelName, color = Color.White, style = MaterialTheme.typography.titleMedium)
        Text(if (state.isOwner) "You own this channel. Only you can remove people." else "You joined this channel. Only its owner can remove people.",
            color = Color.Gray, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(12.dp))

        if (state.isOwner && state.joinRequests.isNotEmpty()) {
            Text("Wants to join", color = Color.Yellow)
            state.joinRequests.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.label, color = Color.White, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    TextButton(onClick = { state.approve(p.fingerprint) }) { Text("ALLOW") }
                    TextButton(onClick = { state.decline(p.fingerprint) }) { Text("DECLINE") }
                }
            }
            Text("Check that the ID matches what the person shows you before allowing.", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.height(12.dp))
        }

        if (state.isOwner) {
            Text("In this channel (${state.members.size})", color = Color.White)
            if (state.members.isEmpty()) Text("Nobody yet. Use INVITE.", color = Color.Gray)
            state.members.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.label, color = Color(0xFF7CFC00), fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    TextButton(onClick = { confirmRemove = p }) { Text("REMOVE", color = Color(0xFFFF6B6B)) }
                }
            }
        } else {
            TextButton(onClick = { state.leaveChannel() }) { Text("LEAVE AND FORGET THIS CHANNEL", color = Color(0xFFFF6B6B)) }
        }

        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Tell senders when I read or hear", color = Color.White)
                Text("\"Received\" is always sent.", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
            }
            Switch(checked = receipts, onCheckedChange = { receipts = it; state.sendReadReceipts = it })
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Relay only", color = Color.White)
                Text("Just pass other people's encrypted traffic along to extend range. You can't chat or talk meanwhile.", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
            }
            Switch(checked = false, onCheckedChange = { if (it) state.enableRelay(true) })
        }
    }

    confirmRemove?.let { p ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            properties = SecureDialog,
            title = { Text("Remove ${p.label}?") },
            text = { Text("The channel key will change and be sent to everyone else. They will no longer be able to read anything new. They keep whatever they already received.") },
            confirmButton = { TextButton(onClick = { state.removeMember(p.fingerprint); confirmRemove = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RelayScreen(state: MystState, runtime: MystRuntime) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    val relayed = remember(tick) { runtime.relayedCount() }
    val nearby = remember(tick) { state.nearby() }
    Surface(Modifier.fillMaxSize(), color = Color.Black) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text("RELAY MODE", color = Color.White, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Text("$nearby nearby  ·  $relayed passed on", color = Color(0xFF7CFC00), fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(12.dp))
            Text("This phone forwards other people's encrypted traffic and cannot read it. Nothing is stored or shown.",
                color = Color.Gray, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = { state.enableRelay(false) }) { Text("STOP RELAYING") }
        }
    }
}
