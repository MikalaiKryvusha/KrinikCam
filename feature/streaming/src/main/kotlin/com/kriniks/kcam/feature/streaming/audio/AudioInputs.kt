/**
 * AudioInputs — внешние USB-аудиовходы (звук HDMI-граббера, USB-микрофон) и выбор пользователя.
 * Выбор хранится по имени устройства (id меняется при каждом переподключении). Пусто = микрофон планшета.
 */

package com.kriniks.kcam.feature.streaming.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

object AudioInputs {
    private const val PREFS = "kcam_audio"
    private const val KEY = "usb_input_name"

    // USB (граббер/микрофон), проводная гарнитура, Bluetooth-гарнитура (SCO), микрофон телефона.
    private val INPUT_TYPES = setOf(
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    )

    fun usbInputs(ctx: Context, withBuiltin: Boolean = false): List<AudioDeviceInfo> =
        ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { it.type in INPUT_TYPES || (withBuiltin && it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) }

    fun selectedName(ctx: Context): String? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)

    fun select(ctx: Context, name: String?) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (name == null) remove(KEY) else putString(KEY, name)
        }.apply()
    }

    // ВТОРОЙ вход, подмешиваемый к основному (граббер + микрофон ведущего). Пусто = без микса.
    private const val KEY2 = "mix_input_name"
    fun selectedName2(ctx: Context): String? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY2, null)
    fun select2(ctx: Context, name: String?) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (name == null) remove(KEY2) else putString(KEY2, name)
        }.apply()
    }
    fun resolveSelected2(ctx: Context): AudioDeviceInfo? {
        val name = selectedName2(ctx) ?: return null
        return usbInputs(ctx, withBuiltin = true).firstOrNull { it.productName.toString() == name }
    }

    /** Мьют входа: энкодер получает тишину. Только в памяти — новый запуск приложения = звук включён. */
    @Volatile var muted = false

    private const val KEY_DENOISE = "denoise"
    /** Шумоподавление микрофона (системный NoiseSuppressor + ФВЧ 100 Гц против гула вентилятора). По умолчанию вкл. */
    fun denoise(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DENOISE, true)
    fun setDenoise(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DENOISE, on).apply()
    }

    private const val KEY_DELAY = "av_delay_ms"
    /**
     * Задержка звука для синхронизации с картинкой, мс. Видео с граббера идёт позже звука (захват+декод MJPEG) —
     * замер 2026-12-08: звук опережает картинку на ~145 мс. Сдвигается ТОЛЬКО звук в записи/эфире (метки времени); живой монитор уже синхронен с картинкой на экране.
     */
    fun avDelayMs(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_DELAY, 145)
    fun setAvDelayMs(ctx: Context, ms: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_DELAY, ms).apply()
    }

    private const val KEY_MONITOR = "monitor"

    fun monitor(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_MONITOR, false)

    fun setMonitor(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_MONITOR, on).apply()
    }

    /** Выбранное устройство, если оно сейчас подключено; иначе null → микрофон планшета. */
    fun resolveSelected(ctx: Context): AudioDeviceInfo? {
        val name = selectedName(ctx) ?: return null
        return usbInputs(ctx).firstOrNull { it.productName.toString() == name }
    }
}
