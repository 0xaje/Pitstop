package dev.pitstop.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Says the one-line summary out loud through the car's speakers (Android Auto carries the phone's
 * guidance audio to the car). It ducks music while it speaks, then gives the audio back.
 */
object Speaker {
    @Volatile var enabled = true
        set(value) { field = value; if (!value) stop(); Pitstop.record(Pitstop.Kind.CAR, "Spoken answers ${if (value) "on" else "off"}") }

    private var tts: TextToSpeech? = null
    /** Every call into the speech engine runs here, never on the thread that handles taps: the engine can be slow to answer. */
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "pitstop-voice").apply { isDaemon = true } }
    private var engine = ""
    @Volatile private var ready = false
    @Volatile private var waiting: String? = null
    private lateinit var audio: AudioManager
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
    }

    fun init(context: Context) {
        if (tts != null) return
        val app = context.applicationContext
        audio = app.getSystemService(AudioManager::class.java)
        val listener = TextToSpeech.OnInitListener { status -> worker.execute {
            ready = status == TextToSpeech.SUCCESS
            if (!ready) { Pitstop.record(Pitstop.Kind.ERROR, "Text to speech isn't available on this phone"); return@execute }
            tts?.setAudioAttributes(attrs)
            tts?.language = Locale.getDefault().takeIf { tts?.isLanguageAvailable(it) ?: -1 >= 0 } ?: Locale.UK
            pickClearestVoice()
            tts?.setSpeechRate(1.05f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { audio.abandonAudioFocusRequest(focus) }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { audio.abandonAudioFocusRequest(focus) }
            })
            waiting?.let { waiting = null; say(it) }
        } }
        // Google's engine has far clearer voices than most phones' defaults; fall back to the default engine.
        engine = if (installed(app, GOOGLE_TTS)) GOOGLE_TTS else "phone default"
        tts = if (engine == GOOGLE_TTS) TextToSpeech(app, listener, GOOGLE_TTS) else TextToSpeech(app, listener)
    }

    /**
     * The clearest installed voice for the language: highest quality first, then one that works offline
     * (no wait for the network while driving), then the engine's own default.
     */
    private fun pickClearestVoice() {
        val t = tts ?: return
        val lang = t.voice?.locale?.language ?: Locale.getDefault().language
        val best = runCatching { t.voices }.getOrNull().orEmpty()
            .filter { it.locale.language == lang && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
            .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.isNetworkConnectionRequired }.thenByDescending { it.locale == t.voice?.locale })
            .firstOrNull()
        if (best != null) t.voice = best
        Pitstop.record(Pitstop.Kind.CAR, "Voice: $engine · ${t.voice?.name ?: "default"} (quality ${t.voice?.quality ?: "?"})")
    }

    private const val GOOGLE_TTS = "com.google.android.tts"
    private fun installed(c: Context, pkg: String) = runCatching { c.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    fun say(text: String?) {
        if (text.isNullOrBlank() || !enabled) return
        val t = tts
        if (t == null || !ready) { waiting = text; return }
        Pitstop.record(Pitstop.Kind.CAR, "Said: \"$text\"")
        worker.execute {
            audio.requestAudioFocus(focus)
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pitstop-${System.nanoTime()}")
        }
    }

    fun stop() { val t = tts ?: return; worker.execute { t.stop() } }
}
