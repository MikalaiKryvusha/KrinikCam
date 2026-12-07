/**
 * GifOverlay — анимированные GIF как слой-картинка сцены.
 *
 * Слой остаётся обычным `Layer.Image(bitmap)`: [decode] возвращает ПЕРВЫЙ кадр, а остальные кадры и исходные
 * байты кладёт в реестр, ключ — этот Bitmap. Так не меняются ни модель слоя, ни сериализация, ни дубли
 * слоёв (дубль делит тот же Bitmap). Композитор спрашивает [animationOf] и по времени выбирает кадр;
 * хранилище сохраняет исходный GIF (см. ImageOverlayStore). Кадры снимаются через android.graphics.Movie
 * (только GIF, но с корректной прозрачностью и дисposal) заранее — в GL летят готовые Bitmap.
 *
 * shortcut: кадры предрендерены с потолком (480px по большой стороне, ≤60 кадров ≈ 30 МБ), длинные GIF
 * прореживаются по времени; upgrade — потоковый декод AnimatedImageDrawable, если понадобятся длинные/большие GIF.
 */

package com.kriniks.kcam.feature.streaming.scene

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Movie
import com.kriniks.kcam.core.logging.KLog
import java.util.Collections
import java.util.WeakHashMap

private const val TAG = "GifOverlay"
private const val MAX_DIM = 480
private const val MAX_FRAMES = 60
private const val MIN_FRAME_MS = 50

/** [rest] — кадры 1..N (кадр 0 — сам ключ-Bitmap, чтобы значение не держало ключ и реестр чистился GC). */
class GifAnimation(val bytes: ByteArray, private val rest: List<Bitmap>, private val frameMs: Int) {
    val allFrames: (Bitmap) -> List<Bitmap> = { first -> listOf(first) + rest }

    fun frameAt(first: Bitmap, nowMs: Long): Bitmap {
        val n = rest.size + 1
        val i = ((nowMs / frameMs) % n).toInt()
        return if (i == 0) first else rest[i - 1]
    }
}

object GifOverlay {
    private val registry: MutableMap<Bitmap, GifAnimation> = Collections.synchronizedMap(WeakHashMap())

    fun isGif(bytes: ByteArray): Boolean =
        bytes.size > 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()

    fun animationOf(bitmap: Bitmap): GifAnimation? = registry[bitmap]

    /** Декод GIF → первый кадр (слой); анимация регистрируется. null — не GIF/битый. */
    fun decode(bytes: ByteArray): Bitmap? {
        val movie = runCatching { Movie.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        if (movie == null || movie.width() <= 0 || movie.height() <= 0) {
            KLog.w(TAG, "decode: не GIF или битый файл")
            return null
        }
        val scale = minOf(1f, MAX_DIM.toFloat() / maxOf(movie.width(), movie.height()))
        val w = (movie.width() * scale).toInt().coerceAtLeast(1)
        val h = (movie.height() * scale).toInt().coerceAtLeast(1)
        val dur = movie.duration()
        val frameMs = if (dur <= 0) MIN_FRAME_MS else maxOf(MIN_FRAME_MS, dur / MAX_FRAMES)
        val count = if (dur <= 0) 1 else minOf(MAX_FRAMES, (dur + frameMs - 1) / frameMs).coerceAtLeast(1)
        val frames = ArrayList<Bitmap>(count)
        for (i in 0 until count) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)   // прозрачный фон
            if (dur > 0) movie.setTime((i * frameMs) % dur)
            val c = Canvas(bmp)
            c.scale(scale, scale)
            movie.draw(c, 0f, 0f)
            frames.add(bmp)
        }
        val first = frames[0]
        if (frames.size > 1) registry[first] = GifAnimation(bytes, frames.drop(1), frameMs)
        else registry[first] = GifAnimation(bytes, emptyList(), frameMs)
        KLog.i(TAG, "GIF: ${movie.width()}x${movie.height()} → ${w}x${h}, ${frames.size} кадров, шаг ${frameMs}мс, ${dur}мс")
        return first
    }
}
