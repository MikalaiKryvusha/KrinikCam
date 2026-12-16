/**
 * UsbAudioSource — аудио-вход RootEncoder с ЯВНЫМ устройством (звук HDMI-граббера / USB-микрофона).
 *
 * Штатный MicrophoneSource библиотеки пишет только со входа по умолчанию (микрофон планшета).
 * Здесь тот же PCM-конвейер, но AudioRecord жёстко привязан к [device] через setPreferredDevice.
 * Подменяется через StreamBase.changeAudioSource (см. RtmpStreamer.prepareAudioFor).
 */

package com.kriniks.kcam.feature.streaming.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.kriniks.kcam.core.logging.KLog
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.library.util.sources.audio.AudioSource

private const val TAG = "UsbAudioSource"

/**
 * [device] = основной вход (null → микрофон по умолчанию); [mixDevice] = второй вход, ПОДМЕШИВАЕМЫЙ к основному
 * (граббер + микрофон ведущего). Микс: блокирующее чтение основного + неблокирующее второго, сумма с обрезкой.
 * [NOT-TESTED] на устройстве.
 */
class UsbAudioSource(
    private val ctx: Context,
    private val device: AudioDeviceInfo?,
    private val mixDevice: AudioDeviceInfo? = null,
) : AudioSource() {
    private var record2: Src? = null
    private val effects = mutableListOf<android.media.audiofx.AudioEffect>()
    private var denoise = false
    private var hpf1: Hpf? = null
    private var hpf2: Hpf? = null
    private var outRate = 44100
    private var outCh = 2

    private var record: Src? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    // Размер PCM-куска = 1024 сэмпла стерео (= один AAC-кадр). Его же сообщаем энкодеру через
    // getMaxInputSize: раньше отдавали 0, а читали кусками по размеру буфера AudioRecord — кадр не влезал во
    // входной буфер кодека, хвост терялся (звук «в 2 раза быстрее» и мусор).
    private var maxInput = 4096
    private var am: AudioManager? = null

    /** Встроенный микрофон телефона: пришиваем к нему «телефонный» вход, чтобы Bluetooth-гарнитура его не перехватывала. */
    private fun builtinMic(): AudioDeviceInfo? =
        ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    /** Bluetooth-гарнитуре нужен ОТКРЫТЫЙ SCO-канал (подключение асинхронное), иначе AudioRecord пишет тишину. */
    @Suppress("DEPRECATION")
    private fun openSco(): Boolean {
        val m = ctx.getSystemService(AudioManager::class.java)
        if (am == null) { am = m; m.mode = AudioManager.MODE_IN_COMMUNICATION; m.startBluetoothSco() }
        val f = android.content.IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
        repeat(40) {
            val st = ctx.registerReceiver(null, f)?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
            if (st == AudioManager.SCO_AUDIO_STATE_CONNECTED) return true
            Thread.sleep(100)
        }
        KLog.w(TAG, "Bluetooth SCO не поднялся за 4 с")
        return false
    }

    @SuppressLint("MissingPermission") // RECORD_AUDIO запрашивается приложением до старта стрима
    private fun buildRec(dev: AudioDeviceInfo?, rate: Int, ch: Int): AudioRecord? {
        val mask = if (ch == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val min = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val rec = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(mask)
                        .build(),
                )
                .setBufferSizeInBytes(min * 4)
                .build()
        } catch (e: Exception) {
            KLog.w(TAG, "AudioRecord build failed: ${e.message}")
            return null
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED || (dev != null && !rec.setPreferredDevice(dev))) {
            KLog.w(TAG, "audio '${dev?.productName}' ${rate}Hz/${ch}ch rejected (state=${rec.state})")
            rec.release()
            return null
        }
        return rec
    }

    private fun build(dev: AudioDeviceInfo?): Src? {
        val d = dev ?: builtinMic()
        var src: Src? = null
        if (d?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            // SCO отдаёт только 16/8 кГц моно — пишем так и переводим на частоту эфира.
            if (openSco()) for (r in intArrayOf(16000, 8000)) {
                val rec = buildRec(d, r, 1) ?: continue
                KLog.i(TAG, "Bluetooth mic '${d.productName}' открыт на ${r} Гц моно")
                src = Src(rec, r, 1, outRate, outCh); break
            }
        } else {
            buildRec(d, outRate, outCh)?.let { src = Src(it, outRate, outCh, outRate, outCh) }
        }
        val s = src ?: return null
        // Шумоподавление системой — только на микрофоне (не на граббере); эффекта может не быть на устройстве.
        if (denoise && isMic(dev) && android.media.audiofx.NoiseSuppressor.isAvailable()) {
            android.media.audiofx.NoiseSuppressor.create(s.rec.audioSessionId)?.let { it.enabled = true; effects += it }
        }
        return s
    }

    override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean): Boolean {
        outRate = sampleRate; outCh = if (isStereo) 2 else 1
        KLog.d(TAG, "inputs: " + AudioInputs.usbInputs(ctx, true).joinToString { "'${it.productName}'/t${it.type}" })
        denoise = AudioInputs.denoise(ctx)
        if (denoise) {
            if (isMic(device)) hpf1 = Hpf(outCh, sampleRate)
            if (mixDevice != null && isMic(mixDevice)) hpf2 = Hpf(outCh, sampleRate)
        }
        // Основной вход не открылся (напр. Bluetooth отвалился) → не валим эфир, берём микрофон телефона.
        record = build(device) ?: if (device != null) build(null) else null
        if (record == null) return false
        if (mixDevice != null) {
            record2 = build(mixDevice)   // не вышло → эфир идёт без микса
            if (record2 == null) KLog.w(TAG, "mix input '${mixDevice.productName}' unavailable — основной вход один")
        }
        KLog.i(TAG, "audio input created: '${device?.productName ?: "phone mic"}'" +
            (if (record2 != null) " + mix '${mixDevice?.productName}'" else "") +
            " ${sampleRate}Hz ${if (isStereo) "stereo" else "mono"}")
        return true
    }

    override fun start(getMicrophoneData: GetMicrophoneData) {
        val rec = record ?: return
        if (running) return
        rec.rec.startRecording()
        record2?.rec?.startRecording()
        running = true
        val size = maxInput
        thread = Thread({
            while (running) {
                val buf = ByteArray(size)
                val n = rec.read(buf, size, true)
                val r2 = record2
                if (n > 0) hpf1?.process(buf, n)
                if (n > 0 && r2 != null) mixInto(buf, n, r2)
                // Мьют глушит только МИКРОФОН (не-USB вход); звук граббера идёт всегда.
                if (n > 0 && AudioInputs.muted && isMic(device)) java.util.Arrays.fill(buf, 0, n, 0)
                if (n > 0) getMicrophoneData.inputPCMData(Frame(buf, 0, n, System.nanoTime() / 1000))
                else if (n < 0) break   // ERROR_* — вытащили граббер: выходим, стрим переживёт тишину
            }
        }, "UsbAudioSource").also { it.start() }
    }

    private val buf2 = ByteArray(8192)

    // Микрофон = телефон (null) / проводная / Bluetooth. USB-вход считаем граббером (USB-микрофон от него не отличить).
    private fun isMic(d: AudioDeviceInfo?) =
        d == null || (d.type != AudioDeviceInfo.TYPE_USB_DEVICE && d.type != AudioDeviceInfo.TYPE_USB_HEADSET)

    /** Подмешивает в [buf] PCM второго входа (недобор = тишина), сумма 16-bit с обрезкой. */
    private fun mixInto(buf: ByteArray, n: Int, r2: Src) {
        val got = r2.read(buf2, minOf(n, buf2.size), false).coerceAtLeast(0)
        if (got > 0) hpf2?.process(buf2, got)
        var i = 0
        while (i + 1 < got) {
            val a = (buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)
            val b = if (AudioInputs.muted && isMic(mixDevice)) 0 else (buf2[i].toInt() and 0xFF) or (buf2[i + 1].toInt() shl 8)
            val m = (a + b).coerceIn(-32768, 32767)
            buf[i] = m.toByte(); buf[i + 1] = (m shr 8).toByte()
            i += 2
        }
    }

    override fun stop() {
        running = false
        thread?.let { if (it !== Thread.currentThread()) it.join(500) }
        thread = null
        runCatching { record?.rec?.stop() }
        runCatching { record2?.rec?.stop() }
        // SCO закрываем сразу при остановке, не дожидаясь release — иначе он залипает и уводит звук телефона в гарнитуру.
        @Suppress("DEPRECATION") am?.let { it.stopBluetoothSco(); it.mode = AudioManager.MODE_NORMAL }; am = null
    }

    override fun isRunning(): Boolean = running

    override fun release() {
        stop()
        record?.rec?.release()
        record = null
        record2?.rec?.release()
        record2 = null
        effects.forEach { runCatching { it.release() } }; effects.clear()
    }

    override fun getMaxInputSize(): Int = maxInput

    override fun setMaxInputSize(size: Int) { if (size > 0) maxInput = size }
}

/** ФВЧ ~100 Гц + спектральное шумоподавление [SpectralNr] на 16-bit interleaved PCM (вентилятор, гул). */
private class Hpf(private val ch: Int, rate: Int) {
    private val a = Math.exp(-2.0 * Math.PI * 100.0 / rate).toFloat()
    private val px = FloatArray(ch)
    private val py = FloatArray(ch)
    private val nr = Array(ch) { SpectralNr() }

    fun process(buf: ByteArray, n: Int) {
        var i = 0
        var c = 0
        while (i + 1 < n) {
            val x = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toFloat()
            val y = a * (py[c] + x - px[c])
            px[c] = x; py[c] = y
            val o = nr[c].push(y).toInt().coerceIn(-32768, 32767)
            buf[i] = o.toByte(); buf[i + 1] = (o shr 8).toByte()
            i += 2; c = if (c + 1 == ch) 0 else c + 1
        }
    }
}

/**
 * Вход с приведением к формату эфира: если источник пишет не на частоте/каналах энкодера (Bluetooth SCO = 16 кГц моно),
 * потоково пересэмплируем линейной интерполяцией и размножаем моно в стерео.
 */
private class Src(val rec: AudioRecord, private val srcRate: Int, private val srcCh: Int, outRate: Int, private val outCh: Int) {
    private val direct = srcRate == outRate && srcCh == outCh
    private val step = srcRate.toDouble() / outRate
    private var phase = 0.0
    private var prev = 0

    /** Читает до [bytes] байт в формате эфира; возвращает число байт (или код ошибки AudioRecord < 0). */
    fun read(dst: ByteArray, bytes: Int, blocking: Boolean): Int {
        val mode = if (blocking) AudioRecord.READ_BLOCKING else AudioRecord.READ_NON_BLOCKING
        if (direct) return rec.read(dst, 0, bytes, mode)
        val outFrames = bytes / (2 * outCh)
        val need = maxOf(1, (outFrames * step).toInt() - 1)
        val tmp = ShortArray(need)
        val got = rec.read(tmp, 0, need, mode)
        if (got <= 0) return got
        var o = 0
        for (i in 0 until got) {
            val x = tmp[i].toInt()
            while (phase < 1.0 && o < outFrames) {
                val v = (prev + (x - prev) * phase).toInt()
                for (c in 0 until outCh) {
                    val p = (o * outCh + c) * 2
                    dst[p] = v.toByte(); dst[p + 1] = (v shr 8).toByte()
                }
                o++
                phase += step
            }
            phase -= 1.0
            prev = x
        }
        return o * outCh * 2
    }
}
