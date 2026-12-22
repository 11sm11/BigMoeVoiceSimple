package com.atlas.bigmoe.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * On-device Sherpa-ONNX Keyword Spotter (GigaSpeech 3.3M int8 Zipformer) running over AudioRecord.
 * Copies the bundled assets once to `filesDir/kws`, writes the user's dynamic `keywords.txt`,
 * and runs model init + streaming 16 kHz mono audio on a dedicated background thread.
 */
class KwsEngine(private val appContext: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val running = AtomicBoolean(false)
    private val generation = AtomicLong(0L)

    private var vocab: Set<String> = emptySet()
    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var audioRecord: AudioRecord? = null
    private var worker: Thread? = null

    private var activeKeywordsSpec: String = ""
    private var activeThreshold: Float = -1f

    /**
     * Starts (or restarts) streaming wake-word detection on a background thread.
     * Immediately stops AudioRecord before invoking [onDetected] so Settings STT can own the mic cleanly.
     */
    fun start(
        wakeWordsRaw: String,
        threshold: Float,
        useCommunicationSource: Boolean,
        preferredInputDevice: AudioDeviceInfo? = null,
        onDetected: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        stopListening()
        val gen = generation.incrementAndGet()
        running.set(true)
        val t = Thread({
            runStartAndAudioLoop(
                gen = gen,
                wakeWordsRaw = wakeWordsRaw,
                threshold = threshold,
                useCommunicationSource = useCommunicationSource,
                preferredInputDevice = preferredInputDevice,
                onDetected = onDetected,
                onError = onError,
            )
        }, "bigmoe-kws-audio")
        t.priority = Thread.NORM_PRIORITY
        synchronized(lock) { worker = t }
        t.start()
    }

    /** Stops AudioRecord immediately without tearing down the loaded ONNX model. */
    fun stopListening() {
        generation.incrementAndGet()
        running.set(false)
        val oldRecord: AudioRecord?
        val oldWorker: Thread?
        synchronized(lock) {
            oldRecord = audioRecord
            audioRecord = null
            oldWorker = worker
            worker = null
        }
        runCatching { oldRecord?.stop() }
        runCatching { oldRecord?.release() }
        if (oldWorker != null && oldWorker !== Thread.currentThread()) {
            runCatching { oldWorker.join(500) }
        }
    }

    /** Releases both AudioRecord and the native Sherpa-ONNX KeywordSpotter. */
    fun release() {
        stopListening()
        synchronized(lock) {
            runCatching { stream?.release() }
            stream = null
            runCatching { spotter?.release() }
            spotter = null
            activeKeywordsSpec = ""
            activeThreshold = -1f
        }
    }

    private fun isCurrent(gen: Long): Boolean = running.get() && generation.get() == gen

    private fun postErrorIfCurrent(gen: Long, onError: (String) -> Unit, msg: String) {
        if (generation.get() != gen) return
        running.set(false)
        mainHandler.post {
            if (generation.get() == gen) onError(msg)
        }
    }

    private fun runStartAndAudioLoop(
        gen: Long,
        wakeWordsRaw: String,
        threshold: Float,
        useCommunicationSource: Boolean,
        preferredInputDevice: AudioDeviceInfo?,
        onDetected: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val kwsDir = try {
            ensureModelFiles()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to prepare KWS model files", t)
            postErrorIfCurrent(gen, onError, "Could not load wake-word model: ${t.message ?: "storage error"}")
            return
        }
        if (!isCurrent(gen)) return

        val keywordsSpec = try {
            WakeWordTokenizer.formatKeywordsFile(wakeWordsRaw, vocab)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to format wake-word phrases", t)
            postErrorIfCurrent(gen, onError, "Could not parse wake words: ${t.message ?: "invalid phrase"}")
            return
        }
        if (keywordsSpec.isBlank() || !WakeWordTokenizer.isValidKeywordsSpec(keywordsSpec, vocab)) {
            Log.e(TAG, "Invalid KWS keywords spec: $keywordsSpec")
            postErrorIfCurrent(gen, onError, "Add at least one English wake word in Settings.")
            return
        }

        try {
            ensureSpotter(kwsDir, keywordsSpec, threshold)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize Sherpa-ONNX KeywordSpotter", t)
            postErrorIfCurrent(gen, onError, "Wake-word engine failed to start: ${t.message ?: "init error"}")
            return
        }
        if (!isCurrent(gen)) return

        runAudioLoop(gen, useCommunicationSource, preferredInputDevice, onDetected, onError)
    }

    private fun ensureModelFiles(): File {
        val dir = File(appContext.filesDir, "kws")
        if (!dir.exists()) dir.mkdirs()
        for (name in MODEL_FILES) {
            val out = File(dir, name)
            if (!out.exists() || out.length() == 0L) {
                appContext.assets.open("kws/$name").use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
        if (vocab.isEmpty()) {
            vocab = WakeWordTokenizer.parseTokensTxt(File(dir, "tokens.txt").readText())
        }
        return dir
    }

    private fun ensureSpotter(kwsDir: File, keywordsSpec: String, threshold: Float) {
        synchronized(lock) {
            if (spotter != null && activeKeywordsSpec == keywordsSpec && activeThreshold == threshold) {
                val s = spotter!!
                runCatching { stream?.release() }
                stream = s.createStream()
                return
            }
            runCatching { stream?.release() }
            stream = null
            runCatching { spotter?.release() }
            spotter = null

            val keywordsFile = File(kwsDir, "keywords.txt")
            keywordsFile.writeText(keywordsSpec)

            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = File(kwsDir, "encoder.int8.onnx").absolutePath,
                        decoder = File(kwsDir, "decoder.int8.onnx").absolutePath,
                        joiner = File(kwsDir, "joiner.int8.onnx").absolutePath,
                    ),
                    tokens = File(kwsDir, "tokens.txt").absolutePath,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu",
                ),
                maxActivePaths = 4,
                keywordsFile = keywordsFile.absolutePath,
                keywordsScore = KEYWORDS_SCORE,
                keywordsThreshold = threshold,
                numTrailingBlanks = 1,
            )

            val created = KeywordSpotter(assetManager = null, config = config)
            spotter = created
            stream = created.createStream()
            activeKeywordsSpec = keywordsSpec
            activeThreshold = threshold
        }
    }

    @SuppressLint("MissingPermission")
    private fun runAudioLoop(
        gen: Long,
        useCommunicationSource: Boolean,
        preferredInputDevice: AudioDeviceInfo?,
        onDetected: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            postErrorIfCurrent(gen, onError, "Microphone audio format not supported.")
            return
        }
        val bufBytes = maxOf(minBuf * 2, CHUNK_SAMPLES * 2 * 4)
        val source = if (useCommunicationSource) {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        val recorder = try {
            AudioRecord(
                source,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufBytes,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "AudioRecord creation failed", t)
            postErrorIfCurrent(gen, onError, "Microphone permission or audio device unavailable.")
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            postErrorIfCurrent(gen, onError, "Could not initialize microphone for wake word.")
            return
        }

        if (preferredInputDevice != null) {
            val routed = runCatching { recorder.setPreferredDevice(preferredInputDevice) }.getOrDefault(false)
            if (!routed) {
                Log.w(TAG, "setPreferredDevice(${preferredInputDevice.productName}) returned false; using default input")
            }
        }

        synchronized(lock) {
            if (!isCurrent(gen)) {
                runCatching { recorder.release() }
                return
            }
            audioRecord = recorder
        }

        val pcm = ShortArray(CHUNK_SAMPLES)
        val samples = FloatArray(CHUNK_SAMPLES)

        try {
            recorder.startRecording()
            while (isCurrent(gen)) {
                val read = recorder.read(pcm, 0, pcm.size)
                if (read <= 0) {
                    if (read < 0 && isCurrent(gen)) {
                        Thread.sleep(30)
                    }
                    continue
                }
                for (i in 0 until read) {
                    samples[i] = pcm[i] / 32768.0f
                }
                val chunk = if (read == samples.size) samples else samples.copyOf(read)

                val detected = synchronized(lock) {
                    val s = spotter ?: return@synchronized ""
                    val st = stream ?: return@synchronized ""
                    st.acceptWaveform(chunk, SAMPLE_RATE)
                    while (s.isReady(st)) {
                        s.decode(st)
                    }
                    val kw = s.getResult(st).keyword.trim()
                    if (kw.isNotEmpty()) {
                        s.reset(st)
                    }
                    kw
                }

                if (detected.isNotEmpty() && isCurrent(gen)) {
                    running.set(false)
                    runCatching { recorder.stop() }
                    runCatching { recorder.release() }
                    synchronized(lock) {
                        if (audioRecord === recorder) audioRecord = null
                    }
                    val readable = WakeWordTokenizer.displayKeyword(detected)
                    mainHandler.post {
                        if (generation.get() == gen) onDetected(readable)
                    }
                    return
                }
            }
        } catch (t: Throwable) {
            if (isCurrent(gen)) {
                Log.e(TAG, "KWS audio loop error", t)
                postErrorIfCurrent(gen, onError, "Wake-word listening stopped: ${t.message ?: "audio error"}")
            }
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            synchronized(lock) {
                if (audioRecord === recorder) audioRecord = null
            }
        }
    }

    companion object {
        private const val TAG = "KwsEngine"
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_SAMPLES = 1600 // 100 ms
        private const val KEYWORDS_SCORE = 1.5f
        private val MODEL_FILES = listOf(
            "encoder.int8.onnx",
            "decoder.int8.onnx",
            "joiner.int8.onnx",
            "tokens.txt",
        )
    }
}
