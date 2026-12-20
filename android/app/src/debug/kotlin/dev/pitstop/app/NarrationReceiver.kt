package dev.pitstop.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.util.Locale

/**
 * Debug builds only. Writes one narration line for the demo video to a WAV file, with the same
 * Google voice Pitstop speaks with in the car:
 *   adb shell am broadcast -a dev.pitstop.app.SAY_TO_FILE -n dev.pitstop.app/.NarrationReceiver \
 *     --es name s1 --es text "In a car, you can't read paragraphs."
 * The file lands in /sdcard/Android/data/dev.pitstop.app/files/narration/<name>.wav
 */
class NarrationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text") ?: return
        val name = (intent.getStringExtra("name") ?: "line").filter { it.isLetterOrDigit() || it == '-' }
        val rate = intent.getStringExtra("rate")?.toFloatOrNull() ?: 1.0f
        val out = File(context.getExternalFilesDir(null), "narration").apply { mkdirs() }.resolve("$name.wav")
        val pending = goAsync()
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext, { status ->
            val t = tts ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) { Log.e(TAG, "no tts"); pending.finish(); return@TextToSpeech }
            t.language = Locale.US
            t.voices?.firstOrNull { it.name == intent.getStringExtra("voice") }?.let { t.voice = it }
                ?: t.voices?.filter { it.locale.language == "en" && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
                    ?.maxWithOrNull(compareBy({ it.quality }, { !it.isNetworkConnectionRequired }, { it.locale == Locale.US }))?.let { t.voice = it }
            t.setSpeechRate(rate)
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { Log.i(TAG, "wrote ${out.name} with ${t.voice?.name}"); t.shutdown(); pending.finish() }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { Log.e(TAG, "failed ${out.name}"); t.shutdown(); pending.finish() }
            })
            t.synthesizeToFile(text, null, out, name)
        }, "com.google.android.tts")
    }

    private companion object { const val TAG = "PitstopNarration" }
}
