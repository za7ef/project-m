// Copyright © 2026 za7ef
// The account, keys, contacts and 1:1 E2E chats (phase A1). One instance for the whole process, owned by the
// Application, kept alive by MessagingService so the WebSocket stays connected with the app closed.
// All state changes run on one serial dispatcher (`serial`), like the iOS @MainActor model; the UI reads StateFlows.
package io.github.za7ef.projectm.core

import android.content.Context
import io.github.za7ef.projectm.crypto.*
import io.github.za7ef.projectm.data.*
import io.github.za7ef.projectm.net.Api
import io.github.za7ef.projectm.net.ApiException
import io.github.za7ef.projectm.net.WebSocketClient
import kotlinx.coroutines.*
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
        const val MAX_BACKUP_BYTES = 40 * 1024 * 1024
        const val MAX_ATTACHMENT_BYTES = 100 * 1024 * 1024 - 64
        const val AUTO_DOWNLOAD_BYTES = 25 * 1024 * 1024
    }

    private val serial = Dispatchers.Default.limitedParallelism(1)
    val scope = CoroutineScope(SupervisorJob() + serial)
    private val store = Store(context)

    // MARK: observable state
    val signedIn = MutableStateFlow(false)
    val me = MutableStateFlow<String?>(null)
    val chats = MutableStateFlow<Map<String, Conversation>>(emptyMap())
    val contacts = MutableStateFlow(ContactsState())
    val profiles = MutableStateFlow<Map<String, Profile>>(emptyMap())
    val connected = MutableStateFlow(false)
    val lastError = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val backupStatus = MutableStateFlow<String?>(null)
    /** message ids whose attachment is downloading */
    val downloading = MutableStateFlow<Set<String>>(emptySet())
    /** chat currently on screen: no notification, read receipts sent at once */
    @Volatile var activePeer: String? = null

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
    private val lastResync = mutableMapOf<String, Long>()

    init {
        val s = store.readObject("secrets.json")?.let(Secrets::from)
        if (s != null) {
            secrets = s
            api = Api(s.serverURL, s.token)
            chats.value = migrateAttachments(Conversation.mapFrom(store.readObject("chats.json")))
            contacts.value = store.readObject("contacts.json")?.let { o ->
                fun l(k: String) = (o[k] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()
                ContactsState(l("contacts"), l("incoming"), l("outgoing"), l("blocked"))
            } ?: ContactsState()
            profiles.value = (store.readObject("profiles.json") ?: JsonObject(emptyMap()))
                .mapNotNull { (k, v) -> Profile.from(v as? JsonObject)?.let { k to it } }.toMap()
            me.value = s.username
            signedIn.value = true
        }
    }

    val loginName: String? get() = secrets?.let { it.loginName ?: it.username }
    val serverUrl: String get() = secrets?.serverURL ?: DEFAULT_SERVER

    // MARK: persistence

    private fun persist(backup: Boolean = true) {
        val s = secrets ?: return
        store.write("secrets.json", s.toJson())
        store.write("chats.json", Conversation.mapTo(chats.value))
        if (backup) scheduleBackup()
    }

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
        if (!a.health()) { lastError.value = "تعذّر الوصول إلى الخادم. تحقّق من الاتصال بالإنترنت."; return null }
        return a
    }

    private suspend fun derive(password: String, salt: ByteArray, iterations: Int) =
        withContext(Dispatchers.Default) { PM1Vault.derive(password, salt, iterations) }

    // MARK: account

    fun signUp(login: String, handle: String, password: String, nickname: String) = scope.launch {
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
            })
            s.token = rj["token"]?.jsonPrimitive?.content ?: throw ApiException("bad_response", 0)
            s.uid = rj["uid"]?.jsonPrimitive?.contentOrNull
            client.token = s.token
            secrets = s; api = client
            chats.value = emptyMap(); contacts.value = ContactsState(); profiles.value = emptyMap()
            me.value = user
            persist()
            signedIn.value = true
            connectNow()
            if (nickname.isNotBlank()) saveProfileNow(Profile(name = nickname.trim().take(32)))
        } catch (e: ApiException) {
            lastError.value = e.arabic
        } catch (e: Exception) {
            lastError.value = "حدث خطأ غير متوقع."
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
            val keys = derive(password, salt, iter)
            val lj = client.request("POST", "v1/login", buildJsonObject { put("login", loginName); put("authKey", Prim.b64(keys.auth)) })
            val token = lj["token"]!!.jsonPrimitive.content
            val user = lj["username"]!!.jsonPrimitive.content
            val identity = try { PM1Vault.openIdentity(Prim.unb64(lj["keyBlob"]!!.jsonPrimitive.content), keys.vault, user) }
                catch (e: PM1Exception) { lastError.value = "تعذّر فك مفاتيح الحساب."; return@launch }
            client.token = token
            val s = Secrets(DEFAULT_SERVER, user, token, identity)
            s.vaultKey = keys.vault; s.loginName = loginName; s.uid = lj["uid"]?.jsonPrimitive?.contentOrNull

            var backup: BackupPayload? = null
            if (restoreFile != null) {
                val (fileUser, sealed) = BackupCodec.unwrapFile(restoreFile) ?: run { lastError.value = "الملف ليس نسخة احتياطية من Project M."; return@launch }
                backup = runCatching { BackupCodec.open(sealed, keys.vault, user) }.getOrNull()
                    ?: runCatching { BackupCodec.open(sealed, keys.vault, fileUser) }.getOrNull()
                if (backup == null) { lastError.value = "تعذّر فك النسخة. ربما هي لحساب آخر أو أُنشئت قبل تغيير كلمة المرور."; return@launch }
            } else if (lj["hasBackup"]?.jsonPrimitive?.booleanOrNull == true) {
                backup = runCatching {
                    val blob = Prim.unb64(client.request("GET", "v1/backup")["blob"]!!.jsonPrimitive.content)
                    withContext(Dispatchers.Default) { BackupCodec.open(blob, keys.vault, user) }
                }.getOrNull()
            }
            var restored: Map<String, Conversation> = emptyMap()
            val prof = mutableMapOf<String, Profile>()
            backup?.let { b ->
                restored = b.chats
                s.sessions = b.sessions.toMutableMap(); s.trusted = b.trusted.toMutableMap()
                s.signedPreKeys = b.signedPreKeys.toMutableMap(); s.oneTimePreKeys = b.oneTimePreKeys.toMutableMap()
                s.profileKey = b.profileKey; s.peerProfileKeys = b.peerProfileKeys.toMutableMap()
                s.backupExtra = b.extra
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
            contactsLoaded = false
            me.value = user
            persist(); saveProfiles()
            signedIn.value = true
            connectNow()
            refreshContacts()
            for (peer in contacts.value.contacts) if (s.sessions[peer] == null) resync(peer)
        } catch (e: ApiException) {
            lastError.value = if (e.code == "bad_credentials") "اسم الدخول أو كلمة المرور غير صحيحة." else e.arabic
        } catch (e: Exception) {
            lastError.value = "حدث خطأ غير متوقع."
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

    private fun resetLocal() {
        backupJob?.cancel()
        disconnect()
        store.wipe()
        MediaFiles.wipe(context)
        secrets = null; api = null
        chats.value = emptyMap(); contacts.value = ContactsState(); profiles.value = emptyMap()
        me.value = null; contactsLoaded = false; contactsKnown = false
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
        return BackupPayload(chats.value, s.sessions, s.trusted, s.signedPreKeys, s.oneTimePreKeys, s.profileKey,
            s.peerProfileKeys, profiles.value[s.username], s.backupExtra)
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
        return sealed
    }

    suspend fun uploadBackupNow() {
        val a = api ?: return
        if (secrets?.backupOff == true) return
        try {
            val sealed = withContext(serial) { sealedBackup() } ?: return
            a.request("PUT", "v1/backup", buildJsonObject { put("blob", Prim.b64(sealed)) })
            backupStatus.value = "آخر نسخة: " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        } catch (e: Exception) {
            backupStatus.value = "تعذّر رفع النسخة الاحتياطية."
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
        val a = api ?: run { onMain { result("غير متصل.") }; return@launch }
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
        val s = secrets ?: return "غير متصل."
        val a = api ?: return "غير متصل."
        val clean = Profile(p.name.trim().take(32), p.status.trim().take(140), p.photo)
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
            onText = { text -> scope.launch { connected.value = true; reconnectDelay = 1; handleFrame(text) } },
            onClosed = { err -> scope.launch { onSocketClosed(err) } })
        ws = client
        wsThread = Thread({ client.run() }, "pm-ws").apply { isDaemon = true; start() }
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive) { delay(30_000); runCatching { ws?.send("{\"t\":\"ping\"}") } }
        }
        scope.launch { maintainKeys() }
    }

    private suspend fun onSocketClosed(err: Throwable?) {
        ws = null; connected.value = false
        if (stopped) return
        if (err?.message == "unauthorized") {
            resetLocal(); lastError.value = "انتهت الجلسة. سجّل الدخول من جديد."; return
        }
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
                a.request("PUT", "v1/keys", buildJsonObject { put("preKeys", pks) })
            }
            if (System.currentTimeMillis() - s.spkCreated > 7 * 24 * 3600_000L) {
                val newId = (s.currentSPK + 1) and 0xFFFFFFFFL
                s.signedPreKeys[newId] = X25519.newPrivateKey()
                s.currentSPK = newId; s.spkCreated = System.currentTimeMillis()
                s.signedPreKeys.keys.retainAll { it >= newId - 1 }
                a.request("PUT", "v1/keys", buildJsonObject { put("signedPreKey", spkJson(s)) })
            }
            persist()
        } catch (e: ApiException) {
            if (e.code == "unauthorized") { resetLocal(); lastError.value = "انتهت الجلسة. سجّل الدخول من جديد." }
        }
    }

    // MARK: incoming

    private suspend fun handleFrame(text: String) {
        val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (o["t"]?.jsonPrimitive?.contentOrNull) {
            "msg" -> handleMessage(o)
            "hello" -> { refreshContacts(); flushQueued() }
            "sent" -> noteSent(o)
            "error" -> {
                val parts = o["ref"]?.jsonPrimitive?.contentOrNull?.split("|", limit = 3)
                if (parts != null && parts.size == 3 && parts[0] == "m") {
                    updateMessage(parts[1], parts[2]) { if (it.status == ChatStatus.read) it else it.copy(status = ChatStatus.failed) }
                    if (o["error"]?.jsonPrimitive?.contentOrNull == "not_contact") appendSystem(parts[1], "يمكن المراسلة بعد قبول طلب الإضافة فقط.", System.currentTimeMillis())
                    persist(false)
                }
            }
            "contact" -> {
                val ev = o["event"]?.jsonPrimitive?.contentOrNull
                val old = o["old"]?.jsonPrimitive?.contentOrNull
                val new = o["username"]?.jsonPrimitive?.contentOrNull
                if (ev == "renamed" && old != null && new != null) migratePeer(old, new)
                refreshContacts()
                if (ev == "request" && new != null) notifier?.invoke("contacts", "طلب إضافة", "@$new يريد إضافتك.")
            }
            else -> {}   // group, relay (typing), pong: later phases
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
        if (type == 4) return   // group (Sender Keys): left on the server, unacknowledged, until phase A4
        try {
            var wire = body
            var session = s.sessions[sender]
            if (type == 3) {
                val (info, rest) = PM1Session.parsePreKey(body)
                wire = rest
                val mine = session
                if (mine != null && mine.pendingPreKey != null && !(mine.initEK contentEqualsNullable info.ek) && s.username < sender) throw SessionRace()
                if (!(session?.initEK contentEqualsNullable info.ek)) {
                    val known = s.trusted[sender]
                    if (known != null && !known.contentEquals(info.identity)) updateChat(sender) { it.copy(keyChanged = true) }
                    val spk = s.signedPreKeys[info.spkId] ?: throw PM1Exception("bad key")
                    val opk = info.opkId?.let { s.oneTimePreKeys[it] }
                    if (info.opkId != null && opk == null) throw PM1Exception("bad key")
                    session = withContext(Dispatchers.Default) { PM1Session.respond(s.identity, spk, opk, info) }
                    info.opkId?.let { s.oneTimePreKeys.remove(it) }
                    if (s.trusted[sender] == null) s.trusted[sender] = info.identity
                }
            }
            val sess = session ?: throw PM1Exception("bad message")
            val plain = withContext(Dispatchers.Default) { sess.decrypt(wire) }
            s.sessions[sender] = sess
            apply(plain, sender, ts)
        } catch (e: SessionRace) {
        } catch (e: Exception) {
            appendSystem(sender, "تعذّر فك تشفير رسالة.", ts)
            if (type == 2) { s.sessions.remove(sender); scope.launch { resync(sender) } }
        }
        persist()
        runCatching { sendFrame(buildJsonObject { put("t", "ack"); put("ids", JsonArray(listOf(JsonPrimitive(id)))) }) }
    }

    private infix fun ByteArray?.contentEqualsNullable(o: ByteArray?): Boolean =
        if (this == null || o == null) this == null && o == null else contentEquals(o)

    private fun apply(payload: ByteArray, peer: String, date: Long) {
        val p = runCatching { Json.parseToJsonElement(String(payload)).jsonObject }.getOrNull() ?: return
        val kind = p["kind"]?.jsonPrimitive?.contentOrNull ?: return
        if (contactsKnown && !isContact(peer) && kind !in setOf("gkeys", "sync", "read")) return
        val c = chats.value[peer] ?: Conversation(peer)
        when (kind) {
            "text", "attachment" -> {
                val cid = p["cid"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString()
                if (c.messages.any { it.id == cid }) return
                val att = (p["att"] as? JsonObject)?.let(Attachment::fromWire)
                if (kind == "attachment" && att == null) return
                val text = (p["text"]?.jsonPrimitive?.contentOrNull ?: "").take(if (att != null) 4000 else 10_000)
                val msg = ChatMessage(cid, text, false, date, ChatStatus.received,
                    statusRef = p["sref"]?.jsonPrimitive?.contentOrNull?.take(120)).withAttachment(att)
                val onScreen = activePeer == peer
                updateChat(peer) { it.copy(messages = it.messages + msg, unread = if (onScreen) it.unread else it.unread + 1) }
                if (onScreen) scope.launch { sendRead(peer, listOf(cid)) }
                else notifier?.invoke(peer, displayName(peer), if (att != null) attachmentLabel(att.kind) + (if (text.isNotEmpty()) ": $text" else "") else text)
                if (att != null && att.kind != AttachmentKind.location && att.size <= AUTO_DOWNLOAD_BYTES && shouldAutoDownload(att.kind))
                    scope.launch { downloadAttachment(cid, peer) }
            }
            "profileKey" -> handleProfileKey(p, peer)
            "reaction" -> {
                val target = p["target"]?.jsonPrimitive?.contentOrNull ?: return
                val e = p["emoji"]?.jsonPrimitive?.contentOrNull
                updateMessage(peer, target) { it.copy(reaction = if (e.isNullOrEmpty()) null else e.take(4)) }
            }
            "edit" -> {
                val cid = p["cid"]?.jsonPrimitive?.contentOrNull ?: return
                val m = c.messages.firstOrNull { it.id == cid } ?: return
                if (!m.outgoing && m.deleted != true && date - m.date <= EDIT_WINDOW_MS + CLOCK_GRACE_MS)
                    updateMessage(peer, cid) { it.copy(text = (p["text"]?.jsonPrimitive?.contentOrNull ?: "").take(10_000), edited = true) }
            }
            "delete" -> {
                val cid = p["cid"]?.jsonPrimitive?.contentOrNull ?: return
                val m = c.messages.firstOrNull { it.id == cid } ?: return
                if (!m.outgoing && date - m.date <= DELETE_WINDOW_MS + CLOCK_GRACE_MS) {
                    MediaFiles.delete(context, m.attachment?.localFile)
                    updateMessage(peer, cid) { it.copy(text = "", deleted = true, edited = null, reaction = null,
                        extra = JsonObject(it.extra - setOf("attachment", "game", "attachmentPayload"))) }
                }
            }
            "read" -> {
                if (p["gid"] != null) return
                val ids = (p["ids"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet() ?: return
                val last = c.messages.indexOfLast { it.outgoing && it.id in ids }
                if (last >= 0) updateChat(peer) { conv ->
                    conv.copy(messages = conv.messages.mapIndexed { i, x -> if (i <= last && x.outgoing && x.status != ChatStatus.failed) x.copy(status = ChatStatus.read) else x })
                }
            }
            "call" -> {
                // calls arrive in phase A3; an invite still leaves a trace so nothing is silently lost
                if (p["op"]?.jsonPrimitive?.contentOrNull == "invite") {
                    appendSystem(peer, "مكالمة فائتة (المكالمات قادمة في نسخة أندرويد قريبة).", date)
                    notifier?.invoke(peer, displayName(peer), "مكالمة فائتة")
                }
            }
            else -> {}   // sync, game, gkeys, status…: later phases
        }
    }

    private fun attachmentLabel(k: AttachmentKind) = when (k) {
        AttachmentKind.image -> "📷 صورة"; AttachmentKind.video -> "🎥 فيديو"; AttachmentKind.voice -> "🎙️ رسالة صوتية"
        AttachmentKind.location -> "📍 موقع"; AttachmentKind.file -> "📄 ملف"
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
        var s = secrets ?: return
        val sess: PM1Session = s.sessions[peer] ?: run {
            val b = a.bundle(peer)
            s = secrets ?: return
            val ib = Prim.unb64(b["identityKey"]!!.jsonPrimitive.content)
            val spk = b["signedPreKey"]!!.jsonObject
            val known = s.trusted[peer]
            if (known != null && !known.contentEquals(ib)) { updateChat(peer) { it.copy(keyChanged = true) }; throw PM1Exception("bad key") }
            val pk = b["preKey"] as? JsonObject
            val n = withContext(Dispatchers.Default) {
                PM1Session.initiate(s.identity, bundleIdentity = ib, spkId = spk["id"]!!.jsonPrimitive.long,
                    spkPub = Prim.unb64(spk["pub"]!!.jsonPrimitive.content), spkSig = Prim.unb64(spk["sig"]!!.jsonPrimitive.content),
                    opkId = pk?.get("id")?.jsonPrimitive?.long, opkPub = pk?.get("pub")?.jsonPrimitive?.content?.let(Prim::unb64))
            }
            s.trusted[peer] = ib
            n
        }
        val e = withContext(Dispatchers.Default) { sess.encrypt(payload.toString().toByteArray()) }
        s.sessions[peer] = sess
        persist()
        val ref = track?.let { "m|${it.first}|${it.second}" } ?: UUID.randomUUID().toString()
        sendFrame(buildJsonObject { put("t", "send"); put("ref", ref); put("to", peer); put("type", e.type); put("body", Prim.b64(e.wire)) })
    }

    private suspend fun resync(peer: String) {
        val t = lastResync[peer]
        if (t != null && System.currentTimeMillis() - t < 60_000) return
        lastResync[peer] = System.currentTimeMillis()
        secrets?.sessions?.remove(peer)
        runCatching { encryptAndSend(peer, buildJsonObject { put("kind", "sync"); put("v", 1) }) }
    }

    fun send(text: String, chat: String) = scope.launch {
        val t = text.trim()
        if (t.isEmpty()) return@launch
        val cid = UUID.randomUUID().toString().uppercase()
        updateChat(chat) { it.copy(messages = it.messages + ChatMessage(cid, t, true, System.currentTimeMillis(), ChatStatus.sending)) }
        persist()
        deliver(cid, chat)
    }

    fun retry(cid: String, chat: String) = scope.launch { deliver(cid, chat) }

    private suspend fun deliver(cid: String, chat: String) {
        val m = chats.value[chat]?.messages?.firstOrNull { it.id == cid } ?: return
        if (m.hasAttachment) { deliverAttachment(cid, chat, null); return }
        if (m.hasGame) return   // games arrive in a later Android phase
        var status = ChatStatus.sent
        if (!connected.value) status = ChatStatus.queued
        else try {
            encryptAndSend(chat, buildJsonObject { put("kind", "text"); put("text", m.text); put("cid", cid); put("v", 1) }, chat to cid)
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
        if (!ref.startsWith("m|")) return
        val parts = ref.split("|", limit = 3)
        if (parts.size != 3) return
        val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return
        updateMessage(parts[1], parts[2]) { msg ->
            val ids = (msg.extra["serverIds"] as? JsonArray ?: JsonArray(emptyList())) + JsonPrimitive(id)
            msg.copy(extra = JsonObject(msg.extra + ("serverIds" to JsonArray(ids))))
        }
    }

    fun react(emoji: String?, cid: String, chat: String) = scope.launch {
        updateMessage(chat, cid) { it.copy(reaction = emoji) }
        persist()
        runCatching { encryptAndSend(chat, buildJsonObject { put("kind", "reaction"); put("target", cid); put("emoji", emoji ?: ""); put("v", 1) }) }
    }

    fun canEdit(m: ChatMessage) = m.outgoing && m.deleted != true && !m.hasAttachment && !m.hasGame &&
        System.currentTimeMillis() - m.date <= EDIT_WINDOW_MS
    fun canDeleteForEveryone(m: ChatMessage) = m.outgoing && m.deleted != true && System.currentTimeMillis() - m.date <= DELETE_WINDOW_MS

    fun edit(cid: String, chat: String, text: String) = scope.launch {
        val t = text.trim(); if (t.isEmpty()) return@launch
        updateMessage(chat, cid) { it.copy(text = t, edited = true) }
        persist()
        runCatching { encryptAndSend(chat, buildJsonObject { put("kind", "edit"); put("cid", cid); put("text", t); put("v", 1) }) }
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
        updateMessage(chat, cid) { it.copy(text = "", deleted = true, edited = null, reaction = null, extra = JsonObject(it.extra - setOf("attachment", "game"))) }
        persist()
        runCatching { encryptAndSend(chat, buildJsonObject { put("kind", "delete"); put("cid", cid); put("v", 1) }) }
    }

    fun open(chat: String) = scope.launch {
        activePeer = chat
        val unread = chats.value[chat]?.messages?.filter { !it.outgoing && it.status == ChatStatus.received && it.system != true } ?: emptyList()
        updateChat(chat) { c -> c.copy(unread = 0, messages = c.messages.map { if (!it.outgoing && it.status == ChatStatus.received && it.system != true) it.copy(status = ChatStatus.read) else it }) }
        persist()
        if (unread.isNotEmpty()) sendRead(chat, unread.map { it.id })
    }

    fun close(chat: String) { if (activePeer == chat) activePeer = null }

    private suspend fun sendRead(chat: String, ids: List<String>) {
        if (chat.startsWith("g:") || chat.startsWith("l:")) return
        runCatching { encryptAndSend(chat, buildJsonObject { put("kind", "read"); put("ids", JsonArray(ids.map(::JsonPrimitive))) }) }
    }

    fun deleteChat(chat: String) = scope.launch {
        chats.value[chat]?.messages?.forEach { MediaFiles.delete(context, it.attachment?.localFile) }
        chats.value = chats.value - chat
        persist()
    }

    // MARK: attachments (iOS AppModel+Attachments)

    /** Adds the message right away (from the local copy), then encrypts, uploads and sends the key inside PM1. */
    fun sendAttachment(plain: ByteArray, meta: Attachment, caption: String = "", chat: String) = scope.launch {
        if (plain.size > MAX_ATTACHMENT_BYTES) { lastError.value = "الملف أكبر من 100 ميجابايت."; return@launch }
        val cid = UUID.randomUUID().toString().uppercase()
        val local = withContext(Dispatchers.IO) { runCatching { MediaFiles.save(context, plain, cid, Attachment.ext(meta.mime, meta.name)) }.getOrNull() }
        val a = meta.copy(size = plain.size, localFile = local)
        val msg = ChatMessage(cid, caption.trim().take(4000), true, System.currentTimeMillis(), ChatStatus.sending).withAttachment(a)
        updateChat(chat) { it.copy(messages = it.messages + msg) }
        persist()
        deliverAttachment(cid, chat, plain)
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
                val blob = withContext(Dispatchers.Default) { AttachmentSeal.seal(key, data) }
                val id = ap.uploadBlob(blob, listOf(chat))
                a = a.copy(blobId = id, key = key, sha256 = Prim.sha256(blob).toHex())
                updateMessage(chat, cid) { it.withAttachment(a) }
                persist()
            }
            encryptAndSend(chat, buildJsonObject {
                put("kind", "attachment"); put("cid", cid); put("text", m.text); put("att", a.wire()); put("v", 1)
            }, chat to cid)
            setStatus(chat, cid, ChatStatus.sent)
        } catch (e: Exception) {
            if (!connected.value) { setStatus(chat, cid, ChatStatus.queued); return }
            setStatus(chat, cid, ChatStatus.failed)
            val ae = e as? ApiException
            if (ae != null) lastError.value = if (ae.code == "no_file") "تعذّر العثور على الملف لإعادة إرساله." else ae.arabic
        }
    }

    private fun setStatus(chat: String, cid: String, st: ChatStatus) {
        updateMessage(chat, cid) { if (it.status == ChatStatus.read) it else it.copy(status = st) }
        persist()
    }

    /** iOS defaults: photos and voice always, video and files on Wi-Fi only. */
    private fun shouldAutoDownload(k: AttachmentKind): Boolean = when (k) {
        AttachmentKind.image, AttachmentKind.voice -> true
        AttachmentKind.video, AttachmentKind.file -> !onCellular()
        AttachmentKind.location -> false
    }

    private fun onCellular(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(true)

    fun download(cid: String, chat: String) = scope.launch { downloadAttachment(cid, chat) }

    private suspend fun downloadAttachment(cid: String, chat: String) {
        val ap = api ?: return
        val a = chats.value[chat]?.messages?.firstOrNull { it.id == cid }?.attachment ?: return
        if (MediaFiles.existing(context, a.localFile) != null) return
        val id = a.blobId ?: return; val key = a.key ?: return; val sha = a.sha256 ?: return
        if (cid in downloading.value) return
        downloading.value = downloading.value + cid
        try {
            val blob = ap.downloadBlob(id)
            val plain = withContext(Dispatchers.Default) { AttachmentSeal.open(key, blob, sha) }
            val name = withContext(Dispatchers.IO) { MediaFiles.save(context, plain, cid, Attachment.ext(a.mime, a.name)) }
            updateMessage(chat, cid) { m -> m.attachment?.let { m.withAttachment(it.copy(localFile = name, failed = null)) } ?: m }
            persist()
            runCatching { ap.request("POST", "v1/blobs/$id/done") }   // lets the server delete it
        } catch (e: Exception) {
            updateMessage(chat, cid) { m -> m.attachment?.let { m.withAttachment(it.copy(failed = true)) } ?: m }
            persist()
        } finally {
            downloading.value = downloading.value - cid
        }
    }

    /** The decrypted file of a message, when it is on this phone. */
    fun localFile(m: ChatMessage): java.io.File? = MediaFiles.existing(context, m.attachment?.localFile)

    // MARK: safety

    fun safetyNumber(peer: String): String? {
        val s = secrets ?: return null
        val their = s.trusted[peer] ?: return null
        return PM1Safety.number(s.identity.blob(), s.username, their, peer)
    }

    fun acceptNewKey(peer: String) = scope.launch {
        secrets?.trusted?.remove(peer); secrets?.sessions?.remove(peer)
        updateChat(peer) { it.copy(keyChanged = false) }
        persist()
    }
}
