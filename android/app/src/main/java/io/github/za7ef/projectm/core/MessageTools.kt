// Copyright © 2026 za7ef
// 1.9.14 (iOS 2.10.17): «إعادة توجيه», «ترجمة» (ML Kit, on-device), «تحويل إلى نص» (Android on-device recognizer),
// «ترجمة تلقائية» (per chat, this phone only). Message text and audio never leave the phone.
package io.github.za7ef.projectm.core

import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import io.github.za7ef.projectm.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

private const val TAG = "PMTools"

class MessageTools(private val core: Core) {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val skip = ConcurrentHashMap.newKeySet<String>()          // same language / emoji / unsupported (this session)
    private val busy = ConcurrentHashMap.newKeySet<String>()
    val transcribing = MutableStateFlow<Set<String>>(emptySet())
    /** 1.9.16: messages found already in the app language (the menu hides «ترجمة»). */
    val sameLanguage = ConcurrentHashMap.newKeySet<String>()

    /** 1.9.16: errors used to go to lastError, which the chat never shows; now a short toast. */
    fun note(s: String) {
        Log.i(TAG, "toast: $s")
        android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(core.appContext, s, android.widget.Toast.LENGTH_SHORT).show() }
    }
    /** A menu translation whose language pack is missing: (source tag, chat, cid) → the UI asks before downloading. */
    val askDownload = MutableStateFlow<Triple<String, String, String>?>(null)
    private val langId by lazy { LanguageIdentification.getClient(LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.5f).build()) }

    // MARK: reply / forward

    fun replyRef(m: ChatMessage, chat: String): ReplyRef {
        val t = m.text.ifEmpty { m.attachment?.let { core.attachmentLabel(it.kind) } ?: "" }
        val sender = if (m.outgoing) core.me.value else m.sender ?: if (!chat.startsWith("g:")) chat else null
        return ReplyRef(m.id, t.take(200), sender, m.attachment?.kind?.name)
    }

    fun forward(m: ChatMessage, targets: List<String>) = io.launch {
        Log.i(TAG, "forward ${m.id} → ${targets.size} kind=${m.attachment?.kind ?: "text"}")
        for (chat in targets) {
            if (!core.canSend(chat)) continue
            val a = m.attachment
            if (a == null) { if (m.text.isNotEmpty()) core.send(m.text, chat, forwarded = true).join(); continue }
            if (a.kind == AttachmentKind.location && a.lat != null && a.lon != null) {
                core.sendLocation(a.lat, a.lon, a.place, chat).join()
                core.chats.value[chat]?.messages?.lastOrNull { it.outgoing }?.let { last -> core.editMessage(chat, last.id) { it.withExtra("forwarded", JsonPrimitive(true)) } }
                continue
            }
            val f = core.localFile(m) ?: run { Log.i(TAG, "forward skip: not downloaded"); null } ?: continue
            val data = withContext(Dispatchers.IO) { runCatching { f.readBytes() }.getOrNull() } ?: continue
            val meta = Attachment(a.kind, mime = a.mime, name = a.name, width = a.width, height = a.height, duration = a.duration,
                thumb = a.thumb, waveform = a.waveform)
            core.sendAttachment(data, meta, m.text, chat, forwarded = true).join()
        }
    }

    // MARK: translation

    private fun targetTag() = L.current.let { if (it == "in") "id" else it }

    fun toggleOriginal(chat: String, cid: String) =
        core.editMessage(chat, cid) { it.withExtra("showOriginal", if (it.showOriginal) null else JsonPrimitive(true)) }

    fun isAuto(chat: String) = (core.chats.value[chat]?.extra?.get("autoTranslate") as? JsonPrimitive)?.booleanOrNull == true
    fun setAuto(chat: String, on: Boolean) {
        core.editChat(chat) { c -> c.copy(extra = kotlinx.serialization.json.JsonObject(if (on) c.extra + ("autoTranslate" to JsonPrimitive(true)) else c.extra - "autoTranslate")) }
        Log.i(TAG, "autoTranslate $chat=$on")
        if (on) autoScan(chat)
    }

    /** «ترجمة تلقائية»: the latest 150 incoming texts not translated yet; runs off the main thread, results cached in the message. */
    fun autoScan(chat: String) {
        if (!isAuto(chat)) return
        val msgs = core.chats.value[chat]?.messages ?: return
        for (m in msgs.takeLast(150)) if (!m.outgoing && m.translation == null && m.deleted != true && m.system != true &&
            m.text.isNotEmpty() && !m.hasGame && m.id !in skip && m.id !in busy) translate(m, chat, manual = false)
    }

    fun translate(m: ChatMessage, chat: String, manual: Boolean, allowDownload: Boolean = false) {
        if (m.text.isEmpty() || !busy.add(m.id)) return
        io.launch {
            try {
                if (!m.text.any { Character.isLetter(it) }) { skip.add(m.id); return@launch }   // emoji / digits only
                val src = suspendCancellableCoroutine<String> { c ->
                    langId.identifyLanguage(m.text).addOnSuccessListener { c.resume(it) }.addOnFailureListener { c.resume("und") }
                }
                val tgt = targetTag()
                val sl = TranslateLanguage.fromLanguageTag(src); val tl = TranslateLanguage.fromLanguageTag(tgt)
                Log.i(TAG, "translate ${m.id} $src→$tgt manual=$manual")
                if (src == "und" || src.substringBefore('-') == tgt || sl == null || tl == null) {
                    skip.add(m.id); if (src.substringBefore('-') == tgt) sameLanguage.add(m.id)
                    if (manual) note(if (src.substringBefore('-') == tgt) "الرسالة بلغة التطبيق نفسها." else "الترجمة غير متاحة لهذه اللغة على الجهاز.")
                    return@launch
                }
                val mm = RemoteModelManager.getInstance()
                val have = listOf(sl, tl).all { l -> suspendCancellableCoroutine<Boolean> { c ->
                    mm.isModelDownloaded(TranslateRemoteModel.Builder(l).build()).addOnSuccessListener { c.resume(it) }.addOnFailureListener { c.resume(false) } } }
                if (!have && !allowDownload) {
                    if (manual) askDownload.value = Triple(src, chat, m.id) else skip.add(m.id)   // auto never downloads
                    return@launch
                }
                val tr = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(sl).setTargetLanguage(tl).build())
                try {
                    val ok = suspendCancellableCoroutine<Boolean> { c ->
                        tr.downloadModelIfNeeded(DownloadConditions.Builder().build()).addOnSuccessListener { c.resume(true) }.addOnFailureListener { c.resume(false) }
                    }
                    if (!ok) { if (manual) note("تعذّر تنزيل لغة الترجمة."); return@launch }
                    val out = suspendCancellableCoroutine<String?> { c ->
                        tr.translate(m.text).addOnSuccessListener { c.resume(it) }.addOnFailureListener { Log.w(TAG, "translate failed", it); c.resume(null) }
                    }
                    if (out.isNullOrBlank()) { skip.add(m.id); if (manual) note("تعذّرت الترجمة على الجهاز."); return@launch }
                    withContext(Dispatchers.Main) { core.editMessage(chat, m.id) { it.withExtra("translation", JsonPrimitive(out)).withExtra("showOriginal", null) } }
                    Log.i(TAG, "translated ${m.id} (${out.length} chars)")
                } finally { tr.close() }
            } finally { busy.remove(m.id) }
        }
    }

    fun confirmDownload(yes: Boolean) {
        val (_, chat, cid) = askDownload.value ?: return
        askDownload.value = null
        if (!yes) return
        val m = core.chats.value[chat]?.messages?.firstOrNull { it.id == cid } ?: return
        translate(m, chat, manual = true, allowDownload = true)
    }

    // MARK: transcription (Android 13+: the on-device recognizer reads decoded PCM from a file descriptor)

    @android.annotation.SuppressLint("NewApi")
    fun transcribe(m: ChatMessage, chat: String) {
        val f = core.localFile(m) ?: run { note("نزّل الرسالة الصوتية أولًا."); return }
        if (Build.VERSION.SDK_INT < 33) { note("تحويل الصوت إلى نص على الجهاز يحتاج أندرويد 13 أو أحدث."); Log.i(TAG, "transcribe: API ${Build.VERSION.SDK_INT}"); return }
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(core.appContext)) {
            note("لا يوجد تعرّف على الكلام على هذا الجهاز."); Log.i(TAG, "transcribe: no on-device recognizer"); return
        }
        if (m.id in transcribing.value) return
        transcribing.value = transcribing.value + m.id
        io.launch {
            try {
                val pcm = withContext(Dispatchers.IO) { decodePcm(f) } ?: run { note("تعذّرت قراءة الرسالة الصوتية."); return@launch }
                val langs = listOf(if (L.current == "ar") "ar-SA" else L.current, "ar-SA", "en-US").distinct()
                for (lang in langs) {
                    val text = withContext(Dispatchers.Main) { recognize(pcm, lang) }
                    Log.i(TAG, "transcribe ${m.id} $lang → ${text?.length ?: -1}")
                    if (!text.isNullOrBlank()) {
                        withContext(Dispatchers.Main) { core.editMessage(chat, m.id) { it.withExtra("transcript", JsonPrimitive(text)) } }
                        return@launch
                    }
                }
                note("تعذّر تحويل الرسالة إلى نص على الجهاز (قد تحتاج تنزيل لغة التعرّف على الكلام من إعدادات Google).")
            } finally { transcribing.value = transcribing.value - m.id; pcmCleanup() }
        }
    }

    private class Pcm(val file: File, val rate: Int, val channels: Int)
    private var lastPcm: File? = null
    private fun pcmCleanup() { lastPcm?.delete(); lastPcm = null }

    /** AAC (audio/mp4) → raw 16-bit PCM file. */
    private fun decodePcm(src: File): Pcm? = runCatching {
        val ex = MediaExtractor(); ex.setDataSource(src.path)
        val ti = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        ex.selectTrack(ti)
        val fmt = ex.getTrackFormat(ti)
        val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        dec.configure(fmt, null, null, 0); dec.start()
        val out = File(core.appContext.cacheDir, "pm-stt.pcm"); lastPcm = out
        var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        out.outputStream().use { os ->
            val info = MediaCodec.BufferInfo(); var inDone = false; var outDone = false
            while (!outDone) {
                if (!inDone) {
                    val i = dec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                        if (n < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { dec.outputFormat.let { rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT) } }
                else if (o >= 0) {
                    val b = dec.getOutputBuffer(o)!!; val arr = ByteArray(info.size); b.get(arr); os.write(arr)
                    dec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                }
            }
        }
        dec.stop(); dec.release(); ex.release()
        Log.i(TAG, "pcm ${out.length()} bytes ${rate}Hz ch=$ch")
        Pcm(out, rate, ch)
    }.onFailure { Log.w(TAG, "decode failed", it) }.getOrNull()

    /** Must run on the main thread (SpeechRecognizer). Returns the joined text, or null. */
    @androidx.annotation.RequiresApi(33)
    private suspend fun recognize(pcm: Pcm, lang: String): String? = suspendCancellableCoroutine { c ->
        val sr = SpeechRecognizer.createOnDeviceSpeechRecognizer(core.appContext)
        val pfd = ParcelFileDescriptor.open(pcm.file, ParcelFileDescriptor.MODE_READ_ONLY)
        val parts = mutableListOf<String>()
        var done = false
        fun finish(t: String?) { if (done) return; done = true; runCatching { sr.destroy() }; runCatching { pfd.close() }; c.resume(t) }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onResults(r: Bundle?) {
                r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { parts += it }
                finish(parts.joinToString(" ").trim().ifEmpty { null })
            }
            override fun onSegmentResults(r: Bundle) { r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { parts += it } }
            override fun onEndOfSegmentedSession() { finish(parts.joinToString(" ").trim().ifEmpty { null }) }
            override fun onError(e: Int) { Log.i(TAG, "recognizer $lang error $e"); finish(parts.joinToString(" ").trim().ifEmpty { null }) }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pfd)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, pcm.rate)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, pcm.channels)
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)   // whole file, not just the first pause
        }
        c.invokeOnCancellation { runCatching { sr.destroy() }; runCatching { pfd.close() } }
        sr.startListening(i)
    }
}
