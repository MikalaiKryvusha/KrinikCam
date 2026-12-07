/**
 * CompositorVideoSource — НАШ GL-композитор слоёв как единственный базовый VideoSource RootEncoder
 * (Idea 25, «мобильный OBS»). Сам рисует ВСЕ слои сцены (камера-OES + картинки + …) в SurfaceTexture
 * энкодера; RootEncoder кодирует готовый композит и блитит его в превью. Камера тут — обычный слой
 * ВНУТРИ композитора (удаляемый/переставляемый), а не «особенный» базовый источник.
 *
 * Почему так (см. bugs/18 + plans/ideas/25): путь «камера = SurfaceFilterRender-фильтр RootEncoder» не
 * доходил до энкодера. Свой композитор отдаёт ОДИН готовый кадр базовым источником → доходит тривиально.
 *
 * ШАГ 1 (сейчас): EGL→энкодер, рисуем ЧЁРНЫЙ кадр @30fps (пустая база OBS). Дальше слои:
 * картинка (2D-текстура), камера (OES external texture), z-order/трансформа.
 *
 * Весь GL — на одном выделенном потоке (EglCore создаётся и используется только там).
 */

package com.kriniks.kcam.feature.streaming.gl

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import com.kriniks.kcam.core.logging.KLog
// plans/18 Ф2 — тип перехода между сценами (домен сцен того же модуля).
import com.kriniks.kcam.feature.streaming.scene.GifOverlay
import com.kriniks.kcam.feature.streaming.scene.NetworkSlateImage
import com.kriniks.kcam.feature.streaming.scene.SceneTransition
import com.pedro.library.util.sources.video.VideoSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TAG = "CompositorVideoSource"
private const val FPS = 30L
private const val FRAME_MS = 1000L / FPS
private const val FRAME_NS = 1_000_000_000L / FPS

// plans/sourses_timeout — заглушка «нет сигнала» как СОСТОЯНИЕ слоя-камеры (Криник: «живёт ВНУТРИ слоя»).
private const val STANDBY_HOLD_MS = 10_000L   // держим последний кадр до показа заглушки (Криник: до 10с)
// ↑ ПОДТВЕРЖДЕНО владельцем 2026-08-02 (interviews/interview_022 В2=а): 10 с оставляем осознанно —
// дольше держим кадр = микро-разрывы USB зритель не замечает; короче = заглушка мигает чаще.
// Июньское ТЗ (interview_004 Q5) называло 5 с — это число УСТАРЕЛО, не «чинить» его обратно.
// bug 62 — свежесозданному слоту (go-live/stop РЕИНИТит GL → слот пересоздаётся с hasEverHadFrame=false)
// даём время догнать ПЕРВЫЙ кадр ПЕРЕД показом заглушки. Иначе на старте/стопе трансляции заглушка мигает,
// пока камера-продюсер переоткрывается. Для слота без кадров это окно = время с момента его создания (initGl).
private const val STANDBY_STARTUP_GRACE_MS = 2500L
private const val STANDBY_FADE_MS = 500f      // плавный фейд появления/исчезновения заглушки
private const val STANDBY_PULSE_MS = 1600f    // период «дыхания» заголовка (пульс альфы, как старое превью)
private const val STANDBY_PULSE_MIN = 0.55f   // минимальная альфа заголовка в пульсе (макс = 1.0)

/**
 * Описание слоя для GL-композитора (z-order = порядок в списке, снизу вверх).
 *
 * Трансформа (PiP, Idea 25 шаг 4) — нормализована к кадру: [scale] доля кадра, [cx],[cy] центр в [0,1]
 * (0,0=верх-лево), [alpha] прозрачность. Дефолт — во весь кадр по центру (как было до трансформы).
 */
sealed interface CompositorLayer {
    val scale: Float
    val cx: Float
    val cy: Float
    val alpha: Float
    /** Поворот СОДЕРЖИМОГО слоя внутри сцены, градусы CW (interview_006 Q3: «слои как в Photoshop»). */
    val rotation: Int

    /**
     * Слой камеры (OES external texture). [id] — id слоя сцены: ключ per-слойного ресурса камеры
     * (CameraSlot: своя OES/SurfaceTexture/снапшот/заглушка). Несколько Camera-слоёв с разными id =
     * НЕЗАВИСИМЫЕ камеры одновременно (мульти-источники, idea 21 Фаза B).
     *
     * [mirrorOf] (bug 58 / шаринг фида) — если задан, слой НЕ держит своего продюсера, а РИСУЕТ кадр
     * слота слоя-ПЕРВИЧНОГО [mirrorOf] со СВОЕЙ трансформой (как OBS «дублировать источник»). Так один
     * физический источник (одно открытие устройства) раздаётся в несколько слоёв — без второго open
     * того же устройства (который крешил, bug 58). null = слой сам первичный (свой слот/продюсер).
     */
    data class Camera(
        val id: String = "camera",
        val mirrorOf: String? = null,
        override val scale: Float = 1f,
        override val cx: Float = 0.5f,
        override val cy: Float = 0.5f,
        override val alpha: Float = 1f,
        override val rotation: Int = 0,
    ) : CompositorLayer

    /** Слой-картинка (2D-текстура из bitmap). */
    data class Image(
        val bitmap: android.graphics.Bitmap,
        override val scale: Float = 1f,
        override val cx: Float = 0.5f,
        override val cy: Float = 0.5f,
        override val alpha: Float = 1f,
        override val rotation: Int = 0,
    ) : CompositorLayer
}

class CompositorVideoSource : VideoSource() {

    private var surface: Surface? = null
    // Bug 29.3: держим ССЫЛКУ на выходную SurfaceTexture энкодера, чтобы РЕСАЙЗИТЬ её буфер на смене
    // поворота БЕЗ пересоздания (и без рестарта композитора → камера не переоткрывается).
    private var outputSurfaceTexture: SurfaceTexture? = null
    private var eglCore: EglCore? = null
    private var eglSurface: EGLSurface? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var running = false
    private var encW = 1920
    private var encH = 1080

    private var renderer: GlQuadRenderer? = null

    // ── Двухпроходный рендер через FBO (bug 29.2, отвязка камеры от холста) ──────────────
    // Проход 1: рисуем сцену (камера в НАТИВНОМ 16:9-буфере + оверлеи) в ФИКСИРОВАННЫЙ 16:9 FBO —
    // аспект-корректно, БЕЗ поворота холста. Проход 2: блитим FBO-текстуру в выходной кадр (encW×encH)
    // с поворотом холста (поворот тексов: FBO 1920×1080 повёрнутый 90° = 1080×1920 = портретный выход,
    // 1:1, без искажения). Камера ВСЕГДА 16:9, не сжимается; поворот — отдельный финальный шаг.
    private var sceneFbo = 0
    private var sceneTex = 0

    // ── plans/18 Фаза 2 (Криник) — ПЕРЕХОДЫ МЕЖДУ СЦЕНАМИ ────────────────────────────────────────
    // Держим СНИМОК СТАРОЙ сцены (весь композит целиком) в своём FBO и рисуем его ПОВЕРХ новой сцены,
    // пока идёт переход. Это решает две задачи разом:
    //   1) эффект (фейд/выезд), который просил Криник — тип и длительность живут в профиле сцены;
    //   2) ЧЁРНОЕ ОКНО при смене физ-камеры: у новой сцены свои слоты-камеры (другие id слоёв), их
    //      снапшоты пусты, а встроенная камера открывается ~1-2с → зритель видел чёрный прямоугольник.
    //      Теперь снимок старой сцены ДЕРЖИТСЯ, пока новая не отдаст первый кадр, и только потом
    //      начинается сам эффект. Чернота исчезает как класс.
    //   3) plans/20 (правка Криника): уходящая сцена не ЗАМИРАЕТ — снимок работает лишь БАЗОЙ, а её
    //      живые слои дорисовываются поверх каждый кадр, пока переход не доиграл.
    //      [TESTED: 2026-07-26 · живьём на Titan 1: вебка→селфи уходящий слой +42 кадра за переход (живой), селфи→вебка встроенная замирает (retired=0), одна вебка в обеих сценах live=1 без касания камеры; стресс 4 переключений подряд — 4 begin/4 finish, сироты погашены, 0 крашей; худший кадр 10мс]
    private var transFbo = 0
    private var transTex = 0
    private var transHasFrame = false                 // снимок старой сцены реально снят
    // plans/20 C2 — СТАТИЧНЫЙ снимок уходящей сцены. Раньше он ЖЕ и показывался (сцена замирала);
    // теперь это лишь БАЗА: в ней слои, чьи продюсеры уже мертвы, а живые слои дорисовываются поверх
    // каждый кадр в transTex.
    private var transBaseTex = 0
    private var transActive = false
    private var transStarted = false                  // фаза эффекта пошла (новая сцена готова)
    private var transType = SceneTransition.FADE
    private var transDurationMs = 0
    private var transStartMs = 0L
    private var transHoldStartMs = 0L
    private val transPosM = FloatArray(16)
    // plans/20 B3 — ТЕЛЕМЕТРИЯ перехода (наблюдаемость ДО фичи «живая уходящая сцена»): сколько кадров
    // забрал КАЖДЫЙ слот за время перехода. Ноль у уходящего слоя = сцена всё-таки замерла, и ставить
    // [TESTED] на живость НЕЛЬЗЯ. Плюс худшее время кадра — удвоение проходов не должно ронять fps.
    private val transFramesAtBegin = HashMap<String, Int>()
    private var transBeganAtMs = 0L
    private var transEffectStartMs = 0L
    private var transMaxFrameMs = 0L
    private val canvasTexM = FloatArray(16) // матрица поворота тексов для прохода 2 (переиспользуем)

    // Упорядоченный список слоёв (z-order СНИЗУ ВВЕРХ) — из Scene. Камера и картинки РАВНОПРАВНЫ
    // и идут в порядке сцены (камера переставляема, как в OBS).
    @Volatile private var requestedLayers: List<CompositorLayer> = emptyList()
    // plans/20 C1 — КОПИЯ списка слоёв, живущая ТОЛЬКО на GL-потоке. Раньше рендер читал volatile
    // requestedLayers, и beginTransition (пост в GL) мог увидеть УЖЕ НОВЫЙ набор — снимок уходящей
    // сцены получился бы снимком входящей. Теперь актуальный набор обновляется В GL-посте setLayers,
    // строго ПОСЛЕ поста beginTransition (FIFO одного handler'а) → уходящая сцена всегда та, что была.
    private var sceneLayers: List<CompositorLayer> = emptyList()
    // ГОНКА, пойманная замером 2026-07-26: между beginTransition и постом setLayers набор слоёв ещё
    // СТАРЫЙ, а его слоты уже отцеплены в retiringSlots → cameraSlots пуст, и гейт готовности принимал
    // это за «новая сцена готова» (удержание схлопывалось в 2мс, входящая камера не успевала прогреться).
    // Поколение растёт в посте setLayers; переход не считает сцену готовой, пока оно не изменилось.
    private var layersGeneration = 0
    private var layersGenAtTransBegin = -1

    // ── plans/20 C4 — состояние УХОДЯЩЕЙ сцены (Криник: «уходящий слой жив, пока не зафейдится») ──
    // outgoingLayers — набор слоёв на момент начала перехода; их слоты-камеры продолжают отдавать
    // кадры, и слои перерисовываются КАЖДЫЙ кадр поверх статичного снимка-базы.
    private var outgoingLayers: List<CompositorLayer> = emptyList()
    // Ключи слотов уходящей сцены, которые остались ЖИВЫМИ (тот же слой+то же физустройство в новой
    // сцене) — их разрешено рисовать из общего cameraSlots.
    private var transLiveIds: Set<String> = emptySet()
    // Индекс самого нижнего уходящего слоя, который реально живой: всё, что НИЖЕ, берётся из снимка-базы
    // (перерисовывать нечем — слоты мертвы). 0 = перерисовываем весь набор.
    private var outgoingFrom = 0
    // plans/20 D1 — слоты, ОТЦЕПЛЁННЫЕ от новой сцены, но ещё живые до конца перехода (кейс «вебка →
    // селфи»: уходящая вебка продолжает стримить, пока открывается селфи). Вне cameraSlots, поэтому
    // syncCameraSlots их не гасит и гейт готовности новой сцены ими не отравляется.
    private val retiringSlots = LinkedHashMap<String, CameraSlot>()
    private val uploaded = ArrayList<Pair<Bitmap, Int>>() // (bitmap, texId) для картинок-слоёв

    // ── Поворот ХОЛСТА (interview_006, Phase 3) ─────────────────────────────
    // Глобальный поворот НАД сценой: сцена всегда компонуется в логическом 16:9, а весь готовый
    // композит ворочается на 0/90/180/270 (90/270 → выходной кадр 9:16, encW/encH уже свапнуты
    // стримером через prepareVideo). Сцена о повороте «не знает» — слои крутятся вместе с холстом.
    @Volatile private var canvasRotation = 0

    // Колбэк «отрисован первый кадр НОВОГО размера» — для синхронизации превью-GL RootEncoder с ресайзом
    // холста (портрет↔ландшафт) без прыжка: RootEncoder переключает вьюпорт только после готового кадра.
    @Volatile private var onResizedFrameReady: (() -> Unit)? = null

    // #3 (Криник) — флаг «есть СВЕЖИЙ кадр хотя бы у одного слоя-камеры». Обновляется на GL-потоке в
    // drawFrame; читается снаружи (schedulePreviewRestoreAfterStream), чтобы ОТЛОЖИТЬ re-attach превью до
    // живого кадра и не цеплять его на чёрный кадр (интермиттентное мигание в чёрный на старте эфира).
    @Volatile private var anyLiveCameraFrame = false

    /** #3 — есть ли живой кадр камеры (или слоёв-камер нет вовсе — ждать нечего). Читается извне. */
    fun hasLiveCameraContent(): Boolean = anyLiveCameraFrame

    // bug 80 — возраст последнего кадра САМОГО ПРОТУХШЕГО слоя-камеры, мс (-1 = мерить нечего).
    // Пишется на GL-потоке в drawFrame, читается тикером пульса `RtmpStreamer`. Существует затем,
    // чтобы отказ ИСТОЧНИКА при здоровой сети был виден ЧИСЛОМ В ЛОГЕ, а не только глазами на кадре
    // с сервера: именно так bug 80 неделю жил незамеченным («открытый риск C1» в plans/21).
    // [TESTED: 2026-08-02 · A51 + UVC. Гард скормлен собственному дефекту: на версии с `newFrame =
    //  false` значение росло 2308 → 3281 → 4282 → 5317 мс при Live/cache=0/dropV=0 и 5.9 Мбит/с —
    //  то есть умеет краснеть; после фикса на том же сценарии ≤ 43 мс. Живая камера даёт 0–43 мс.]
    @Volatile var oldestFrameAgeMs: Long = -1L
        private set

    /**
     * CameraSlot — ВСЁ per-слой состояние камеры (мульти-источники, idea 21 Фаза B). У каждого слоя-камеры
     * (по id) — своя OES-текстура + SurfaceTexture (свой продюсер), свой пинг-понг снапшот (два кадра, держим
     * предпоследний хороший), своя заглушка (свежесть/заморозка/фейд/пульс), свой sensor-поворот и аспект.
     * Раньше это был единый набор полей → все слои-камеры делили одну камеру; теперь независимо.
     * Ресурсы создаются/удаляются СТРОГО на GL-потоке (create/recreate/release зовём оттуда).
     */
    private inner class CameraSlot(val id: String) {
        var oesTex = 0
        var surfaceTexture: SurfaceTexture? = null
        @Volatile var newFrame = false
        val texMatrix = FloatArray(16)
        val drawTexMatrix = FloatArray(16)
        private val slotTexRot = FloatArray(16)
        @Volatile var sensorRotation = 0
        @Volatile var mirror = false
        @Volatile var aspect = SCENE_ASPECT
        // Пинг-понг снапшот (см. большой коммент про требования Криника а/б/в).
        var freezeFbo = 0
        var freezeReadTex = 0
        var freezeWriteTex = 0
        var hasSnapshot = false
        // Свежесть/заглушка per-слой.
        var lastFrameAtMs = 0L
        var hasEverHadFrame = false
        // plans/18 Ф2 — сколько кадров слот реально забрал с момента создания. Нужен именно СЧЁТЧИК, а
        // не флаг: на экран идёт ПРЕДПОСЛЕДНИЙ кадр (пинг-понг снапшота), поэтому после ПЕРВОГО кадра
        // видимая текстура ещё чёрная-стартовая. Готовым слой считается с ДВУХ кадров.
        var framesConsumed = 0
        @Volatile var framesAvailable = 0   // кадров, ДОСТАВЛЕННЫХ продюсером (для диагностики fps источника)
        @Volatile var frozen = false
        var standbyAlpha = 0f
        var standbyPulse = 1f
        var lastFadeClockMs = 0L

        /** Создать OES+SurfaceTexture + FBO-снапшот. Зовём на GL-потоке. */
        fun initGl(r: GlQuadRenderer) {
            oesTex = r.createOesTexture()
            val st = SurfaceTexture(oesTex)
            st.setDefaultBufferSize(SCENE_W, SCENE_H)
            st.setOnFrameAvailableListener { newFrame = true; framesAvailable++ }
            surfaceTexture = st
            val (ffb, ftx) = r.createFramebuffer(SCENE_W, SCENE_H)
            freezeFbo = ffb; freezeReadTex = ftx
            freezeWriteTex = r.createColorTexture(SCENE_W, SCENE_H)
            hasSnapshot = false
            for (t in intArrayOf(freezeReadTex, freezeWriteTex)) {
                r.setFramebufferColor(freezeFbo, t)
                GLES20.glViewport(0, 0, SCENE_W, SCENE_H)
                GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            }
            lastFrameAtMs = SystemClock.elapsedRealtime()
            hasEverHadFrame = false; framesConsumed = 0; standbyAlpha = 0f; lastFadeClockMs = 0L; frozen = false
        }

        /** Пересоздать OES+SurfaceTexture (чистое окно новому продюсеру; bug 31/реконнект). Снапшот держит кадр. */
        fun recreate(r: GlQuadRenderer) {
            runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
            runCatching { surfaceTexture?.release() }
            if (oesTex != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(oesTex), 0) }
            oesTex = r.createOesTexture()
            val st = SurfaceTexture(oesTex)
            st.setDefaultBufferSize(SCENE_W, SCENE_H)
            st.setOnFrameAvailableListener { newFrame = true; framesAvailable++ }
            surfaceTexture = st
            newFrame = false; frozen = false
            // plans/18 Ф2 — окно новое: кадры этого продюсера ещё не приходили (снапшот держит СТАРЫЙ кадр,
            // поэтому hasEverHadFrame НЕ сбрасываем — картинка на экране есть, а вот счётчик обнуляем).
            framesConsumed = 0
        }

        private fun buildDrawTexMatrix() {
            android.opengl.Matrix.setIdentityM(slotTexRot, 0)
            android.opengl.Matrix.translateM(slotTexRot, 0, 0.5f, 0.5f, 0f)
            if (sensorRotation != 0) android.opengl.Matrix.rotateM(slotTexRot, 0, sensorRotation.toFloat(), 0f, 0f, 1f)
            if (mirror) android.opengl.Matrix.scaleM(slotTexRot, 0, -1f, 1f, 1f)
            android.opengl.Matrix.translateM(slotTexRot, 0, -0.5f, -0.5f, 0f)
            android.opengl.Matrix.multiplyMM(drawTexMatrix, 0, texMatrix, 0, slotTexRot, 0)
        }

        private fun snapshot(r: GlQuadRenderer) {
            if (oesTex == 0 || freezeFbo == 0) return
            val tmp = freezeReadTex; freezeReadTex = freezeWriteTex; freezeWriteTex = tmp
            r.setFramebufferColor(freezeFbo, freezeWriteTex)
            GLES20.glViewport(0, 0, SCENE_W, SCENE_H)
            GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            r.draw(oesTex, oes = true, texMatrix = drawTexMatrix, posMatrix = null, alpha = 1f)
            hasSnapshot = true
        }

        /** Раз в кадр: забрать свежий кадр (если не frozen) → снапшот → tex-матрица → обновить альфу/пульс заглушки. */
        fun prepare(r: GlQuadRenderer, nowMs: Long) {
            val st = surfaceTexture
            var consumed = false
            if (st != null && newFrame && !frozen) {
                runCatching { st.updateTexImage(); st.getTransformMatrix(texMatrix) }
                newFrame = false
                lastFrameAtMs = nowMs
                hasEverHadFrame = true
                framesConsumed++
                consumed = true
            }
            buildDrawTexMatrix()
            // Живучесть, УРОВЕНЬ 4 (plans/21 C1) — ЗАМОРОЗКА КАДРА и есть вот эта одна проверка.
            // Кадр у продюсера ЗАБРАН выше (updateTexImage), счётчики и таймер свежести обновлены —
            // мы лишь не переносим его в видимый снапшот, поэтому в эфир продолжает уходить
            // последний хороший кадр. Всё остальное в слейте — обвязка вокруг этой строки.
            if (consumed && !netSlateActive) snapshot(r)
            // Заглушка: цель по свежести, плавный фейд + пульс «дыхания» (как было в едином варианте).
            // bug 62 — свежий слот (после go-live/stop реинита GL) НЕ показывает заглушку сразу: даём
            // камере STANDBY_STARTUP_GRACE_MS догнать первый кадр. Иначе на старте/стопе трансляции
            // заглушка мигала, пока продюсер переоткрывается. lastFrameAtMs у слота без кадров = момент initGl.
            val waited = nowMs - lastFrameAtMs
            val wantStandby = if (hasEverHadFrame) waited >= STANDBY_HOLD_MS else waited >= STANDBY_STARTUP_GRACE_MS
            // plans/20 C8 — ПОКА ИДЁТ ПЕРЕХОД альфу заглушки НЕ двигаем: между грейсом (2500мс) и капом
            // удержания (3000мс) есть окно, в котором заглушка успевала бы всплыть прямо посреди фейда.
            // Пульс и часы фейда обновляем как обычно, чтобы после перехода не было скачка.
            val target = if (transActive) standbyAlpha else if (wantStandby) 1f else 0f
            val dt = if (lastFadeClockMs == 0L) FRAME_MS.toFloat() else (nowMs - lastFadeClockMs).toFloat()
            lastFadeClockMs = nowMs
            val step = (dt / STANDBY_FADE_MS).coerceIn(0f, 1f)
            standbyAlpha =
                if (target > standbyAlpha) (standbyAlpha + step).coerceAtMost(target)
                else (standbyAlpha - step).coerceAtLeast(target)
            val phase = (nowMs % STANDBY_PULSE_MS.toLong()) / STANDBY_PULSE_MS
            val wave = 0.5f + 0.5f * kotlin.math.sin(phase * 2f * Math.PI.toFloat())
            standbyPulse = STANDBY_PULSE_MIN + (1f - STANDBY_PULSE_MIN) * wave
        }

        fun release(r: GlQuadRenderer?) {
            runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
            runCatching { surfaceTexture?.release() }
            surfaceTexture = null
            if (oesTex != 0) runCatching { r?.deleteTexture(oesTex) }
            oesTex = 0
            if (freezeFbo != 0) runCatching { r?.deleteFramebuffer(freezeFbo) }
            if (freezeReadTex != 0) runCatching { r?.deleteTexture(freezeReadTex) }
            if (freezeWriteTex != 0) runCatching { r?.deleteTexture(freezeWriteTex) }
            freezeFbo = 0; freezeReadTex = 0; freezeWriteTex = 0; hasSnapshot = false
        }
    }

    // Слоты камер по id слоя (мульти-источники). Живут строго на GL-потоке (создание/удаление/рендер).
    private val cameraSlots = LinkedHashMap<String, CameraSlot>()

    /** bug 32 — аспект источника КОНКРЕТНОГО слоя-камеры [layerId] (ширина/высота). Опенер зовёт при open(). */
    fun setCameraAspect(layerId: String, aspect: Float) {
        if (aspect > 0f) handler?.post { cameraSlots[layerId]?.aspect = aspect }
    }

    /** bug 19 — ориентация сенсора + зеркало КОНКРЕТНОГО слоя-камеры [layerId] (опенер при open). */
    fun setCameraOrientation(layerId: String, degrees: Int, mirror: Boolean) {
        handler?.post {
            cameraSlots[layerId]?.let {
                it.sensorRotation = ((degrees % 360) + 360) % 360
                it.mirror = mirror
            }
        }
        KLog.i(TAG, "cameraSlot[$layerId] sensor=$degrees° mirror=$mirror")
    }

    /** Задать глобальный поворот холста (0/90/180/270, CW). Применяется со следующего кадра. */
    fun setCanvasRotation(degrees: Int) {
        canvasRotation = ((degrees % 360) + 360) % 360
        KLog.i(TAG, "canvasRotation = $canvasRotation°")
    }

    /**
     * Bug 29.3 — сменить РАЗМЕР холста (портрет↔пейзаж) БЕЗ рестарта композитора и БЕЗ переоткрытия
     * камеры. Криник: «камера ВООБЩЕ не должна знать, что канвас ворочают — поток непрерывный».
     * На GL-потоке: ресайзим буфер ВЫХОДНОЙ поверхности и буфер камеры (тот же аспект, что и раньше —
     * камера-буфер = размеру холста, это load-bearing для аспект-корректности, см. drawFrame), обновляем
     * encW/encH (viewport). SurfaceTexture НЕ пересоздаём → камера-продюсер продолжает писать, НЕ
     * закрывается. Никакого onCameraSurfaceReady. Вызывается вместо changeVideoSource на смене поворота.
     */
    fun resizeCanvasKeepingCamera(w: Int, h: Int, rotation: Int, onFrameReady: (() -> Unit)? = null) {
        if (w <= 0 || h <= 0) return
        handler?.post {
            if (!running) { onFrameReady?.invoke(); return@post }
            // АТОМАРНО (в одном GL-посте): поворот холста И новый размер выхода. Иначе поворот (volatile-
            // поле, применяется сразу) обгонял отложенный ресайз → несколько кадров рендерились с НОВЫМ
            // поворотом, но СТАРЫМ размером выхода (портрет-поворот в ландшафт-буфер) → сцена (видео И
            // заглушка) «прыгала» вбок и возвращалась. Теперь один и тот же drawFrame видит оба изменения.
            canvasRotation = ((rotation % 360) + 360) % 360
            encW = w
            encH = h
            // Ресайзим ТОЛЬКО выходной буфер энкодера (проход 2 рисует в encW×encH). Камера-буфер и
            // FBO-сцена ФИКСИРОВАНЫ 16:9 (проход 1) — их НЕ трогаем: камера не сжимается и не
            // переоткрывается, поток непрерывен (bug 29.2/29.3).
            runCatching { outputSurfaceTexture?.setDefaultBufferSize(w, h) }
            // Синхронизация с превью-GL RootEncoder: НЕ дёргаем его размер сразу (тогда старый кадр
            // композитора отрисуется в НОВОМ вьюпорте → прыжок). Взводим колбэк, который сработает ПОСЛЕ
            // того, как композитор реально отрисует кадр НОВОГО размера (см. конец drawFrame). Тогда
            // RootEncoder переключит вьюпорт уже под готовый новый кадр — рассинхрон минимален.
            onResizedFrameReady = onFrameReady
            KLog.i(TAG, "resizeCanvasKeepingCamera → выход ${w}x${h}, поворот ${canvasRotation}° (атомарно; уведомлю превью-GL после первого нового кадра)")
        } ?: KLog.w(TAG, "resizeCanvasKeepingCamera: handler null (композитор не запущен)")
    }

    // Переиспользуемые матрицы кадра (аллоцируем один раз — рисуем 30 раз в секунду).
    private val canvasM = FloatArray(16)
    private val layerM = FloatArray(16)
    private val finalM = FloatArray(16)
    private val standbyM = FloatArray(16)   // finalM + контр-поворот заглушки против поворота холста

    /**
     * Матрица для ТЕКСТА заглушки: как finalM слоя, но с КОНТР-поворотом, чтобы текст не лежал НАБОК в
     * портрете (90/270), но при этом 90 и 270 отличались на 180° друг от друга (как и всё, что крутится
     * с холстом — Криник). Контр-поворот ФИКСИРОВАННЫЙ -90° для портрета (не -canvasRotation!), 0° для
     * ландшафта → итоговая ориентация заглушки в выходе: 0°/0°/180°/180° для холста 0/90/180/270. Значит
     * текст всегда горизонтальный (не набок), а 0/90 «прямо» vs 180/270 «перевёрнуто» — совпадает с
     * физическим переворотом холста на 180. Поворот аспект-корректный (сцена 16:9) — как у layer.rotation.
     * Кадр камеры/снапшот крутится с холстом как видео (finalM); контр-поворот — ТОЛЬКО у текста заглушки.
     */
    private fun buildStandbyMatrix(cx: Float, cy: Float) {
        val counter = if (canvasRotation == 90 || canvasRotation == 270) 90 else 0
        if (counter == 0) { System.arraycopy(finalM, 0, standbyM, 0, 16); return }
        // Контр-поворот вокруг ЦЕНТРА СЛОЯ (а не сцены): T(P)·[S(1/a)·R·S(a)]·T(-P)·finalM, P — центр
        // слоя в clip. Иначе (rotate вокруг origin) у PiP-слоя смещается позиция заглушки и инвертируется
        // направление её перетаскивания относительно рамки/видео (Криник: заглушка едет не за пальцем).
        val px = 2f * cx - 1f
        val py = 1f - 2f * cy
        android.opengl.Matrix.setIdentityM(standbyM, 0)
        android.opengl.Matrix.translateM(standbyM, 0, px, py, 0f)
        android.opengl.Matrix.scaleM(standbyM, 0, 1f / SCENE_ASPECT, 1f, 1f)
        android.opengl.Matrix.rotateM(standbyM, 0, counter.toFloat(), 0f, 0f, 1f)
        android.opengl.Matrix.scaleM(standbyM, 0, SCENE_ASPECT, 1f, 1f)
        android.opengl.Matrix.translateM(standbyM, 0, -px, -py, 0f)
        android.opengl.Matrix.multiplyMM(standbyM, 0, standbyM, 0, finalM, 0)
    }

    // Матрица без флипа для рисования снапшота-камеры (2D FBO-текстура read) — как sceneTex. Глобальна.
    private val snapIdentity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    // ── Заглушка «нет сигнала» — ОБЩИЙ бренд-битмап для ВСЕХ слоёв-камер (текстуры глобальные; альфа/пульс
    // per-слой в CameraSlot). Рисуется ВНУТРИ квадрата каждого слоя, когда у ЕГО камеры нет свежих кадров.
    // Два текстур-слоя: ЗАГОЛОВОК (пульсирует альфой — Криник) + ПОДПИСЬ (статична). plans/sourses_timeout.
    @Volatile private var standbyTitleBitmap: Bitmap? = null
    @Volatile private var standbyBodyBitmap: Bitmap? = null
    private var standbyTitleTex = 0
    private var standbyBodyTex = 0

    // ── Живучесть, УРОВЕНЬ 4 — СЕТЕВОЙ СЛЕЙТ (plans/21 работа C, шаг C1) ────────────────────────
    // Криник (interview_011, Р1 = «в», гибрид): при просадке сети зритель видит НЕ чёрное и не
    // разрыв, а ЗАМЕРШИЙ последний кадр + плашку «связь восстанавливается».
    //
    // Отличие от per-слойной заглушки (`CameraSlot.frozen`, `enterCameraStandby`) — принципиальное,
    // и переиспользовать её здесь НЕЛЬЗЯ: `frozen` останавливает ПОТРЕБЛЕНИЕ кадров продюсера, из-за
    // чего BufferQueue камеры упирается, `lastFrameAtMs` замирает и через STANDBY_HOLD_MS всплывает
    // брендовая «Please stand by» — то есть вариант (б), который Криник ОТКЛОНИЛ.
    // Здесь наоборот: кадры продолжают ЗАБИРАТЬСЯ (updateTexImage идёт как обычно), но не
    // переносятся в видимый снапшот. Очередь буферов живая, таймер свежести тикает, заглушка не
    // всплывает — а в эфир уходит один и тот же кадр.
    // Флаг относится ко ВСЕЙ сцене, а не к слою: сеть просела для всего эфира сразу.
    @Volatile private var netSlateActive = false

    // Лента-плашка (шаг C2). Альфа отдельная от флага: вход и выход идут ФЕЙДОМ тем же
    // STANDBY_FADE_MS, что и брендовая заглушка, — резкое появление плашки читается как глитч.
    private var netSlateAlpha = 0f
    private var netSlateTex = 0
    private var netSlateTexW = 0
    private var netSlateTexH = 0
    private var netSlateFadeClockMs = 0L

    /** Источник слоя [layerId] удалён — заморозить его OES на последнем хорошем кадре (Криник: держать кадр). */
    fun enterCameraStandby(layerId: String) {
        handler?.post { cameraSlots[layerId]?.frozen = true }
        KLog.i(TAG, "enterCameraStandby[$layerId] — держим последний кадр слоя")
    }

    /**
     * Источник слоя [layerId] вернулся — снова забираем кадры.
     *
     * bug 80 (близнец основного дефекта): флаг ВЗВОДИМ, а не сбрасываем. `newFrame` — единственный
     * след колбэка `onFrameAvailable`, а колбэк приходит ровно один раз на кадр: сбросив флаг, мы
     * выбрасываем уведомление об уже лежащем в очереди буфере, и если продюсер ждёт его
     * освобождения, следующего уведомления не будет НИКОГДА (потребитель ждёт сигнала, продюсер —
     * буфера). Лишний заход в `updateTexImage` безопасен (он под `runCatching`) и стоит один кадр.
     */
    fun exitCameraStandby(layerId: String) {
        handler?.post { cameraSlots[layerId]?.let { it.frozen = false; it.newFrame = true } }
        KLog.i(TAG, "exitCameraStandby[$layerId] — возобновляем живые кадры слоя")
    }

    /**
     * Живучесть, УРОВЕНЬ 4 (plans/21 работа C) — единственная ручка сетевого слейта наружу.
     *
     * [active] `true` — заморозить видимую картинку на последнем кадре (в эфир и в превью идёт он же;
     * Криник, interview_012 В1: WYSIWYG — превью замирает ВМЕСТЕ с эфиром, второго прохода не делаем).
     * `false` — немедленно вернуть живую картинку.
     *
     * Ставится из политики слейта в тикере `RtmpStreamer` (шаг C3) и из harness-команды
     * `ui.mjs cmd simulate-slate` — приёмка держится именно на ней.
     *
     * [TESTED: 2026-08-02 · **A51 + UVC Emeet Piko+**, живой эфир на полигон MediaMTX, кадры С СЕРВЕРА.
     *  Метрика — доля «небледных» пикселей кадра (живая картинка ≫ 20 %, брендовая заглушка ≈ 2–4 %):
     *  6 циклов «слейт вкл 5 с → выкл 6 с» подряд, живость после КАЖДОГО выхода 51–73 %; `src` в
     *  пульсе (возраст кадра источника) ≤ 43 мс. На версии со СТАРОЙ строкой (`newFrame = false`)
     *  тот же сценарий ломается на 2-м цикле: живость 2.3 %, `src` растёт 2308 → 5317 мс — то есть
     *  проверка умеет краснеть. Разбор — `bugs/80`.]
     *
     * Прежний маркер (2026-07-29) снят СОЗНАТЕЛЬНО, хотя его числа не были ложью: PSNR 23.0 → 68.1 →
     * 15.4 дБ и `standbyAlpha ≡ 0.0` действительно наблюдались — но на источнике с ДРУГОЙ дисциплиной
     * буферов. У UVC та же функция роняла кадры насмерть (bug 80), и зелёный маркер это скрывал.
     * Урок в маркер: проверка источника действительна только для того ТИПА источника, на котором снята.
     *
     * Замечание методики (остаётся в силе): md5-сравнение кадров тут НЕ работает — энкодер в CBR
     * добивает поток и меняет артефакты даже на неподвижном входе. Мерить PSNR или долю пикселей.
     */
    fun setNetworkSlate(active: Boolean) {
        if (netSlateActive == active) return
        netSlateActive = active
        // Выход из слейта: ВЗВОДИМ флаг «есть кадр», чтобы гарантированно сходить за свежим.
        //
        // bug 80 — здесь стоял СБРОС `newFrame = false` («чтобы картинка не дёрнулась протухшим
        // кадром»), и он насмерть останавливал UVC-слой: `newFrame` — единственный след колбэка
        // `onFrameAvailable`, который приходит ровно один раз на кадр. Выбросив уведомление об уже
        // лежащем в очереди буфере, мы получали взаимную блокировку — потребитель ждёт сигнала,
        // продюсер ждёт освобождения буфера, — после чего через STANDBY_HOLD_MS всплывала брендовая
        // заглушка и в эфир навсегда уходила она, при полностью здоровых сетевых счётчиках.
        // Страх «дёрнется старым» цену не оправдывал: `updateTexImage` отдаёт САМЫЙ СВЕЖИЙ
        // доступный буфер, то есть «старое» — это кадр возрастом ≤ 33 мс.
        if (!active) handler?.post { cameraSlots.values.forEach { it.newFrame = true } }
        KLog.i(TAG, "сетевой слейт: ${if (active) "ВКЛ — кадр заморожен" else "ВЫКЛ — картинка живая"}")
    }

    /**
     * Живучесть, УРОВЕНЬ 4 (plans/21 C2) — нарисовать ленту-плашку поверх готового выходного кадра.
     * Зовётся ТОЛЬКО из прохода 2 (framebuffer 0), обоснование места — в комментарии точки вызова.
     *
     * Альфа ведётся фейдом (`STANDBY_FADE_MS`), поэтому метод работает и пока плашка ещё видна, но
     * слейт уже выключен. Когда лента полностью погасла — освобождаем текстуру и битмап: держать
     * мегабайты ради невидимого элемента незачем.
     * [TESTED: 2026-07-29 · кадр с RTMP-сервера, ландшафт 1920×1080 и портрет 1080×1920 — лента
     *  внизу, текст горизонтален и не обрезан; подробности приёмки — в шапке NetworkSlateImage.]
     */
    private fun drawNetworkSlate(r: GlQuadRenderer, nowMs: Long) {
        // Фейд к цели. Шаг считаем от РЕАЛЬНОГО времени кадра, а не от номинального FRAME_MS:
        // на просадке fps (а слейт как раз и живёт на просадках) фиксированный шаг растянул бы фейд.
        val target = if (netSlateActive) 1f else 0f
        val dt = if (netSlateFadeClockMs == 0L) FRAME_MS.toFloat() else (nowMs - netSlateFadeClockMs).toFloat()
        netSlateFadeClockMs = nowMs
        val step = (dt / STANDBY_FADE_MS).coerceIn(0f, 1f)
        netSlateAlpha += (target - netSlateAlpha) * step
        if (netSlateAlpha < 0.004f && target == 0f) {
            netSlateAlpha = 0f
            if (netSlateTex != 0) {
                runCatching { r.deleteTexture(netSlateTex) }
                netSlateTex = 0; netSlateTexW = 0; netSlateTexH = 0
                NetworkSlateImage.clear()
            }
            return
        }
        // Битмап рисуется ПОД ФАКТИЧЕСКИЙ размер кадра, поэтому при повороте холста (портрет↔ландшафт)
        // текстуру надо перезалить — иначе лента растянется вместе с квадом и текст поедет.
        if (netSlateTex == 0 || netSlateTexW != encW || netSlateTexH != encH) {
            val bmp = NetworkSlateImage.band(encW, encH) ?: return
            if (netSlateTex != 0) runCatching { r.deleteTexture(netSlateTex) }
            netSlateTex = r.uploadBitmap(bmp)
            netSlateTexW = encW; netSlateTexH = encH
        }
        if (netSlateTex != 0) {
            // Квад во весь выходной кадр: битмап уже нарисован в encW×encH, поворот холста применён
            // к сцене ниже — значит ни posMatrix, ни контр-поворота не нужно.
            //
            // ⚠️ texMatrix НЕ передаём (как и брендовая заглушка). Это не мелочь: `snapIdentity` —
            // матрица «без флипа», она для ЧИТАЕМЫХ FBO-текстур (снапшот камеры, sceneTex). Битмап же
            // приходит из Canvas, где начало координат сверху, а у GL-текстуры снизу — с identity
            // лента уезжает наверх кадра и текст встаёт вверх ногами (поймано кадром с сервера
            // 2026-07-29). Дефолтный путь draw() делает нужный флип сам.
            r.draw(netSlateTex, oes = false, posMatrix = null, alpha = netSlateAlpha)
        }
    }

    /** plans/sourses_timeout — задать битмапы заглушки: [title] пульсирует, [body] статична. RtmpStreamer при init. */
    fun setStandbyBitmaps(title: Bitmap, body: Bitmap) {
        standbyTitleBitmap = title
        standbyBodyBitmap = body
        handler?.post { uploadStandby() }
    }

    // GL-поток: залить/перезалить текстуры заглушки (заголовок + подпись).
    private fun uploadStandby() {
        val r = renderer ?: return
        standbyTitleBitmap?.let { if (standbyTitleTex != 0) r.deleteTexture(standbyTitleTex); standbyTitleTex = r.uploadBitmap(it) }
        standbyBodyBitmap?.let { if (standbyBodyTex != 0) r.deleteTexture(standbyBodyTex); standbyBodyTex = r.uploadBitmap(it) }
    }

    /**
     * Вызывается, когда у КОНКРЕТНОГО слоя-камеры [layerId] готова/исчезла SurfaceTexture. RtmpStreamer
     * откроет продюсера ЭТОГО слоя в эту поверхность (st != null), либо закроет (st == null). Мульти-источники.
     */
    @Volatile var onCameraSurfaceReady: ((layerId: String, SurfaceTexture?) -> Unit)? = null

    // Idea 17 — отложенный захват фото: callback выполняется на GL-потоке после отрисовки кадра.
    @Volatile private var pendingCapture: ((Bitmap?) -> Unit)? = null

    /**
     * Idea 17 — захватить ТЕКУЩИЙ композит-кадр (то, что видит зритель) в Bitmap. Чтение пикселей
     * (`glReadPixels`) делается на GL-потоке сразу после отрисовки слоёв, [onResult] вызывается оттуда же
     * (RtmpStreamer публикует в галерею в IO-корутине). null — если композитор не запущен/ошибка.
     */
    fun capturePhoto(onResult: (Bitmap?) -> Unit) {
        if (!running) { onResult(null); return }
        pendingCapture = onResult
    }

    /**
     * Idea 25 — задать упорядоченный список слоёв сцены (снизу вверх). Камера и картинки равноправны;
     * порядок = z. Вызывается из RtmpStreamer при изменении сцены.
     */
    fun setLayers(layers: List<CompositorLayer>) {
        requestedLayers = layers
        // plans/20 C1 — sceneLayers обновляем ИМЕННО ЗДЕСЬ (в GL-посте), а не сразу: пост beginTransition
        // встаёт в очередь РАНЬШЕ и потому видит ещё старый набор.
        handler?.post { sceneLayers = layers; layersGeneration++; syncTextures(); syncCameraSlots() }
    }

    // GL-поток: привести набор CameraSlot к слоям-камерам в requestedLayers. Новый Camera(id) → создать
    // слот (OES/ST/снапшот) + onCameraSurfaceReady(id, surface) (RtmpStreamer откроет продюсера этого слоя).
    // Слой-камера ушёл → освободить слот + onCameraSurfaceReady(id, null) (закрыть продюсера). Мульти-источники.
    private fun syncCameraSlots() {
        val r = renderer ?: return
        // Слот (продюсер+OES+снапшот) держат ТОЛЬКО ПЕРВИЧНЫЕ слои-камеры (mirrorOf == null). Зеркала
        // (mirrorOf != null) рисуют слот первичного — своего продюсера НЕ открывают (шаринг фида, bug 58).
        val wantIds = sceneLayers.filterIsInstance<CompositorLayer.Camera>()
            .filter { it.mirrorOf == null }.map { it.id }.toSet()
        // Удалить слоты слоёв, которых больше нет.
        val it = cameraSlots.iterator()
        while (it.hasNext()) {
            val (id, slot) = it.next()
            if (id !in wantIds) {
                runCatching { onCameraSurfaceReady?.invoke(id, null) } // закрыть продюсера слоя
                slot.release(r)
                it.remove()
            }
        }
        // Создать слоты для новых слоёв-камер.
        for (id in wantIds) {
            if (cameraSlots[id] == null) {
                val slot = CameraSlot(id).also { s -> s.initGl(r) }
                cameraSlots[id] = slot
                onCameraSurfaceReady?.invoke(id, slot.surfaceTexture) // откроют продюсера в неё
            }
        }
    }

    /**
     * plans/18 Фаза 2 (Криник) — начать ПЕРЕХОД на новую сцену. Зовётся ПЕРЕД [setLayers] новой сцены:
     * снимаем текущий композит целиком в свой FBO, дальше рендер-цикл держит этот снимок поверх новой
     * сцены — сперва «на паузе», пока новая сцена не отдаст первый живой кадр (иначе зритель увидит
     * чёрный прямоугольник, пока открывается камера), затем проигрывает эффект [type] за [durationMs].
     *
     * [SceneTransition.NONE] тоже проходит через удержание — просто без эффекта: мгновенная склейка,
     * но уже по ГОТОВОЙ сцене, а не по чёрной. [NOT-TESTED]
     */
    fun beginTransition(
        type: SceneTransition,
        durationMs: Int,
        liveIds: Set<String> = emptySet(),
        retireIds: Set<String> = emptySet(),
    ) {
        val h = handler
        if (h == null) { runCatching { onTransitionFinished?.invoke() }; return }
        h.post {
            if (!running) { runCatching { onTransitionFinished?.invoke() }; return@post }
            val r = renderer
            if (r == null || transFbo == 0 || transTex == 0 || transBaseTex == 0 || sceneTex == 0) {
                // Контракт «ровно один finish на каждый принятый begin»: иначе отложенные продюсеры
                // (retireIds) остались бы висеть навсегда.
                runCatching { onTransitionFinished?.invoke() }
                return@post
            }
            // Политика: одновременно живёт максимум ОДНА уходящая эпоха. Быстрое второе переключение
            // доигрывает предыдущий переход мгновенно (и отпускает его продюсеров), а не копит эпохи.
            if (transActive) finishTransition("перебит новым переходом")
            runCatching { eglSurface?.let { eglCore?.makeCurrent(it) } }
            // Снимок СТАРОГО композита — теперь в transBaseTex (БАЗА). Поверх него каждый кадр
            // дорисовываются ЖИВЫЕ уходящие слои (plans/20 C6), поэтому уходящая сцена не замирает.
            r.setFramebufferColor(transFbo, transBaseTex)
            GLES20.glViewport(0, 0, SCENE_W, SCENE_H)
            GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            r.draw(sceneTex, oes = false, texMatrix = snapIdentity, posMatrix = null, alpha = 1f)
            // plans/20 D1 — слоты уходящих слоёв ОТЦЕПЛЯЕМ из общего набора, но НЕ освобождаем: их
            // продюсеры (вебка/виртуалка) продолжают отдавать кадры до конца перехода.
            for (id in retireIds) cameraSlots.remove(id)?.let { retiringSlots[id] = it }
            // Уходящий набор — ЕЩЁ СТАРЫЙ список слоёв (пост setLayers встанет позже, plans/20 C1).
            outgoingLayers = sceneLayers
            transLiveIds = liveIds.filterTo(HashSet()) { cameraSlots[it] != null }
            // Ниже самого нижнего ЖИВОГО слоя перерисовывать нечем — там работает снимок-база.
            val liveKeys = transLiveIds + retiringSlots.keys
            outgoingFrom = outgoingLayers.indexOfFirst {
                it is CompositorLayer.Camera && (it.mirrorOf ?: it.id) in liveKeys
            }
            if (outgoingFrom < 0) outgoingLayers = emptyList()   // живых слоёв нет → ровно прежнее поведение
            // Телеметрия (plans/20 B3): базовые счётчики кадров, чтобы посчитать «+N кадров» за переход.
            transFramesAtBegin.clear()
            for ((id, slot) in cameraSlots) transFramesAtBegin[id] = slot.framesConsumed
            for ((id, slot) in retiringSlots) transFramesAtBegin[id] = slot.framesConsumed
            layersGenAtTransBegin = layersGeneration   // ждём, пока прилетит НОВЫЙ набор слоёв
            transBeganAtMs = SystemClock.elapsedRealtime()
            transMaxFrameMs = 0
            transHasFrame = true
            transActive = true
            transStarted = false
            transType = type
            transDurationMs = durationMs.coerceAtLeast(0)
            transHoldStartMs = transBeganAtMs
            KLog.i(TAG, "переход: снят кадр-база старой сцены, тип=$type длительность=${durationMs}мс; " +
                    "живых уходящих слоёв с ${outgoingFrom} (live=${transLiveIds.size} retired=${retiringSlots.size}) — " +
                    "держим, пока новая сцена не отдаст кадр (plans/18 Ф2 + plans/20)")
        }
    }

    /**
     * plans/20 D2 — «переход доиграл»: слушатель гасит ОТЛОЖЕННЫЕ продюсеры уходящей сцены
     * (RtmpStreamer). Контракт: ровно один вызов на каждый принятый [beginTransition].
     */
    @Volatile var onTransitionFinished: (() -> Unit)? = null

    /**
     * plans/20 D2 — освободить GL-ресурсы отцеплённых слотов. Зовётся ПОСЛЕ того, как продюсеры реально
     * закрыты: живой AUSBC/Camera2 не должен писать в освобождённую SurfaceTexture (класс bug 28).
     */
    fun releaseRetiredSlots() {
        val h = handler ?: return
        h.post {
            val r = renderer ?: return@post
            runCatching { eglSurface?.let { eglCore?.makeCurrent(it) } }
            if (retiringSlots.isNotEmpty())
                KLog.d(TAG, "переход: освобождаю ${retiringSlots.size} отцеплённых слот(ов)")
            retiringSlots.values.forEach { runCatching { it.release(r) } }
            retiringSlots.clear()
        }
    }

    /**
     * plans/20 D5 — оборвать переход НЕМЕДЛЕННО (конфликт физустройства: новая сцена не может открыть
     * камеру, пока уходящая держит её). Деградация ровно в прежнее поведение — мгновенная склейка.
     */
    fun abortTransition() {
        handler?.post { if (transActive) finishTransition("оборван конфликтом устройства") }
    }

    /**
     * plans/20 C9 — ЕДИНАЯ точка завершения перехода: сбрасывает состояние, печатает телеметрию
     * (сколько кадров реально забрал каждый слот — ноль у уходящего слоя означает, что сцена замерла)
     * и отпускает отложенные продюсеры через [onTransitionFinished].
     */
    private fun resetTransitionState(reason: String) {
        if (!transActive) { transEffectStartMs = 0; return }
        KLog.i(TAG, "переход СБРОШЕН ($reason) — отпускаю отложенные продюсеры")
        transActive = false
        transStarted = false
        transEffectStartMs = 0
        outgoingLayers = emptyList()
        transLiveIds = emptySet()
        outgoingFrom = 0
        transFramesAtBegin.clear()
        retiringSlots.values.forEach { slot ->
            slot.frozen = true
            runCatching { slot.surfaceTexture?.setOnFrameAvailableListener(null) }
        }
        runCatching { onTransitionFinished?.invoke() }
    }

    private fun finishTransition(reason: String) {
        val nowMs = SystemClock.elapsedRealtime()
        val heldMs = if (transEffectStartMs > 0) transEffectStartMs - transBeganAtMs else nowMs - transBeganAtMs
        val effectMs = if (transEffectStartMs > 0) nowMs - transEffectStartMs else 0
        val frames = (cameraSlots.entries.map { it.key to it.value } + retiringSlots.entries.map { it.key to it.value })
            .joinToString(", ") { (id, slot) -> "$id: +${slot.framesConsumed - (transFramesAtBegin[id] ?: 0)}" }
        KLog.i(TAG, "переход ЗАВЕРШЁН ($reason): удержание ${heldMs}мс, эффект ${effectMs}мс, " +
                "худший кадр ${transMaxFrameMs}мс, кадров за переход [$frames]")
        transActive = false
        transStarted = false
        transEffectStartMs = 0
        outgoingLayers = emptyList()
        transLiveIds = emptySet()
        outgoingFrom = 0
        transFramesAtBegin.clear()
        // Отцеплённые слоты замораживаем и отцепляем от их поверхностей: продюсер вот-вот закроется.
        retiringSlots.values.forEach { slot ->
            slot.frozen = true
            runCatching { slot.surfaceTexture?.setOnFrameAvailableListener(null) }
        }
        runCatching { onTransitionFinished?.invoke() }   // release слотов — уже ПОСЛЕ закрытия продюсеров
        syncTextures(); syncCameraSlots()
    }

    // Готова ли НОВАЯ сцена показываться: у каждого ПЕРВИЧНОГО слоя-камеры уже был живой кадр. Слоёв-камер
    // нет (картинки/пустая сцена) — готова сразу. Именно это условие снимает чёрное окно смены камеры.
    private fun newSceneHasContent(): Boolean =
        // Слои новой сцены ещё не пришли в GL — готовности быть не может по определению.
        if (layersGeneration == layersGenAtTransBegin) false
        else cameraSlots.isEmpty() || cameraSlots.all { (id, slot) ->
            // plans/20 C7 — считаем ДЕЛЬТУ от начала перехода, а не абсолют: слот с СОВПАВШИМ id
            // («camera» есть в обеих сценах) не пересоздаётся мгновенно — recreate() приходит на 1-3
            // кадра позже через мост :app, и плоское «>= 2» схлопнуло бы удержание в ноль (регресс bug 71).
            slot.framesConsumed - (transFramesAtBegin[id] ?: 0) >= VISIBLE_FRAME_LAG
        }

    /**
     * Пересоздать OES+SurfaceTexture КОНКРЕТНОГО слоя-камеры [layerId] для НОВОГО продюсера (чистый
     * BufferQueue): при закрытии/отвале старый продюсер оставляет очередь поверхности в состоянии, из
     * которого новый не доставляет кадры (bug 31/реконнект). Бесшовность держит снапшот слота (свежую
     * чёрную OES на экран не выводим). Продюсер должен быть уже ЗАКРЫТ вызывающим.
     */
    fun recreateCameraSurface(layerId: String) {
        val h = handler ?: return
        h.post {
            if (!running) return@post
            val r = renderer ?: return@post
            val slot = cameraSlots[layerId] ?: return@post
            runCatching { eglSurface?.let { eglCore?.makeCurrent(it) } }
            slot.recreate(r)
            KLog.d(TAG, "CameraSlot[$layerId] OES/SurfaceTexture RECREATED (чистое окно; снапшот держит кадр)")
            onCameraSurfaceReady?.invoke(layerId, slot.surfaceTexture)
        }
    }

    override fun create(width: Int, height: Int, fps: Int, rotation: Int): Boolean = true

    override fun start(surfaceTexture: SurfaceTexture) {
        // RootEncoder может звать start повторно (retry после готовности GL) — чистимся перед стартом.
        if (running || thread != null) stop()
        encW = if (width > 0) width else 1920
        encH = if (height > 0) height else 1080
        surfaceTexture.setDefaultBufferSize(encW, encH)
        outputSurfaceTexture = surfaceTexture   // держим для live-ресайза (bug 29.3)
        val s = Surface(surfaceTexture)
        surface = s
        val t = HandlerThread("CompositorGL").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        running = true
        anyLiveCameraFrame = false // #3 — на рестарте нет живого кадра, пока камера не переоткрылась и не отдала
        h.post { initGl(s) }
        nextFrameNs = SystemClock.uptimeMillis() * 1_000_000L
        h.post(renderLoop)
        KLog.d(TAG, "Compositor started — ${encW}x${encH} @ ${FPS}fps (GL black base, шаг 1)")
    }

    // Инициализация EGL/GL строго на рендер-потоке.
    private fun initGl(s: Surface) {
        try {
            val core = EglCore()
            eglCore = core
            val es = core.createWindowSurface(s)
            eglSurface = es
            core.makeCurrent(es)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_CULL_FACE)
            val r = GlQuadRenderer()
            renderer = r
            // FBO логической сцены — фиксированный 16:9 (проход 1 рисует сюда).
            val (fbo, tex) = r.createFramebuffer(SCENE_W, SCENE_H)
            sceneFbo = fbo
            sceneTex = tex
            // plans/18 Ф2 — FBO для снимка СТАРОЙ сцены (переходы + удержание кадра на смене камеры).
            val (tfbo, ttex) = r.createFramebuffer(SCENE_W, SCENE_H)
            transFbo = tfbo
            transTex = ttex
            transBaseTex = r.createColorTexture(SCENE_W, SCENE_H)   // plans/20 C2 — снимок-база уходящей сцены
            transHasFrame = false
            // plans/20 C9 — реинит GL обнуляет ВСЕ слоты, поэтому незавершённый переход обязан
            // схлопнуться ЗДЕСЬ: иначе отложенные продюсеры уходящей сцены остались бы висеть навсегда
            // (контракт «один finish на каждый begin»), а состояние перехода ссылалось бы на мёртвые GL.
            resetTransitionState("реинит GL")
            cameraSlots.clear()
            retiringSlots.clear()
            // plans/20 C1 — актуальный набор слоёв ДО заливки картинок (syncTextures читает sceneLayers).
            sceneLayers = requestedLayers
            syncTextures() // залить уже запрошенные слои-картинки
            uploadStandby() // залить текстуры бренд-заглушки (общие для всех слоёв)
            // Мульти-источники: создать CameraSlot для КАЖДОГО текущего слоя-камеры + сообщить наверх, что
            // его поверхность готова (RtmpStreamer откроет продюсера ЭТОГО слоя). Слоты пересоздаются на
            // каждом ре-ините GL (превью-рестарт): старые GL-ресурсы уже недействительны.
            syncCameraSlots()
        } catch (e: Exception) {
            // Ожидаемо, если start вызван ДО готовности GL RootEncoder (SurfaceTexture ещё невалидна):
            // RootEncoder ретраит changeVideoSource после готовности GL → следующий start пройдёт.
            KLog.w(TAG, "initGl deferred (surface not ready yet, will retry): ${e.message}")
            running = false
        }
    }

    // Строгий 30 Гц без дрейфа: раньше postDelayed(33мс) ПОСЛЕ отрисовки давал период = 33 + время кадра
    // (~28 fps, рваная каденция → дубли/пропуски кадров на записи). Теперь следующий кадр привязан к сетке.
    private var nextFrameNs = 0L
    private var fpsLogAtMs = 0L
    private var fpsLogAvail = 0
    private var fpsLogUsed = 0
    private var fpsLogRender = 0

    private val renderLoop = object : Runnable {
        override fun run() {
            if (!running) return
            // plans/20 B3 — во время перехода копим ХУДШЕЕ время кадра: два набора слоёв = вдвое больше
            // draw-вызовов, и просадка fps должна быть видна цифрой, а не «на глаз». Каденцию не меняем.
            if (transActive) {
                val t0 = SystemClock.elapsedRealtime()
                drawFrame()
                val dt = SystemClock.elapsedRealtime() - t0
                if (dt > transMaxFrameMs) transMaxFrameMs = dt
            } else {
                drawFrame()
            }
            // Диагностика: раз в 2 с — сколько кадров дала камера / забрали / отрисовали (источник vs рендер).
            fpsLogRender++
            val nowMs = SystemClock.uptimeMillis()
            if (nowMs - fpsLogAtMs >= 2000L) {
                val avail = cameraSlots.values.sumOf { it.framesAvailable }
                val used = cameraSlots.values.sumOf { it.framesConsumed }
                if (fpsLogAtMs != 0L) {
                    val sec = (nowMs - fpsLogAtMs) / 1000f
                    KLog.i(TAG, "FPS: источник=%.1f забрано=%.1f рендер=%.1f".format((avail - fpsLogAvail) / sec, (used - fpsLogUsed) / sec, fpsLogRender / sec))
                }
                fpsLogAtMs = nowMs; fpsLogAvail = avail; fpsLogUsed = used; fpsLogRender = 0
            }
            val nowNs = SystemClock.uptimeMillis() * 1_000_000L
            nextFrameNs += FRAME_NS
            if (nextFrameNs < nowNs) nextFrameNs = nowNs   // отстали больше кадра — не догоняем пачкой
            handler?.postAtTime(this, nextFrameNs / 1_000_000L)
        }
    }


    /**
     * plans/20 C3 — отрисовка НАБОРА слоёв в текущий FBO (вынесено из drawFrame, чтобы один и тот же
     * код рисовал и входящую сцену, и УХОДЯЩУЮ во время перехода — без копипасты правил аспекта,
     * заглушки и трансформ).
     *
     * [fromIndex] — с какого слоя начинать (для уходящего набора всё, что ниже, уже нарисовано
     * снимком-базой). [outgoing] — рисуем уходящий набор: слот берём из [retiringSlots] (отцеплённые,
     * но живые продюсеры) либо из общего [cameraSlots], если слой остался живым в новой сцене
     * ([transLiveIds]). Слоя без слота в уходящем наборе пропускаем — за него отвечает снимок-база.
     */
    private fun drawLayerSet(
        r: GlQuadRenderer,
        layers: List<CompositorLayer>,
        fromIndex: Int = 0,
        outgoing: Boolean = false,
    ) {
        for ((index, layer) in layers.withIndex()) {
            if (index < fromIndex) continue
            when (layer) {
                is CompositorLayer.Camera -> {
                    // Шаринг фида (bug 58): зеркало рисует слот ПЕРВИЧНОГО (mirrorOf), первичный — свой.
                    val key = layer.mirrorOf ?: layer.id
                    val slot = if (!outgoing) cameraSlots[key]
                        else retiringSlots[key] ?: cameraSlots[key]?.takeIf { key in transLiveIds }
                    if (outgoing && slot == null) continue   // не наш продюсер — оставляем то, что дал снимок-база
                    // Видео камеры — в РОДНОМ аспекте источника (пилларбокс/леттербокс под квад, bug 32).
                    layerMatrixOf(layer, slot?.aspect ?: SCENE_ASPECT)
                    // Рисуем СНАПШОТ ЭТОГО слота (read = предпоследний ХОРОШИЙ кадр), а НЕ сырой OES: при
                    // отвале держим хороший кадр (битый последний — в write, на экран не выходит), при
                    // реконнекте показываем его же, пока новый поток не обновит снапшот (без чёрной склейки).
                    // Кадр ГАСНЕТ под заглушкой (frameAlpha=1−standbyAlpha) — заглушка per-слой (свой альфа/пульс).
                    if (slot != null && slot.hasSnapshot && slot.freezeReadTex != 0) {
                        val frameAlpha = layer.alpha * (1f - slot.standbyAlpha)
                        if (frameAlpha > 0.001f)
                            r.draw(slot.freezeReadTex, oes = false, texMatrix = snapIdentity, posMatrix = finalM, alpha = frameAlpha)
                    }
                    // Заглушка (только текст) В КВАДРАТЕ ЭТОГО слоя. КОНТР-поворот (standbyM) держит текст
                    // вертикально правильным и в портрете. Заголовок пульсирует альфой (per-слой standbyPulse).
                    val sa = slot?.standbyAlpha ?: 0f
                    if (sa > 0.001f) {
                        // bug 61 — ЗАГЛУШКА уже 16:9 (SCENE_ASPECT): рисуем её в аспекте СЦЕНЫ, а НЕ в
                        // аспекте камеры. Иначе аспект-фит источника (напр. 4:3 основной камеры) сжимал
                        // заглушку по горизонтали. finalM/standbyM пересчитываем под 16:9 ТОЛЬКО для неё.
                        layerMatrixOf(layer, SCENE_ASPECT)
                        buildStandbyMatrix(layer.cx, layer.cy)
                        val base = sa * layer.alpha
                        if (standbyBodyTex != 0)
                            r.draw(standbyBodyTex, oes = false, posMatrix = standbyM, alpha = base)
                        if (standbyTitleTex != 0)
                            r.draw(standbyTitleTex, oes = false, posMatrix = standbyM, alpha = base * (slot?.standbyPulse ?: 1f))
                    }
                }
                is CompositorLayer.Image -> {
                    // Картинка — в аспекте своего bitmap (idea 35), без растяга.
                    val imgAspect = if (layer.bitmap.height > 0) layer.bitmap.width.toFloat() / layer.bitmap.height else SCENE_ASPECT
                    layerMatrixOf(layer, imgAspect)
                    // GIF: кадр выбирается по времени (все кадры уже загружены в GL, см. syncOverlayTextures).
                    val shown = GifOverlay.animationOf(layer.bitmap)?.frameAt(layer.bitmap, SystemClock.uptimeMillis()) ?: layer.bitmap
                    val texId = uploaded.firstOrNull { it.first === shown }?.second
                    if (texId != null) r.draw(texId, oes = false, posMatrix = finalM, alpha = layer.alpha)
                }
            }
        }
    }

    private fun drawFrame() {
        val core = eglCore ?: return
        val es = eglSurface ?: return
        val r = renderer ?: return
        try {
            core.makeCurrent(es)

            // Мульти-источники: подготовить КАЖДЫЙ слот-камеру (забрать свежий кадр, снапшот, tex-матрица,
            // альфа/пульс заглушки) — независимо, ДО прохода 1. Слоты существуют per слой-камеру (по id).
            val nowMs = SystemClock.elapsedRealtime()
            for (slot in cameraSlots.values) slot.prepare(r, nowMs)
            // plans/20 D1 — И слоты УХОДЯЩЕЙ сцены: вот здесь она и остаётся ЖИВОЙ (забирает свежие
            // кадры своих камер) всё время перехода, вместо замершего снимка.
            for (slot in retiringSlots.values) slot.prepare(r, nowMs)
            // #3 — считаем на GL-потоке: есть ли живой кадр (или слоёв-камер нет — ждать нечего). Флаг
            // читает schedulePreviewRestoreAfterStream, чтобы не пере-цеплять превью на чёрный кадр.
            // plans/20 C11 — уходящие слоты тоже считаются: во время перехода картинку даёт именно они.
            anyLiveCameraFrame = (cameraSlots.isEmpty() && retiringSlots.isEmpty()) ||
                (cameraSlots.values + retiringSlots.values).any { it.hasEverHadFrame && (nowMs - it.lastFrameAtMs) < 1000 }

            // bug 80 — ГАРД на класс «источник встал при ЗДОРОВОЙ сети». Дефект был ТИХИМ: ни строки
            // в логе, `Live`/`cache=0`/`dropV=0`, а в эфир уходила брендовая заглушка — приложение
            // исправно кодировало и отправляло НЕ ТО. Все прежние улики смотрели на сеть, поэтому
            // здесь снимается улика об ИСТОЧНИКЕ: возраст последнего кадра самого протухшего слоя.
            // Печатает её пульс `RtmpStreamer` (`src=Nмс`), и по ней же видно приближение к
            // STANDBY_HOLD_MS ДО того, как заглушка всплывёт. -1 = слоёв с кадрами нет (нечего мерить).
            oldestFrameAgeMs = (cameraSlots.values + retiringSlots.values)
                .filter { it.hasEverHadFrame }
                .maxOfOrNull { nowMs - it.lastFrameAtMs } ?: -1L

            // ── plans/20 C6 — УХОДЯЩАЯ СЦЕНА В transTex: статичный снимок как БАЗА + ЖИВЫЕ слои поверх ──
            // База нужна, потому что часть уходящих слоёв уже без слотов (перерисовать нечем), а
            // рисовать поверх САМОГО transTex нельзя — полупрозрачные слои копили бы альфу за кадры.
            // РЕГРЕСС, пойманный Криником живьём 2026-07-26: условие было `outgoingLayers.isNotEmpty()`,
            // и в ветке ЗАМИРАНИЯ (живых уходящих слоёв нет — напр. уходит встроенная камера) transTex
            // не заполнялся ВООБЩЕ. Эффекту было нечего показывать → переход выглядел резкой склейкой.
            // Базу-снимок кладём в transTex ВСЕГДА, пока идёт переход; живые слои — если они есть.
            // [TESTED: 2026-07-26 · видеозахват экрана, ветка ЗАМИРАНИЯ (селфи→вебка): яркость области
            //  сцены меняется плавно 130→81→103 за 1.5с вместо мгновенного скачка]
            if (transActive && transBaseTex != 0) {
                r.setFramebufferColor(transFbo, transTex)
                GLES20.glViewport(0, 0, SCENE_W, SCENE_H)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                android.opengl.Matrix.setIdentityM(canvasM, 0)   // ВАЖНО: до drawLayerSet (матрицы слоёв)
                r.draw(transBaseTex, oes = false, texMatrix = snapIdentity, posMatrix = null, alpha = 1f)
                if (outgoingLayers.isNotEmpty()) drawLayerSet(r, outgoingLayers, outgoingFrom, outgoing = true)
            }

            // ── ПРОХОД 1: сцена в 16:9 FBO (аспект-корректно, БЕЗ поворота холста) ──────────
            // Камера в нативном 16:9-буфере рисуется в 16:9 FBO → не сжимается. Поворот холста здесь
            // НЕ применяется (canvasM = identity): он отдельным финальным шагом в проходе 2.
            r.bindFramebuffer(sceneFbo)
            GLES20.glViewport(0, 0, SCENE_W, SCENE_H)
            GLES20.glClearColor(0f, 0f, 0f, 1f)               // пустая база OBS — чёрный
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            android.opengl.Matrix.setIdentityM(canvasM, 0)     // в проходе 1 холст НЕ повёрнут
            drawLayerSet(r, sceneLayers)

            // ── ПЕРЕХОД МЕЖДУ СЦЕНАМИ (plans/18 Ф2): снимок СТАРОЙ сцены поверх новой ──────────
            // Рисуем ещё в sceneFbo (до поворота холста), чтобы переход поворачивался вместе со сценой.
            if (transActive && transTex != 0) {
                // Фаза 1 — УДЕРЖАНИЕ: пока новая сцена не отдала кадр, показываем старую целиком. Кап
                // страхует от источника, который не оживёт вовсе (тогда покажется заглушка новой сцены).
                if (!transStarted) {
                    val heldMs = nowMs - transHoldStartMs
                    if (newSceneHasContent() || heldMs >= TRANSITION_HOLD_CAP_MS) {
                        transStarted = true
                        transStartMs = nowMs
                        transEffectStartMs = nowMs   // plans/20 B3 — граница «удержание | эффект» для телеметрии
                        KLog.i(TAG, "переход: новая сцена готова через ${heldMs}мс " +
                                (if (heldMs >= TRANSITION_HOLD_CAP_MS) "(КАП — источник не ожил) " else "") +
                                "— играем эффект $transType ${transDurationMs}мс")
                    }
                }
                // Фаза 2 — ЭФФЕКТ: p = 0→1. NONE/нулевая длительность = мгновенная склейка по готовой сцене.
                val p = when {
                    !transStarted -> 0f
                    transDurationMs <= 0 || transType == SceneTransition.NONE -> 1f
                    else -> ((nowMs - transStartMs).toFloat() / transDurationMs).coerceIn(0f, 1f)
                }
                if (p < 1f) {
                    when (transType) {
                        // Кросс-фейд: старая сцена гаснет, проявляя новую под ней.
                        SceneTransition.FADE, SceneTransition.NONE ->
                            r.draw(transTex, oes = false, texMatrix = snapIdentity, posMatrix = null, alpha = 1f - p)
                        // Выезд: старая сцена уезжает влево (clip-координаты: сдвиг на -2 = ровно ширина кадра).
                        SceneTransition.SLIDE -> {
                            android.opengl.Matrix.setIdentityM(transPosM, 0)
                            android.opengl.Matrix.translateM(transPosM, 0, -2f * p, 0f, 0f)
                            r.draw(transTex, oes = false, texMatrix = snapIdentity, posMatrix = transPosM, alpha = 1f)
                        }
                    }
                } else {
                    finishTransition("доиграл")   // plans/20 C9 — единая точка завершения
                }
            }

            // ── ПРОХОД 2: блит FBO в выходной кадр (encW×encH) с поворотом ХОЛСТА ────────────
            // Поворачиваем ТЕКСТУРНЫЕ координаты FBO на canvasRotation вокруг центра. FBO 1920×1080,
            // повёрнутый на 90°, точно = 1080×1920 = портретный выход → 1:1, без искажения. Квад — во
            // весь выходной кадр (posMatrix identity), так что аспект-коррекция не нужна.
            r.bindFramebuffer(0)
            GLES20.glViewport(0, 0, encW, encH)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            canvasTexMatrix(canvasRotation, encW, encH)
            r.draw(sceneTex, oes = false, texMatrix = canvasTexM, posMatrix = null, alpha = 1f)

            // Живучесть, УРОВЕНЬ 4 (plans/21 C2) — ЛЕНТА-ПЛАШКА поверх готового кадра.
            // Рисуется именно ЗДЕСЬ, в проходе 2 (framebuffer 0), а НЕ в sceneFbo — и это не вкусовщина:
            // beginTransition кладёт в transBaseTex СНИМОК sceneTex, поэтому плашка из sceneFbo при
            // смене сцены попала бы И в базу уходящей сцены, И живой поверх → двойная альфа на всю
            // длительность перехода. Здесь же поворот холста уже применён к сцене, а битмап рисуется
            // под фактический encW×encH — значит контр-поворот и аспект-поправка не нужны вовсе.
            drawNetworkSlate(r, nowMs)

            // Idea 17 — захват фото: читаем готовый ВЫХОДНОЙ кадр ДО swap (то, что видит зритель, с поворотом).
            val cap = pendingCapture
            if (cap != null) {
                pendingCapture = null
                val bmp = runCatching { readPixelsToBitmap(encW, encH) }
                    .onFailure { KLog.w(TAG, "capturePhoto: glReadPixels failed: ${it.message}") }
                    .getOrNull()
                cap(bmp)
            }
            core.setPresentationTime(es, SystemClock.elapsedRealtimeNanos())
            core.swapBuffers(es)

            // Синхронизация превью-GL: кадр НОВОГО размера уже отрисован и выложен (swap) → теперь можно
            // безопасно переключить вьюпорт RootEncoder под него (иначе прыжок при портрет↔ландшафт).
            onResizedFrameReady?.let { cb -> onResizedFrameReady = null; runCatching { cb() } }
        } catch (e: Exception) {
            KLog.w(TAG, "drawFrame failed: ${e.message}")
        }
    }

    // Матрица поворота ТЕКСТУРНЫХ координат FBO на [deg]° вокруг центра (0.5,0.5) для прохода 2.
    // FBO — 2D-текстура (в GlQuadRenderer 2D-путь домножает V-flip внутри), поэтому здесь только поворот.
    // Знак ПЛЮС: canvasRotation крутит композит ПО ЧАСОВОЙ (Криник: 90° = по часовой; было -deg → шло CCW).
    // CROP-TO-FILL [NOT-TESTED на устройстве]: если аспект выходного кадра ([encW]/[encH]) не 16:9 (напр. 16:10
    // под экран ноутбука), берём из FBO ЦЕНТРАЛЬНОЕ окно нужного аспекта вместо растяжки на весь кадр —
    // без искажения, лишнее по краям срезается. Окно считаем в ориентации ВЫХОДА, до поворота холста.
    private fun canvasTexMatrix(deg: Int, encW: Int, encH: Int) {
        val outAspect = if (encH > 0) encW.toFloat() / encH else SCENE_ASPECT
        val sceneAspect = if (deg == 90 || deg == 270) 1f / SCENE_ASPECT else SCENE_ASPECT
        var fx = 1f
        var fy = 1f
        if (outAspect < sceneAspect - 0.01f) fx = outAspect / sceneAspect       // выход уже сцены → режем бока
        else if (outAspect > sceneAspect + 0.01f) fy = sceneAspect / outAspect  // выход шире → режем верх/низ
        android.opengl.Matrix.setIdentityM(canvasTexM, 0)
        android.opengl.Matrix.translateM(canvasTexM, 0, 0.5f, 0.5f, 0f)
        android.opengl.Matrix.rotateM(canvasTexM, 0, deg.toFloat(), 0f, 0f, 1f)
        android.opengl.Matrix.scaleM(canvasTexM, 0, fx, fy, 1f)
        android.opengl.Matrix.translateM(canvasTexM, 0, -0.5f, -0.5f, 0f)
    }

    // Прочитать текущий кадр из GL (RGBA) в Bitmap. GL-начало координат — снизу-слева, поэтому
    // переворачиваем по вертикали. Вызывать ТОЛЬКО на GL-потоке с текущим контекстом.
    private fun readPixelsToBitmap(w: Int, h: Int): Bitmap {
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        raw.copyPixelsFromBuffer(buf)
        val flip = Matrix().apply { postScale(1f, -1f, w / 2f, h / 2f) }
        val out = Bitmap.createBitmap(raw, 0, 0, w, h, flip, false)
        if (out !== raw) raw.recycle()
        return out
    }

    // Сцена компонуется в логическом 16:9 (interview_006 Q2: «сцена = слои в холсте 16 на 9»).
    // Нужен для аспект-корректного поворота СОДЕРЖИМОГО слоя в clip-space (units не квадратные).
    private companion object {
        const val SCENE_ASPECT = 16f / 9f
        // Фиксированный логический холст сцены (проход 1) + нативный буфер камеры — ВСЕГДА 16:9,
        // НЕ зависит от ориентации выходного кадра. Отсюда камера не сжимается ни в портрете, ни в пейзаже.
        const val SCENE_W = 1920
        const val SCENE_H = 1080
        // plans/18 Ф2 — потолок УДЕРЖАНИЯ старой сцены, пока новая не отдаст первый кадр. Встроенная
        // камера открывается ~1-2с, UVC бывает дольше; 3с хватает с запасом, а источник, который не
        // ожил вовсе, не морозит картинку навсегда — переход доигрывается, показывая заглушку слоя.
        const val TRANSITION_HOLD_CAP_MS = 3000L
        // Пинг-понг снапшота отдаёт на экран ПРЕДпоследний кадр (bugs 17/47 — не показывать битый
        // последний кадр отвалившегося источника), поэтому «видимая картинка есть» = 2 забранных кадра.
        const val VISIBLE_FRAME_LAG = 2
    }

    /**
     * Собрать в [finalM] полную матрицу слоя: R_canvas × T(cx,cy) × S(scale) × PhysRot(rotation).
     *
     * • T/S — PiP-трансформа: полноэкранный квад [-1..1] масштабируется на scale и сдвигается в
     *   центр (cx,cy)∈[0,1]; экранный Y (сверху-вниз) → clip-Y флипается (cy=0 → ty=+1).
     * • PhysRot — поворот СОДЕРЖИМОГО слоя (interview_006 Q3, «как в Photoshop»): в clip-space
     *   единицы не квадратные, поэтому поворот заворачивается в аспект-коррекцию
     *   S(1/a,1)·R(−deg)·S(a,1), a = 16/9 — иначе повёрнутый слой сплющится. Повёрнутый на 90°
     *   полнокадровый слой ВЫХОДИТ за холст по вертикали (честная Photoshop-семантика) — блогер
     *   ужимает его scale'ом.
     * • R_canvas — поворот холста (уже в [canvasM], считается раз на кадр).
     * android.opengl.Matrix пост-умножает: цепочка I→translate→scale→rotate даёт T·S·R (R первым к вершине).
     */
    private fun layerMatrixOf(layer: CompositorLayer, contentAspect: Float) {
        val tx = 2f * layer.cx - 1f
        val ty = 1f - 2f * layer.cy
        android.opengl.Matrix.setIdentityM(layerM, 0)
        android.opengl.Matrix.translateM(layerM, 0, tx, ty, 0f)
        android.opengl.Matrix.scaleM(layerM, 0, layer.scale, layer.scale, 1f)
        if (layer.rotation != 0) {
            android.opengl.Matrix.scaleM(layerM, 0, 1f / SCENE_ASPECT, 1f, 1f)
            android.opengl.Matrix.rotateM(layerM, 0, -layer.rotation.toFloat(), 0f, 0f, 1f)
            android.opengl.Matrix.scaleM(layerM, 0, SCENE_ASPECT, 1f, 1f)
        }
        // bug 32 / idea 35 — вписываем СОДЕРЖИМОЕ слоя в его квад с сохранением его РОДНОГО аспекта
        // [contentAspect] (без растяга). Аспект передаёт ВЫЗЫВАЮЩИЙ: камера = аспект источника слота;
        // картинка = аспект bitmap; ЗАГЛУШКА = 16:9 сцены (bug 61 — не сжимать её под аспект камеры).
        // ≠16:9 → ужимаем квад по одной оси (полосы), а не тянем. Innermost (к вершине первым): сырой
        // квад → аспект-фит → [поворот] → масштаб → сдвиг. 16:9-содержимое → фактор 1, no-op.
        if (kotlin.math.abs(contentAspect - SCENE_ASPECT) > 0.01f) {
            val a = contentAspect / SCENE_ASPECT
            if (a < 1f) android.opengl.Matrix.scaleM(layerM, 0, a, 1f, 1f)      // уже 16:9 → полосы по бокам
            else android.opengl.Matrix.scaleM(layerM, 0, 1f, 1f / a, 1f)        // шире 16:9 → полосы сверху/снизу
        }
        android.opengl.Matrix.multiplyMM(finalM, 0, canvasM, 0, layerM, 0)
    }

    // GL-поток: привести залитые текстуры к requestedBitmaps (удалить ушедшие, залить новые, порядок=z).
    private fun syncTextures() {
        val r = renderer ?: return
        // plans/20 C10 — во время перехода нужны картинки ОБОИХ наборов (уходящего и входящего), иначе
        // оверлеи уходящей сцены пропадут посреди фейда. Дедуп по ИДЕНТИЧНОСТИ (один и тот же Bitmap в
        // двух сценах не должен дать две записи → двойной deleteTexture).
        val wantRaw = (sceneLayers + outgoingLayers).filterIsInstance<CompositorLayer.Image>()
            .flatMap { GifOverlay.animationOf(it.bitmap)?.allFrames?.invoke(it.bitmap) ?: listOf(it.bitmap) }
        val want = ArrayList<Bitmap>(wantRaw.size)
        for (b in wantRaw) if (want.none { w -> w === b }) want.add(b)
        val it = uploaded.iterator()
        while (it.hasNext()) {
            val (bmp, tex) = it.next()
            if (want.none { w -> w === bmp }) { r.deleteTexture(tex); it.remove() }
        }
        val ordered = ArrayList<Pair<Bitmap, Int>>(want.size)
        for (bmp in want) {
            val existing = uploaded.firstOrNull { it2 -> it2.first === bmp }
            ordered.add(existing ?: (bmp to r.uploadBitmap(bmp)))
        }
        uploaded.clear(); uploaded.addAll(ordered)
    }

    override fun stop() {
        running = false
        handler?.removeCallbacksAndMessages(null)
        // Освобождаем GL на рендер-потоке, затем гасим поток. Закрыть продюсеров ВСЕХ слоёв-камер.
        runCatching { cameraSlots.keys.toList().forEach { onCameraSurfaceReady?.invoke(it, null) } }
        // plans/20 — незавершённый переход схлопываем: его отложенные продюсеры должны быть отпущены
        // (иначе вебка осталась бы открытой после остановки композитора).
        runCatching { resetTransitionState("остановка композитора") }
        handler?.post {
            runCatching { uploaded.forEach { renderer?.deleteTexture(it.second) } }
            uploaded.clear()
            runCatching { if (sceneFbo != 0) renderer?.deleteFramebuffer(sceneFbo) }
            runCatching { if (sceneTex != 0) renderer?.deleteTexture(sceneTex) }
            sceneFbo = 0; sceneTex = 0
            // plans/18 Ф2 — освободить FBO перехода вместе со сценой (GL-ресурсы одного контекста).
            runCatching { if (transFbo != 0) renderer?.deleteFramebuffer(transFbo) }
            runCatching { if (transTex != 0) renderer?.deleteTexture(transTex) }
            runCatching { if (transBaseTex != 0) renderer?.deleteTexture(transBaseTex) }
            transFbo = 0; transTex = 0; transBaseTex = 0; transHasFrame = false; transActive = false
            // plans/20 D1 — отцеплённые слоты уходящей сцены живут в своей мапе: их тоже освобождаем.
            runCatching { renderer?.let { r -> retiringSlots.values.forEach { it.release(r) } } }
            retiringSlots.clear()
            runCatching { if (standbyTitleTex != 0) renderer?.deleteTexture(standbyTitleTex) }
            runCatching { if (standbyBodyTex != 0) renderer?.deleteTexture(standbyBodyTex) }
            standbyTitleTex = 0; standbyBodyTex = 0
            // Живучесть, УРОВЕНЬ 4 (plans/21 C1) — слейт НЕ переживает stop(): иначе следующий эфир
            // стартовал бы с замороженной картинкой, а причина (просевшая сеть) давно ушла.
            netSlateActive = false
            // …и вместе с ним освобождаем ленту (C2): GL-контекст умирает здесь же, поэтому текстуру
            // надо удалить ДО него, а битмап-кэш — чтобы не держать мегабайты между сессиями.
            runCatching { if (netSlateTex != 0) renderer?.deleteTexture(netSlateTex) }
            netSlateTex = 0; netSlateTexW = 0; netSlateTexH = 0
            netSlateAlpha = 0f; netSlateFadeClockMs = 0L
            NetworkSlateImage.clear()
            // Мульти-источники: освободить ВСЕ слоты камер (OES/ST/снапшот-FBO).
            runCatching { cameraSlots.values.forEach { it.release(renderer) } }
            cameraSlots.clear()
            renderer = null
            runCatching { eglSurface?.let { eglCore?.releaseSurface(it) } }
            runCatching { eglCore?.release() }
            eglSurface = null
            eglCore = null
        }
        thread?.quitSafely()
        thread = null
        handler = null
        runCatching { surface?.release() }
        surface = null
        outputSurfaceTexture = null
        KLog.d(TAG, "Compositor stopped")
    }

    override fun release() = stop()

    override fun isRunning(): Boolean = running
}
