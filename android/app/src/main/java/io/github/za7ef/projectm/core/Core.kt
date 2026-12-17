// Copyright © 2026 za7ef
// The account, keys, contacts and 1:1 E2E chats (phase A1). One instance for the whole process, owned by the
// Application, kept alive by MessagingService so the WebSocket stays connected with the app closed.
// All state changes run on one serial dispatcher (`serial`), like the iOS @MainActor model; the UI reads StateFlows.
package io.github.za7ef.projectm.core

import io.github.za7ef.projectm.R

import android.content.Context
import android.util.Log
import io.github.za7ef.projectm.crypto.*
import io.github.za7ef.projectm.data.*
import io.github.za7ef.projectm.net.Api
import io.github.za7ef.projectm.net.ApiException
import io.github.za7ef.projectm.net.WebSocketClient
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.*
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class Core(private val context: Context) {
    companion object {
        const val DEFAULT_SERVER = "https://193-122-65-216.sslip.io"
        const val PREKEY_BATCH = 50L
        const val PREKEY_LOW = 15
        const val MIN_PASSWORD = 8
        val HANDLE_RE = Regex("^[a-z0-9_]{3,24}$")
        val LOGIN_RE = Regex("^[a-z0-9_.]{3,32}$")
        const val EDIT_WINDOW_MS = 30_000L
        const val DELETE_WINDOW_MS = 48 * 3600_000L
        const val CLOCK_GRACE_MS = 60_000L
        const val DAY_MS = 86_400_000L
        const val MAX_BACKUP_BYTES = 40 * 1024 * 1024
        const val MAX_ATTACHMENT_BYTES = 100 * 1024 * 1024 - 64
        const val AUTO_DOWNLOAD_BYTES = 25 * 1024 * 1024
    }

    private val serial = Dispatchers.Default.limitedParallelism(1)
    // 1.9.19: serializes ratchet / sender-key state changes across suspension points
    // 1.9.21: one lock per chat ("p:<user>") or group ("g:<gid>"), so unrelated chats don't wait on each other
    private val cryptoLocks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    private fun peerLock(peer: String) = cryptoLocks.getOrPut("p:$peer") { kotlinx.coroutines.sync.Mutex() }
    private fun groupLock(gid: String) = cryptoLocks.getOrPut("g:$gid") { kotlinx.coroutines.sync.Mutex() }
    private val decryptFailures = mutableMapOf<String, Int>()
    @Volatile private var stateLoaded = false   // 1.9.20: declared before init (property order)
    private val savedChats = java.util.concurrent.ConcurrentHashMap<String, Conversation>()   // 1.9.22
    val scope = CoroutineScope(SupervisorJob() + serial)
    val appContext: Context get() = context   // 1.9.14 on-device tools
    val tools by lazy { MessageTools(this) }
    private val store = Store(context)
    /** 1.8: reports, official notices, account state (see Support.kt) */
    val support: Support by lazy {
        Support(context, store, { api }, { me.value }, { connected.value }, { onCellular() })
            .also { it.onBanned = { m -> scope.launch { banLogout(m) } } }
    }

    // MARK: observable state
    val signedIn = MutableStateFlow(false)
    val me = MutableStateFlow<String?>(null)
    val chats = MutableStateFlow<Map<String, Conversation>>(emptyMap())
    val contacts = MutableStateFlow(ContactsState())
    val profiles = MutableStateFlow<Map<String, Profile>>(emptyMap())
    val connected = MutableStateFlow(false)
    val lastError = MutableStateFlow<String?>(null)
    /** 2.11: ban message shown as a dialog (after a live ban, a reconnect or a sign-in attempt). */
    val bannedNotice = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val backupStatus = MutableStateFlow<String?>(null)
    /** message ids whose attachment is downloading */
    val downloading = MutableStateFlow<Set<String>>(emptySet())
    /** 1.7.2: live transfer progress per message id (0..1); the ring's stop button cancels the job */
    val transfer = MutableStateFlow<Map<String, Double>>(emptyMap())
    private val transferJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private fun setProgress(cid: String, p: Double) { transfer.value = transfer.value + (cid to p) }
    fun cancelTransfer(cid: String) { transferJobs.remove(cid)?.cancel(); transfer.value = transfer.value - cid }
    /** 2.4 groups (server roster + sealed name/photo) and local broadcast lists */
    val groups = MutableStateFlow<Map<String, GroupInfo>>(emptyMap())
    val lists = MutableStateFlow<Map<String, BroadcastList>>(emptyMap())
    /** 2.5 «التحديثات»: 24-hour statuses (this phone only, never in the backup) */
    val statuses = MutableStateFlow<List<StatusItem>>(emptyList())
    /** 2.0 calls + 2.6 screen share */
    val calls: Calls by lazy {
        Calls(context, scope, signalOut = { peer, p -> encryptAndSend(peer, p) },
            ticket = { peer, id, side -> (api ?: throw ApiException("unauthorized", 401)).request("POST", "v1/call/ticket",
                buildJsonObject { put("peer", peer); put("callId", id); put("side", side) }) },
            isContact = { isContact(it) },
            logChanged = { store.write("calls.json", CallRecord.listTo(calls.log.value)); scheduleBackup() },
            addSide = { id, peer -> (api ?: throw ApiException("unauthorized", 401)).request("POST", "v1/call/add",
                buildJsonObject { put("peer", peer); put("callId", id) })["side"]?.jsonPrimitive?.intOrNull ?: throw ApiException("bad_response", 200) },
            voice = voiceLink)
    }

    // MARK: 1.9.23 group voice chat
    /** gid → what the server says about its voice chat: live, callId, members, sides */
    val voiceChats = MutableStateFlow<Map<String, JsonObject>>(emptyMap())
    private val voiceKeys = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()   // callId → room secret (memory only)
    private val voiceLink = object : Calls.VoiceChatLink {
        override suspend fun join(gid: String, callId: String): JsonObject {
            calls.myName = me.value
            return (api ?: throw ApiException("unauthorized", 401)).request("POST", "v1/groups/$gid/voice/join", buildJsonObject { put("callId", callId) })
        }
        override suspend fun leave(gid: String) { api?.request("POST", "v1/groups/$gid/voice/leave", buildJsonObject {}) }
        override suspend fun secret(gid: String, callId: String, started: Boolean, mine: ByteArray): ByteArray? {
            if (started) {
                voiceKeys[callId] = mine
                groupSend(gid, buildJsonObject { put("kind", "vchat"); put("op", "key"); put("id", callId); put("secret", Prim.b64(mine)); put("start", true) }, null)
                return mine
            }
            voiceKeys[callId]?.let { return it }
            // someone in the chat answers inside the group's end-to-end session
            groupSend(gid, buildJsonObject { put("kind", "vchat"); put("op", "ask"); put("id", callId) }, null)
            repeat(40) { delay(200); voiceKeys[callId]?.let { return it } }
            return null
        }
    }

    private fun handleVoicePayload(p: JsonObject, peer: String, gid: String) {
        val id = p["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.length == 32 } ?: return
        if (groups.value[gid]?.isMember(peer) != true) return
        when (p["op"]?.jsonPrimitive?.contentOrNull) {
            "key" -> {
                val k = p["secret"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Prim.unb64(it) }.getOrNull() }?.takeIf { it.size == 32 } ?: return
                voiceKeys.putIfAbsent(id, k)
                if (p["start"]?.jsonPrimitive?.booleanOrNull == true) {
                    val chat = ChatID.group(gid)
                    appendEvent(chat, L.s(R.string.ac_started, displayName(peer)))
                    // 1.9.24: members hear about a new space even with the app closed (the background connection), unless muted
                    if (activePeer != chat && !isMuted(chat)) notifier?.invoke(chat, chatTitle(chat), L.s(R.string.sp_notify, displayName(peer), chatTitle(chat)))
                }
            }
            "react" -> {
                val e = p["e"]?.jsonPrimitive?.contentOrNull?.takeIf { it.length in 1..16 } ?: return
                scope.launch(Dispatchers.Main) { calls.reaction(gid, id, peer, e) }
            }
            "ask" -> calls.voiceSecret(gid, id)?.let { k ->
                scope.launch { runCatching { groupSend(gid, buildJsonObject { put("kind", "vchat"); put("op", "key"); put("id", id); put("secret", Prim.b64(k)) }, null) } }
            }
        }
    }

    private fun applyVoiceState(o: JsonObject) {
        val gid = o["gid"]?.jsonPrimitive?.contentOrNull ?: return
        voiceChats.value = voiceChats.value + (gid to o)
        val mine = me.value ?: return
        scope.launch(Dispatchers.Main) { calls.applySpace(gid, o, mine) }
    }

    // MARK: 1.9.24 spaces: host/speaker/listener actions (the server enforces who may do what)
    fun spaceAction(gid: String, act: String, body: JsonObject = buildJsonObject {}) = scope.launch {
        try { api?.request("POST", "v1/groups/$gid/voice/$act", body) }
        catch (e: Exception) { lastError.value = (e as? ApiException)?.arabic ?: L.s(R.string.s0516) }
    }
    fun spaceReact(gid: String, callId: String, e: String) {
        me.value?.let { calls.reaction(gid, callId, it, e) }
        scope.launch { runCatching { groupSend(gid, buildJsonObject { put("kind", "vchat"); put("op", "react"); put("id", callId); put("e", e) }, null) } }
    }

    fun refreshVoice(gid: String) = scope.launch {
        val o = runCatching { api?.request("GET", "v1/groups/$gid/voice", null) }.getOrNull() ?: return@launch
        o["off"]?.jsonPrimitive?.booleanOrNull?.let { off -> if (groups.value[gid]?.voiceOff != off) setGroup(gid) { it.copy(voiceOff = off) } }
        applyVoiceState(o)
    }

    fun setVoiceOff(gid: String, off: Boolean) = scope.launch {
        if (groupPost("v1/groups/$gid/settings", buildJsonObject { put("voiceOff", off) })) { setGroup(gid) { it.copy(voiceOff = off) }; persist(false) }
    }

    fun notifyVoiceChat(gid: String) = send(L.s(R.string.vc_notify_text), ChatID.group(gid))
    /** chat currently on screen: no notification, read receipts sent at once */
    @Volatile var activePeer: String? = null
    /** 1.9.27: the chat on screen, observable (a group's live voice bar docks inside it) */
    val visibleChat = MutableStateFlow<String?>(null)

    /** set by MessagingService: shows a notification for an incoming message */
    var notifier: ((chat: String, title: String, text: String) -> Unit)? = null

    private var secrets: Secrets? = null
    private var api: Api? = null
    private var ws: WebSocketClient? = null
    private var wsThread: Thread? = null
    private var stopped = true
    private var reconnectDelay = 1L
    private var contactsKnown = false
    private var contactsLoaded = false
    private var backupJob: Job? = null
    private var pingJob: Job? = null
    @Volatile var appVisible = true
        private set

    /** 1.9.21: the app came to the screen or left it (ping interval). On return, a quick check that the link is alive. */
    fun setVisible(v: Boolean) {
        appVisible = v
        if (v) scope.launch { runCatching { ws?.send("{\"t\":\"ping\"}") } }
    }
    private val lastResync = mutableMapOf<String, Long>()
    // 1.9.17 automatic session repair (Signal/WhatsApp-style retry)
    private val seenIds: ArrayDeque<String> by lazy {
        ArrayDeque((store.read("seen.json") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList())
    }
    private val pendingRetry = mutableMapOf<String, MutableMap<String, Int>>()   // peer -> server id -> asks sent
    private val lastRetryAsk = mutableMapOf<String, Long>()
    private val retryJobs = mutableMapOf<String, Job>()
    private val resend by lazy { ResendCache(store) }

    init {
        DiagLog.init(context); CrashLog.init(context)
        // 1.9.22: storage moved to a database; data from the old storage is not carried over, so its media goes too.
        // Streamed-download leftovers from an interrupted run are removed.
        if (store.legacyRemoved) runCatching { MediaFiles.wipe(context) }
        runCatching { MediaFiles.dir(context).listFiles()?.filter { it.name.startsWith(".dl-") }?.forEach { it.delete() } }
        Api.deviceHash = runCatching { DeviceId.hash(context) }.getOrNull()
        val s = store.readObject("secrets.json")?.let(Secrets::from)
        if (s != null) {
            secrets = s
            api = Api(s.serverURL, s.token)
            contacts.value = store.readObject("contacts.json")?.let { o ->
                fun l(k: String) = (o[k] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()
                ContactsState(l("contacts"), l("incoming"), l("outgoing"), l("blocked"))
            } ?: ContactsState()
            profiles.value = (store.readObject("profiles.json") ?: JsonObject(emptyMap()))
                .mapNotNull { (k, v) -> Profile.from(v as? JsonObject)?.let { k to it } }.toMap()
            groups.value = GroupInfo.mapFrom(store.readObject("groups.json"))
            lists.value = BroadcastList.mapFrom(store.readObject("lists.json"))
            me.value = s.username
            signedIn.value = true
            // 1.9.20: the large files load on the worker thread, first in its queue, so the first screen draws right away;
            // nothing is saved until they are in memory
            scope.launch {
                val loaded = migrateAttachments(Conversation.mapFrom(store.readChats()))
                savedChats.putAll(loaded)
                chats.value = loaded + chats.value
                statuses.value = StatusItem.listFrom(runCatching { store.read("statuses.json") }.getOrNull())
                calls.log.value = CallRecord.listFrom(runCatching { store.read("calls.json") }.getOrNull())
                stateLoaded = true
            }
        } else stateLoaded = true
    }

    val loginName: String? get() = secrets?.let { it.loginName ?: it.username }
    /** 1.8.2 (iOS suggestSeparateHandle): nudge once when the public handle equals the login name */
    val suggestSeparateHandle: Boolean get() = secrets?.let { s -> !uiPrefs.getBoolean("handlePromptDismissed", false) && (s.loginName ?: s.username) == s.username } ?: false
    fun dismissHandlePrompt() = uiPrefs.edit().putBoolean("handlePromptDismissed", true).apply()
    val serverUrl: String get() = secrets?.serverURL ?: DEFAULT_SERVER

    // MARK: persistence

    // 1.9.20: writes are batched (one save ~0.4 s after the last change, on the app's worker thread) and only files
    // whose content changed are rewritten. persistNow() is used before anything leaves the phone (send, ack).
    private var persistJob: Job? = null
    private var persistBackup = false

    @Synchronized private fun persist(backup: Boolean = true) {
        if (secrets == null) return
        persistBackup = persistBackup || backup
        if (persistJob?.isActive == true) return
        persistJob = scope.launch { delay(400); persistNow() }
    }

    @Synchronized private fun persistNow(backup: Boolean = false) {
        if (!stateLoaded) { persistBackup = persistBackup || backup; persistJob = scope.launch { delay(400); persistNow() }; return }
        persistJob?.cancel(); persistJob = null
        val s = secrets ?: return
        val b = backup || persistBackup
        persistBackup = false
        // 1.9.17: chats first, then the handled-ids list and the ratchet state (a crash in between replays a message,
        // deduped by cid, instead of losing it)
        saveChats()
        store.writeIfChanged("seen.json", JsonArray(seenIds.map(::JsonPrimitive)))
        store.writeIfChanged("secrets.json", s.toJson())
        store.writeIfChanged("groups.json", GroupInfo.mapTo(groups.value))
        store.writeIfChanged("lists.json", BroadcastList.mapTo(lists.value))
        store.writeIfChanged("statuses.json", StatusItem.listTo(statuses.value))
        if (b) scheduleBackup()
    }

    // 1.9.22: chats are one database row each; only chats whose object changed since the last save are written
    private fun saveChats() {
        val now = chats.value
        val changed = now.filter { (k, v) -> savedChats[k] !== v }
        val removed = savedChats.keys.filter { it !in now }
        store.writeChats(changed.mapValues { it.value.toJson() }, removed)
        savedChats.putAll(changed); removed.forEach { savedChats.remove(it) }
    }

    /** Saves pending changes right away (app going to the background). */
    fun flush() { scope.launch { if (persistJob?.isActive == true) persistNow() } }

    private fun saveContacts() {
        val c = contacts.value
        store.write("contacts.json", buildJsonObject {
            put("contacts", JsonArray(c.contacts.map(::JsonPrimitive))); put("incoming", JsonArray(c.incoming.map(::JsonPrimitive)))
            put("outgoing", JsonArray(c.outgoing.map(::JsonPrimitive))); put("blocked", JsonArray(c.blocked.map(::JsonPrimitive)))
        })
    }

    private fun saveProfiles() = store.write("profiles.json", JsonObject(profiles.value.mapValues { it.value.toJson() }))

    private fun updateChat(chat: String, f: (Conversation) -> Conversation) {
        val m = chats.value.toMutableMap()
        m[chat] = f(m[chat] ?: Conversation(chat))
        chats.value = m
    }

    /** 1.9.14: for the on-device tools (translation, transcript, auto-translate). */
    fun editMessage(chat: String, cid: String, f: (ChatMessage) -> ChatMessage) { updateMessage(chat, cid, f); persist(false) }
    fun editChat(chat: String, f: (Conversation) -> Conversation) { updateChat(chat, f); persist(false) }

    private fun updateMessage(chat: String, cid: String, f: (ChatMessage) -> ChatMessage) {
        val c = chats.value[chat] ?: return
        val i = c.messages.indexOfFirst { it.id == cid }
        if (i < 0) return
        val list = c.messages.toMutableList()
        list[i] = f(list[i])
        updateChat(chat) { it.copy(messages = list) }
    }

    // MARK: keys

    private fun makePreKeys(s: Secrets, count: Long): JsonArray = buildJsonArray {
        repeat(count.toInt()) {
            val id = s.nextPreKeyId
            s.nextPreKeyId += 1
            val priv = X25519.newPrivateKey()
            s.oneTimePreKeys[id] = priv
            add(buildJsonObject { put("id", id); put("pub", Prim.b64(X25519.publicKey(priv))) })
        }
    }

    private fun spkJson(s: Secrets): JsonObject {
        val pub = X25519.publicKey(s.signedPreKeys[s.currentSPK]!!)
        return buildJsonObject { put("id", s.currentSPK); put("pub", Prim.b64(pub)); put("sig", Prim.b64(s.identity.signPreKey(pub))) }
    }

    private suspend fun reachable(): Api? {
        val a = Api(DEFAULT_SERVER, null)
        if (!a.health()) { lastError.value = L.s(R.string.s0528); return null }
        return a
    }

    private suspend fun derive(password: String, salt: ByteArray, iterations: Int) =
        withContext(Dispatchers.Default) { PM1Vault.derive(password, salt, iterations) }

    // MARK: account

    fun signUp(login: String, handle: String, password: String, nickname: String, invite: String = "") = scope.launch {
        lastError.value = null; busy.value = true
        try {
            val client = reachable() ?: return@launch
            val user = handle.lowercase(); val loginName = login.lowercase()
            val salt = Prim.random(16)
            val keys = derive(password, salt, PM1Vault.ITERATIONS)
            val identity = withContext(Dispatchers.Default) { PM1Identity.generate() }
            val s = Secrets(DEFAULT_SERVER, user, "", identity)
            s.vaultKey = keys.vault; s.loginName = loginName
            s.signedPreKeys[1] = X25519.newPrivateKey()
            val pks = withContext(Dispatchers.Default) { makePreKeys(s, PREKEY_BATCH) }
            val rj = client.request("POST", "v1/register", buildJsonObject {
                put("username", user); put("login", loginName); put("registrationId", 0)
                put("identityKey", Prim.b64(identity.blob()))
                put("signedPreKey", spkJson(s)); put("preKeys", pks)
                put("auth", buildJsonObject { put("key", Prim.b64(keys.auth)); put("salt", Prim.b64(salt)); put("iterations", PM1Vault.ITERATIONS) })
                put("keyBlob", Prim.b64(PM1Vault.sealIdentity(identity, keys.vault, user)))
                put("pwPolicy", PasswordPolicy.VERSION)
                if (invite.isNotBlank()) put("invite", invite.trim())
            })
            s.token = rj["token"]?.jsonPrimitive?.content ?: throw ApiException("bad_response", 0)
            s.uid = rj["uid"]?.jsonPrimitive?.contentOrNull
            client.token = s.token
            secrets = s; api = client
            chats.value = emptyMap(); contacts.value = ContactsState(); profiles.value = emptyMap()
            groups.value = emptyMap(); lists.value = emptyMap()
            me.value = user
            persist()
            signedIn.value = true
            connectNow()
            if (nickname.isNotBlank()) saveProfileNow(Profile(name = nickname.trim().take(32)))
        } catch (e: ApiException) {
            lastError.value = e.arabic
        } catch (e: Exception) {
            lastError.value = L.s(R.string.s0650)
        } finally { busy.value = false }
    }

    /**
     * Same identity as on the iPhone (keyBlob opened with the vault key), so contacts see no key-change warning;
     * chats and ratchet sessions come back from the encrypted server backup or a .pmbackup file.
     */
    fun login(login: String, password: String, restoreFile: ByteArray? = null) = scope.launch {
        lastError.value = null; busy.value = true
        try {
            val client = reachable() ?: return@launch
            val loginName = login.lowercase()
            val pj = client.request("POST", "v1/login/params", buildJsonObject { put("login", loginName) })
            val salt = Prim.unb64(pj["salt"]!!.jsonPrimitive.content)
            val iter = pj["iterations"]!!.jsonPrimitive.int
            if (iter < PM1Vault.ITERATIONS || iter > 10_000_000) throw PM1Exception("bad kdf")
            val keys = derive(password, salt, iter)
            val lj = client.request("POST", "v1/login", buildJsonObject { put("login", loginName); put("authKey", Prim.b64(keys.auth)) })
            val token = lj["token"]!!.jsonPrimitive.content
            val user = lj["username"]!!.jsonPrimitive.content
            val identity = try { PM1Vault.openIdentity(Prim.unb64(lj["keyBlob"]!!.jsonPrimitive.content), keys.vault, user) }
                catch (e: PM1Exception) { lastError.value = L.s(R.string.s0559); return@launch }
            client.token = token
            val s = Secrets(DEFAULT_SERVER, user, token, identity)
            s.vaultKey = keys.vault; s.loginName = loginName; s.uid = lj["uid"]?.jsonPrimitive?.contentOrNull

            var backup: BackupPayload? = null
            // 1.9.19: a copy kept when the session was revoked wins over the (older) server backup, same account only
            var usedRescue = false
            if (restoreFile == null) rescueFile().takeIf { it.exists() }?.let { f ->
                backup = runCatching { BackupCodec.unwrapFile(f.readBytes())?.let { (fileUser, sealed) ->
                    runCatching { BackupCodec.open(sealed, keys.vault, user) }.getOrNull() ?: BackupCodec.open(sealed, keys.vault, fileUser) } }.getOrNull()
                usedRescue = backup != null   // kept on failure (e.g. a different account signed in)
            }
            if (backup != null) Log.i("PMRepair", "restore: device copy after revoked session")
            else if (restoreFile != null) {
                val (fileUser, sealed) = BackupCodec.unwrapFile(restoreFile) ?: run { lastError.value = L.s(R.string.s0417); return@launch }
                backup = runCatching { BackupCodec.open(sealed, keys.vault, user) }.getOrNull()
                    ?: runCatching { BackupCodec.open(sealed, keys.vault, fileUser) }.getOrNull()
                if (backup == null) { lastError.value = L.s(R.string.s0557); return@launch }
            } else if (lj["hasBackup"]?.jsonPrimitive?.booleanOrNull == true) {
                backup = runCatching {
                    val blob = Prim.unb64(client.request("GET", "v1/backup")["blob"]!!.jsonPrimitive.content)
                    withContext(Dispatchers.Default) { BackupCodec.open(blob, keys.vault, user) }
                }.getOrNull()
            }
            var restored: Map<String, Conversation> = emptyMap()
            var restoredGroups: Map<String, GroupInfo> = emptyMap()
            var restoredLists: Map<String, BroadcastList> = emptyMap()
            val prof = mutableMapOf<String, Profile>()
            backup?.let { b ->
                restored = b.chats
                // 1.9.17: backup sessions are always older than the peers' live ones (the main cause of «تعذّر فك
                // التشفير»). Start every chat fresh; same identity, so no key-change line.
                Log.i("PMRepair", "restore: dropped ${b.sessions.size} stale sessions")
                s.sessions = mutableMapOf(); s.trusted = b.trusted.toMutableMap()
                s.signedPreKeys = b.signedPreKeys.toMutableMap(); s.oneTimePreKeys = b.oneTimePreKeys.toMutableMap()
                s.profileKey = b.profileKey; s.peerProfileKeys = b.peerProfileKeys.toMutableMap()
                s.groupKeys = GroupSecrets.mapFrom(b.extra["groupKeys"])
                s.makeConcurrent()
                restoredGroups = GroupInfo.mapFrom(b.extra["groups"])
                restoredLists = BroadcastList.mapFrom(b.extra["lists"])
                b.extra["calls"]?.let { e -> calls.log.value = CallRecord.listFrom(e); store.write("calls.json", CallRecord.listTo(calls.log.value)) }
                (b.extra["stickers"] as? JsonObject)?.let { lib -> runCatching { stickers.restore(lib, b.extra["stickerFiles"] as? JsonObject) } }
                s.backupExtra = JsonObject(b.extra - setOf("groups", "groupKeys", "lists", "calls", "stickers", "stickerFiles"))
                b.myProfile?.let { prof[user] = it }
            }
            // fresh prekeys with ids that cannot collide with the old ones (same rule as iOS)
            val base = (System.currentTimeMillis() / 1000) and 0x3FFF_FFFF
            s.currentSPK = base
            s.signedPreKeys[base] = X25519.newPrivateKey()
            s.spkCreated = System.currentTimeMillis()
            s.nextPreKeyId = base
            val pks = withContext(Dispatchers.Default) { makePreKeys(s, PREKEY_BATCH) }
            client.request("PUT", "v1/keys", buildJsonObject { put("preKeys", pks); put("replace", true); put("signedPreKey", spkJson(s)) })
            secrets = s; api = client
            chats.value = restored; profiles.value = prof; contacts.value = ContactsState()
            groups.value = restoredGroups; lists.value = restoredLists
            contactsLoaded = false
            me.value = user
            persistNow(backup = true); saveProfiles()
            if (usedRescue) runCatching { rescueFile().delete() }
            signedIn.value = true
            connectNow()
            refreshContacts()
            for (peer in contacts.value.contacts) if (s.sessions[peer] == null) resync(peer)
        } catch (e: ApiException) {
            if (e.code == "banned") bannedNotice.value = e.arabic   // 2.11: same ban dialog as a live ban
            else lastError.value = if (e.code == "bad_credentials") L.s(R.string.s0200) else e.arabic
        } catch (e: Exception) {
            lastError.value = L.s(R.string.s0650)
        } finally { busy.value = false }
    }

    fun logout(onDone: () -> Unit = {}) = scope.launch {
        uploadBackupNow()
        runCatching { api?.request("POST", "v1/logout") }
        resetLocal(); onMain(onDone)
    }

    fun deleteAccount(onDone: () -> Unit = {}) = scope.launch {
        runCatching { api?.request("DELETE", "v1/account") }
        resetLocal(); onMain(onDone)
    }

    private fun rescueFile() = java.io.File(context.noBackupFilesDir, "rescue.pmbackup")

    /** Writes the device copy atomically and reads it back; false = nothing safe on disk, so local data must stay. */
    private suspend fun writeRescue(): Boolean = runCatching {
        val data = localBackupFile() ?: return false
        val tmp = java.io.File(context.noBackupFilesDir, "rescue.pmbackup.tmp")
        tmp.writeBytes(data)
        if (!tmp.readBytes().contentEquals(data) || !tmp.renameTo(rescueFile())) { tmp.delete(); return false }
        true
    }.getOrDefault(false)

    /** 2.11: the account was banned: its sessions are gone on the server. Sign out here, keeping the encrypted
     *  device copy (as for a revoked session) so a lifted ban + new sign-in brings the chats back. */
    private suspend fun banLogout(msg: String) {
        stopped = true; disconnect()
        if (secrets != null) { writeRescue(); resetLocal(keepMedia = true) }
        bannedNotice.value = msg + "\n" + L.s(R.string.ban_logged_out)
    }

    private fun resetLocal(keepMedia: Boolean = false) {
        if (persistJob?.isActive == true && stateLoaded) persistNow()   // pending changes first (they go into the device copy)
        persistJob?.cancel(); persistJob = null; persistBackup = false; stateLoaded = true
        backupJob?.cancel()
        disconnect()
        store.wipe()
        savedChats.clear()
        if (!keepMedia) { MediaFiles.wipe(context); runCatching { rescueFile().delete() } }
        secrets = null; api = null
        chats.value = emptyMap(); contacts.value = ContactsState(); profiles.value = emptyMap()
        groups.value = emptyMap(); lists.value = emptyMap(); statuses.value = emptyList(); calls.reset()
        me.value = null; contactsLoaded = false; contactsKnown = false
        support.reset()
        signedIn.value = false
    }

    fun handleAvailable(handle: String, result: (Boolean?) -> Unit) = scope.launch {
        val h = handle.lowercase()
        if (!HANDLE_RE.matches(h)) { onMain { result(false) }; return@launch }
        val a = api ?: Api(DEFAULT_SERVER, null)
        val r = runCatching { a.request("GET", "v1/handle/$h")["available"]?.jsonPrimitive?.booleanOrNull }.getOrNull()
        onMain { result(r) }
    }

    // MARK: backup

    private fun scheduleBackup() {
        val s = secrets ?: return
        if (s.vaultKey == null || s.backupOff) return
        backupJob?.cancel()
        backupJob = scope.launch { delay(15_000); uploadBackupNow() }
    }

    private fun makeBackup(): BackupPayload? {
        val s = secrets ?: return null
        val extra = JsonObject(s.backupExtra + mapOf("groups" to GroupInfo.mapTo(groups.value),
            "groupKeys" to GroupSecrets.mapTo(s.groupKeys), "lists" to BroadcastList.mapTo(lists.value),
            "calls" to CallRecord.listTo(calls.log.value),
            // 1.7.6: «ملصقاتي» and saved GIFs, same keys and caps as iOS 2.8 (files as base64 Data)
            "stickers" to stickers.toJson(), "stickerFiles" to stickers.backupFiles()))
        return BackupPayload(chats.value, s.sessions, s.trusted, s.signedPreKeys, s.oneTimePreKeys, s.profileKey,
            s.peerProfileKeys, profiles.value[s.username], extra)
    }

    private fun sealedBackup(): ByteArray? {
        val s = secrets ?: return null
        val key = s.vaultKey ?: return null
        var p = makeBackup() ?: return null
        var sealed = BackupCodec.seal(p, key, s.username)
        while (sealed.size > MAX_BACKUP_BYTES && p.chats.values.any { it.messages.size > 50 }) {
            p = BackupPayload(p.chats.mapValues { (_, c) -> if (c.messages.size > 50) c.copy(messages = c.messages.takeLast(c.messages.size / 2)) else c },
                p.sessions, p.trusted, p.signedPreKeys, p.oneTimePreKeys, p.profileKey, p.peerProfileKeys, p.myProfile, p.extra)
            sealed = BackupCodec.seal(p, key, s.username)
        }
        // 1.7.6: the server takes ≤ 12 MB of base64 (≈ 9 MB sealed); sticker files shrink first, chats stay
        for (budget in intArrayOf(4 * 1024 * 1024, 1024 * 1024, 0)) {
            if (sealed.size <= 8_800_000) break
            p = BackupPayload(p.chats, p.sessions, p.trusted, p.signedPreKeys, p.oneTimePreKeys, p.profileKey, p.peerProfileKeys, p.myProfile,
                JsonObject(p.extra + ("stickerFiles" to stickers.backupFiles(budget))))
            sealed = BackupCodec.seal(p, key, s.username)
        }
        return sealed
    }

    suspend fun uploadBackupNow() {
        val a = api ?: return
        if (secrets?.backupOff == true) return
        try {
            val sealed = withContext(serial) { sealedBackup() } ?: return
            a.request("PUT", "v1/backup", buildJsonObject { put("blob", Prim.b64(sealed)) })
            backupStatus.value = L.s(R.string.s0076) + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        } catch (e: Exception) {
            backupStatus.value = L.s(R.string.s0554)
        }
    }

    /** «.pmbackup» file contents, same format as iOS. */
    suspend fun localBackupFile(): ByteArray? = withContext(serial) {
        val s = secrets ?: return@withContext null
        sealedBackup()?.let { BackupCodec.wrapFile(it, s.username) }
    }

    val backupOn: Boolean get() = secrets?.backupOff != true

    fun setBackup(on: Boolean) = scope.launch {
        secrets?.backupOff = !on; persist(backup = false)
        if (on) uploadBackupNow() else runCatching { api?.request("DELETE", "v1/backup") }
    }

    // MARK: contacts

    suspend fun refreshContacts() {
        val a = api ?: return
        val j = runCatching { a.request("GET", "v1/contacts") }.getOrNull() ?: return
        fun rows(k: String) = (j[k] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        fun names(k: String) = rows(k).mapNotNull { it["username"]?.jsonPrimitive?.contentOrNull }
        val s = secrets ?: return
        // 2.3: follow handle changes by immutable uid
        for (k in listOf("contacts", "outgoing", "blocked")) for (row in rows(k)) {
            val u = row["username"]?.jsonPrimitive?.contentOrNull ?: continue
            val id = row["uid"]?.jsonPrimitive?.contentOrNull ?: continue
            s.peerUids.entries.firstOrNull { it.value == id && it.key != u }?.key?.let { migratePeer(it, u) }
            s.peerUids[u] = id
        }
        val before = contacts.value.contacts.toSet()
        contacts.value = ContactsState(names("contacts"), names("incoming"), names("outgoing"), names("blocked"))
        contactsKnown = true
        saveContacts()
        val now = contacts.value.contacts.toSet()
        contactsChanged(removed = before - now, initial = !contactsLoaded)
        contactsLoaded = true
        persist(backup = false)
    }

    enum class ContactAction { request, accept, reject, cancel, remove, block, unblock }

    fun contact(action: ContactAction, username: String, result: (String?) -> Unit = {}) = scope.launch {
        val a = api ?: run { onMain { result(L.s(R.string.s0773)) }; return@launch }
        val user = username.lowercase().trim().removePrefix("@")
        try {
            a.request("POST", "v1/contacts/${action.name}", buildJsonObject { put("username", user) })
            if ((action == ContactAction.remove || action == ContactAction.block) && secrets?.profileKey != null) rotateProfileKey(user)
            refreshContacts()
            onMain { result(null) }
        } catch (e: ApiException) {
            onMain { result(e.arabic) }
        }
    }

    fun isContact(peer: String) = contacts.value.contacts.contains(peer)

    private fun migratePeer(old: String, new: String) {
        val s = secrets ?: return
        if (old == new) return
        val m = chats.value.toMutableMap()
        m.remove(old)?.let { c ->
            val merged = (m[new]?.messages ?: emptyList()) + c.messages
            m[new] = c.copy(peer = new, messages = merged.sortedBy { it.date })
        }
        chats.value = m
        fun <V> MutableMap<String, V>.move() { remove(old)?.let { this[new] = it } }
        s.sessions.move(); s.trusted.move(); s.peerProfileKeys.move(); s.peerUids.move()
        if (s.profileKeySentTo.remove(old)) s.profileKeySentTo.add(new)
        profiles.value = profiles.value.toMutableMap().apply { move() }
        saveProfiles()
        if (activePeer == old) activePeer = new
        persist()
        scope.launch { fetchProfile(new) }
    }

    // MARK: profiles (2.2)

    fun displayName(peer: String): String {
        val p = profiles.value[peer]?.name?.trim()
        return if ((isContact(peer) || peer == me.value) && !p.isNullOrEmpty()) p else peer
    }

    fun profile(peer: String): Profile? = if (isContact(peer) || peer == me.value) profiles.value[peer] else null

    fun saveProfile(p: Profile, result: (String?) -> Unit) = scope.launch { val r = saveProfileNow(p); onMain { result(r) } }

    fun reloadContacts() = scope.launch { refreshContacts() }

    private suspend fun onMain(f: () -> Unit) = withContext(Dispatchers.Main) { f() }

    private suspend fun saveProfileNow(p: Profile): String? {
        val s = secrets ?: return L.s(R.string.s0773)
        val a = api ?: return L.s(R.string.s0773)
        val clean = Profile(p.name.trim().take(32), p.status.trim().take(140), p.photo)
        if (NameFilter.textBad(clean.name) || NameFilter.textBad(clean.status)) return L.s(R.string.text_bad)   // 1.10
        if (s.profileKey == null) { s.profileKey = Prim.random(32); s.profileKeySentTo.clear(); persist(false) }
        try {
            a.putRaw("v1/profile", ProfileSeal.seal(s.profileKey!!, s.username, clean.toJson().toString().toByteArray()))
        } catch (e: ApiException) { return e.arabic }
        profiles.value = profiles.value + (s.username to clean)
        saveProfiles(); scheduleBackup()
        for (c in contacts.value.contacts) sendProfileKey(c)
        return null
    }

    private suspend fun sendProfileKey(peer: String) {
        val k = secrets?.profileKey ?: return
        runCatching {
            encryptAndSend(peer, buildJsonObject { put("kind", "profileKey"); put("key", Prim.b64(k)); put("v", 1) })
            secrets?.profileKeySentTo?.add(peer); persist(false)
        }
    }

    private suspend fun rotateProfileKey(dropping: String) {
        val s = secrets ?: return
        s.profileKey = Prim.random(32)
        s.peerProfileKeys.remove(dropping); s.profileKeySentTo.clear()
        profiles.value = profiles.value - dropping
        persist(false); saveProfiles()
        val mine = profiles.value[s.username] ?: Profile()
        runCatching { api?.putRaw("v1/profile", ProfileSeal.seal(s.profileKey!!, s.username, mine.toJson().toString().toByteArray())) }
        for (c in contacts.value.contacts) if (c != dropping) sendProfileKey(c)
    }

    private fun handleProfileKey(p: JsonObject, from: String) {
        if (contacts.value.blocked.contains(from)) return
        val k = p["key"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Prim.unb64(it) }.getOrNull() } ?: return
        if (k.size != 32) return
        secrets?.peerProfileKeys?.set(from, k)
        persist(false)
        scope.launch { fetchProfile(from) }
    }

    suspend fun fetchProfile(peer: String) {
        val a = api ?: return
        val key = secrets?.peerProfileKeys?.get(peer) ?: return
        try {
            val blob = a.getRaw("v1/profile/$peer", 20_000)
            val o = Json.parseToJsonElement(String(ProfileSeal.open(key, peer, blob))).jsonObject
            Profile.from(o)?.let { profiles.value = profiles.value + (peer to it); saveProfiles() }
        } catch (e: ApiException) {
            if (e.status == 404 && profiles.value.containsKey(peer)) { profiles.value = profiles.value - peer; saveProfiles() }
        } catch (_: Exception) {}
    }

    private suspend fun contactsChanged(removed: Set<String>, initial: Boolean) {
        val s = secrets ?: return
        for (u in removed) { s.peerProfileKeys.remove(u); s.profileKeySentTo.remove(u); profiles.value = profiles.value - u }
        if (removed.isNotEmpty()) { persist(false); saveProfiles() }
        if (s.profileKey != null) for (u in contacts.value.contacts) if (u !in s.profileKeySentTo) sendProfileKey(u)
        if (initial) for (u in contacts.value.contacts) if (s.peerProfileKeys[u] != null) fetchProfile(u)
    }

    // MARK: connection

    fun connect() { scope.launch { connectNow() } }

    private fun connectNow() {
        val a = api ?: return
        val token = a.token ?: return
        if (ws != null) return
        stopped = false
        val client = WebSocketClient(a.webSocketUrl(), token,
            onText = { text -> lastRxAt = System.currentTimeMillis(); scope.launch { connected.value = true; reconnectDelay = 1; handleFrame(text) } },
            onClosed = { err -> scope.launch { onSocketClosed(err) } })
        ws = client
        wsThread = Thread({ client.run() }, "pm-ws").apply { isDaemon = true; start() }
        pingJob?.cancel()
        lastRxAt = System.currentTimeMillis()
        pingJob = scope.launch {
            while (isActive) {
                // 1.9.21: 30 s while the app is on screen, 50 s in the background (server idle limit is 120 s)
                val every = if (appVisible) 30_000L else 50_000L
                delay(every)
                // 1.6.2: a half-dead TCP connection (network switch, NAT timeout) never errors on read, so the app looked
                // connected but received nothing. The server answers every ping with a pong: no frame for 2.5 intervals = dead.
                if (ws === client && System.currentTimeMillis() - lastRxAt > every * 5 / 2) { withContext(Dispatchers.IO) { runCatching { client.close() } }; return@launch }
                runCatching { ws?.send("{\"t\":\"ping\"}") }
            }
        }
        scope.launch { maintainKeys() }
    }

    @Volatile private var lastRxAt = 0L

    private suspend fun onSocketClosed(err: Throwable?) {
        ws = null; connected.value = false
        if (stopped) return
        // 1.7: one device per account. 4002 = a newer login replaced this device; 401 = its token was revoked.
        if (err?.message == "replaced") {
            stopped = true
            resetLocal(); signedInElsewhere.value = true
            lastError.value = L.s(R.string.s0597); return
        }
        // 1.9.19: a revoked token (401) no longer destroys local history. An encrypted copy (same vault key as the
        // server backup) is kept on this device and restored automatically at the next sign-in; media stay too.
        if (err?.message == "unauthorized") {
            stopped = true
            scope.launch {
                // the local store is only cleared once a verified copy exists
                if (writeRescue()) resetLocal(keepMedia = true)   // otherwise everything stays as it is
                signedInElsewhere.value = true
                lastError.value = "انتهت جلسة الدخول. سجّل دخولك من جديد وترجع محادثاتك."
            }
            return
        }
        // 1.8: suspended or banned: stop retrying (the session is kept) and ask the server why
        if (err?.message == "blocked") { stopped = true; support.checkAccount(); return }
        DiagLog.add("ws closed ${err?.message ?: ""}")
        val d = reconnectDelay
        reconnectDelay = minOf(reconnectDelay * 2, 30)
        delay(d * 1000)
        if (!stopped) connectNow()
    }

    /** Network came back: retry now instead of waiting for the backoff. */
    fun networkAvailable() = scope.launch { if (!stopped && ws == null) { reconnectDelay = 1; connectNow() } }

    fun disconnect() {
        stopped = true
        pingJob?.cancel()
        ws?.close(); ws = null
        connected.value = false
    }

    private suspend fun sendFrame(o: JsonObject) {
        val c = ws ?: throw ApiException("disconnected", 0)
        withContext(Dispatchers.IO) { c.send(o.toString()) }
    }

    private suspend fun maintainKeys() {
        val a = api ?: return
        val s = secrets ?: return
        try {
            if (a.preKeyCount() < PREKEY_LOW) {
                val pks = withContext(Dispatchers.Default) { makePreKeys(s, PREKEY_BATCH) }
                persistNow()   // private halves on disk before the public ones are published
                a.request("PUT", "v1/keys", buildJsonObject { put("preKeys", pks) })
            }
            if (System.currentTimeMillis() - s.spkCreated > 7 * 24 * 3600_000L) {
                val newId = (s.currentSPK + 1) and 0xFFFFFFFFL
                s.signedPreKeys[newId] = X25519.newPrivateKey()
                s.currentSPK = newId; s.spkCreated = System.currentTimeMillis()
                s.signedPreKeys.keys.retainAll { it >= newId - 1 }
                persistNow()
                a.request("PUT", "v1/keys", buildJsonObject { put("signedPreKey", spkJson(s)) })
            }
            persist()
        } catch (e: ApiException) {
            if (e.code == "unauthorized") { if (writeRescue()) resetLocal(keepMedia = true) else { stopped = true; disconnect() }; lastError.value = L.s(R.string.s0445) }
        }
    }

    // MARK: incoming

    private suspend fun handleFrame(text: String) {
        val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (o["t"]?.jsonPrimitive?.contentOrNull) {
            "msg" -> handleMessage(o)
            "hello" -> { refreshContacts(); refreshGroups(); flushQueued(); purgeStatuses(); fetchPendingStatuses()
                support.fetchNotices(); support.checkAccount() }
            "notice" -> support.fetchNotices()
            "account" -> when (o["event"]?.jsonPrimitive?.contentOrNull) {
                "must_rename" -> support.mustRename.value = true
                "restrictions" -> support.setRestrictions(o["restrictions"] as? JsonObject)
                else -> {}
            }
            "group" -> handleGroupPush(o)
            "sent" -> noteSent(o)
            "error" -> {
                val parts = o["ref"]?.jsonPrimitive?.contentOrNull?.split("|", limit = 3)
                if (parts != null && parts.size == 3 && parts[0] == "m") {
                    updateMessage(parts[1], parts[2]) { if (it.status == ChatStatus.read) it else it.copy(status = ChatStatus.failed) }
                    if (o["error"]?.jsonPrimitive?.contentOrNull == "not_contact") appendSystem(parts[1], L.s(R.string.s1074), System.currentTimeMillis())
                    if (o["error"]?.jsonPrimitive?.contentOrNull == "restricted")
                        appendSystem(parts[1], SupportText.restricted(o["action"]?.jsonPrimitive?.contentOrNull ?: "", null), System.currentTimeMillis())
                    persist(false)
                }
            }
            "contact" -> {
                val ev = o["event"]?.jsonPrimitive?.contentOrNull
                val old = o["old"]?.jsonPrimitive?.contentOrNull
                val new = o["username"]?.jsonPrimitive?.contentOrNull
                if (ev == "renamed" && old != null && new != null) migratePeer(old, new)
                refreshContacts()
                if (ev == "request" && new != null) notifier?.invoke("contacts", L.s(R.string.s0750), L.s(R.string.s0024, new))
            }
            "relay" -> handleRelay(o)          // 1.8: typing
            "presence" -> handlePresence(o)    // 1.8: last seen / online
            "vchat" -> applyVoiceState(o)      // 1.9.23: group voice chat
            else -> {}
        }
    }

    private class SessionRace : Exception()

    private suspend fun handleMessage(m: JsonObject) {
        val s = secrets ?: return
        val id = m["id"]?.jsonPrimitive?.contentOrNull ?: return
        val sender = m["sender"]?.jsonPrimitive?.contentOrNull ?: return
        val type = m["type"]?.jsonPrimitive?.intOrNull ?: return
        val body = m["body"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Prim.unb64(it) }.getOrNull() } ?: return
        val ts = m["ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
        if (type == 4) {
            // 2.4 group message (Sender Key)
            handleGroupWire(body, sender, ts)
            persistNow(backup = true)
            runCatching { sendFrame(buildJsonObject { put("t", "ack"); put("ids", JsonArray(listOf(JsonPrimitive(id)))) }) }
            return
        }
        if (id in seenIds) {
            Log.i("PMRepair", "duplicate delivery skipped")
            runCatching { sendFrame(buildJsonObject { put("t", "ack"); put("ids", JsonArray(listOf(JsonPrimitive(id)))) }) }
            return
        }
        try {
            // 1.9.19: ratchet state changes run one at a time; a new identity is recorded after a successful decrypt
            val plain = peerLock(sender).withLock {
                var wire = body
                var session = s.sessions[sender]
                var newIdentity: ByteArray? = null
                if (type == 3) {
                    val (info, rest) = PM1Session.parsePreKey(body)
                    wire = rest
                    val mine = session
                    if (mine != null && mine.pendingPreKey != null && !(mine.initEK contentEqualsNullable info.ek) && s.username < sender) throw SessionRace()
                    if (!(session?.initEK contentEqualsNullable info.ek)) {
                        val spk = s.signedPreKeys[info.spkId] ?: throw PM1Exception("bad key")
                        val opk = info.opkId?.let { s.oneTimePreKeys[it] }
                        if (info.opkId != null && opk == null) throw PM1Exception("bad key")
                        session = withContext(Dispatchers.Default) { PM1Session.respond(s.identity, spk, opk, info) }
                        newIdentity = info.identity
                    }
                }
                val sess = session ?: throw PM1Exception("bad message")
                val out = withContext(Dispatchers.Default) { sess.decrypt(wire) }
                s.sessions[sender] = sess
                decryptFailures.remove(sender)
                newIdentity?.let { ni ->
                    PM1Session.parsePreKey(body).first.opkId?.let { s.oneTimePreKeys.remove(it) }
                    val known = s.trusted[sender]
                    // 1.7: WhatsApp-style, a changed key is accepted automatically with an info line in the chat
                    if (known != null && !known.contentEquals(ni)) { s.trusted[sender] = ni; noteKeyChanged(sender) }
                    if (s.trusted[sender] == null) s.trusted[sender] = ni
                    checkQRPin(sender, ni)   // 1.9.17
                }
                out
            }
            markSeen(id)
            applyRepaired(plain, sender, ts)
            if (pendingRetry[sender]?.isNotEmpty() == true && System.currentTimeMillis() - (lastRetryAsk[sender] ?: 0L) > 20_000)
                requestRetry(sender, fresh = false)   // session works again, some asks still open (e.g. lost in a race)
        } catch (e: Exception) {
            Log.w("PMRepair", "decrypt failed type $type: ${e.javaClass.simpleName}")
            markSeen(id)
            // 1.9.17: no manual reset. Placeholder + ask the sender to re-encrypt it over a fresh session.
            addWaitingPlaceholder(sender, id, ts)
            pendingRetry.getOrPut(sender) { mutableMapOf() }.putIfAbsent(id, 0)
            if (e is SessionRace) requestRetry(sender, fresh = false)   // ours wins: the ask goes over it, peer adopts it
            else {
                // 1.9.19: one bad message no longer throws away a working session; a second failure in a row does
                val n = (decryptFailures[sender] ?: 0) + 1
                decryptFailures[sender] = n
                if (n >= 2 || s.sessions[sender] == null) { peerLock(sender).withLock { s.sessions.remove(sender) }; decryptFailures.remove(sender); requestRetry(sender, fresh = true) }
                else requestRetry(sender, fresh = false)
            }
        }
        persistNow(backup = true)
        runCatching { sendFrame(buildJsonObject { put("t", "ack"); put("ids", JsonArray(listOf(JsonPrimitive(id)))) }) }
    }

    private infix fun ByteArray?.contentEqualsNullable(o: ByteArray?): Boolean =
        if (this == null || o == null) this == null && o == null else contentEquals(o)

    private fun isAuthor(m: ChatMessage, peer: String, gid: String?) = if (gid == null) !m.outgoing else m.sender == peer

    /** Applies a decrypted payload. `gid` is set for group messages (Sender Key); otherwise it came over 1:1 PM1. */
    private fun apply(payload: ByteArray, peer: String, date: Long, gid: String? = null) {
        val p = runCatching { Json.parseToJsonElement(String(payload)).jsonObject }.getOrNull() ?: return
        val kind = p["kind"]?.jsonPrimitive?.contentOrNull ?: return
        // a group member who is not a contact may only send group key material and receipts over 1:1
        if (gid == null && contactsKnown && !isContact(peer) && kind !in setOf("gkeys", "sync", "read", "retry")) return
        val chat = gid?.let(ChatID::group) ?: peer
        val c = chats.value[chat] ?: Conversation(chat)
        when (kind) {
            "text", "attachment" -> {
                val cid = p["cid"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString()
                if (c.messages.any { it.id == cid }) return
                val att = (p["att"] as? JsonObject)?.let(Attachment::fromWire)
                if (kind == "attachment" && att == null) return
                val text = (p["text"]?.jsonPrimitive?.contentOrNull ?: "").take(if (att != null) 4000 else 10_000)
                val msg = ChatMessage(cid, text, false, date, ChatStatus.received, sender = gid?.let { peer },
                    statusRef = if (gid == null) p["sref"]?.jsonPrimitive?.contentOrNull?.take(120) else null).withAttachment(att)
                    // 1.9.2: the sender's link preview (fetched on their phone); none in a restricted chat
                    .let { m -> if (kind == "text" && !isRestricted(chat)) m.withExtra("link", LinkPreview.fromJson(p["link"])?.toJson()) else m }
                    // 1.9.14: «رد» / «تمت إعادة التوجيه» (stored with the iOS backup keys)
                    .withExtra("reply", ReplyRef.fromWire(p["reply"])?.toStore())
                    .let { m -> if (p["fwd"]?.jsonPrimitive?.booleanOrNull == true) m.withExtra("forwarded", JsonPrimitive(true)) else m }
                val onScreen = activePeer == chat
                updateChat(chat) { it.copy(messages = it.messages + msg, unread = if (onScreen) it.unread else it.unread + 1) }
                if (onScreen) scope.launch { sendRead(chat, listOf(msg)) }
                else if (!isMuted(chat)) {   // 1.8: muted chats stay quiet (same as iOS)
                    val body = if (att != null) attachmentLabel(att.kind) + (if (text.isNotEmpty()) ": $text" else "") else text
                    notifier?.invoke(chat, chatTitle(chat), if (gid != null) displayName(peer) + ": " + body else body)
                }
                if (att != null && att.kind != AttachmentKind.location && att.size <= AUTO_DOWNLOAD_BYTES && shouldAutoDownload(att.kind))
                    scope.launch { downloadAttachment(cid, chat) }
            }
            "profileKey" -> if (gid == null) handleProfileKey(p, peer)
            "gkeys" -> if (gid == null) handleGroupKeys(p, peer)
            "reaction" -> {
                val target = p["target"]?.jsonPrimitive?.contentOrNull ?: return
                val e = p["emoji"]?.jsonPrimitive?.contentOrNull
                updateMessage(chat, target) { it.copy(reaction = if (e.isNullOrEmpty()) null else e.take(4)) }
            }
            "edit" -> {
                // only the original author, within the edit window (+ clock-skew grace)
                val cid = p["cid"]?.jsonPrimitive?.contentOrNull ?: return
                val m = c.messages.firstOrNull { it.id == cid } ?: return
                if (isAuthor(m, peer, gid) && m.deleted != true && date - m.date <= EDIT_WINDOW_MS + CLOCK_GRACE_MS)
                    updateMessage(chat, cid) { it.copy(text = (p["text"]?.jsonPrimitive?.contentOrNull ?: "").take(10_000), edited = true).dropStaleLink() }
            }
            "delete" -> {
                // the author, or a group admin, within 48 h (+ grace)
                val cid = p["cid"]?.jsonPrimitive?.contentOrNull ?: return
                val m = c.messages.firstOrNull { it.id == cid } ?: return
                val admin = gid != null && groups.value[gid]?.isAdmin(peer) == true
                if ((isAuthor(m, peer, gid) || admin) && date - m.date <= DELETE_WINDOW_MS + CLOCK_GRACE_MS) {
                    MediaFiles.delete(context, m.attachment?.localFile)
                    updateMessage(chat, cid) { it.copy(text = "", deleted = true, edited = null, reaction = null,
                        extra = JsonObject(it.extra - setOf("attachment", "game", "attachmentPayload", "link"))) }
                }
            }
            "read" -> {
                if (gid != null) return
                val ids = (p["ids"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet() ?: return
                val g = p["gid"]?.jsonPrimitive?.contentOrNull
                if (g != null) { markReadBy(peer, ids, ChatID.group(g)); return }   // group receipt, sent pairwise to the author
                // a receipt also covers every earlier outgoing message, like iMessage
                val last = c.messages.indexOfLast { it.outgoing && it.id in ids }
                if (last >= 0) {
                    updateChat(peer) { conv ->
                        conv.copy(messages = conv.messages.mapIndexed { i, x -> if (i <= last && x.outgoing && x.status != ChatStatus.failed) x.copy(status = ChatStatus.read) else x })
                    }
                } else {
                    for (l in lists.value.keys) markReadBy(peer, ids, ChatID.list(l))   // a broadcast-list message
                }
            }
            "call" -> if (gid == null) { val pp = p; scope.launch(Dispatchers.Main) { calls.handleSignal(pp, peer) } }
            "status", "statusSeen", "statusDelete" -> if (gid == null) runCatching { handleStatusPayload(kind, p, peer, date) }
            "game" -> handleGamePayload(p, peer, chat, gid, date)
            "vchat" -> if (gid != null) handleVoicePayload(p, peer, gid)
            "retry" -> if (gid == null) handleRetryAsk(p, peer)   // 1.9.17 automatic session repair
            "chatctl" -> if (gid == null) handleChatControl(p, peer, date)   // 1.8: disappearing / restricted (iOS 2.8)
            else -> {}   // sync: not used on Android
        }
    }

    private fun markReadBy(peer: String, ids: Set<String>, chat: String) {
        val c = chats.value[chat] ?: return
        if (c.messages.none { it.outgoing && it.id in ids && peer !in it.readBy }) return
        updateChat(chat) { conv -> conv.copy(messages = conv.messages.map { m ->
            if (m.outgoing && m.id in ids && peer !in m.readBy) m.withExtra("readBy", JsonArray((m.readBy + peer).map { JsonPrimitive(it) })) else m
        }) }
    }

    fun attachmentLabel(k: AttachmentKind) = when (k) {
        AttachmentKind.image -> L.s(R.string.s1107); AttachmentKind.video -> L.s(R.string.s1102); AttachmentKind.voice -> L.s(R.string.s1101)
        AttachmentKind.location -> L.s(R.string.s1106); AttachmentKind.file -> L.s(R.string.s1105)
        AttachmentKind.sticker -> L.s(R.string.s0989); AttachmentKind.gif -> "GIF"
    }

    /** A1 kept incoming attachments as the raw PM1 payload ("attachmentPayload"); turn them into real attachments. */
    private fun migrateAttachments(m: MutableMap<String, Conversation>): MutableMap<String, Conversation> {
        for ((k, c) in m.toMap()) {
            if (c.messages.none { it.extra["attachmentPayload"] != null }) continue
            m[k] = c.copy(messages = c.messages.map { msg ->
                val p = msg.extra["attachmentPayload"] as? JsonObject ?: return@map msg
                val a = (p["att"] as? JsonObject)?.let(Attachment::fromWire)
                msg.copy(extra = JsonObject(msg.extra - "attachmentPayload")).let { if (a != null && msg.attachment == null) it.withAttachment(a) else it }
            })
        }
        return m
    }

    private fun appendSystem(peer: String, text: String, date: Long) =
        updateChat(peer) { it.copy(messages = it.messages + ChatMessage(UUID.randomUUID().toString(), "⚠︎ $text", false, date, ChatStatus.received, system = true)) }

    // MARK: outgoing

    private suspend fun encryptAndSend(peer: String, payload: JsonObject, track: Pair<String, String>? = null) {
        val a = api ?: return
        val s0 = secrets ?: return
        // 1.9.19: the network fetch happens before the lock; the session is re-checked inside it
        val fetched = if (s0.sessions[peer] == null) a.bundle(peer) else null
        val e = peerLock(peer).withLock {
        var s = secrets ?: return
        val sess: PM1Session = s.sessions[peer] ?: run {
            val b = fetched ?: a.bundle(peer)
            s = secrets ?: return
            val ib = Prim.unb64(b["identityKey"]!!.jsonPrimitive.content)
            val spk = b["signedPreKey"]!!.jsonObject
            val known = s.trusted[peer]
            if (known != null && !known.contentEquals(ib)) noteKeyChanged(peer)   // 1.7: auto-accept, never block
            val pk = b["preKey"] as? JsonObject
            val n = withContext(Dispatchers.Default) {
                PM1Session.initiate(s.identity, bundleIdentity = ib, spkId = spk["id"]!!.jsonPrimitive.long,
                    spkPub = Prim.unb64(spk["pub"]!!.jsonPrimitive.content), spkSig = Prim.unb64(spk["sig"]!!.jsonPrimitive.content),
                    opkId = pk?.get("id")?.jsonPrimitive?.long, opkPub = pk?.get("pub")?.jsonPrimitive?.content?.let(Prim::unb64))
            }
            s.trusted[peer] = ib
            checkQRPin(peer, ib)   // 1.9.17
            n
        }
        val enc = withContext(Dispatchers.Default) { sess.encrypt(payload.toString().toByteArray()) }
        s.sessions[peer] = sess
        enc
        }
        val s = secrets ?: s0
        // 1.9.17: a short nonce after the cid so a resend gets its own entry; payload kept on this device only
        val ref = track?.let { "m|${it.first}|${it.second}|${UUID.randomUUID().toString().take(8)}" } ?: UUID.randomUUID().toString()
        resend.put(ref, peer, payload)
        persistNow(backup = true)
        sendFrame(buildJsonObject { put("t", "send"); put("ref", ref); put("to", peer); put("type", e.type); put("body", Prim.b64(e.wire)) })
    }

    // MARK: 1.9.17 automatic session repair

    private fun markSeen(id: String) { seenIds.addLast(id); while (seenIds.size > 3000) seenIds.removeFirst() }

    /** Gray «بانتظار هذه الرسالة…» row standing in for a message that could not be decrypted yet. */
    private fun addWaitingPlaceholder(peer: String, sid: String, date: Long) {
        val pid = "wait|$sid"
        if (chats.value[peer]?.messages?.any { it.id == pid } == true) return
        updateChat(peer) { it.copy(messages = it.messages + ChatMessage(pid, "بانتظار هذه الرسالة…", false, date, ChatStatus.received, system = true)) }
    }

    /** A resend («rt» = original server id) takes the placeholder's place. */
    private fun applyRepaired(plain: ByteArray, peer: String, date: Long) {
        val p = runCatching { Json.parseToJsonElement(String(plain)).jsonObject }.getOrNull()
        val sid = p?.get("rt")?.jsonPrimitive?.contentOrNull ?: return apply(plain, peer, date)
        pendingRetry[peer]?.remove(sid)
        val c = chats.value[peer]
        val i = c?.messages?.indexOfFirst { it.id == "wait|$sid" } ?: -1
        if (c == null || i < 0) { Log.i("PMRepair", "resend arrived (no placeholder)"); return apply(plain, peer, date) }
        val whenMs = c.messages[i].date
        updateChat(peer) { it.copy(messages = it.messages.filterNot { m -> m.id == "wait|$sid" }) }
        val before = chats.value[peer]?.messages?.size ?: 0
        apply(plain, peer, whenMs)
        updateChat(peer) { cv ->
            if (cv.messages.size == before + 1 && i < cv.messages.size - 1) {
                val ms = cv.messages.toMutableList(); val m = ms.removeAt(ms.size - 1); ms.add(i, m); cv.copy(messages = ms)
            } else cv
        }
        Log.i("PMRepair", "message restored in place")
    }

    /** Asks the peer to re-send what we could not decrypt. `fresh`: a new session from the peer's public bundle first
     *  (the ask is then a PreKey message: identity, ephemeral key and prekey ids, all public). Batched 1.5 s,
     *  at most one ask per 10 s per contact, each id asked at most 3 times. */
    private fun requestRetry(peer: String, fresh: Boolean) {
        if (retryJobs[peer]?.isActive == true) return
        retryJobs[peer] = scope.launch {
            delay(1500)
            val since = System.currentTimeMillis() - (lastRetryAsk[peer] ?: 0L)
            if (since < 10_000) delay(10_000 - since)
            val open = pendingRetry[peer] ?: mutableMapOf()
            for (sid in open.filterValues { it >= 3 }.keys) {
                open.remove(sid)
                updateMessage(peer, "wait|$sid") { it.copy(text = "تعذّر استلام هذه الرسالة.") }
                Log.w("PMRepair", "gave up on one message after 3 asks")
            }
            if (open.isEmpty()) { persist(); return@launch }
            val ids = open.keys.take(100)
            ids.forEach { open[it] = (open[it] ?: 0) + 1 }
            pendingRetry[peer] = open
            lastRetryAsk[peer] = System.currentTimeMillis()
            // the broken session was already dropped at failure time; one made since (our own send) is new and fine
            Log.i("PMRepair", "asking for ${ids.size} message(s) again (fresh session: $fresh)")
            runCatching { encryptAndSend(peer, buildJsonObject { put("kind", "retry"); put("ids", JsonArray(ids.map(::JsonPrimitive))); put("v", 1) }) }
                .onFailure { Log.w("PMRepair", "ask failed: ${it.javaClass.simpleName}") }
            persist()
        }
    }

    /** The peer could not decrypt some of our messages: re-encrypt the same payloads here and send them over the
     *  session its ask came in on. Max 3 resends per message. */
    private fun handleRetryAsk(p: JsonObject, peer: String) {
        val ids = (p["ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.take(100) ?: return
        Log.i("PMRepair", "peer asked for ${ids.size} message(s)")
        val payloads = ids.mapNotNull { sid -> resend.take(sid, peer).also { if (it == null) Log.i("PMRepair", "one asked message is not resendable") } }
        if (payloads.isEmpty()) return
        scope.launch {
            for (pl in payloads) {
                val track = pl["cid"]?.jsonPrimitive?.contentOrNull?.let { peer to it }
                runCatching { encryptAndSend(peer, pl, track) }
                    .onSuccess { Log.i("PMRepair", "re-sent one message (try ${pl["rtn"]})") }
                    .onFailure { Log.w("PMRepair", "resend failed: ${it.javaClass.simpleName}") }
            }
        }
    }

    private suspend fun resync(peer: String) {
        val t = lastResync[peer]
        if (t != null && System.currentTimeMillis() - t < 60_000) return
        lastResync[peer] = System.currentTimeMillis()
        peerLock(peer).withLock { secrets?.sessions?.remove(peer) }
        runCatching { encryptAndSend(peer, buildJsonObject { put("kind", "sync"); put("v", 1) }) }
    }

    fun send(text: String, chat: String, link: LinkPreview? = null, reply: ReplyRef? = null, forwarded: Boolean = false) = scope.launch {
        val t = text.trim()
        if (t.isEmpty()) return@launch
        val cid = UUID.randomUUID().toString().uppercase()
        // 1.9.2: the preview goes only with a text that still contains its URL, never into a restricted chat
        val lp = link?.takeIf { linkPreviews() && !isRestricted(chat) && t.contains(it.url) }
        updateChat(chat) { it.copy(messages = it.messages + ChatMessage(cid, t, true, System.currentTimeMillis(), ChatStatus.sending).withExtra("link", lp?.toJson())
            .withExtra("reply", reply?.toStore()).withExtra("forwarded", if (forwarded) JsonPrimitive(true) else null)) }
        persist()
        deliver(cid, chat)
    }

    fun retry(cid: String, chat: String) = scope.launch { deliver(cid, chat) }

    private suspend fun deliver(cid: String, chat: String) {
        val m = chats.value[chat]?.messages?.firstOrNull { it.id == cid } ?: return
        if (pendingPrep.containsKey(cid)) { finishOutgoing(cid, chat, retrying = true); return }   // 1.9.13: not prepared yet
        if (m.hasAttachment) { deliverAttachment(cid, chat, null); return }
        if (m.hasGame) { m.game?.let { resendGameInvite(it, chat) }; return }
        var status = ChatStatus.sent
        if (!connected.value) status = ChatStatus.queued
        else try {
            transmit(chat, buildJsonObject { put("kind", "text"); put("text", m.text); put("cid", cid); m.statusRef?.let { put("sref", it) }
                m.extra["link"]?.let { put("link", it) }   // 1.9.2: older apps ignore unknown keys
                m.replyRef?.let { put("reply", it.toWire()) }; if (m.isForwarded) put("fwd", true)   // 1.9.14
                put("v", 1) }, cid)
        } catch (e: Exception) { status = if (connected.value) ChatStatus.failed else ChatStatus.queued }
        updateMessage(chat, cid) { if (it.status == ChatStatus.read) it else it.copy(status = status) }
        persist()
    }

    private suspend fun flushQueued() {
        val pending = chats.value.values.flatMap { c -> c.messages.filter { it.outgoing && (it.status == ChatStatus.queued || it.status == ChatStatus.sending) }.map { c.peer to it } }
            .sortedBy { it.second.date }
        for ((peer, m) in pending) if (connected.value) deliver(m.id, peer)
    }

    private fun noteSent(o: JsonObject) {
        val ref = o["ref"]?.jsonPrimitive?.contentOrNull ?: return
        o["id"]?.jsonPrimitive?.contentOrNull?.let { resend.bind(ref, it) }   // 1.9.17
        if (!ref.startsWith("m|")) return
        val parts = ref.split("|")
        if (parts.size < 3) return
        // 1:1 replies carry "id"; a group fan-out ("gsend") carries "ids"
        val got = (o["ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: listOfNotNull(o["id"]?.jsonPrimitive?.contentOrNull)
        if (got.isEmpty()) return
        updateMessage(parts[1], parts[2]) { msg ->
            val ids = (msg.extra["serverIds"] as? JsonArray ?: JsonArray(emptyList())) + got.map { JsonPrimitive(it) }
            msg.copy(extra = JsonObject(msg.extra + ("serverIds" to JsonArray(ids))))
        }
    }

    fun react(emoji: String?, cid: String, chat: String) = scope.launch {
        updateMessage(chat, cid) { it.copy(reaction = emoji) }
        persist()
        runCatching { transmit(chat, buildJsonObject { put("kind", "reaction"); put("target", cid); put("emoji", emoji ?: ""); put("v", 1) }) }
    }

    fun canEdit(m: ChatMessage) = m.outgoing && m.deleted != true && !m.hasAttachment && !m.hasGame &&
        System.currentTimeMillis() - m.date <= EDIT_WINDOW_MS
    fun canDeleteForEveryone(m: ChatMessage, chat: String): Boolean {
        if (m.deleted == true || m.system == true || System.currentTimeMillis() - m.date > DELETE_WINDOW_MS) return false
        if (m.outgoing) return true
        // group admins may delete anyone's message
        val g = ChatID.gid(chat)?.let { groups.value[it] } ?: return false
        return !g.left && g.isAdmin(me.value ?: "")
    }

    fun edit(cid: String, chat: String, text: String) = scope.launch {
        val t = text.trim(); if (t.isEmpty()) return@launch
        updateMessage(chat, cid) { it.copy(text = t, edited = true).dropStaleLink() }
        persist()
        runCatching { transmit(chat, buildJsonObject { put("kind", "edit"); put("cid", cid); put("text", t); put("v", 1) }) }
    }

    fun deleteForMe(cid: String, chat: String) = scope.launch {
        MediaFiles.delete(context, chats.value[chat]?.messages?.firstOrNull { it.id == cid }?.attachment?.localFile)
        updateChat(chat) { it.copy(messages = it.messages.filterNot { m -> m.id == cid }) }
        persist()
    }

    fun deleteForEveryone(cid: String, chat: String) = scope.launch {
        val m = chats.value[chat]?.messages?.firstOrNull { it.id == cid } ?: return@launch
        (m.extra["serverIds"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { ids ->
            runCatching { sendFrame(buildJsonObject { put("t", "unsend"); put("ids", ids) }) }
        }
        MediaFiles.delete(context, m.attachment?.localFile)
        updateMessage(chat, cid) { it.copy(text = "", deleted = true, edited = null, reaction = null, extra = JsonObject(it.extra - setOf("attachment", "game", "link"))) }
        persist()
        runCatching { transmit(chat, buildJsonObject { put("kind", "delete"); put("cid", cid); put("v", 1) }) }
    }

    fun open(chat: String) = scope.launch {
        activePeer = chat
        visibleChat.value = chat
        watchPresence(chat)
        val unread = chats.value[chat]?.messages?.filter { !it.outgoing && it.status == ChatStatus.received && it.system != true } ?: emptyList()
        updateChat(chat) { c -> c.copy(unread = 0, messages = c.messages.map { if (!it.outgoing && it.status == ChatStatus.received && it.system != true) it.copy(status = ChatStatus.read) else it }) }
        persist()
        if (unread.isNotEmpty()) sendRead(chat, unread)
    }

    fun close(chat: String) {
        if (visibleChat.value == chat) visibleChat.value = null
        if (activePeer == chat) { activePeer = null; watchPresence(null) }
    }

    /** Read receipts: 1:1 as before; in groups, pairwise to each author; none in broadcast lists. */
    private suspend fun sendRead(chat: String, msgs: List<ChatMessage>) {
        if (ChatID.listId(chat) != null) return
        if (!readReceipts()) return   // 1.7: Settings › الخصوصية › إشعارات القراءة
        val gid = ChatID.gid(chat)
        if (gid != null) {
            for ((author, list) in msgs.filter { it.sender != null && it.sender != me.value }.groupBy { it.sender!! })
                runCatching { encryptAndSend(author, buildJsonObject {
                    put("kind", "read"); put("gid", gid); put("ids", JsonArray(list.map { JsonPrimitive(it.id) }))
                }) }
        } else runCatching { encryptAndSend(chat, buildJsonObject { put("kind", "read"); put("ids", JsonArray(msgs.map { JsonPrimitive(it.id) })) }) }
    }

    fun deleteChat(chat: String) = scope.launch {
        chats.value[chat]?.messages?.forEach { MediaFiles.delete(context, it.attachment?.localFile) }
        // 1.7: deleting a 1:1 chat also drops its encryption session; the next message starts a fresh one
        if (ChatID.gid(chat) == null && ChatID.listId(chat) == null) secrets?.sessions?.remove(chat)
        chats.value = chats.value - chat
        // a group we already left: forget it completely; a broadcast list goes with its chat
        ChatID.gid(chat)?.let { g -> if (groups.value[g]?.left != false) { groups.value = groups.value - g; secrets?.groupKeys?.remove(g) } }
        ChatID.listId(chat)?.let { l -> lists.value = lists.value - l }
        persist()
    }

    // MARK: attachments (iOS AppModel+Attachments)

    /** Adds the message right away (from the local copy), then encrypts, uploads and sends the key inside PM1. */
    fun sendAttachment(plain: ByteArray, meta: Attachment, caption: String = "", chat: String, forwarded: Boolean = false) = scope.launch {
        if (plain.size > MAX_ATTACHMENT_BYTES) { lastError.value = L.s(R.string.s0411); return@launch }
        val cid = UUID.randomUUID().toString().uppercase()
        val local = withContext(Dispatchers.IO) { runCatching { MediaFiles.save(context, plain, cid, Attachment.ext(meta.mime, meta.name)) }.getOrNull() }
        val a = meta.copy(size = plain.size, localFile = local)
        val msg = ChatMessage(cid, caption.trim().take(4000), true, System.currentTimeMillis(), ChatStatus.sending).withAttachment(a)
            .withExtra("forwarded", if (forwarded) JsonPrimitive(true) else null)
        updateChat(chat) { it.copy(messages = it.messages + msg) }
        persist()
        deliverAttachment(cid, chat, plain)
    }

    // 1.9.13 WhatsApp-style optimistic send: the bubble is added the moment «إرسال» is tapped (thumbnail, aspect,
    // caption, album) with the ring at 0; preparing (re-encode) + upload run after, in order. The prepare step is kept
    // in memory so a stopped/failed one can be retried; the ring's stop cancels whichever step is running.
    private val pendingPrep = java.util.concurrent.ConcurrentHashMap<String, suspend () -> Pair<ByteArray, Attachment>?>()

    fun placeOutgoing(video: Boolean, w: Int?, h: Int?, thumb: ByteArray?, caption: String, album: String?, chat: String,
                      prep: suspend () -> Pair<ByteArray, Attachment>?): String {
        val cid = UUID.randomUUID().toString().uppercase()
        val a = Attachment(if (video) AttachmentKind.video else AttachmentKind.image, width = w, height = h, thumb = thumb, album = album)
        val msg = ChatMessage(cid, caption.trim().take(4000), true, System.currentTimeMillis(), ChatStatus.sending).withAttachment(a)
        updateChat(chat) { it.copy(messages = it.messages + msg) }
        pendingPrep[cid] = prep
        setProgress(cid, 0.0)
        android.util.Log.i("PMSend", "placed $cid")
        persist()
        return cid
    }

    suspend fun finishOutgoing(cid: String, chat: String, retrying: Boolean = false) {
        val prep = pendingPrep[cid] ?: run { deliverAttachment(cid, chat, null); return }
        if (!retrying && !transfer.value.containsKey(cid)) { setStatus(chat, cid, ChatStatus.failed); return }   // stopped while waiting
        setProgress(cid, 0.0); setStatus(chat, cid, ChatStatus.sending)
        val job = scope.async(Dispatchers.IO) { prep() }
        transferJobs[cid] = job
        val res = try { job.await() } catch (e: Exception) { null } finally { transferJobs.remove(cid) }
        if (res == null || res.first.size > MAX_ATTACHMENT_BYTES) {
            transfer.value = transfer.value - cid; setStatus(chat, cid, ChatStatus.failed); return
        }
        val old = chats.value[chat]?.messages?.firstOrNull { it.id == cid }?.attachment
        val local = withContext(Dispatchers.IO) { runCatching { MediaFiles.save(context, res.first, cid, Attachment.ext(res.second.mime, res.second.name)) }.getOrNull() }
        val a = res.second.copy(size = res.first.size, localFile = local, album = old?.album, thumb = res.second.thumb ?: old?.thumb)
        updateMessage(chat, cid) { it.withAttachment(a) }
        persist()
        deliverAttachment(cid, chat, res.first)
        if (chats.value[chat]?.messages?.firstOrNull { it.id == cid }?.status != ChatStatus.failed) pendingPrep.remove(cid)
        android.util.Log.i("PMSend", "done $cid")
    }

    fun sendLocation(lat: Double, lon: Double, place: String?, chat: String) = scope.launch {
        val a = Attachment(AttachmentKind.location, mime = "application/x-location", lat = lat, lon = lon, place = place?.take(200))
        val cid = UUID.randomUUID().toString().uppercase()
        updateChat(chat) { it.copy(messages = it.messages + ChatMessage(cid, "", true, System.currentTimeMillis(), ChatStatus.sending).withAttachment(a)) }
        persist()
        deliverAttachment(cid, chat, null)
    }

    private suspend fun deliverAttachment(cid: String, chat: String, plain: ByteArray?) {
        val ap = api ?: return
        val m = chats.value[chat]?.messages?.firstOrNull { it.id == cid } ?: return
        var a = m.attachment ?: return
        if (!connected.value) { setStatus(chat, cid, ChatStatus.queued); return }   // sent automatically on reconnect
        setStatus(chat, cid, ChatStatus.sending)
        try {
            if (a.kind != AttachmentKind.location && a.blobId == null) {
                val data = plain ?: withContext(Dispatchers.IO) { MediaFiles.existing(context, a.localFile)?.readBytes() }
                    ?: throw ApiException("no_file", 0)
                val key = Prim.random(32)
                // 1.7.2: ring = encryption (first 5 %) + real upload bytes; stop cancels this job
                setProgress(cid, 0.0)
                val to = recipients(chat); val gid = ChatID.gid(chat)
                val job = scope.async(Dispatchers.IO) {
                    val blob = withContext(Dispatchers.Default) { AttachmentSeal.seal(key, data) }
                    setProgress(cid, 0.05)
                    blob to ap.uploadBlob(blob, to, gid) { f -> if (transfer.value.containsKey(cid)) setProgress(cid, 0.05 + 0.95 * f) }
                }
                transferJobs[cid] = job
                val (blob, id) = try { job.await() } finally { transferJobs.remove(cid); transfer.value = transfer.value - cid }
                a = a.copy(blobId = id, key = key, sha256 = Prim.sha256(blob).toHex())
                updateMessage(chat, cid) { it.withAttachment(a) }
                persist()
            }
            transmit(chat, buildJsonObject {
                put("kind", "attachment"); put("cid", cid); put("text", m.text); put("att", a.wire()); put("v", 1)
                m.replyRef?.let { put("reply", it.toWire()) }; if (m.isForwarded) put("fwd", true)   // 1.9.14
            }, cid)
            setStatus(chat, cid, ChatStatus.sent)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) { setStatus(chat, cid, ChatStatus.failed); return }   // 1.7.2: stopped by the user
            if (!connected.value) { setStatus(chat, cid, ChatStatus.queued); return }
            setStatus(chat, cid, ChatStatus.failed)
            val ae = e as? ApiException
            if (ae != null) lastError.value = if (ae.code == "no_file") L.s(R.string.s0525) else ae.arabic
        }
    }

    private fun setStatus(chat: String, cid: String, st: ChatStatus) {
        updateMessage(chat, cid) { if (it.status == ChatStatus.read) it else it.copy(status = st) }
        persist()
    }

    /** 1.8.2 «التنزيل التلقائي» (iOS AutoDownload): "always" | "wifi" | "never" per kind.
     *  iOS defaults: photos and voice always, video and files on Wi-Fi only. */
    fun autoDownload(key: String): String = uiPrefs.getString(key, null) ?: when (key) { "autoPhoto", "autoVoice" -> "always"; else -> "wifi" }
    fun setAutoDownload(key: String, v: String) = uiPrefs.edit().putString(key, v).apply()
    private fun allowed(key: String) = when (autoDownload(key)) { "always" -> true; "never" -> false; else -> !onCellular() }
    /** «مساحة الوسائط»: bytes of every stored attachment on this device */
    fun mediaBytes(): Long = runCatching { io.github.za7ef.projectm.data.MediaFiles.dir(context).walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)

    private fun shouldAutoDownload(k: AttachmentKind): Boolean = when (k) {
        AttachmentKind.image -> allowed("autoPhoto")
        AttachmentKind.voice -> allowed("autoVoice")
        AttachmentKind.video -> allowed("autoVideo")
        AttachmentKind.file -> allowed("autoFile")
        AttachmentKind.location -> false
        AttachmentKind.sticker -> true            // a few KB, shown without tapping (like WhatsApp / iOS)
        AttachmentKind.gif -> true
    }

    private fun onCellular(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(true)

    fun download(cid: String, chat: String) = scope.launch { if (!pendingPrep.containsKey(cid)) downloadAttachment(cid, chat) }   // 1.9.13: not our own pending bubble

    private suspend fun downloadAttachment(cid: String, chat: String) {
        val ap = api ?: return
        val a = chats.value[chat]?.messages?.firstOrNull { it.id == cid }?.attachment ?: return
        if (MediaFiles.existing(context, a.localFile) != null) return
        val id = a.blobId; val key = a.key; val sha = a.sha256
        if (id == null || key == null || sha == null) {   // 1.9.5: nothing to fetch = unavailable, not an endless spinner
            if (a.failed != true) { updateMessage(chat, cid) { m -> m.attachment?.let { m.withAttachment(it.copy(failed = true)) } ?: m }; persist() }
            return
        }
        if (cid in downloading.value) return
        downloading.value = downloading.value + cid
        setProgress(cid, 0.0)
        try {
            // 1.7.2: real download progress; stop cancels
            // 1.9.22: sealed file streamed to disk, then opened piece by piece into the media file (low memory)
            val sealed = MediaFiles.temp(context); val opened = MediaFiles.temp(context)
            val job = scope.async(Dispatchers.IO) { ap.downloadBlobTo(id, a.size.toLong(), sealed) { f -> if (transfer.value.containsKey(cid)) setProgress(cid, 0.95 * f) } }
            transferJobs[cid] = job
            val name = try {
                // 1.9.5: a small download that hangs gives up after 60 s → retry state
                if (a.kind == AttachmentKind.sticker || a.size < 2_000_000)
                    kotlinx.coroutines.withTimeoutOrNull(60_000) { job.await() } ?: run { job.cancel(); throw java.io.IOException("timeout") }
                else job.await()
                withContext(Dispatchers.IO) {
                    AttachmentSeal.openFile(key, sealed, sha, opened)
                    MediaFiles.saveFile(context, opened, cid, Attachment.ext(a.mime, a.name))
                }
            } finally { sealed.delete(); opened.delete() }
            updateMessage(chat, cid) { m -> m.attachment?.let { m.withAttachment(it.copy(localFile = name, failed = null)) } ?: m }
            persistNow()
            autoSaveIfNeeded(cid, chat)   // iOS 2.8 «حفظ في الصور»
            runCatching { ap.request("POST", "v1/blobs/$id/done") }   // lets the server delete it
            if (a.liveId != null) downloadLive(cid, chat)
        } catch (e: Exception) {
            if (e !is kotlinx.coroutines.CancellationException) {
                updateMessage(chat, cid) { m -> m.attachment?.let { m.withAttachment(it.copy(failed = true)) } ?: m }
                persist()
            }
        } finally {
            downloading.value = downloading.value - cid
            transferJobs.remove(cid); transfer.value = transfer.value - cid
        }
    }

    /** 1.9.5: the Live Photo motion, fetched right after the still (the server deletes blobs once delivered). */
    private suspend fun downloadLive(cid: String, chat: String) {
        val ap = api ?: return
        val a = chats.value[chat]?.messages?.firstOrNull { it.id == cid }?.attachment ?: return
        if (a.liveLocal != null) return
        val id = a.liveId ?: return; val key = a.liveKey ?: return; val sha = a.liveSha ?: return
        runCatching {
            val sealed = MediaFiles.temp(context); val opened = MediaFiles.temp(context)
            val name = try {
                withContext(Dispatchers.IO) {
                    ap.downloadBlobTo(id, a.liveSize.toLong(), sealed)
                    AttachmentSeal.openFile(key, sealed, sha, opened)
                    MediaFiles.saveFile(context, opened, "$cid-live", "mov")
                }
            } finally { sealed.delete(); opened.delete() }
            updateMessage(chat, cid) { m -> m.attachment?.let { m.withAttachment(it.copy(liveLocal = name)) } ?: m }
            persistNow()
            runCatching { ap.request("POST", "v1/blobs/$id/done") }
        }
    }

    fun liveFile(m: ChatMessage): java.io.File? = MediaFiles.existing(context, m.attachment?.liveLocal)

    /** The decrypted file of a message, when it is on this phone. */
    fun localFile(m: ChatMessage): java.io.File? = MediaFiles.existing(context, m.attachment?.localFile)

    // MARK: safety

    fun safetyNumber(peer: String): String? {
        val s = secrets ?: return null
        val their = s.trusted[peer] ?: return null
        return PM1Safety.number(s.identity.blob(), s.username, their, peer)
    }

    /** 1.7: «تغيّر رمز الأمان» line (tap opens the safety number); the new key has to be verified again. */
    private fun noteKeyChanged(peer: String) {
        // 1.9.17: a new key has to be verified again (the flag used to survive the change)
        updateChat(peer) { it.copy(keyChanged = false, extra = it.extra.with("verified", null), messages = it.messages + ChatMessage(UUID.randomUUID().toString(),
            L.s(R.string.s0575, displayName(peer)), false, System.currentTimeMillis(), ChatStatus.read,
            system = true, extra = buildJsonObject { put("keyNote", true) })) }
    }

    /** 1.7: «إعادة ضبط التشفير»: drops the pinned key and the session, then starts a fresh one from the server's bundle. */
    fun resetEncryption(peer: String) = scope.launch {
        peerLock(peer).withLock { secrets?.trusted?.remove(peer); secrets?.sessions?.remove(peer) }
        updateChat(peer) { it.copy(keyChanged = false) }
        persist()
        runCatching { encryptAndSend(peer, buildJsonObject { put("kind", "sync"); put("v", 1) }) }
        updateChat(peer) { it.copy(messages = it.messages + ChatMessage(UUID.randomUUID().toString(), L.s(R.string.s0106), false,
            System.currentTimeMillis(), ChatStatus.read, system = true)) }
        persist()
    }

    /** 1.7: «مسح كل المحادثات» (Settings). */
    fun clearAllChats() = scope.launch {
        chats.value.values.forEach { c -> c.messages.forEach { MediaFiles.delete(context, it.attachment?.localFile) } }
        chats.value = chats.value.mapValues { it.value.copy(messages = emptyList()) }
        persist()
    }

    /** 1.7: set when another device logged into this account (server close 4002 or revoked token). */
    val signedInElsewhere = MutableStateFlow(false)

    fun acceptNewKey(peer: String) = scope.launch {
        peerLock(peer).withLock { secrets?.trusted?.remove(peer); secrets?.sessions?.remove(peer) }
        updateChat(peer) { it.copy(keyChanged = false) }
        persist()
    }

    // MARK: groups (iOS AppModel+Groups, PROTOCOL.md §Groups)

    private fun j(k: String, v: String) = buildJsonObject { put(k, v) }

    /** Sends a payload to any chat: 1:1 over PM1, a group once with our Sender Key, a list 1:1 to each recipient. */
    private suspend fun transmit(chat: String, payload: JsonObject, cid: String? = null) {
        val gid = ChatID.gid(chat)
        val lid = ChatID.listId(chat)
        when {
            gid != null -> groupSend(gid, payload, cid)
            lid != null -> {
                val l = lists.value[lid] ?: throw ApiException("not_found", 0)
                var ok = 0
                for (u in l.members) if (isContact(u)) {
                    if (runCatching { encryptAndSend(u, payload, cid?.let { chat to it }) }.isSuccess) ok += 1
                }
                val kind = payload["kind"]?.jsonPrimitive?.contentOrNull
                if (cid != null && (kind == "text" || kind == "attachment")) updateMessage(chat, cid) { it.withExtra("sentTo", JsonPrimitive(ok)) }
                if (ok == 0) throw ApiException("not_contact", 0)
            }
            else -> encryptAndSend(chat, payload, cid?.let { chat to it })
        }
    }

    private fun recipients(chat: String): List<String> {
        ChatID.gid(chat)?.let { g -> return (groups.value[g]?.members ?: emptyList()).map { it.username }.filter { it != me.value } }
        ChatID.listId(chat)?.let { l -> return (lists.value[l]?.members ?: emptyList()).filter { isContact(it) } }
        return listOf(chat)
    }

    private fun setGroup(gid: String, f: (GroupInfo) -> GroupInfo) {
        val g = groups.value[gid] ?: GroupInfo(gid)
        groups.value = groups.value + (gid to f(g))
    }

    suspend fun refreshGroups() {
        val a = api ?: return
        val rows = runCatching { a.request("GET", "v1/groups") }.getOrNull()?.get("groups") as? JsonArray ?: return
        val seen = HashSet<String>()
        for (e in rows) {
            val row = e as? JsonObject ?: continue
            val gid = row["gid"]?.jsonPrimitive?.contentOrNull ?: continue
            if (gid.length != 32) continue
            seen.add(gid)
            val members = (row["members"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(GroupMember::from) } ?: emptyList()
            val updated = (row["stateUpdated"] as? JsonPrimitive)?.longOrNull ?: 0
            val stale = updated > (groups.value[gid]?.stateUpdated ?: 0)
            setGroup(gid) { it.copy(members = members, adminsOnly = row["adminsOnly"]?.jsonPrimitive?.booleanOrNull ?: false,
                voiceOff = row["voiceOff"]?.jsonPrimitive?.booleanOrNull ?: false, left = false) }
            // 1.9.24: a live space shows on the chats list right away
            if (row["voiceLive"]?.jsonPrimitive?.booleanOrNull == true) {
                if (voiceChats.value[gid]?.get("live")?.jsonPrimitive?.booleanOrNull != true)
                    voiceChats.value = voiceChats.value + (gid to buildJsonObject { put("gid", gid); put("live", true); put("count", row["voiceCount"] ?: JsonPrimitive(0)) })
            } else if (voiceChats.value.containsKey(gid)) voiceChats.value = voiceChats.value - gid
            val chat = ChatID.group(gid)
            if (chats.value[chat] == null) updateChat(chat) { it }
            if (stale && fetchGroupState(gid)) setGroup(gid) { it.copy(stateUpdated = updated) }
        }
        // groups we are no longer in stay as read-only chats
        for ((gid, g) in groups.value) if (gid !in seen && !g.left) { setGroup(gid) { it.copy(left = true) }; secrets?.groupKeys?.remove(gid) }
        persist(false)
    }

    /** Downloads and opens the sealed name/photo. False if we don't hold the group key yet. */
    private suspend fun fetchGroupState(gid: String): Boolean {
        val a = api ?: return false
        val key = secrets?.groupKeys?.get(gid)?.groupKey ?: return false
        return try {
            val blob = a.getRaw("v1/groups/$gid/state", 30_000)
            val st = Json.parseToJsonElement(String(GroupCrypto.openState(blob, key, gid))).jsonObject
            val photo = SwiftJson.data(st["photo"])?.takeIf { it.size <= 1_100_000 }
            setGroup(gid) { it.copy(name = (st["name"]?.jsonPrimitive?.contentOrNull ?: L.s(R.string.s0911)).take(GroupInfo.MAX_NAME),
                photo = photo, about = st["about"]?.jsonPrimitive?.contentOrNull?.take(300)) }
            persist(false)
            true
        } catch (e: Exception) { false }
    }

    private suspend fun putGroupState(gid: String) {
        val a = api ?: return
        val g = groups.value[gid] ?: return
        val key = secrets?.groupKeys?.get(gid)?.groupKey ?: return
        val plain = buildJsonObject {
            put("name", g.name); g.photo?.let { put("photo", SwiftJson.data(it)) }; g.about?.let { put("about", it) }; put("v", 1)
        }.toString().toByteArray()
        a.request("PUT", "v1/groups/$gid/state", j("blob", Prim.b64(GroupCrypto.sealState(plain, key, gid))))
    }

    private fun groupSecrets(gid: String): GroupSecrets = secrets?.groupKeys?.getOrPut(gid) { GroupSecrets() } ?: GroupSecrets()

    /** Creates the group on the server, seals its name/photo and hands every member the keys. Returns the chat id. */
    fun createGroup(name: String, photo: ByteArray?, members: List<String>, result: (String?) -> Unit) = scope.launch {
        val a = api ?: run { onMain { result(null) }; return@launch }
        try {
            val rj = a.request("POST", "v1/groups", buildJsonObject { put("members", JsonArray(members.map { JsonPrimitive(it) })) })
            val gid = rj["gid"]?.jsonPrimitive?.contentOrNull ?: throw ApiException("bad_response", 0)
            val gs = groupSecrets(gid)
            gs.groupKey = Prim.random(32); gs.mine = SenderKey.generate(); gs.sentTo.clear()
            val mine = me.value ?: ""
            groups.value = groups.value + (gid to GroupInfo(gid, name.trim().take(GroupInfo.MAX_NAME).ifEmpty { L.s(R.string.s0911) }, photo,
                members = listOf(GroupMember(mine, true)) + members.map { GroupMember(it, false) }))
            val chat = ChatID.group(gid)
            appendEvent(chat, L.s(R.string.s0101, groups.value[gid]!!.name))
            persist()
            putGroupState(gid)
            distributeKeys(gid, members)
            onMain { result(chat) }
        } catch (e: Exception) {
            lastError.value = (e as? ApiException)?.arabic ?: L.s(R.string.s0513)
            onMain { result(null) }
        }
    }

    fun updateGroup(gid: String, name: String, photo: ByteArray?, about: String?, result: (Boolean) -> Unit = {}) = scope.launch {
        val old = groups.value[gid] ?: return@launch
        setGroup(gid) { it.copy(name = name.trim().take(GroupInfo.MAX_NAME).ifEmpty { L.s(R.string.s0911) }, photo = photo, about = about?.trim()?.take(300)?.ifEmpty { null }) }
        try { putGroupState(gid); persist(); onMain { result(true) } }
        catch (e: Exception) { groups.value = groups.value + (gid to old); lastError.value = (e as? ApiException)?.arabic; onMain { result(false) } }
    }

    private suspend fun groupPost(path: String, body: JsonObject? = null): Boolean = try {
        api?.request("POST", path, body); true
    } catch (e: Exception) { lastError.value = (e as? ApiException)?.arabic ?: L.s(R.string.s0549); false }

    fun addMembers(gid: String, users: List<String>) = scope.launch {
        if (groupPost("v1/groups/$gid/members", buildJsonObject { put("add", JsonArray(users.map { JsonPrimitive(it) })) })) refreshGroups()
    }

    fun removeMember(gid: String, user: String) = scope.launch { groupPost("v1/groups/$gid/remove", j("username", user)) }

    fun setAdmin(gid: String, user: String, on: Boolean) = scope.launch {
        groupPost("v1/groups/$gid/admin", buildJsonObject { put("username", user); put("admin", on) })
    }

    fun setAdminsOnly(gid: String, on: Boolean) = scope.launch {
        if (groupPost("v1/groups/$gid/settings", buildJsonObject { put("adminsOnly", on) })) { setGroup(gid) { it.copy(adminsOnly = on) }; persist(false) }
    }

    fun leaveGroup(gid: String) = scope.launch {
        if (!groupPost("v1/groups/$gid/leave")) return@launch
        setGroup(gid) { it.copy(left = true) }
        secrets?.groupKeys?.remove(gid)
        appendEvent(ChatID.group(gid), L.s(R.string.s0770))
        persist()
    }

    fun canSend(chat: String): Boolean {
        val gid = ChatID.gid(chat) ?: return true
        val g = groups.value[gid] ?: return false
        if (g.left) return false
        return !g.adminsOnly || g.isAdmin(me.value ?: "")
    }

    private suspend fun handleGroupPush(o: JsonObject) {
        val gid = o["gid"]?.jsonPrimitive?.contentOrNull ?: return
        val event = o["event"]?.jsonPrimitive?.contentOrNull ?: return
        val by = o["by"]?.jsonPrimitive?.contentOrNull ?: ""
        val users = (o["users"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        val chat = ChatID.group(gid)
        val mine = me.value ?: ""
        fun who(u: String) = if (u == mine) L.s(R.string.s0099) else displayName(u)
        refreshGroups()
        when (event) {
            "created" -> if (by != mine) {
                appendEvent(chat, L.s(R.string.s0042, who(by)))
                notifier?.invoke(chat, chatTitle(chat), L.s(R.string.s0042, who(by)))
            }
            "added" -> {
                appendEvent(chat, L.s(R.string.s0041, who(by)) + users.joinToString(L.s(R.string.s0064)) { who(it) })
                // new members get our current sender key (and the group key) right away
                if (mine !in users) distributeKeys(gid, users)
            }
            "removed", "left" -> if (mine in users) {
                setGroup(gid) { it.copy(left = true) }
                secrets?.groupKeys?.remove(gid)
                appendEvent(chat, if (event == "left") L.s(R.string.s0770) else L.s(R.string.s0039, who(by)))
            } else {
                appendEvent(chat, if (event == "left") L.s(R.string.s0051, who(users.firstOrNull() ?: "")) else L.s(R.string.s0038, who(by)) + users.joinToString(L.s(R.string.s0064)) { who(it) })
                rotateAfterRemoval(gid, users)
            }
            "promoted" -> appendEvent(chat, L.s(R.string.s0040, who(users.firstOrNull() ?: "")))
            "demoted" -> appendEvent(chat, L.s(R.string.s0056, who(users.firstOrNull() ?: "")))
            "settings" -> if (o["what"]?.jsonPrimitive?.contentOrNull == "voice")
                appendEvent(chat, if (o["voiceOff"]?.jsonPrimitive?.booleanOrNull == true) L.s(R.string.vc_off_off) else L.s(R.string.vc_off_on))
            else appendEvent(chat, if (o["adminsOnly"]?.jsonPrimitive?.booleanOrNull == true) L.s(R.string.s0254) else L.s(R.string.s1078))
            "state" -> fetchGroupState(gid)
        }
        persist()
    }

    /**
     * Someone left or was removed: everyone makes a fresh sender key, and the first admin a fresh group key,
     * so the removed member cannot read anything new.
     */
    private suspend fun rotateAfterRemoval(gid: String, removed: List<String>) {
        val gs = secrets?.groupKeys?.get(gid) ?: return
        val g = groups.value[gid] ?: return
        groupLock(gid).withLock { removed.forEach { gs.peers.remove(it) }; gs.mine = SenderKey.generate(); gs.sentTo.clear() }
        val firstAdmin = g.members.firstOrNull { it.admin }?.username
        if (firstAdmin == me.value) gs.groupKey = Prim.random(32)
        persist(false)
        if (firstAdmin == me.value) runCatching { putGroupState(gid) }
        distributeKeys(gid, g.members.map { it.username }.filter { it != me.value })
    }

    private fun appendEvent(chat: String, text: String) =
        updateChat(chat) { it.copy(messages = it.messages + ChatMessage(UUID.randomUUID().toString().uppercase(), text, false,
            System.currentTimeMillis(), ChatStatus.read, system = true)) }

    /** Sends our sender key (and the group key, if we hold it) to members over 1:1 PM1. */
    private suspend fun distributeKeys(gid: String, users: List<String>) {
        val gs = secrets?.groupKeys?.get(gid) ?: return
        // 1.9.19: a consistent snapshot of our sender key (chain and iteration taken together)
        val p = groupLock(gid).withLock {
            if (gs.mine == null) { gs.mine = SenderKey.generate(); gs.sentTo.clear() }
            val mine = gs.mine ?: return
            buildJsonObject {
                put("kind", "gkeys"); put("gid", gid)
                put("sender", buildJsonObject {
                    put("keyId", mine.keyId); put("chain", Prim.b64(mine.chainKey)); put("iter", mine.iteration); put("sigPub", Prim.b64(mine.sigPub))
                })
                gs.groupKey?.let { put("groupKey", Prim.b64(it)) }
                put("v", 1)
            }
        }
        for (u in users) if (u != me.value) {
            if (runCatching { encryptAndSend(u, p) }.isSuccess && u !in gs.sentTo) gs.sentTo.add(u)
        }
        persist(false)
    }

    private fun handleGroupKeys(p: JsonObject, peer: String) {
        val gid = p["gid"]?.jsonPrimitive?.contentOrNull ?: return
        if (gid.length != 32) return
        groups.value[gid]?.let { if (!it.isMember(peer)) return }
        val gs = groupSecrets(gid)
        (p["sender"] as? JsonObject)?.let { d ->
            val id = (d["keyId"] as? JsonPrimitive)?.longOrNull
            val ck = d["chain"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Prim.unb64(it) }.getOrNull() }
            val iter = (d["iter"] as? JsonPrimitive)?.longOrNull
            val sp = d["sigPub"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Prim.unb64(it) }.getOrNull() }
            if (id != null && ck != null && iter != null && sp != null && ck.size == 32 && sp.size == 32 && gs.peers[peer]?.keyId != id)
                gs.peers[peer] = SenderKey(id, ck, iter, sp)
        }
        // the group key is accepted from an admin, or from any member if we don't have one yet
        val kb = p["groupKey"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Prim.unb64(it) }.getOrNull() }
        if (kb != null && kb.size == 32 && (gs.groupKey == null || groups.value[gid]?.isAdmin(peer) == true)) {
            val changed = !(gs.groupKey?.contentEquals(kb) ?: false)
            gs.groupKey = kb
            if (changed) scope.launch { fetchGroupState(gid) }
        }
        persist(false)
        retryPending(gid, peer)
        if (groups.value[gid] == null) scope.launch { refreshGroups() }
    }

    private suspend fun groupSend(gid: String, payload: JsonObject, cid: String?) {
        val g = groups.value[gid]
        if (g == null || g.left) throw ApiException("not_member", 0)
        val gs = groupSecrets(gid)
        if (gs.mine == null) { gs.mine = SenderKey.generate(); gs.sentTo.clear() }
        // members who don't hold our current key get it first
        val missing = g.members.map { it.username }.filter { it != me.value && it !in gs.sentTo }
        if (missing.isNotEmpty()) distributeKeys(gid, missing)
        val gidBytes = GroupCrypto.hexBytes(gid) ?: throw PM1Exception("bad key")
        val wire = groupLock(gid).withLock {
            val mine = gs.mine ?: throw PM1Exception("bad key")
            withContext(Dispatchers.Default) { GroupCrypto.seal(payload.toString().toByteArray(), gidBytes, mine) }
        }
        persistNow()
        val ref = cid?.let { "m|${ChatID.group(gid)}|$it" } ?: UUID.randomUUID().toString()
        sendFrame(buildJsonObject { put("t", "gsend"); put("ref", ref); put("gid", gid); put("body", Prim.b64(wire)) })
    }

    private suspend fun handleGroupWire(wire: ByteArray, sender: String, date: Long) {
        val h = GroupCrypto.parse(wire) ?: return
        val gid = h.gid.toHex()
        val gs = secrets?.groupKeys?.get(gid)
        val key = gs?.peers?.get(sender)
        if (gs == null || key == null || key.keyId != h.keyId) {
            // the sender's key hasn't arrived yet: keep the message until it does
            val pend = groupSecrets(gid)
            pend.pending.add(PendingGroupWire(sender, wire, date))
            if (pend.pending.size > 200) repeat(pend.pending.size - 200) { pend.pending.removeAt(0) }
            return
        }
        try {
            val plain = groupLock(gid).withLock { withContext(Dispatchers.Default) { GroupCrypto.open(wire, key) } }
            apply(plain, sender, date, gid)
        } catch (e: Exception) {
            appendEvent(ChatID.group(gid), L.s(R.string.s1094, displayName(sender)))
        }
    }

    private fun retryPending(gid: String, sender: String) {
        val gs = secrets?.groupKeys?.get(gid) ?: return
        val mine = gs.pending.filter { it.sender == sender }
        if (mine.isEmpty()) return
        gs.pending.removeAll { it.sender == sender }
        scope.launch { for (p in mine) handleGroupWire(p.wire, p.sender, p.date); persist() }
    }

    // MARK: broadcast lists (local only)

    fun createList(name: String, members: List<String>): String {
        val id = UUID.randomUUID().toString().lowercase()
        val chat = ChatID.list(id)
        scope.launch {
            lists.value = lists.value + (id to BroadcastList(id, name.trim().take(GroupInfo.MAX_NAME).ifEmpty { L.s(R.string.s0709) }, members.take(BroadcastList.MAX_MEMBERS)))
            updateChat(chat) { it }
            persist()
        }
        return chat
    }

    fun updateList(id: String, name: String, members: List<String>) = scope.launch {
        val l = lists.value[id] ?: return@launch
        lists.value = lists.value + (id to l.copy(name = name.trim().take(GroupInfo.MAX_NAME).ifEmpty { l.name }, members = members.take(BroadcastList.MAX_MEMBERS)))
        persist()
    }

    // MARK: names for any chat

    fun chatTitle(chat: String): String {
        ChatID.gid(chat)?.let { return groups.value[it]?.name ?: L.s(R.string.s0911) }
        ChatID.listId(chat)?.let { return lists.value[it]?.name ?: L.s(R.string.s0709) }
        return displayName(chat)
    }

    fun chatSubtitle(chat: String): String {
        ChatID.gid(chat)?.let { g -> val info = groups.value[g] ?: return L.s(R.string.s0911); return if (info.left) L.s(R.string.s0870) else L.p(R.plurals.p_members, info.members.size) }
        ChatID.listId(chat)?.let { return L.s(R.string.s0057, lists.value[it]?.members?.size ?: 0) }
        return "@$chat"
    }

    // MARK: 2.5 statuses «التحديثات» (PROTOCOL.md §Statuses)

    val myStatuses: List<StatusItem> get() = statuses.value.filter { it.owner == me.value && !it.expired }.sortedBy { it.created }

    /** Contacts with live statuses, newest first. `muted` picks the «مكتومة» section. */
    fun statusOwners(muted: Boolean): List<String> {
        val m = statusMuted()
        val live = statuses.value.filter { it.owner != me.value && !it.expired && isContact(it.owner) }
        return live.map { it.owner }.toSet().filter { (it in m) == muted }.sortedByDescending { latestStatus(it) }
    }
    fun statusesOf(owner: String) = statuses.value.filter { it.owner == owner && !it.expired }.sortedBy { it.created }
    fun latestStatus(owner: String) = statusesOf(owner).lastOrNull()?.created ?: 0L
    fun hasUnseenStatus(owner: String) = statusesOf(owner).any { it.seen != true }

    private val uiPrefs get() = context.getSharedPreferences("pm_ui", Context.MODE_PRIVATE)
    // 1.7 Settings (iOS AppSettings)
    fun readReceipts() = uiPrefs.getBoolean("readReceipts", true)
    /** 1.9.2: «معاينة الروابط» (Privacy), on by default. */
    fun linkPreviews() = uiPrefs.getBoolean("linkPreviews", true)
    fun setLinkPreviews(v: Boolean) = uiPrefs.edit().putBoolean("linkPreviews", v).apply()
    fun setReadReceipts(v: Boolean) = uiPrefs.edit().putBoolean("readReceipts", v).apply()
    fun showPreview() = io.github.za7ef.projectm.ui.Appearance.showPreview
    fun setShowPreview(v: Boolean) { io.github.za7ef.projectm.ui.Appearance.updateShowPreview(v); chats.value = chats.value.toMap() }
    fun hideInSwitcher() = uiPrefs.getBoolean("hideInSwitcher", false)
    fun setHideInSwitcher(v: Boolean) { uiPrefs.edit().putBoolean("hideInSwitcher", v).apply(); hideContent.value = v }
    val hideContent = MutableStateFlow(false)
    fun sendOnEnter() = uiPrefs.getBoolean("sendOnEnter", false)
    fun setSendOnEnter(v: Boolean) = uiPrefs.edit().putBoolean("sendOnEnter", v).apply()
    fun statusMuted(): Set<String> = uiPrefs.getStringSet("statusMuted", emptySet())?.toSet() ?: emptySet()
    fun toggleStatusMute(owner: String) {
        val m = statusMuted().toMutableSet(); if (!m.remove(owner)) m.add(owner)
        uiPrefs.edit().putStringSet("statusMuted", m).apply()
        statuses.value = statuses.value.toList()   // refresh observers
    }
    /** contacts who do not see my new statuses («إخفاء عن») */
    fun statusExcept(): Set<String> = uiPrefs.getStringSet("statusExcept", emptySet())?.toSet() ?: emptySet()
    fun setStatusExcept(users: Set<String>) = uiPrefs.edit().putStringSet("statusExcept", users).apply()

    private fun setStatuses(f: (List<StatusItem>) -> List<StatusItem>) { statuses.value = f(statuses.value) }

    fun postTextStatus(text: String, bg: Int, result: (String?) -> Unit) = scope.launch {
        val t = text.trim()
        if (t.isEmpty()) { onMain { result(null) }; return@launch }
        val e = postStatus(StatusKind.text, t, bg, null, null, null)
        onMain { result(e) }
    }

    fun postImageStatus(uri: android.net.Uri, caption: String, result: (String?) -> Unit) = scope.launch {
        val jpeg = withContext(Dispatchers.IO) { MediaPrep.readAll(context, uri)?.let { MediaPrep.image(it, false)?.first } }
        val e = if (jpeg == null) L.s(R.string.s0535) else postStatus(StatusKind.image, caption.trim(), null, null, jpeg, "jpg")
        onMain { result(e) }
    }

    /** Videos are sent as recorded (no transcode on Android yet); over 30 s or 16 MB is refused. */
    fun postVideoStatus(uri: android.net.Uri, caption: String, result: (String?) -> Unit) = scope.launch {
        val dur: Double? = withContext(Dispatchers.IO) {
            runCatching {
                val r = android.media.MediaMetadataRetriever()
                try { r.setDataSource(context, uri); r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() }
                finally { r.release() }
            }.getOrNull()?.let { it / 1000.0 }
        }
        val e = if (dur != null && dur > StatusItem.MAX_VIDEO_SECONDS + 0.5) L.s(R.string.s0401)
        else {
            val data = withContext(Dispatchers.IO) { MediaPrep.readAll(context, uri, StatusItem.MAX_BYTES.toLong()) }
            if (data == null) L.s(R.string.s0536) else postStatus(StatusKind.video, caption.trim(), null, dur, data, "mp4")
        }
        onMain { result(e) }
    }

    private suspend fun postStatus(kind: StatusKind, text: String, bg: Int?, duration: Double?, media: ByteArray?, ext: String?): String? {
        val ap = api ?: return L.s(R.string.s0773)
        if (!connected.value) return L.s(R.string.s0773)
        val except = statusExcept()
        val audience = contacts.value.contacts.filter { it !in except }
        if (audience.isEmpty()) return L.s(R.string.s0833)
        return try {
            val plain = StatusCodec.pack(kind, text, bg, duration, media)
            if (plain.size > StatusItem.MAX_BYTES) return L.s(R.string.s0280)
            val key = Prim.random(32)
            val blob = withContext(Dispatchers.Default) { AttachmentSeal.seal(key, plain) }
            val sha = Prim.sha256(blob).toHex()
            val j = ap.putRaw("v1/statuses?to=" + java.net.URLEncoder.encode(audience.joinToString(","), "UTF-8"), blob)
            val id = j["id"]?.jsonPrimitive?.contentOrNull ?: throw ApiException("bad_response", 200)
            val created = j["created"]?.jsonPrimitive?.doubleOrNull ?: throw ApiException("bad_response", 200)
            val expires = j["expires"]?.jsonPrimitive?.doubleOrNull ?: throw ApiException("bad_response", 200)
            val file = if (media != null && ext != null) withContext(Dispatchers.IO) { MediaFiles.save(context, media, "status-$id", ext) } else null
            val item = StatusItem(id, me.value ?: "", created.toLong(), expires.toLong(), key, sha, kind, text.ifEmpty { null }, bg, file, duration,
                seen = true, audience = audience, viewers = emptyMap())
            setStatuses { it + item }
            persist(false)
            val p = buildJsonObject {
                put("kind", "status"); put("id", id); put("key", Prim.b64(key)); put("sha256", sha)
                put("created", created); put("expires", expires); put("v", 1)
            }
            for (u in audience) runCatching { encryptAndSend(u, p) }
            null
        } catch (e: ApiException) {
            if (e.code == "too_large") L.s(R.string.s0280) else e.arabic
        } catch (e: Exception) {
            L.s(R.string.s0563)
        }
    }

    fun deleteStatus(id: String) = scope.launch {
        val item = statuses.value.firstOrNull { it.id == id && it.owner == me.value } ?: return@launch
        setStatuses { l -> l.filter { it.id != id } }
        MediaFiles.delete(context, item.mediaFile)
        persist(false)
        runCatching { api?.request("DELETE", "v1/statuses/$id") }
        val p = buildJsonObject { put("kind", "statusDelete"); put("id", id); put("v", 1) }
        for (u in item.audience ?: emptyList()) runCatching { encryptAndSend(u, p) }
    }

    private fun handleStatusPayload(kind: String, p: JsonObject, peer: String, date: Long) {
        val id = p["id"]?.jsonPrimitive?.contentOrNull ?: return
        if (id.length != 32 || !id.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) return
        when (kind) {
            "status" -> {
                if (!isContact(peer) || statuses.value.any { it.id == id }) return
                val key = p["key"]?.jsonPrimitive?.contentOrNull?.let { k -> runCatching { Prim.unb64(k) }.getOrNull() } ?: return
                val sha = p["sha256"]?.jsonPrimitive?.contentOrNull ?: return
                if (key.size != 32 || sha.length != 64) return
                val now = System.currentTimeMillis()
                // trust the server's clock but never more than 24 h ahead of now
                val created = p["created"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: date
                val expires = minOf(p["expires"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: (created + DAY_MS), now + DAY_MS)
                if (expires <= now) return
                setStatuses { it + StatusItem(id, peer, minOf(created, now), expires, key, sha) }
                persist(false)
                scope.launch { downloadStatus(id) }
            }
            "statusSeen" -> {
                val s = statuses.value.firstOrNull { it.id == id && it.owner == me.value } ?: return
                if (s.audience?.contains(peer) != true || s.viewers?.containsKey(peer) == true) return
                setStatuses { l -> l.map { if (it.id == id) it.copy(viewers = (it.viewers ?: emptyMap()) + (peer to date)) else it } }
                persist(false)
            }
            "statusDelete" -> {
                val s = statuses.value.firstOrNull { it.id == id && it.owner == peer } ?: return
                MediaFiles.delete(context, s.mediaFile)
                setStatuses { l -> l.filter { it.id != id } }
                persist(false)
            }
        }
    }

    /** Opening a status always downloads it. */
    fun openStatus(id: String) = scope.launch { downloadStatus(id, force = true) }

    /** Text and photos come in at once (photo auto-download rule). */
    private suspend fun downloadStatus(id: String, force: Boolean = false) {
        val ap = api ?: return
        val s = statuses.value.firstOrNull { it.id == id } ?: return
        val tag = "status-$id"
        if (s.ready || tag in downloading.value) return
        if (!force && !shouldAutoDownload(AttachmentKind.image)) return
        downloading.value = downloading.value + tag
        try {
            val blob = ap.getRaw("v1/statuses/$id")
            val plain = withContext(Dispatchers.Default) { AttachmentSeal.open(s.key, blob, s.sha256) }
            val u = StatusCodec.unpack(plain) ?: throw IllegalStateException("bad status")
            var file: String? = null
            val media = u.media
            if (media != null) {
                if (u.kind == StatusKind.image && android.graphics.BitmapFactory.decodeByteArray(media, 0, media.size) == null) throw IllegalStateException("bad image")
                file = withContext(Dispatchers.IO) { MediaFiles.save(context, media, tag, if (u.kind == StatusKind.video) "mp4" else "jpg") }
            }
            setStatuses { l -> l.map { if (it.id == id) it.copy(kind = u.kind, text = u.text, bg = u.bg, duration = u.duration, mediaFile = file, failed = null) else it } }
            persist(false)
        } catch (e: ApiException) {
            // 404: deleted, expired or no longer allowed
            if (e.status == 404) setStatuses { l -> l.filter { it.id != id } }
            else setStatuses { l -> l.map { if (it.id == id) it.copy(failed = true) else it } }
            persist(false)
        } catch (e: Exception) {
            setStatuses { l -> l.map { if (it.id == id) it.copy(failed = true) else it } }
            persist(false)
        } finally {
            downloading.value = downloading.value - tag
        }
    }

    /** Marks a status as seen and tells its owner (Android always sends read receipts, as in its chats). */
    fun markStatusSeen(id: String) {
        val s = statuses.value.firstOrNull { it.id == id } ?: return
        if (s.owner == me.value || s.seen == true) return
        setStatuses { l -> l.map { if (it.id == id) it.copy(seen = true) else it } }
        persist(false)
        scope.launch { runCatching { encryptAndSend(s.owner, buildJsonObject { put("kind", "statusSeen"); put("id", id); put("v", 1) }) } }
    }

    /** A reply goes to the owner's 1:1 chat as a normal text with a short label of the status (sref). */
    fun replyToStatus(item: StatusItem, text: String) = scope.launch {
        val t = text.trim()
        if (t.isEmpty()) return@launch
        val cid = UUID.randomUUID().toString().uppercase()
        val msg = ChatMessage(cid, t, true, System.currentTimeMillis(), ChatStatus.sending, statusRef = StatusItem.label(item))
        updateChat(item.owner) { it.copy(messages = it.messages + msg) }
        persist()
        deliver(cid, item.owner)
    }

    fun statusFile(s: StatusItem): java.io.File? = MediaFiles.existing(context, s.mediaFile)

    /** Drops expired statuses (and those of people who are no longer contacts) with their media. */
    fun purgeStatuses() {
        val gone = statuses.value.filter { it.expired || (it.owner != me.value && contactsLoaded && !isContact(it.owner)) }
        if (gone.isEmpty()) return
        gone.forEach { MediaFiles.delete(context, it.mediaFile) }
        val ids = gone.map { it.id }.toSet()
        setStatuses { l -> l.filter { it.id !in ids } }
        persist(false)
    }

    private suspend fun fetchPendingStatuses() {
        for (s in statuses.value.filter { !it.ready && !it.expired && it.owner != me.value }) downloadStatus(s.id)
    }


    // MARK: 1.8 — iOS parity: presence, typing, password, handle, app lock

    data class PresenceInfo(val online: Boolean = false, val lastSeen: Long? = null, val hidden: Boolean = false)
    val presence = MutableStateFlow<Map<String, PresenceInfo>>(emptyMap())
    /** chat → (sender → shown until ms) */
    val typing = MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())
    private val lastTypingSent = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun typingIndicator() = uiPrefs.getBoolean("typingIndicator", true)
    fun setTypingIndicator(v: Boolean) { uiPrefs.edit().putBoolean("typingIndicator", v).apply(); if (!v) typing.value = emptyMap() }
    fun presenceHidden() = uiPrefs.getBoolean("presenceHidden", false)
    fun setPresenceHidden(v: Boolean) {
        uiPrefs.edit().putBoolean("presenceHidden", v).apply()
        if (v) presence.value = emptyMap()
        scope.launch { runCatching { sendFrame(buildJsonObject { put("t", "presence_cfg"); put("hidden", v) }) }; activePeer?.let { watchPresence(it) } }
    }
    fun appLock() = uiPrefs.getBoolean("appLock", false)
    fun setAppLock(v: Boolean) = uiPrefs.edit().putBoolean("appLock", v).apply()
    fun saveToPhotos() = uiPrefs.getBoolean("saveToPhotos", false)
    fun setSaveToPhotos(v: Boolean) = uiPrefs.edit().putBoolean("saveToPhotos", v).apply()

    /** Watches one contact while their chat is open (null stops). */
    fun watchPresence(chat: String?) = scope.launch {
        val sub: JsonElement = chat?.takeIf { ChatID.gid(it) == null && ChatID.listId(it) == null && isContact(it) }?.let { JsonPrimitive(it) } ?: JsonNull
        runCatching { sendFrame(buildJsonObject { put("t", "presence"); put("sub", sub) }) }
    }

    private fun handlePresence(o: JsonObject) {
        val user = o["user"]?.jsonPrimitive?.contentOrNull ?: return
        val hidden = o["hidden"]?.jsonPrimitive?.booleanOrNull ?: false
        val online = !hidden && (o["online"]?.jsonPrimitive?.booleanOrNull ?: false)
        val ls = if (hidden) null else o["lastSeen"]?.jsonPrimitive?.doubleOrNull?.toLong()
        presence.value = presence.value + (user to PresenceInfo(online, ls, hidden))
    }

    /** «متصل الآن» / «آخر ظهور اليوم 10:45 م» / «آخر ظهور أمس …» / «آخر ظهور 12/3/2026»; empty when unknown or hidden (same as iOS). */
    fun presenceText(peer: String): String {
        if (presenceHidden()) return ""
        val p = presence.value[peer] ?: return ""
        if (p.hidden) return ""
        if (p.online) return L.s(R.string.s0906)
        val d = p.lastSeen ?: return ""
        val loc = io.github.za7ef.projectm.core.L.fmtLocale()
        val time = java.text.SimpleDateFormat("h:mm a", loc).format(java.util.Date(d))
        fun day(t: Long) = java.util.Calendar.getInstance().apply { timeInMillis = t }.let { it.get(java.util.Calendar.YEAR) * 400 + it.get(java.util.Calendar.DAY_OF_YEAR) }
        val today = day(System.currentTimeMillis()); val that = day(d)
        return when {
            that == today -> L.s(R.string.s0072, time)
            that == day(System.currentTimeMillis() - 86_400_000L) -> L.s(R.string.s0071, time)
            else -> L.s(R.string.s0069) + java.text.SimpleDateFormat("d/M/yyyy", loc).format(java.util.Date(d))
        }
    }

    /** 1:1: HKDF over X25519 of the two identity keys; groups: the group key (same as iOS 2.8). */
    private fun typingKey(chat: String): ByteArray? {
        val s = secrets ?: return null
        ChatID.gid(chat)?.let { return s.groupKeys[it]?.groupKey }
        val their = s.trusted[chat]?.takeIf { it.size >= 32 } ?: return null
        val shared = runCatching { X25519.dh(s.identity.dhPriv, their.copyOfRange(0, 32)) }.getOrNull() ?: return null
        return Prim.hkdf(shared, ByteArray(0), "ProjectM_Typing_v1".toByteArray(), 32)
    }

    /** Called as the user types: at most one signal every 3 s per chat. */
    fun userTyping(chat: String) {
        if (!typingIndicator() || !connected.value || ChatID.listId(chat) != null) return
        val now = System.currentTimeMillis()
        if (now - (lastTypingSent[chat] ?: 0L) < 3_000) return
        lastTypingSent[chat] = now
        scope.launch {
            val k = typingKey(chat) ?: return@launch
            val nonce = Prim.random(12)
            val aad = "typing|${me.value}|${now / 1000 / 30}".toByteArray()
            val body = Prim.b64(nonce + Prim.gcmSeal(k, nonce, "1".toByteArray(), aad))
            runCatching {
                val gid = ChatID.gid(chat)
                sendFrame(if (gid != null) buildJsonObject { put("t", "grelay"); put("gid", gid); put("kind", "typing"); put("body", body) }
                          else buildJsonObject { put("t", "relay"); put("to", chat); put("kind", "typing"); put("body", body) })
            }
        }
    }

    private fun handleRelay(o: JsonObject) {
        if (o["kind"]?.jsonPrimitive?.contentOrNull != "typing" || !typingIndicator()) return
        val sender = o["sender"]?.jsonPrimitive?.contentOrNull ?: return
        val body = o["body"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Prim.unb64(it) }.getOrNull() }?.takeIf { it.size > 28 } ?: return
        val chat = o["gid"]?.jsonPrimitive?.contentOrNull?.let(ChatID::group) ?: sender
        val k = typingKey(chat) ?: return
        val slot = System.currentTimeMillis() / 1000 / 30
        val ok = listOf(slot, slot - 1).any { sl -> runCatching { Prim.gcmOpen(k, body.copyOfRange(0, 12), body.copyOfRange(12, body.size), "typing|$sender|$sl".toByteArray()) }.isSuccess }
        if (!ok) return
        val until = System.currentTimeMillis() + 5_000
        typing.value = typing.value + (chat to ((typing.value[chat] ?: emptyMap()) + (sender to until)))
        scope.launch {
            kotlinx.coroutines.delay(5_200)
            val cur = typing.value[chat]?.get(sender)
            if (cur != null && cur <= System.currentTimeMillis()) typing.value = typing.value + (chat to (typing.value[chat]!! - sender))
        }
    }

    /** «يكتب…» for 1:1; «أحمد، سارة يكتب…» in groups; empty otherwise. */
    fun typingText(chat: String, t: Map<String, Map<String, Long>> = typing.value): String {
        val now = System.currentTimeMillis()
        val who = (t[chat] ?: emptyMap()).filter { it.value > now }.keys.sorted()
        if (who.isEmpty()) return ""
        if (ChatID.gid(chat) == null) return L.s(R.string.s1071)
        return who.take(2).joinToString(L.s(R.string.s0064)) { displayName(it) } + (if (who.size > 2) L.s(R.string.s0015) else "") + L.s(R.string.s0016)
    }

    val hasPassword: Boolean get() = secrets?.vaultKey != null

    /** Change the password, or set one (same server call as iOS). Returns an Arabic error or null. */
    suspend fun changePassword(old: String?, new: String): String? {
        val s = secrets ?: return L.s(R.string.s0773)
        val a = api ?: return L.s(R.string.s0773)
        return try {
            var oldAuth: String? = null
            if (old != null && s.vaultKey != null) {
                val pj = a.request("POST", "v1/login/params", buildJsonObject { put("login", s.loginName ?: s.username) })
                val salt = pj["salt"]?.jsonPrimitive?.contentOrNull?.let(Prim::unb64) ?: return L.s(R.string.s0518)
                val iter = pj["iterations"]?.jsonPrimitive?.intOrNull?.takeIf { it in PM1Vault.ITERATIONS..10_000_000 } ?: return L.s(R.string.s0518)
                oldAuth = Prim.b64(derive(old, salt, iter).auth)
            }
            val salt = Prim.random(16)
            val keys = derive(new, salt, PM1Vault.ITERATIONS)
            a.request("PUT", "v1/account/password", buildJsonObject {
                put("auth", buildJsonObject { put("key", Prim.b64(keys.auth)); put("salt", Prim.b64(salt)); put("iterations", PM1Vault.ITERATIONS) })
                put("keyBlob", Prim.b64(PM1Vault.sealIdentity(s.identity, keys.vault, s.username)))
                oldAuth?.let { put("oldAuthKey", it) }
                put("pwPolicy", PasswordPolicy.VERSION)
            })
            s.vaultKey = keys.vault
            persist(false)
            uploadBackupNow()
            null
        } catch (e: ApiException) {
            if (e.code == "bad_credentials") L.s(R.string.s0824) else e.arabic
        }
    }

    /** null = unknown (offline). */
    suspend fun handleAvailable(handle: String): Boolean? {
        val h = handle.lowercase()
        if (!HANDLE_RE.matches(h)) return false
        val a = api ?: return null
        return runCatching { a.request("GET", "v1/handle/$h")["available"]?.jsonPrimitive?.booleanOrNull }.getOrNull()
    }

    /** Next allowed handle change (ms), or null when allowed now. */
    suspend fun nextHandleChange(): Long? {
        val a = api ?: return null
        val j = runCatching { a.request("GET", "v1/account") }.getOrNull() ?: return null
        val ms = j["nextHandleChangeAt"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: return null
        return ms.takeIf { it > System.currentTimeMillis() }
    }

    /** Returns an Arabic error, or null on success (same as iOS changeHandle). */
    suspend fun changeHandle(newHandle: String): String? {
        val s = secrets ?: return L.s(R.string.s0773)
        val a = api ?: return L.s(R.string.s0773)
        val h = newHandle.lowercase()
        if (!HANDLE_RE.matches(h)) return L.s(R.string.s0393)
        if (h == s.username) return null
        val vault = s.vaultKey ?: return L.s(R.string.s0768)
        return try {
            a.request("PUT", "v1/account/handle", buildJsonObject { put("handle", h); put("keyBlob", Prim.b64(PM1Vault.sealIdentity(s.identity, vault, h))) })
            val old = s.username
            if (s.loginName == null) s.loginName = old
            s.username = h
            profiles.value[old]?.let { mine -> profiles.value = profiles.value - old + (h to mine) }
            saveProfiles()
            me.value = h
            persist(false)
            profiles.value[h]?.let { if (s.profileKey != null) saveProfileNow(it) }
            uploadBackupNow()
            support.mustRename.value = false
            null
        } catch (e: ApiException) {
            when (e.code) { "too_soon" -> L.s(R.string.s1076); "username_taken" -> L.s(R.string.s1022); else -> e.arabic }
        }
    }

    /** iOS «مسح المحادثة»: keeps the chat, drops its messages and media. */
    fun clearChat(chat: String) = scope.launch {
        chats.value[chat]?.messages?.forEach { MediaFiles.delete(context, it.attachment?.localFile) }
        updateChat(chat) { it.copy(messages = emptyList(), unread = 0) }
        persist()
    }

    // MARK: 1.8 per-chat settings (same JSON keys as iOS, so they survive the backup both ways)

    private fun JsonObject.with(k: String, v: JsonElement?): JsonObject = JsonObject(if (v == null) this - k else this + (k to v))

    fun isStarred(m: ChatMessage) = (m.extra["starred"] as? JsonPrimitive)?.booleanOrNull == true
    fun toggleStar(chat: String, cid: String) {
        updateMessage(chat, cid) { m -> m.copy(extra = m.extra.with("starred", if (isStarred(m)) null else JsonPrimitive(true))) }
        persist(false)
    }
    fun mutedUntil(chat: String): Long? = chats.value[chat]?.extra?.get("mutedUntil")?.let { SwiftJson.date(it) }
    fun isMuted(chat: String) = (mutedUntil(chat) ?: 0L) > System.currentTimeMillis()
    /** null unmutes; Long.MAX_VALUE = always (Swift Date.distantFuture) */
    fun setMuted(chat: String, until: Long?) {
        val v: JsonElement? = when (until) { null -> null; Long.MAX_VALUE -> JsonPrimitive(63113904000.0); else -> SwiftJson.date(until) }
        updateChat(chat) { it.copy(extra = it.extra.with("mutedUntil", v)) }
        persist(false)
    }
    // MARK: 1.9.17 contact QR (public @handle + fingerprint of the PUBLIC identity key only)
    val qrAdd = MutableStateFlow<Pair<String, String?>?>(null)   // from a scanned code or a projectm://add link
    val showMyQR = MutableStateFlow(false)
    fun myContactLink(): String? { val s = secrets ?: return null; return ContactQRCodec.link(s.username, s.identity.blob()) }
    fun isSelf(u: String) = secrets?.username == u
    fun secretsUsername() = secrets?.username ?: ""

    fun noteQRPin(user: String, fp: String) {
        uiPrefs.edit().putString("qrPin:$user", fp).apply()
        secrets?.trusted?.get(user)?.let { checkQRPin(user, it) }
    }

    /** Match → verified + a note; mismatch → warning line. Called when the person's key becomes known. */
    private fun checkQRPin(peer: String, identity: ByteArray) {
        val fp = uiPrefs.getString("qrPin:$peer", null) ?: return
        uiPrefs.edit().remove("qrPin:$peer").apply()
        val ok = ContactQRCodec.fingerprint(identity) == fp
        Log.i("PMRepair", "qr pin ${if (ok) "matched" else "MISMATCH"}")
        updateChat(peer) { c ->
            c.copy(keyChanged = false, extra = c.extra.with("verified", if (ok) JsonPrimitive(true) else null),
                messages = c.messages + ChatMessage(UUID.randomUUID().toString(),
                    if (ok) "تم التحقق من التشفير عبر رمز QR." else "⚠︎ مفتاح التشفير لا يطابق رمز QR الذي مسحته. تحقّق من رمز الأمان.",
                    false, System.currentTimeMillis(), ChatStatus.read, system = true))
        }
        persist(false)
    }

    fun isVerified(chat: String) = (chats.value[chat]?.extra?.get("verified") as? JsonPrimitive)?.booleanOrNull == true && chats.value[chat]?.keyChanged != true
    fun setVerified(chat: String, v: Boolean) {
        updateChat(chat) { it.copy(extra = it.extra.with("verified", if (v) JsonPrimitive(true) else null)) }
        persist(false)
    }
    /** «سمة الدردشة»: RGBA (0…1) like iOS; null = app colours */
    fun chatColor(chat: String, key: String): androidx.compose.ui.graphics.Color? {
        val o = chats.value[chat]?.extra?.get(key) as? JsonObject ?: return null
        fun d(k: String, def: Double = 0.0) = (o[k] as? JsonPrimitive)?.doubleOrNull ?: def
        return androidx.compose.ui.graphics.Color(d("r").toFloat(), d("g").toFloat(), d("b").toFloat(), d("a", 1.0).toFloat())
    }
    fun setChatColor(chat: String, key: String, c: androidx.compose.ui.graphics.Color?) {
        val v = c?.let { buildJsonObject { put("r", it.red.toDouble()); put("g", it.green.toDouble()); put("b", it.blue.toDouble()); put("a", it.alpha.toDouble()) } }
        updateChat(chat) { it.copy(extra = it.extra.with(key, v)) }
        persist(false)
    }

    // MARK: 1.7.6 wallpapers (iOS Wallpaper JSON: kind none|solid|gradient|photo, colors [RGBA], photoFile, dim)

    val wallpaperTick = MutableStateFlow(0)
    fun defaultWallpaper(): JsonObject? = uiPrefs.getString("wallpaper", null)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
    /** The chat's own wallpaper if set, otherwise the default from المظهر. */
    fun wallpaper(chat: String?): JsonObject? = (chat?.let { chats.value[it]?.extra?.get("wallpaper") as? JsonObject }) ?: defaultWallpaper()
    fun chatHasWallpaper(chat: String) = chats.value[chat]?.extra?.get("wallpaper") is JsonObject
    /** [w] null on a chat = use the default. Old photo files are deleted when nothing uses them. */
    // MARK: «حفظ في الصور» (iOS SaveMedia: conversation "saveMedia" = always | never, missing = app default)
    fun saveMedia(chat: String): String? = (chats.value[chat]?.extra?.get("saveMedia") as? JsonPrimitive)?.contentOrNull
    fun setSaveMedia(chat: String, v: String?) { updateChat(chat) { it.copy(extra = it.extra.with("saveMedia", v?.let { JsonPrimitive(it) })) }; persist(false) }
    private fun autoSaveIfNeeded(cid: String, chat: String) {
        val c = chats.value[chat] ?: return
        if (!canExport(chat)) return
        val on = saveMedia(chat)?.let { it == "always" } ?: saveToPhotos()
        if (!on) return
        val m = c.messages.firstOrNull { it.id == cid } ?: return
        if (m.outgoing) return
        val a = m.attachment ?: return
        if (a.kind != AttachmentKind.image && a.kind != AttachmentKind.video) return
        val f = MediaFiles.existing(context, a.localFile) ?: return
        scope.launch(Dispatchers.IO) {
            io.github.za7ef.projectm.ui.saveToGallery(context, f, a.mime ?: if (a.kind == AttachmentKind.video) "video/mp4" else "image/jpeg", a.kind == AttachmentKind.video)
        }
    }

    fun setWallpaper(chat: String?, w: JsonObject?) {
        val old = if (chat == null) defaultWallpaper() else chats.value[chat]?.extra?.get("wallpaper") as? JsonObject
        if (chat == null) uiPrefs.edit().apply { if (w == null) remove("wallpaper") else putString("wallpaper", w.toString()) }.apply()
        else { updateChat(chat) { it.copy(extra = it.extra.with("wallpaper", w)) }; persist(false) }
        fun photo(o: JsonObject?) = (o?.get("photoFile") as? JsonPrimitive)?.contentOrNull
        photo(old)?.takeIf { it != photo(w) }?.let { f ->
            val used = photo(defaultWallpaper()) == f || chats.value.values.any { photo(it.extra["wallpaper"] as? JsonObject) == f }
            if (!used) MediaFiles.delete(context, f)
        }
        wallpaperTick.value++
    }

    // MARK: 1.8 synced chat controls (iOS AppModel+ChatInfo: end-to-end encrypted «chatctl» payloads, same keys)

    object DisappearTimer {
        val options = listOf(0, 86_400, 604_800, 7_776_000)
        fun title(s: Int?): String = when (s ?: 0) { 86_400 -> L.s(R.string.s0019); 604_800 -> L.s(R.string.s0020); 7_776_000 -> L.s(R.string.s0022); 0 -> L.s(R.string.s0908); else -> L.s(R.string.s0049, maxOf(1, (s ?: 0) / 3600)) }
    }
    private fun convInt(chat: String, k: String) = (chats.value[chat]?.extra?.get(k) as? JsonPrimitive)?.intOrNull
    private fun convBool(chat: String, k: String) = (chats.value[chat]?.extra?.get(k) as? JsonPrimitive)?.booleanOrNull == true
    fun disappear(chat: String): Int = convInt(chat, "disappear") ?: 0
    fun isRestricted(chat: String) = convBool(chat, "restricted")
    fun isLocked(chat: String) = convBool(chat, "locked")
    /** Restricted chats: no save, export, share or forward, on either side. */
    fun canExport(chat: String) = !isRestricted(chat)

    fun setDisappear(seconds: Int, chat: String) = scope.launch {
        if (!ChatID.isDirect(chat)) return@launch
        applyDisappear(seconds, chat, true, System.currentTimeMillis())
        runCatching { encryptAndSend(chat, buildJsonObject { put("kind", "chatctl"); put("disappear", seconds); put("v", 1) }) }
    }
    fun setRestricted(on: Boolean, chat: String) = scope.launch {
        if (!ChatID.isDirect(chat)) return@launch
        applyRestricted(on, chat, true, System.currentTimeMillis())
        runCatching { encryptAndSend(chat, buildJsonObject { put("kind", "chatctl"); put("restrict", on); put("v", 1) }) }
    }
    /** This device only, like iOS (hidden from the list; the toggle is behind the app-lock prompt in the UI). */
    fun setLocked(chat: String, on: Boolean) {
        updateChat(chat) { it.copy(extra = it.extra.with("locked", if (on) JsonPrimitive(true) else null)) }
        persist(false)
    }
    private fun handleChatControl(p: JsonObject, peer: String, date: Long) {
        (p["disappear"] as? JsonPrimitive)?.intOrNull?.let { applyDisappear(it, peer, false, date) }
        (p["restrict"] as? JsonPrimitive)?.booleanOrNull?.let { applyRestricted(it, peer, false, date) }
        if ((p["shot"] as? JsonPrimitive)?.booleanOrNull == true) addNote(peer, L.s(R.string.s0046, displayName(peer)), date)
        persist()
    }
    private fun applyDisappear(seconds: Int, chat: String, byMe: Boolean, date: Long) {
        val s = if (seconds in DisappearTimer.options) seconds else 0
        if (disappear(chat) == s) return
        updateChat(chat) { it.copy(extra = it.extra.with("disappear", if (s == 0) null else JsonPrimitive(s))
            .with("disappearSince", if (s == 0) null else SwiftJson.date(date))) }
        val who = if (byMe) L.s(R.string.s0099) else displayName(chat)
        addNote(chat, if (s == 0) L.s(R.string.s0045, who) else L.s(R.string.s0055, who, DisappearTimer.title(s)), date)
        persist()
    }
    private fun applyRestricted(on: Boolean, chat: String, byMe: Boolean, date: Long) {
        if (isRestricted(chat) == on) return
        updateChat(chat) { it.copy(extra = it.extra.with("restricted", if (on) JsonPrimitive(true) else null)) }
        val who = if (byMe) L.s(R.string.s0099) else displayName(chat)
        addNote(chat, if (on) L.s(R.string.s0054, who) else L.s(R.string.s0044, who), date)
        persist()
    }
    /** A centred system capsule in the chat. */
    private fun addNote(chat: String, text: String, date: Long) {
        updateChat(chat) { it.copy(messages = it.messages + ChatMessage(UUID.randomUUID().toString(), text, false, date, ChatStatus.read, system = true)) }
    }
    private fun msgTtl(m: ChatMessage) = (m.extra["ttl"] as? JsonPrimitive)?.intOrNull
    /** Stamps new messages of chats with a timer, then deletes everything past its time (with its media). Both sides run it. */
    fun purgeExpired() {
        val now = System.currentTimeMillis(); var changed = false
        val m = chats.value.toMutableMap()
        for ((k, c0) in m) {
            var c = c0; var touched = false
            val t = (c.extra["disappear"] as? JsonPrimitive)?.intOrNull ?: 0
            val since = c.extra["disappearSince"]?.let { SwiftJson.date(it) }
            if (t > 0 && since != null && c.messages.any { msgTtl(it) == null && it.date >= since }) {
                c = c.copy(messages = c.messages.map { if (msgTtl(it) == null && it.date >= since) it.copy(extra = it.extra.with("ttl", JsonPrimitive(t))) else it })
                touched = true
            }
            val expired = c.messages.filter { x -> msgTtl(x)?.let { x.date + it * 1000L <= now } ?: false }
            if (expired.isNotEmpty()) {
                expired.forEach { MediaFiles.delete(context, it.attachment?.localFile) }
                val ids = expired.map { it.id }.toSet()
                c = c.copy(messages = c.messages.filter { it.id !in ids }); touched = true
            }
            if (touched) { m[k] = c; changed = true }
        }
        if (changed) { chats.value = m; persist() }
    }
    private var purgeJob: kotlinx.coroutines.Job? = null
    /** Started once the chats are loaded; every 15 s (iOS uses a timer too). */
    fun startPurgeLoop() {
        if (purgeJob?.isActive == true) return
        purgeJob = scope.launch { while (isActive) { runCatching { purgeExpired() }; delay(15_000) } }
    }

    // MARK: games (1.8, port of iOS AppModel+Games.swift; same wire ops and checks)

    val stickers by lazy { StickerStore(context) { d, a, chat -> sendAttachment(d, a, "", chat) }.also { it.onChange = { scheduleBackup() } } }

    val openGame = MutableStateFlow<Pair<String, String>?>(null)   // (game id, chat)
    private val gameOpLimit = 600
    private fun gstr(p: JsonObject, k: String) = (p[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun game(id: String, chat: String): GameSession? = chats.value[chat]?.messages?.firstOrNull { it.id == id }?.game

    private fun gameMsg(m: ChatMessage, s: GameSession) = m.copy(text = "🎮 " + s.kind.title, extra = m.extra.with("game", s.toJson()))

    private fun mutateGame(id: String, chat: String, f: (GameSession) -> GameSession) {
        updateMessage(chat, id) { m -> m.game?.let { gameMsg(m, f(it)) } ?: m }
    }

    private fun sendGame(p: JsonObject, chat: String, cid: String? = null) = scope.launch {
        var st = ChatStatus.sent
        try { transmit(chat, p, cid) } catch (e: Exception) { st = if (connected.value) ChatStatus.failed else ChatStatus.queued }
        if (cid != null) updateMessage(chat, cid) { if (it.status == ChatStatus.sending) it.copy(status = st) else it }
        persist()
    }

    private fun gp(op: String, id: String, more: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("kind", "game"); put("op", op); put("id", id); more(); put("v", 1)
    }

    fun inviteGame(kind: GameKind, chat: String, invitee: String? = null, rematchOf: String? = null) {
        if (ChatID.listId(chat) != null) return
        val me = me.value ?: return
        val id = UUID.randomUUID().toString().uppercase()
        val target = invitee ?: if (ChatID.gid(chat) == null) chat else null
        val s = GameSession(id, kind, me, target, listOf(me), GamePhase.invited)
        updateChat(chat) { it.copy(messages = it.messages + gameMsg(ChatMessage(id, "", true, System.currentTimeMillis(), ChatStatus.sending), s)) }
        if (rematchOf != null) mutateGame(rematchOf, chat) { it.copy(rematch = id) }
        persist()
        sendGame(gp("invite", id) { put("game", kind.name); target?.let { put("to", it) }; rematchOf?.let { put("re", it) } }, chat, id)
    }

    fun acceptGame(id: String, chat: String) {
        val s = game(id, chat) ?: return; val me = me.value
        if (s.phase != GamePhase.invited || s.inviter == me || (s.invitee != null && s.invitee != me)) return
        mutateGame(id, chat) { it.copy(phase = GamePhase.starting) }
        sendGame(gp("accept", id), chat)
    }

    fun declineGame(id: String, chat: String) {
        val s = game(id, chat) ?: return
        if (s.phase != GamePhase.invited || s.inviter == me.value || s.invitee != me.value) return
        mutateGame(id, chat) { it.copy(phase = GamePhase.declined) }
        sendGame(gp("decline", id), chat)
    }

    fun cancelGame(id: String, chat: String) {
        val s = game(id, chat) ?: return
        if (s.inviter != me.value || (s.phase != GamePhase.invited && s.phase != GamePhase.starting)) return
        mutateGame(id, chat) { it.copy(phase = GamePhase.cancelled) }
        sendGame(gp("cancel", id), chat)
    }

    fun playGame(id: String, chat: String, move: String): Boolean {
        val s = game(id, chat) ?: return false
        val mi = s.index(me.value) ?: return false
        if (s.phase != GamePhase.active) return false
        val g = Rules.replay(s.kind, s.moves) ?: return false
        if (g.outcome != null || g.turn != mi || !g.play(move)) return false
        val moves = s.moves + move
        val done = if (g.outcome != null) GamePhase.finished else s.phase
        mutateGame(id, chat) { it.copy(moves = moves, phase = done) }
        persist()
        sendGame(gp("move", id) { put("seq", moves.size); put("move", move) }, chat)
        return true
    }

    fun resignGame(id: String, chat: String) {
        val s = game(id, chat) ?: return
        if (s.phase != GamePhase.active || s.index(me.value) == null) return
        mutateGame(id, chat) { it.copy(phase = GamePhase.finished, resigned = me.value) }
        sendGame(gp("resign", id) { put("seq", s.moves.size) }, chat)
    }

    fun rematchGame(id: String, chat: String) {
        val s = game(id, chat) ?: return
        if (s.phase != GamePhase.finished || s.rematch != null || s.index(me.value) == null) return
        val other = s.players.firstOrNull { it != me.value } ?: return
        inviteGame(s.kind, chat, other, id)
    }

    private fun resendGameInvite(s: GameSession, chat: String) {
        if (s.inviter != me.value || s.phase != GamePhase.invited) { updateMessage(chat, s.id) { it.copy(status = ChatStatus.sent) }; return }
        sendGame(gp("invite", s.id) { put("game", s.kind.name); s.invitee?.let { put("to", it) } }, chat, s.id)
    }

    /** Sent when a game opens: lets the other side catch up on any of our moves it missed. */
    fun syncGame(id: String, chat: String) {
        val s = game(id, chat) ?: return
        if ((s.phase != GamePhase.active && s.phase != GamePhase.finished) || s.index(me.value) == null || s.moves.isEmpty()) return
        if (s.resigned != null && s.resigned == me.value) sendGame(gp("resign", id) { put("moves", JsonArray(s.moves.map(::JsonPrimitive))); put("seq", s.moves.size) }, chat)
        else sendGame(gp("sync", id) { put("moves", JsonArray(s.moves.map(::JsonPrimitive))) }, chat)
    }

    /** Every rule is checked here, so a modified client can't make an illegal move or play out of turn. */
    private fun handleGamePayload(p: JsonObject, peer: String, chat: String, gid: String?, date: Long) {
        val op = gstr(p, "op") ?: return
        val id = gstr(p, "id")?.takeIf { it.length <= 64 } ?: return
        val me = me.value ?: return
        if (op == "invite") {
            val k = GameKind.of(gstr(p, "game")) ?: return
            if (chats.value[chat]?.messages?.any { it.id == id } == true) return
            val to = if (gid == null) me else gstr(p, "to")
            val s = GameSession(id, k, peer, to, listOf(peer), GamePhase.invited)
            val m = gameMsg(ChatMessage(id, "", false, date, ChatStatus.received, sender = if (gid != null) peer else null), s)
            updateChat(chat) { c ->
                var msgs = c.messages + m
                gstr(p, "re")?.let { re -> msgs = msgs.map { x -> val old = x.game; if (x.id == re && old != null && old.index(peer) != null) gameMsg(x, old.copy(rematch = id)) else x } }
                c.copy(messages = msgs, unread = if (activePeer != chat) c.unread + 1 else c.unread)
            }
            persist()
            if (activePeer != chat && !isMuted(chat)) notifier?.invoke(chat, chatTitle(chat), (if (gid != null) displayName(peer) + ": " else "") + "🎮 " + k.title)
            return
        }
        val s = game(id, chat) ?: return
        when (op) {
            "accept" -> {
                if (s.inviter != me || s.phase != GamePhase.invited || peer == me || (s.invitee != null && s.invitee != peer)) return
                val rematch = chats.value[chat]?.messages?.any { it.game?.rematch == id } == true
                val players = if (rematch) listOf(peer, me) else listOf(me, peer)
                mutateGame(id, chat) { it.copy(players = players, phase = GamePhase.active) }
                sendGame(gp("start", id) { put("players", JsonArray(players.map(::JsonPrimitive))) }, chat)
            }
            "start" -> {
                val pl = (p["players"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: return
                if (peer != s.inviter || (s.phase != GamePhase.invited && s.phase != GamePhase.starting) || pl.size != 2 || pl.toSet().size != 2 || peer !in pl) return
                mutateGame(id, chat) { it.copy(players = pl, phase = GamePhase.active) }
            }
            "decline" -> { if (s.inviter == me && s.phase == GamePhase.invited && s.invitee == peer) mutateGame(id, chat) { it.copy(phase = GamePhase.declined) } }
            "cancel" -> { if (peer == s.inviter && (s.phase == GamePhase.invited || s.phase == GamePhase.starting)) mutateGame(id, chat) { it.copy(phase = GamePhase.cancelled) } }
            "move" -> {
                val who = s.index(peer) ?: return
                val mv = gstr(p, "move")?.takeIf { it.length <= 8 } ?: return
                val seq = (p["seq"] as? JsonPrimitive)?.intOrNull ?: return
                if (s.phase != GamePhase.active || seq != s.moves.size + 1 || seq > gameOpLimit) return
                val g = Rules.replay(s.kind, s.moves) ?: return
                if (g.turn != who || !g.play(mv)) return
                val over = g.outcome != null
                mutateGame(id, chat) { it.copy(moves = it.moves + mv, phase = if (over) GamePhase.finished else it.phase) }
            }
            "sync" -> {
                val who = s.index(peer) ?: return
                val list = (p["moves"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: return
                if (s.phase != GamePhase.active || list.size <= s.moves.size || list.size > gameOpLimit || list.take(s.moves.size) != s.moves) return
                val g = Rules.replay(s.kind, s.moves) ?: return
                val added = mutableListOf<String>()
                for (mv in list.drop(s.moves.size)) { if (g.outcome != null || g.turn != who || mv.length > 8 || !g.play(mv)) break; added.add(mv) }
                if (added.isEmpty()) return
                val over = g.outcome != null
                mutateGame(id, chat) { it.copy(moves = it.moves + added, phase = if (over) GamePhase.finished else it.phase) }
            }
            "resign" -> { if (s.phase == GamePhase.active && s.index(peer) != null) mutateGame(id, chat) { it.copy(phase = GamePhase.finished, resigned = peer) } }
        }
        persist()
    }
}
