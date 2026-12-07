/**
 * AudioMonitor — мониторинг звука на динамик телефона (превью + запись/стрим).
 *
 * Вход (USB-граббер / микрофон) НЕЛЬЗЯ открывать двумя AudioRecord сразу: второй получает status -22 и
 * запись не стартует (мухер не получает аудио). Поэтому источник звука всегда ОДИН:
 *  - пока энкодер не пишет — монитор сам держит вход (standalone);
 *  - пока энкодер пишет — монитор отдаёт вход ему и слушает копию его PCM (TappedAudioSource → feed).
 * Включается кнопкой на главном экране (AudioInputs.monitor); жизненный цикл ведёт MainScreen.
 */

package com.kriniks.kcam.feature.streaming.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.kriniks.kcam.core.logging.KLog
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.library.util.sources.audio.AudioSource
import com.pedro.library.util.sources.audio.MicrophoneSource

private const val TAG = "AudioMonitor"
private const val DEFAULT_RATE = 44100

object AudioMonitor {
    private var ctx: Context? = null
    private var standalone: AudioSource? = null
    @Volatile private var track: AudioTrack? = null
    private var trackRate = 0
    private var trackStereo = true

    private var tapped = false          // энкодер сейчас владеет входом
    private var tapRate = DEFAULT_RATE
    private var tapStereo = true
    private var foreground = false      // экран на виду (в фоне микрофон всё равно не отдадут)

    private fun enabled() = ctx?.let { AudioInputs.monitor(it) } == true

    /** Применить текущие настройки (зовётся на старте экрана и при нажатии кнопки). */
    @Synchronized
    fun apply(context: Context) {
        ctx = context.applicationContext
        foreground = true
        refresh()
    }

    /** Экран ушёл с виду: остановить всё (кроме того, что делает энкодер сам). */
    @Synchronized
    fun stop() {
        foreground = false
        stopStandalone()
        releaseTrack()
    }

    /** Энкодер забрал вход: отпускаем свой AudioRecord, слушаем копию его PCM. */
    @Synchronized
    internal fun onEncoderStart(rate: Int, stereo: Boolean) {
        tapped = true; tapRate = rate; tapStereo = stereo
        refresh()
    }

    @Synchronized
    internal fun onEncoderStop() {
        tapped = false
        refresh()
    }

    /** Копия PCM-кадра от энкодерного источника. NON_BLOCKING: монитор не должен тормозить захват. */
    internal fun feed(frame: Frame) {
        write(frame.buffer, frame.offset, frame.size)
    }

    private fun write(buf: ByteArray, off: Int, len: Int) {
        track?.write(buf, off, len, AudioTrack.WRITE_NON_BLOCKING)
    }

    private fun refresh() {
        stopStandalone()
        if (!enabled() || (!foreground && !tapped)) { releaseTrack(); return }
        if (tapped) { ensureTrack(tapRate, tapStereo); return }
        if (!foreground) return
        val c = ctx ?: return
        val usb = AudioInputs.resolveSelected(c)
        val mix = AudioInputs.resolveSelected2(c)
        val src: AudioSource = UsbAudioSource(c, usb, mix)
        if (!src.init(DEFAULT_RATE, true, false, false)) {
            KLog.w(TAG, "monitor source init failed (нет разрешения на микрофон / вход занят)")
            return
        }
        ensureTrack(DEFAULT_RATE, true)
        val t = track
        if (t == null) { src.release(); return }
        src.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) {
                write(frame.buffer, frame.offset, frame.size)
            }
        })
        standalone = src
        KLog.i(TAG, "monitor ON standalone (${if (usb != null) "USB '${usb.productName}'" else "phone mic"})")
    }

    private fun ensureTrack(rate: Int, stereo: Boolean) {
        if (track != null && trackRate == rate && trackStereo == stereo) return
        releaseTrack()
        val mask = if (stereo) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(mask)
                        .build(),
                )
                .setBufferSizeInBytes(AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT) * 2)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also { it.play() }
        }.onFailure { KLog.w(TAG, "monitor AudioTrack failed: ${it.message}") }.getOrNull()
        trackRate = rate; trackStereo = stereo
    }

    private fun stopStandalone() {
        standalone?.let { runCatching { it.stop(); it.release() } }
        if (standalone != null) KLog.i(TAG, "monitor standalone OFF")
        standalone = null
    }

    private fun releaseTrack() {
        val t = track
        track = null
        t?.let { runCatching { it.pause(); it.flush(); it.release() } }
    }
}

/**
 * TappedAudioSource — обёртка энкодерного аудио-входа: PCM идёт энкодеру как обычно, а копия —
 * в [AudioMonitor] (если мониторинг включён). Сам вход открывается ОДИН раз — внутри [inner].
 */
class TappedAudioSource(private val inner: AudioSource, private val delayMs: Int = 0) : AudioSource() {
    private var rate = DEFAULT_RATE
    private var stereo = true
    private var delay: DelayLine? = null

    override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean): Boolean {
        rate = sampleRate; stereo = isStereo
        // Синхронизация записи/эфира с картинкой: видео с граббера позже звука. RootEncoder сам ставит метки времени, поэтому
        // сдвигаем сами сэмплы. Монитор получает звук ДО сдвига (на экране он и так синхронен).
        val dBytes = delayMs * sampleRate / 1000 * 2 * (if (isStereo) 2 else 1)
        delay = if (dBytes > 0) DelayLine(dBytes) else null
        return inner.init(sampleRate, isStereo, echoCanceler, noiseSuppressor)
    }

    override fun start(getMicrophoneData: GetMicrophoneData) {
        AudioMonitor.onEncoderStart(rate, stereo)
        inner.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) {
                AudioMonitor.feed(frame)
                delay?.process(frame.buffer, frame.offset, frame.size)
                getMicrophoneData.inputPCMData(frame)
            }
        })
    }

    override fun stop() {
        inner.stop()
        AudioMonitor.onEncoderStop()
    }

    override fun isRunning(): Boolean = inner.isRunning()

    override fun release() {
        inner.release()
        AudioMonitor.onEncoderStop()
    }

    override fun getMaxInputSize(): Int = inner.getMaxInputSize()

    override fun setMaxInputSize(size: Int) = inner.setMaxInputSize(size)
}

/** Линия задержки PCM на [n] байт (кратно кадру): на выходе то, что пришло n байт назад; сначала тишина. */
internal class DelayLine(private val n: Int) {
    private val ring = ByteArray(n)
    private var pos = 0

    fun process(buf: ByteArray, off: Int, len: Int) {
        for (i in off until off + len) {
            val o = ring[pos]
            ring[pos] = buf[i]
            buf[i] = o
            if (++pos == n) pos = 0
        }
    }
}
