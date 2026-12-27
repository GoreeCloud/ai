package com.goreecloud.ai.preview

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/** Listens for the two words. A small recognizer writes down speech sounds, and [HeySound] knows the call among them. All of it happens in memory on this phone. */
internal class WakeWord(context: Context) : AutoCloseable {
    private val recognizer = OnlineRecognizer(context.assets, OnlineRecognizerConfig(featConfig = FeatureConfig(Wav.RATE, 80, 0f),
        modelConfig = OnlineModelConfig(transducer = OnlineTransducerModelConfig("hey/encoder.onnx", "hey/decoder.onnx", "hey/joiner.onnx"), tokens = "hey/tokens.txt", numThreads = 1, provider = "cpu"),
        enableEndpoint = false, decodingMethod = "greedy_search"))
    private val gate = HeyGate()
    private val ears = LEADS.map(::Ear)
    private var pieces = 0

    /** Hears the same sound as the others, but a little later. The recognizer works in steps of a third of a second, and a word that falls badly between two steps for one ear falls well for another. */
    private inner class Ear(private val lead: Int) {
        private val finder = HeySound.Finder()
        private var stream: OnlineStream? = null
        fun hears(sound: FloatArray): Boolean {
            val into = stream ?: recognizer.createStream("").also { stream = it; it.acceptWaveform(FloatArray(lead), Wav.RATE) }
            into.acceptWaveform(sound, Wav.RATE)
            while (recognizer.isReady(into)) {
                recognizer.decode(into)
                val now = recognizer.getResult(into)
                if (finder.calls(now.tokens, now.timestamps)) return true
            }
            return false
        }
        fun forget() { stream?.release(); stream = null; finder.forget() }
    }

    /** [piece] is a tenth of a second. True when a call ended just now. */
    fun hear(piece: ByteArray): Boolean {
        for (part in gate.hear(piece)) {
            // Afresh with every new sound after a quiet moment, and in long talk now and then, so that it never grows.
            if (gate.begins() && pieces > 0 || pieces > LONG) forget()
            pieces++
            val sound = FloatArray(part.size / 2) { ((part[it * 2].toInt() and 255) or (part[it * 2 + 1].toInt() shl 8)).toShort() / 32768f }
            if (ears.any { it.hears(sound) }) { rest(); return true }
        }
        return false
    }

    private fun forget() { ears.forEach { it.forget() }; pieces = 0 }
    fun rest() { gate.rest(); forget() }
    override fun close() { forget(); recognizer.release() }
    private companion object {
        const val LONG = 600
        /** The silence before the sound for each ear, a third of a step apart. */
        val LEADS = listOf(5_328, 7_040, 8_752)
    }
}
