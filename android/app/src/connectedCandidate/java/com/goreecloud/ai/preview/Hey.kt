package com.goreecloud.ai.preview

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * "Hey GoreeCloud": off until the person turns it on. The recognizer runs on this phone. Until somebody calls, what the
 * microphone hears is looked at for two or three seconds, never written down and never sent. This belongs to the phone,
 * not to an account: a call is answered by the account in use.
 */
internal object Hey {
    private val main = Handler(Looper.getMainLooper())
    private fun kept(context: Context) = AccountSpace.app(context).getSharedPreferences("gcai.hey", Context.MODE_PRIVATE)
    fun on(context: Context) = kept(context).getBoolean("on", false)
    fun whenTo(context: Context): HeyRules.When = HeyRules.When.named(kept(context).getString("when", null))
    fun locked(context: Context): HeyRules.Locked = HeyRules.Locked.named(kept(context).getString("locked", null))
    fun turn(context: Context, on: Boolean) { kept(context).edit().putBoolean("on", on).apply(); stopped = null; look(context) }
    fun choose(context: Context, one: HeyRules.When) { kept(context).edit().putString("when", one.name).apply(); stopped = null; look(context) }
    fun choose(context: Context, one: HeyRules.Locked) = kept(context).edit().putString("locked", one.name).apply()

    /** What it does now, for the settings page. */
    var state by mutableStateOf(HeyRules.Now.OFF); private set
    /** Why it does not listen although it should. */
    private var stopped: HeyRules.Now? = null

    /** Whoever uses the microphone or speaks for this app. Meanwhile nobody can be calling. */
    private val held: MutableSet<Any> = Collections.newSetFromMap(ConcurrentHashMap())
    fun hold(who: Any, on: Boolean) { if (on) held += who else held -= who }
    val busy get() = held.isNotEmpty()

    /** The open screens of this app. Main thread only. */
    private val screens = HashSet<Any>()
    fun screen(context: Context, one: Any, open: Boolean) {
        if (open) { screens += one; if (stopped == HeyRules.Now.REFUSED) stopped = null } else screens -= one
        look(context)
    }

    fun allowed(context: Context) = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun charging(context: Context) = (context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    /** Starts or stops listening, whichever is right at this moment. Main thread only, and safe to call at any time. */
    fun look(context: Context) {
        val app = AccountSpace.app(context)
        val now = HeyRules.now(on(app), whenTo(app), allowed(app), HeyAssistant.active(app), charging(app), app.getSystemService(PowerManager::class.java).isPowerSaveMode, screens.isNotEmpty())
        // A question that is being asked is heard to its end. What is right after that is seen when its screen closes.
        if (now != HeyRules.Now.LISTENS && HeyActivity.here != null && HeyListening.runs) return
        if (now != HeyRules.Now.LISTENS) { HeyListening.stop(app); state = now; return }
        state = stopped ?: now
        if (stopped == null && !HeyListening.runs) try { app.startForegroundService(Intent(app, HeyListening::class.java)) } catch (_: RuntimeException) { gone(HeyRules.Now.REFUSED) }
    }

    fun gone(why: HeyRules.Now) { stopped = why; state = why }

    /** Somebody called. False when the call is not answered. */
    fun called(context: Context): Boolean {
        if (HeyActivity.here != null) return false
        if (!HeyRules.answers(context.getSystemService(KeyguardManager::class.java).isKeyguardLocked, locked(context))) return false
        // Somebody is on the phone.
        if (context.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL) return false
        try { context.startActivity(HeyActivity.intent(context)) } catch (_: RuntimeException) { }
        // Where Android does not let it open by itself, the assistant asks for it.
        main.postDelayed({ if (HeyActivity.here == null) HeyAssistant.current?.showSession(Bundle.EMPTY, 0) }, 1_000)
        return true
    }
}

/** The one open microphone. It waits for a call, and then lends what it hears to the one who listens to the question. */
internal class HeyLine(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var on = true
    private val lock = Any()
    /** What was said since the call, until somebody listens. */
    private var early: ArrayList<ByteArray>? = null
    private var since = 0L
    private var lent: Lent? = null

    fun start() = Thread(::work, "gcai-hey").start()
    fun end() { on = false }

    private fun work() {
        val word = try { WakeWord(context) } catch (_: Throwable) { main.post { HeyListening.failed(HeyRules.Now.BROKEN) }; return }
        try {
            var tries = 0
            while (on) {
                val from = microphone()
                if (from == null) { if (++tries > 60) { main.post { HeyListening.failed(HeyRules.Now.REFUSED) }; return }; Thread.sleep(3_000); continue }
                try { if (listen(from, word)) tries = 0 } finally { from.end(); word.rest() }
                if (on) Thread.sleep(500)
            }
        } catch (_: InterruptedException) { }
        finally { on = false; synchronized(lock) { lent?.end(); lent = null; early = null }; word.close() }
    }

    private fun listen(from: Sound, word: WakeWord): Boolean {
        val piece = ByteArray(HeyGate.PIECE)
        var heard = false
        while (on) {
            var got = 0
            while (on && got < piece.size) { val n = from.read(piece, got, piece.size - got); if (n <= 0) return heard; got += n }
            if (!on) break
            heard = true
            val elsewhere = synchronized(lock) {
                lent?.let { if (it.open) { it.add(piece.copyOf()); return@synchronized true } else lent = null }
                early?.let { if (System.nanoTime() - since < WAIT) { it += piece.copyOf(); return@synchronized true } else early = null }
                false
            }
            if (elsewhere) continue
            if (Hey.busy) { word.rest(); continue }
            if (word.hear(piece)) {
                synchronized(lock) { early = ArrayList(); since = System.nanoTime() }
                main.post { if (!Hey.called(context)) synchronized(lock) { early = null } }
            }
        }
        return heard
    }

    /** From the moment of the call when there was one just now, otherwise from now on. */
    fun lend(): Sound? = synchronized(lock) {
        if (!on) return null
        lent?.end()
        Lent().also { one -> early?.forEach(one::add); early = null; lent = one }
    }

    private class Lent : Sound {
        private val waiting = LinkedBlockingQueue<ByteArray>()
        private var part = ByteArray(0)
        private var at = 0
        @Volatile var open = true; private set
        fun add(piece: ByteArray) { if (waiting.size < 600) waiting.add(piece) }
        override fun read(into: ByteArray, at: Int, most: Int): Int {
            while (this.at >= part.size) {
                part = waiting.poll(200, TimeUnit.MILLISECONDS) ?: if (open) continue else return -1
                this.at = 0
                if (part.isEmpty()) return -1
            }
            val n = minOf(most, part.size - this.at)
            part.copyInto(into, at, this.at, this.at + n)
            this.at += n
            return n
        }
        override fun end() { open = false }
    }

    private companion object { const val WAIT = 5_000_000_000L }
}

/** Android's proof to the person that the microphone is on: the notification stays as long as it listens. */
class HeyListening : Service() {
    private var line: HeyLine? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == OFF) { Hey.turn(this, false); stopSelf(); return START_NOT_STICKY }
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(NOTE, note())
        } catch (_: RuntimeException) { Hey.gone(HeyRules.Now.REFUSED); stopSelf(); return START_NOT_STICKY }
        // It may have been turned off again before Android got here.
        if (Hey.state != HeyRules.Now.LISTENS) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        if (current !== this) { current = this; line = HeyLine(AccountSpace.app(this)).also { it.start() } }
        return START_NOT_STICKY
    }

    override fun onDestroy() { line?.end(); line = null; if (current === this) current = null; super.onDestroy() }

    private fun note(): Notification {
        ReplyService.manager(this).createNotificationChannel(NotificationChannel("hey", "Hey GoreeCloud", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val off = PendingIntent.getService(this, NOTE, Intent(this, HeyListening::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, NOTE, Intent(this, ConnectedChatActivity::class.java).putExtra(Widgets.DO, Widgets.HEY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, "hey").setSmallIcon(R.drawable.gcai_notification).setColor(0xFF0E5C40.toInt()).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentTitle("Say “Hey GoreeCloud”").setContentText("Listening on this phone only. Nothing is sent until you call.").setContentIntent(open).setOngoing(true).setShowWhen(false)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.gcai_glyph_mute), "Turn off", off).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }.build()
    }

    internal companion object {
        private const val OFF = "com.goreecloud.ai.preview.HEY_OFF"
        private const val NOTE = 4
        private var current: HeyListening? = null
        val runs get() = current != null
        fun lend(): Sound? = current?.line?.lend()
        fun stop(context: Context) { current?.let { it.line?.end(); it.line = null; current = null; it.stopForeground(STOP_FOREGROUND_REMOVE); it.stopSelf() } }
        fun failed(why: HeyRules.Now) { Hey.gone(why); current?.let { stop(it) } }
    }
}

/** The phone's assistant, if the person chose it in Android's settings. Android keeps it ready, also after a restart. */
class HeyAssistant : VoiceInteractionService() {
    private val power = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) = Hey.look(context) }

    override fun onReady() {
        super.onReady()
        current = this
        // What is on the screen is nobody's business, not even for a moment.
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
        val filter = IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED); addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(power, filter, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(power, filter)
        Hey.look(this)
    }

    override fun onShutdown() { leave(); super.onShutdown() }
    override fun onDestroy() { leave(); super.onDestroy() }
    private fun leave() {
        if (current !== this) return
        current = null
        try { unregisterReceiver(power) } catch (_: IllegalArgumentException) { }
        Hey.look(this)
    }

    override fun onLaunchVoiceAssistFromKeyguard() { startActivity(HeyActivity.intent(this)) }

    internal companion object {
        @Volatile var current: HeyAssistant? = null
            private set
        fun active(context: Context) = isActiveService(context, ComponentName(context, HeyAssistant::class.java))
    }
}

/** Holding the power button opens the same screen as a call. Android only hands that over; the screen is the app's own. */
class HeySessions : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = object : VoiceInteractionSession(this) {
        override fun onCreate() { super.onCreate(); setDisabledShowContext(SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT) }
        override fun onPrepareShow(args: Bundle?, showFlags: Int) { super.onPrepareShow(args, showFlags); setUiEnabled(false) }
        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            try { startAssistantActivity(HeyActivity.intent(context)) } catch (_: RuntimeException) { }
            hide()
        }
    }
}

/**
 * Android wants every assistant to bring a recognizer and then gives it to other apps as the usual one. This one adds
 * nothing and keeps nothing: it passes everything on to the recognizer that is on the phone, so dictation keeps working.
 */
class HeyRecognition : RecognitionService() {
    private var now: SpeechRecognizer? = null
    private fun fresh(): SpeechRecognizer? { now?.destroy(); now = null; return try { if (Build.VERSION.SDK_INT >= 33) Words.make(this) else null } catch (_: RuntimeException) { null }.also { now = it } }

    override fun onStartListening(intent: Intent, to: Callback) {
        val one = fresh() ?: run { to.error(SpeechRecognizer.ERROR_CLIENT); return }
        one.setRecognitionListener(object : RecognitionListener {
            private fun pass(what: () -> Unit) { try { what() } catch (_: android.os.RemoteException) { } }
            override fun onReadyForSpeech(params: Bundle?) = pass { to.readyForSpeech(params) }
            override fun onBeginningOfSpeech() = pass { to.beginningOfSpeech() }
            override fun onRmsChanged(rms: Float) = pass { to.rmsChanged(rms) }
            override fun onBufferReceived(buffer: ByteArray?) = pass { to.bufferReceived(buffer) }
            override fun onEndOfSpeech() = pass { to.endOfSpeech() }
            override fun onError(error: Int) = pass { to.error(error) }
            override fun onResults(results: Bundle?) = pass { to.results(results ?: Bundle.EMPTY) }
            override fun onPartialResults(partial: Bundle?) = pass { to.partialResults(partial ?: Bundle.EMPTY) }
            @RequiresApi(33) override fun onSegmentResults(results: Bundle) = pass { to.segmentResults(results) }
            @RequiresApi(33) override fun onEndOfSegmentedSession() = pass { to.endOfSegmentedSession() }
            override fun onEvent(type: Int, params: Bundle?) { }
        })
        one.startListening(intent)
    }

    override fun onStopListening(to: Callback) { now?.stopListening() }
    override fun onCancel(to: Callback) { now?.cancel() }
    override fun onDestroy() { now?.destroy(); now = null; super.onDestroy() }

    @RequiresApi(33)
    override fun onCheckRecognitionSupport(intent: Intent, to: SupportCallback) {
        val one = try { Words.make(this) } catch (_: RuntimeException) { null } ?: run { to.onError(SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT); return }
        one.checkRecognitionSupport(intent, mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) { to.onSupportResult(support); one.destroy() }
            override fun onError(error: Int) { to.onError(error); one.destroy() }
        })
    }
}
