package app.rubblemesh.node

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import kotlin.math.PI
import kotlin.math.sin

/**
 * RING (SPEC §15.3): two-tone alarm on USAGE_ALARM at full alarm volume, vibration and a torch strobe,
 * for 30 s or until RING_STOP. USAGE_ALARM bypasses silent mode; full Do Not Disturb is not bypassed.
 */
class Siren(private val context: Context, private val log: (String) -> Unit) : SirenControl {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val camera = context.getSystemService(CameraManager::class.java)
    @Suppress("DEPRECATION")
    private val vibrator = context.getSystemService(Vibrator::class.java)

    private var ringing = false
    private var track: AudioTrack? = null
    private var savedVolume: Int? = null
    private var torchOn = false
    private val torchId: String? by lazy { findTorch() }

    private val autoStop = Runnable { stopNow() }
    private val strobe = object : Runnable {
        override fun run() {
            setTorch(!torchOn)
            main.postDelayed(this, STROBE_MS)
        }
    }

    override fun ring() {
        main.post(::startNow)
    }

    override fun stop() {
        main.post(::stopNow)
    }

    private fun startNow() {
        stopNow()
        ringing = true
        log("siren on")
        runCatching {
            savedVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        }
        track = runCatching { buildTrack().apply { play() } }.onFailure { log("✗ siren audio: ${it.message}") }.getOrNull()
        runCatching { vibrateAlarm() }
        main.post(strobe)
        main.postDelayed(autoStop, DURATION_MS)
    }

    private fun stopNow() {
        main.removeCallbacks(autoStop)
        main.removeCallbacks(strobe)
        if (!ringing) return
        ringing = false
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
        runCatching { vibrator?.cancel() }
        setTorch(false)
        savedVolume?.let { runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) } }
        savedVolume = null
        log("siren off")
    }

    private fun vibrateAlarm() {
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 600, 300), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs = VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_ALARM).build()
            vibrator?.vibrate(effect, attrs)
        } else {
            @Suppress("DEPRECATION")
            vibrator?.vibrate(
                effect,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
        }
    }

    /** One second of a two-tone siren (960 Hz / 770 Hz), looped forever until stopped. */
    private fun buildTrack(): AudioTrack {
        val samples = ShortArray(SAMPLE_RATE) { i ->
            val freq = if (i < SAMPLE_RATE / 2) 960.0 else 770.0
            (sin(2 * PI * freq * i / SAMPLE_RATE) * Short.MAX_VALUE * 0.9).toInt().toShort()
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()
        track.write(samples, 0, samples.size)
        track.setLoopPoints(0, samples.size, -1)
        return track
    }

    private fun setTorch(on: Boolean) {
        val id = torchId ?: return
        runCatching { camera.setTorchMode(id, on) }
        torchOn = on
    }

    private fun findTorch(): String? = runCatching {
        camera.cameraIdList.firstOrNull {
            camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }.getOrNull()

    private companion object {
        const val SAMPLE_RATE = 22_050
        const val DURATION_MS = 30_000L
        const val STROBE_MS = 200L
    }
}
