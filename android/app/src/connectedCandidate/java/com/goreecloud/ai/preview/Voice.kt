package com.goreecloud.ai.preview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue

// ---------------------------------------------------------------- Listening

/** One piece of what the microphone hears, every 50 milliseconds. */
private const val PIECE = Wav.RATE * 2 / 20

/** Where sound comes from. Anything below one means there is no more. */
internal interface Sound { fun read(into: ByteArray, at: Int, most: Int): Int; fun end() }

/** The microphone. Null when another app has it. */
@SuppressLint("MissingPermission")
internal fun microphone(): Sound? {
    val room = maxOf(AudioRecord.getMinBufferSize(Wav.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), PIECE * 8)
    val from = try { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Wav.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, room) }
        catch (_: RuntimeException) { return null }
    try {
        if (from.state != AudioRecord.STATE_INITIALIZED) { from.release(); return null }
        from.startRecording()
        if (from.recordingState != AudioRecord.RECORDSTATE_RECORDING) { from.release(); return null }
    } catch (_: RuntimeException) { from.release(); return null }
    return object : Sound {
        override fun read(into: ByteArray, at: Int, most: Int) = from.read(into, at, most)
        override fun end() { try { from.stop() } catch (_: IllegalStateException) { }; from.release() }
    }
}

/**
 * The microphone, open only while the person sees it is. What it hears stays in memory. Words are made from it on
 * this phone where the phone can do that; where it cannot, there are none, and nothing is sent anywhere to get them.
 */
internal class Ear(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var recording: Recording? = null
    private var words: Words? = null
    var open by mutableStateOf(false); private set
    /** False once the longest sound was reached or the app was left. What was heard can still be sent. */
    var hearing by mutableStateOf(false); private set
    var seconds by mutableFloatStateOf(0f); private set
    var loudness by mutableFloatStateOf(0f); private set
    val levels = mutableStateListOf<Float>()
    var settled by mutableStateOf(""); private set
    var fresh by mutableStateOf(""); private set
    /** Null until this phone answered whether it can turn speech into words by itself. */
    var makesWords by mutableStateOf<Boolean?>(null); private set
    /** The person asked to send while the last words were still being worked out. */
    var finishing by mutableStateOf(false); private set
    var turn: ((TurnTaking.Now) -> Unit)? = null

    fun said() = (settled + " " + fresh).trim()

    /** False when another app is using the microphone. [from] goes on with one that is open already. */
    fun start(turns: ((TurnTaking.Now) -> Unit)? = null, from: Sound? = null, patience: Int = TurnTaking.PATIENCE): Boolean {
        close()
        turn = turns
        val next = Recording(if (turns == null) null else TurnTaking(patience))
        if (!next.begin(from)) return false
        Hey.hold(this, true)
        recording = next
        open = true; hearing = true
        if (Build.VERSION.SDK_INT >= 33) Words.look(context) { can ->
            if (recording !== next) return@look
            makesWords = can
            if (can) words = Words(context, next.follow(), failed = { if (recording === next) makesWords = false }) { done, now -> if (recording === next) { settled = done; fresh = now } }
        } else makesWords = false
        return true
    }

    /** Closes the microphone and keeps what was heard. */
    fun rest() { hearing = false; loudness = 0f; recording?.end(); Hey.hold(this, false) }

    /** Closes it and hands over the words, waiting a moment for the last ones. */
    fun finish(then: (String) -> Unit) {
        rest()
        val now = recording ?: return
        finishing = true
        val end = { if (recording === now && finishing) { finishing = false; then(said()) } }
        val still = words
        if (Build.VERSION.SDK_INT < 33 || still == null) end() else { still.whenDone { main.post(end) }; main.postDelayed(end, 2_500) }
    }

    fun sound(): ByteArray? = recording?.heard()?.takeIf { it.size > Wav.RATE / 2 }?.let { Wav.of(it, it.size) }

    fun close() {
        Hey.hold(this, false)
        recording?.end(); recording = null
        if (Build.VERSION.SDK_INT >= 33) words?.close()
        words = null
        turn = null
        open = false; hearing = false; finishing = false
        seconds = 0f; loudness = 0f; settled = ""; fresh = ""
        levels.clear()
    }

    private inner class Recording(private val taking: TurnTaking?) {
        private val kept = ByteArrayOutputStream()
        private var pipe: Feed? = null
        @Volatile private var on = true

        fun begin(given: Sound?): Boolean {
            val from = given ?: microphone() ?: return false
            Thread({ listen(from) }, "gcai-ear").start()
            return true
        }

        private fun listen(from: Sound) {
            val piece = ByteArray(PIECE)
            val most = Attachment.MAX_SOUND_BYTES - Wav.HEADER
            try {
                while (on) {
                    var got = 0
                    while (on && got < piece.size) { val n = from.read(piece, got, piece.size - got); if (n <= 0) { on = false; break }; got += n }
                    if (got < 2) break
                    synchronized(kept) { kept.write(piece, 0, minOf(got, most - kept.size())); pipe?.add(piece.copyOf(got)) }
                    val loud = Wav.loudness(piece, got)
                    val now = taking?.hear(loud, got * 1000 / (Wav.RATE * 2))
                    val size = synchronized(kept) { kept.size() }
                    if (size >= most) on = false
                    main.post { if (recording === this) heardOne(loud, size, now) }
                }
            } finally {
                from.end()
                synchronized(kept) { pipe?.end() }
                // It ended by itself, at the longest a sound may be. In a conversation that counts as having finished.
                main.post { if (recording === this && hearing) { hearing = false; loudness = 0f; turn?.invoke(TurnTaking.Now.FINISHED) } }
            }
        }

        fun end() { on = false }
        fun heard(): ByteArray = synchronized(kept) { kept.toByteArray() }
        /** Everything heard so far and everything to come, for the one that makes words of it. */
        fun follow(): ParcelFileDescriptor {
            val (read, write) = ParcelFileDescriptor.createPipe()
            synchronized(kept) { pipe = Feed(write).also { it.add(kept.toByteArray()); if (!on) it.end() } }
            return read
        }
    }

    private var peak = 0f
    private var counted = 0
    private fun heardOne(loud: Float, size: Int, now: TurnTaking.Now?) {
        if (!hearing) return
        seconds = size / (Wav.RATE * 2f)
        val level = (loud / 5_000f).coerceIn(0f, 1f).let { kotlin.math.sqrt(it) }
        loudness = level
        peak = maxOf(peak, level)
        if (++counted % 2 == 0) { levels += peak; peak = 0f; if (levels.size > 200) levels.removeRange(0, 100) }
        if (now != null && now != TurnTaking.Now.WAITING && now != TurnTaking.Now.SPEAKING) turn?.invoke(now)
    }
}

/** Hands sound on without ever holding up the microphone. */
private class Feed(private val to: ParcelFileDescriptor) {
    private val waiting = LinkedBlockingQueue<ByteArray>()
    init {
        Thread({
            try { ParcelFileDescriptor.AutoCloseOutputStream(to).use { out -> while (true) { val next = waiting.take(); if (next.isEmpty()) break; out.write(next) } } }
            catch (_: IOException) { } catch (_: InterruptedException) { }
        }, "gcai-feed").start()
    }
    fun add(piece: ByteArray) { if (piece.isNotEmpty()) waiting.add(piece) }
    fun end() { waiting.add(ByteArray(0)) }
}

/** Android's speech recognizer, used only when it says it has this language on the phone itself. */
@RequiresApi(33)
internal class Words(context: Context, from: ParcelFileDescriptor, private val failed: () -> Unit, private val changed: (String, String) -> Unit) : RecognitionListener {
    private val recognizer = make(context)
    private var settled = ""
    private var over = false
    private var done: (() -> Unit)? = null

    init {
        recognizer.setRecognitionListener(this)
        recognizer.startListening(ask().putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, from).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Wav.RATE)
            .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            .putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY))
        from.close()
    }

    fun whenDone(then: () -> Unit) { if (over) then() else done = then }
    fun close() { done = null; recognizer.destroy() }
    private fun end() { over = true; done?.invoke(); done = null }
    private fun best(from: Bundle?) = from?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
    private fun settle(from: Bundle?) { settled = (settled + " " + best(from)).trim(); changed(settled, "") }

    override fun onPartialResults(partial: Bundle?) { changed(settled, best(partial)) }
    override fun onSegmentResults(results: Bundle) = settle(results)
    override fun onEndOfSegmentedSession() = end()
    override fun onResults(results: Bundle?) { settle(results); end() }
    override fun onError(error: Int) {
        // Silence is an answer too. Anything else means there will be no words, and the sound itself has to do.
        if (settled.isEmpty() && error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) failed()
        end()
    }
    override fun onReadyForSpeech(params: Bundle?) { }
    override fun onBeginningOfSpeech() { }
    override fun onRmsChanged(rms: Float) { }
    override fun onBufferReceived(buffer: ByteArray?) { }
    override fun onEndOfSpeech() { }
    override fun onEvent(type: Int, params: Bundle?) { }

    companion object {
        private var known: Boolean? = null
        private fun ask() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag()).putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        fun make(context: Context): SpeechRecognizer = if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else SpeechRecognizer.createSpeechRecognizer(context, other(context) ?: throw IllegalStateException("No recognizer"))
        /** Once this app is the phone's assistant, the phone's usual recognizer is this app, which only passes on. So another one is named here. */
        private fun other(context: Context) = context.packageManager.queryIntentServices(Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0).map { it.serviceInfo }
            .filter { it.packageName != context.packageName }.let { all -> all.firstOrNull { it.packageName == usual(context) } ?: all.firstOrNull() }?.let { android.content.ComponentName(it.packageName, it.name) }
        private fun usual(context: Context) = try { android.provider.Settings.Secure.getString(context.contentResolver, "voice_recognition_service")?.substringBefore('/') } catch (_: RuntimeException) { null }

        /** Asks the phone's recognizer whether this language is installed on the phone. Anything unclear counts as no. */
        fun look(context: Context, say: (Boolean) -> Unit) {
            known?.let { say(it); return }
            val main = Handler(Looper.getMainLooper())
            var said = false
            fun answer(can: Boolean, sure: Boolean) { if (!said) { said = true; if (sure) known = can; say(can) } }
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context) && other(context) == null) { answer(can = false, sure = false); return }
            try {
                val one = make(context)
                fun end(can: Boolean, sure: Boolean) { answer(can, sure); main.post { one.destroy() } }
                one.checkRecognitionSupport(ask(), { main.post(it) }, object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) {
                        val mine = Locale.getDefault().language
                        end(support.installedOnDeviceLanguages.any { Locale.forLanguageTag(it.replace('_', '-')).language == mine }, sure = true)
                    }
                    override fun onError(error: Int) = end(can = false, sure = false)
                })
                main.postDelayed({ answer(can = false, sure = false) }, 4_000)
            } catch (_: RuntimeException) { answer(can = false, sure = false) }
        }
    }
}

// ---------------------------------------------------------------- Speaking

/** The phone's own voice. One that would send the words to a server is never used. */
internal class Voice(private val context: Context) {
    enum class Problem(val said: String) {
        NONE("This phone has no voice. You can add one in Android's settings, under Text-to-speech output."),
        LANGUAGE("This phone has no voice for that language. You can add one in Android's settings, under Text-to-speech output.")
    }
    private val main = Handler(Looper.getMainLooper())
    private val side = Executors.newSingleThreadExecutor()
    private fun aside(work: () -> Unit) { try { side.execute(work) } catch (_: java.util.concurrent.RejectedExecutionException) { } }
    private var engine: TextToSpeech? = null
    private var ready: Boolean? = null
    private val waiting = ArrayList<(Boolean) -> Unit>()
    private var number = 0
    private val going = HashMap<String, Going>()
    /** Files being written. One that nobody waits for any more is deleted when the engine lets go of it. */
    private val files = HashMap<String, File>()
    private fun drop(id: String) { if (id !in going) files.remove(id)?.let { file -> aside { file.delete() } } }
    private class Going(val begins: () -> Unit, val ends: (Boolean) -> Unit)

    private fun engine(then: (TextToSpeech?) -> Unit) {
        if (ready == true) { then(engine); return }
        waiting += { can -> then(engine.takeIf { can }) }
        if (engine != null) return
        engine = TextToSpeech(context.applicationContext) { status -> main.post {
            ready = status == TextToSpeech.SUCCESS
            if (ready == true) engine?.setOnUtteranceProgressListener(progress)
            val all = waiting.toList(); waiting.clear()
            all.forEach { it(ready == true) }
            if (ready != true) { engine?.shutdown(); engine = null; ready = null }
        } }
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String) { main.post { going[id]?.begins?.invoke() } }
        override fun onDone(id: String) { main.post { going.remove(id)?.ends?.invoke(true); drop(id) } }
        @Deprecated("Deprecated in Java") override fun onError(id: String) { main.post { going.remove(id)?.ends?.invoke(false); drop(id) } }
        override fun onError(id: String, code: Int) = onError(id)
        override fun onStop(id: String, interrupted: Boolean) { main.post { going.remove(id); drop(id) } }
    }

    /** Picks a voice that fits the language of [text] and works without the internet. */
    fun fit(text: String, then: (Problem?) -> Unit) = engine { tts ->
        if (tts == null) { then(Problem.NONE); return@engine }
        aside {
            val language = language(text)
            val problem = try {
                val here = tts.voices.orEmpty().filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
                val usual = tts.voice ?: tts.defaultVoice
                val home = Locale.getDefault()
                val best = here.firstOrNull { it.name == usual?.name && it.locale.language == language }
                    ?: here.filter { it.locale.language == language || it.locale.isO3Language == Locale.forLanguageTag(language).isO3Language }
                        .maxByOrNull { (if (it.locale.country == home.country) 10_000 else 0) + it.quality }
                if (here.isEmpty()) Problem.NONE else if (best == null) Problem.LANGUAGE else { tts.voice = best; null }
            } catch (_: RuntimeException) { Problem.NONE }
            main.post { then(problem) }
        }
    }

    private fun language(text: String): String {
        val home = Locale.getDefault().language
        if (Build.VERSION.SDK_INT < 29) return home
        return try {
            val found = context.getSystemService(TextClassificationManager::class.java).textClassifier.detectLanguage(TextLanguage.Request.Builder(text.take(600)).build())
            if (found.localeHypothesisCount > 0 && found.getConfidenceScore(found.getLocale(0)) > 0.7f) found.getLocale(0).language else home
        } catch (_: RuntimeException) { home }
    }

    /** Says it aloud after whatever is still being said. */
    fun say(text: String, begins: () -> Unit, ends: (Boolean) -> Unit) = engine { tts ->
        val id = "say" + number++
        going[id] = Going(begins, ends)
        if (tts == null || tts.speak(text, TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) { going.remove(id); ends(false) }
    }

    /** The same voice as a sound in memory. The engine can only write to a file, which is read and deleted at once. */
    fun record(text: String, then: (ByteArray?) -> Unit) = engine { tts ->
        val id = "read" + number++
        val file = File(Media.folder(context), "$id.wav")
        fun finish(good: Boolean) { files.remove(id); aside { val sound = try { if (good) file.readBytes() else null } catch (_: IOException) { null } finally { file.delete() }; main.post { then(sound?.takeIf { it.size > Wav.HEADER }) } } }
        going[id] = Going({ }, ::finish)
        files[id] = file
        if (tts == null || tts.synthesizeToFile(text, Bundle(), file, id) != TextToSpeech.SUCCESS) { going.remove(id); finish(false) }
    }

    fun hush() { going.clear(); try { engine?.stop() } catch (_: RuntimeException) { } }
    fun close() { going.clear(); waiting.clear(); engine?.shutdown(); engine = null; ready = null; side.shutdown() }
}

/** Plays one thing at a time: a sound from a message, or an answer read aloud. */
internal class Player(private val context: Context, private val voice: Voice) {
    private class Piece(val words: String?, val share: Float, var wav: ByteArray? = null, var asked: Boolean = false)
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private var pieces = emptyList<Piece>()
    private var at = 0
    private var before = 0
    private var player: MediaPlayer? = null
    private var turn = 0
    /** What is playing: the number of a message, or the name of an attachment. */
    var on by mutableStateOf<Any?>(null); private set
    var playing by mutableStateOf(false); private set
    var part by mutableFloatStateOf(0f); private set
    var millis by mutableStateOf(0); private set
    var speed by mutableFloatStateOf(1f); private set
    /** For drawing. Parts that are not ready yet are flat. */
    var levels by mutableStateOf(FloatArray(BARS)); private set
    var problem: ((String) -> Unit)? = null

    fun sound(key: Any, wav: ByteArray) { stop(); on = key; pieces = listOf(Piece(null, 1f, wav, true)); draw(); playing = true; begin() }

    fun read(key: Any, answer: String) {
        stop()
        val words = Spoken.pieces(Spoken.plain(answer), 260, 900)
        if (words.isEmpty()) return
        val all = words.sumOf { it.length }.toFloat()
        on = key; pieces = words.map { Piece(it, it.length / all) }; playing = true
        val mine = turn
        voice.fit(answer) { wrong -> if (mine == turn) { if (wrong == null) begin() else { stop(); problem?.invoke(wrong.said) } } }
    }

    fun toggle() {
        if (on == null) return
        if (playing) { playing = false; try { player?.pause() } catch (_: IllegalStateException) { }; leave() }
        else { playing = true; val now = player; if (now == null) begin() else { take(); now.start(); pace(now); watch() } }
    }

    fun faster() {
        speed = when (speed) { 1f -> 1.25f; 1.25f -> 1.5f; 1.5f -> 2f; else -> 1f }
        if (playing) player?.let { pace(it) }
    }

    fun stop() {
        turn++
        main.removeCallbacks(tick)
        player?.release(); player = null
        if (pieces.any { it.words != null && it.asked && it.wav == null }) voice.hush()
        if (on != null) leave()
        on = null; pieces = emptyList(); at = 0; before = 0; playing = false; part = 0f; millis = 0; levels = FloatArray(BARS)
    }

    private fun ask(piece: Piece?) {
        if (piece == null || piece.asked || piece.words == null) return
        piece.asked = true
        val mine = turn
        voice.record(piece.words) { wav ->
            if (mine != turn) return@record
            if (wav == null) { if (pieces.getOrNull(at) === piece) { stop(); problem?.invoke("This answer could not be read aloud.") } else piece.asked = false }
            else { piece.wav = wav; draw(); if (pieces.getOrNull(at) === piece && player == null && playing) begin() }
        }
    }

    private fun begin() {
        val piece = pieces.getOrNull(at) ?: return
        val wav = piece.wav
        if (wav == null) { ask(piece); return }
        // The next part is made while this one is heard.
        ask(pieces.getOrNull(at + 1))
        val next = MediaPlayer()
        try {
            next.setAudioAttributes(ABOUT)
            next.setDataSource(Memory(wav))
            next.prepare()
            next.setOnCompletionListener { ended(it) }
            player = next
            take()
            next.start()
            pace(next)
            watch()
        } catch (_: Exception) { next.release(); player = null; stop(); problem?.invoke("That sound could not be played.") }
    }

    private fun ended(one: MediaPlayer) {
        if (player !== one) return
        before += one.duration
        one.release(); player = null
        if (++at < pieces.size) begin()
        else { main.removeCallbacks(tick); at = 0; before = 0; playing = false; part = 0f; millis = 0; leave() }
    }

    private fun pace(one: MediaPlayer) { try { one.playbackParams = one.playbackParams.setSpeed(speed) } catch (_: RuntimeException) { } }

    private val tick = object : Runnable { override fun run() { show(); if (playing) main.postDelayed(this, 80) } }
    private fun watch() { main.removeCallbacks(tick); main.post(tick) }
    private fun show() {
        val now = player ?: return
        try {
            val long = now.duration.coerceAtLeast(1)
            part = pieces.take(at).sumOf { it.share.toDouble() }.toFloat() + (pieces.getOrNull(at)?.share ?: 0f) * (now.currentPosition.toFloat() / long).coerceIn(0f, 1f)
            millis = before + now.currentPosition
        } catch (_: IllegalStateException) { }
    }

    private fun draw() {
        val out = FloatArray(BARS)
        var from = 0f
        pieces.forEach { piece ->
            val first = (from * BARS).toInt(); from += piece.share
            val last = (from * BARS + 0.01f).toInt().coerceIn(first, BARS)
            piece.wav?.let { wav -> if (last > first) Wav.levels(wav, Wav.HEADER, wav.size - Wav.HEADER, last - first).copyInto(out, first) }
        }
        levels = out
    }

    private val focus by lazy { AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(ABOUT)
        .setOnAudioFocusChangeListener { if (it < 0 && playing) toggle() }.build() }
    private fun take() { audio.requestAudioFocus(focus) }
    private fun leave() { audio.abandonAudioFocusRequest(focus) }

    companion object {
        const val BARS = 40
        private val ABOUT: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}
