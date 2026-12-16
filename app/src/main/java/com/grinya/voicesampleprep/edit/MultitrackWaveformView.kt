package com.grinya.voicesampleprep.edit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.grinya.voicesampleprep.model.AudioProject
import com.grinya.voicesampleprep.model.ProjectManager
import com.grinya.voicesampleprep.model.ProjectTrack
import kotlin.math.max
import kotlin.math.min
import android.graphics.RectF
import com.grinya.voicesampleprep.model.AudioClip

class MultitrackWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onTrackSelected(track: ProjectTrack)
        fun onTrackLongPressed(track: ProjectTrack)
        /** Несколько наложенных на одной дорожке в точке (touchX, touchY). */
        fun onTrackLongPressedAmbiguous(tracks: List<ProjectTrack>, touchX: Float, touchY: Float)
        fun onSeek(frame: Int)
        fun onTrackMoved()
        fun onTrackMoveStarted()
    }

    private var listener: Listener? = null
    fun setListener(l: Listener?) { listener = l }

    private var project: AudioProject? = null
    private var activeTrack: ProjectTrack? = null

    // Просмотр
    private var viewStartFrame = 0.0
    private var viewFramesPerPixel = 1.0
    private var paddingPx = (8 * resources.displayMetrics.density).toInt()
    private var isEditMode = false
    private var playheadFrame = 0
    // Красный курсор (перемещается тапом)
    private var cursorFrame = 0
    private var downX = 0f
    private var downY = 0f
    private var draggingCursor = false

    // Линейка
    private var rulerHeightPx = (24 * resources.displayMetrics.density).toInt()

    // Жесты и перетаскивание
    private var gestureDetector: GestureDetector? = null
    private var scaleDetector: ScaleGestureDetector? = null
    private var lastTouchX = 0f
    private var draggingTrack: ProjectTrack? = null
    private var dragStartOffset = 0
    private var dragStartTouchX = 0f

    // Краски
    private val pActiveBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFB300.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
    }
    private val pRulerBg = Paint().apply { color = 0xFF1A1A1E.toInt(); style = Paint.Style.FILL }
    private val pRulerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF808080.toInt()
        textSize = 10f * resources.displayMetrics.density
    }
    private val pGrid = Paint().apply { color = 0xFF1F1F22.toInt(); strokeWidth = 1f }
    private val pCenterLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFFFFF.toInt()
        strokeWidth = 1f * resources.displayMetrics.density
        style = Paint.Style.STROKE
        // Пунктир
        pathEffect = android.graphics.DashPathEffect(
            floatArrayOf(10f, 10f), 0f
        )
    }

    private val pPlayhead = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00FF00.toInt() // Зелёный — проигрывание
        strokeWidth = 2f * resources.displayMetrics.density
        style = Paint.Style.STROKE
    }

    private val pCursor = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF0000.toInt() // Красный — курсор (тап)
        strokeWidth = 2f * resources.displayMetrics.density
        style = Paint.Style.STROKE
    }
    private val pTrackName = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x88FFFFFF.toInt()
        textSize = 14f * resources.displayMetrics.density
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    /** Кисть для имени трека (обводка). Создаётся один раз. */
    private val pTrackNameStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF000000.toInt()
        textSize = 14f * resources.displayMetrics.density
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
    }
    /** Кисть для подсветки зон пересечения треков. */
    private val pOverlap = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x7700FF00.toInt()
        style = Paint.Style.FILL
    }
    /** Кисть для рисования блоков волны (цвет перезаписывается перед каждым блоком). */
    private val pWaveBlock = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    init {
        setBackgroundColor(0xFF0E0E10.toInt())

        scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (project == null) return true
                    val oldFpp = viewFramesPerPixel
                    var newFpp = oldFpp / detector.scaleFactor
                    val minFpp = 1.0 / 8.0
                    val maxFpp = max(1, project?.totalFrames() ?: 1).toDouble()
                    if (newFpp < minFpp) newFpp = minFpp
                    if (newFpp > maxFpp) newFpp = maxFpp

                    val fx = detector.focusX - paddingPx
                    val focusFrame = viewStartFrame + fx * oldFpp
                    viewStartFrame = focusFrame - fx * newFpp
                    viewFramesPerPixel = newFpp
                    clampView()
                    invalidate()
                    return true
                }
        })

        gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    zoomToFit()
                    return true
                }
                override fun onLongPress(e: MotionEvent) {
                    val tracks = findTracksAt(e.x, e.y)
                    if (tracks.isEmpty()) return
                    val track = if (tracks.size == 1) {
                        // Один трек — выбираем сразу
                        tracks.first()
                    } else {
                        // Несколько наложенных — диалог выбора в активности
                        null
                    }
                    if (track != null) {
                        activeTrack = track
                        invalidate()
                        if (isEditMode) {
                            // В режиме редактирования — начинаем перемещение трека
                            listener?.onTrackMoveStarted()
                            draggingTrack = track
                            dragStartOffset = track.startOffsetFrames
                            dragStartTouchX = e.x
                            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        } else {
                            // Вне режима редактирования — контекстное меню
                            listener?.onTrackLongPressed(track)
                        }
                    } else {
                        // Несколько наложенных — диалог выбора в активности
                        listener?.onTrackLongPressedAmbiguous(tracks, e.x, e.y)
                    }
                }
        })
    }

    fun setProject(p: AudioProject?) {
        project = p
        activeTrack = p?.tracks?.firstOrNull()
        viewStartFrame = 0.0
        viewFramesPerPixel = 1.0
        post { zoomToFit() }
        invalidate()
    }

    fun setEditMode(enabled: Boolean) { isEditMode = enabled; invalidate() }

    fun setPlayheadFrame(frame: Int, autoScroll: Boolean = true) {
        playheadFrame = frame

        if (autoScroll && project != null) {
            val p = project!!
            val minOffset = p.tracks.minOfOrNull { it.startOffsetFrames } ?: 0
            // Жёсткий минимум для автоскролла: не левее начала самого раннего трека
            val hardMinStart = minOffset.toDouble()

            val playheadX = paddingPx + ((frame - viewStartFrame) / viewFramesPerPixel).toFloat()
            val rightEdge = width - paddingPx
            val leftEdge = paddingPx

            if (playheadX > rightEdge - 50) {
                // Уходит за правый край — сдвигаем вправо
                val newStart = frame - (rightEdge - 50 - paddingPx) * viewFramesPerPixel
                viewStartFrame = max(hardMinStart, newStart)
                clampView()
            } else if (playheadX < leftEdge + 50) {
                // Уходит за левый край — сдвигаем влево, но не левее hardMinStart
                val newStart = frame - (leftEdge + 50 - paddingPx) * viewFramesPerPixel
                viewStartFrame = max(hardMinStart, newStart)
                clampView()
            }
        }

        invalidate()
    }

    fun setCursorFrame(frame: Int) {
        cursorFrame = frame
        invalidate()
    }

    fun zoomToFit() {
        val p = project ?: return
        val totalFrames = p.totalFrames()
        if (totalFrames <= 0) return
        val visibleWidth = width - 2 * paddingPx
        if (visibleWidth <= 0) return
        viewFramesPerPixel = totalFrames.toDouble() / visibleWidth
        viewStartFrame = 0.0
        invalidate()
    }

    private fun clampView() {
        val p = project ?: return
        val totalFrames = p.totalFrames()
        if (totalFrames <= 0) {
            viewStartFrame = 0.0
            return
        }
        val visibleWidth = width - 2 * paddingPx
        if (visibleWidth <= 0) return
        val visibleFrames = visibleWidth * viewFramesPerPixel

        // Люфт в половину экрана
        val minStart = -visibleFrames / 2.0
        val maxStart = max(0.0, totalFrames - visibleFrames) + visibleFrames / 2.0

        if (viewStartFrame < minStart) viewStartFrame = minStart
        if (viewStartFrame > maxStart) viewStartFrame = maxStart
    }

    /** Найти все треки на одной дорожке в точке (x, y). Возвращает отсортированный по startOffsetFrames список. */
    private fun findTracksAt(x: Float, y: Float): List<ProjectTrack> {
        val p = project ?: return emptyList()
        val lanes = p.laneCount()
        val laneHeight = (height - rulerHeightPx).toFloat() / lanes
        val laneIndex = ((y - rulerHeightPx) / laneHeight).toInt()

        val found = mutableListOf<ProjectTrack>()
        if (laneIndex in 0 until lanes) {
            for (track in p.tracks) {
                if (track.laneIndex == laneIndex) {
                    val trackStartX = paddingPx + ((track.startOffsetFrames - viewStartFrame) / viewFramesPerPixel).toFloat()
                    val trackWidthPx = track.clip.effectiveFrameCount() / viewFramesPerPixel
                    val trackEndX = trackStartX + trackWidthPx
                    if (x >= trackStartX && x <= trackEndX) found.add(track)
                }
            }
        }
        return found.sortedBy { it.startOffsetFrames }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (project != null && viewFramesPerPixel == 1.0) zoomToFit()
        clampView()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector?.onTouchEvent(e)
        gestureDetector?.onTouchEvent(e)
        if (scaleDetector?.isInProgress == true) return true

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = e.x
                downX = e.x
                downY = e.y

                // Проверяем, попал ли тап по курсору (красная полоса)
                val cursorX = paddingPx + ((cursorFrame - viewStartFrame) / viewFramesPerPixel).toFloat()
                val onCursor = Math.abs(e.x - cursorX) <= 20 // 20px зона захвата
                if (onCursor) {
                    draggingCursor = true
                    return true
                }

                // Выбор активного трека (тап — берём первый наложенный, без диалога)
                val tracks = findTracksAt(e.x, e.y)
                if (tracks.isNotEmpty()) {
                    activeTrack = tracks.first()
                    invalidate()
                    listener?.onTrackSelected(tracks.first())
                }
                // Курсор НЕ ставим здесь (только при коротком тапе в ACTION_UP)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                // 1. Перетаскивание курсора
                if (draggingCursor) {
                    val frame = ((e.x - paddingPx) * viewFramesPerPixel + viewStartFrame).toInt()
                    cursorFrame = frame
                    listener?.onSeek(frame)
                    cursorFrame = frame
                    invalidate()
                    return true
                }

                // 2. Перетаскивание трека
                val dt = draggingTrack
                if (dt != null) {
                    val dx = e.x - dragStartTouchX
                    val deltaFrames = (dx * viewFramesPerPixel).toInt()
                    dt.startOffsetFrames = dragStartOffset + deltaFrames
                    invalidate()
                    return true
                }

                // 3. Скролл проекта
                val dx = lastTouchX - e.x
                viewStartFrame += dx * viewFramesPerPixel
                lastTouchX = e.x
                clampView()
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingCursor) {
                    draggingCursor = false
                    return true
                }

                if (draggingTrack != null) {
                    listener?.onTrackMoved()
                    draggingTrack = null
                    return true
                }

                // Короткий тап (без движения) — ставим курсор
                val dx = Math.abs(e.x - downX)
                val dy = Math.abs(e.y - downY)
                if (dx < 10 && dy < 10) {
                    val frame = ((e.x - paddingPx) * viewFramesPerPixel + viewStartFrame).toInt()
                    listener?.onSeek(frame)
                    cursorFrame = frame
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        canvas.drawColor(0xFF0E0E10.toInt())

        val p = project ?: return
        if (p.tracks.isEmpty()) return

        // Линейка
        canvas.drawRect(0f, 0f, w.toFloat(), rulerHeightPx.toFloat(), pRulerBg)
        drawRuler(canvas, w, p)

        // Контент под линейкой
        canvas.save()
        canvas.translate(0f, rulerHeightPx.toFloat())

        val lanes = p.laneCount()
        val laneHeight = (h - rulerHeightPx).toFloat() / lanes

        // Сетка
        drawGrid(canvas, w, (h - rulerHeightPx), p)

        // Границы проекта
        val projectStartX = paddingPx + ((0 - viewStartFrame) / viewFramesPerPixel).toFloat()
        val projectEndX = paddingPx + ((p.totalFrames() - viewStartFrame) / viewFramesPerPixel).toFloat()

        if (projectStartX >= 0 && projectStartX <= w) {
            canvas.drawLine(projectStartX, 0f, projectStartX, (h - rulerHeightPx).toFloat(), pProjectBound)
        }
        if (projectEndX >= 0 && projectEndX <= w) {
            canvas.drawLine(projectEndX, 0f, projectEndX, (h - rulerHeightPx).toFloat(), pProjectBound)
        }

        // Волны
        for (track in p.tracks) {
            val laneTop = track.laneIndex * laneHeight
            val laneCenterY = laneTop + laneHeight / 2
            val halfH = laneHeight / 2 - 6

            if (track === activeTrack) {
                canvas.drawRect(0f, laneTop, w.toFloat(), laneTop + laneHeight, pActiveBorder)
            }

            val trackStartX = paddingPx + ((track.startOffsetFrames - viewStartFrame) / viewFramesPerPixel).toFloat()
            // Цвет волны: Solo (красный) важнее Mute (серый), обычный — оранжевый
            val waveColor = when {
                track.isSolo -> 0xFFFF3B30.toInt() // Красный (соло)
                track.isMuted -> 0xFF555555.toInt() // Серый (заглушен)
                else -> 0xFFFFB300.toInt()          // Оранжевый (обычный)
            }

            drawWaveformBlocks(canvas, track, trackStartX, laneCenterY, halfH, w, waveColor)
            // Рисуем текст в точке начала волны, но не левее paddingPx
            val textX = trackStartX + 4f
            val textY = laneTop + 20f * resources.displayMetrics.density

            // Обводка
            pTrackNameStroke.color = 0xFF000000.toInt()
            canvas.drawText(track.displayName, textX, textY, pTrackNameStroke)

            // Заливка цветом волны
            pTrackName.color = waveColor
            canvas.drawText(track.displayName, textX, textY, pTrackName)
        }

        // Подсветка пересечений треков на одной дорожке (чтобы не потерять одну волну за другой)
        pOverlap.color = 0x7700FF00.toInt()
        // Группируем треки по дорожке без аллокаций: проверяем пары напрямую
        val laneTracks = mutableListOf<MutableList<ProjectTrack>>()
        p.tracks.forEach { t ->
            while (laneTracks.size <= t.laneIndex) laneTracks.add(mutableListOf())
            laneTracks[t.laneIndex].add(t)
        }
        for (laneIndex in laneTracks.indices) {
            val tracksOnLane = laneTracks[laneIndex]
            if (tracksOnLane.size < 2) continue
            val laneTop = laneIndex * laneHeight
            for (i in tracksOnLane.indices) {
                for (j in i + 1 until tracksOnLane.size) {
                    val t1 = tracksOnLane[i]
                    val t2 = tracksOnLane[j]
                    val s1 = t1.startOffsetFrames
                    val e1 = s1 + t1.clip.effectiveFrameCount()
                    val s2 = t2.startOffsetFrames
                    val e2 = s2 + t2.clip.effectiveFrameCount()
                    val overlapStart = maxOf(s1, s2)
                    val overlapEnd = minOf(e1, e2)
                    if (overlapEnd > overlapStart) {
                        val startX = paddingPx + ((overlapStart - viewStartFrame) / viewFramesPerPixel).toFloat()
                        val endX = paddingPx + ((overlapEnd - viewStartFrame) / viewFramesPerPixel).toFloat()
                        if (endX > paddingPx && startX < w - paddingPx) {
                            canvas.drawRect(
                                startX.coerceAtLeast(paddingPx.toFloat()),
                                laneTop,
                                endX.coerceAtMost((w - paddingPx).toFloat()),
                                laneTop + laneHeight,
                                pOverlap
                            )
                        }
                    }
                }
            }
        }

        // Центральная линия
        val centerX = w / 2f
        canvas.drawLine(centerX, 0f, centerX, (h - rulerHeightPx).toFloat(), pCenterLine)

        // Зелёная полоса — проигрывание
        val playheadX = paddingPx + ((playheadFrame - viewStartFrame) / viewFramesPerPixel).toFloat()
        canvas.drawLine(playheadX, 0f, playheadX, (h - rulerHeightPx).toFloat(), pPlayhead)

        // Красная полоса — курсор (тап)
        val cursorX = paddingPx + ((cursorFrame - viewStartFrame) / viewFramesPerPixel).toFloat()
        canvas.drawLine(cursorX, 0f, cursorX, (h - rulerHeightPx).toFloat(), pCursor)



        canvas.restore()
    }

    private fun drawRuler(canvas: Canvas, w: Int, p: AudioProject) {
        val sr = p.sampleRate
        if (sr <= 0) return

        // Определяем шаг в зависимости от масштаба
        val visibleSec = w * viewFramesPerPixel / sr
        val steps = doubleArrayOf(0.001, 0.005, 0.01, 0.05, 0.1, 0.5, 1.0, 5.0, 10.0, 30.0, 60.0)
        var step = steps.last()
        for (s in steps) {
            if (visibleSec / s < 12) { // Не более 12 меток на экране
                step = s
                break
            }
        }

        val startSec = viewStartFrame / sr
        val firstMark = kotlin.math.ceil(startSec / step) * step
        val endSec = (viewStartFrame + w * viewFramesPerPixel) / sr

        var t = firstMark
        while (t <= endSec) {
            val x = paddingPx + ((t * sr - viewStartFrame) / viewFramesPerPixel).toFloat()
            if (x >= paddingPx && x <= w - paddingPx) {
                canvas.drawLine(x, (rulerHeightPx - 6).toFloat(), x, rulerHeightPx.toFloat(), pGrid)

                // Формат подписи
                val label = if (step < 1.0) {
                    // Миллисекунды
                    String.format(java.util.Locale.US, "%.0fms", t * 1000)
                } else {
                    // Секунды
                    val sec = t.toInt()
                    "${sec / 60}:${String.format(java.util.Locale.US, "%02d", sec % 60)}"
                }
                canvas.drawText(label, x + 2, (rulerHeightPx - 8).toFloat(), pRulerText)
            }
            t += step
        }
    }

    private fun drawGrid(canvas: Canvas, w: Int, h: Int, p: AudioProject) {
        val sr = p.sampleRate
        if (sr <= 0) return
        val stepSec = 1.0
        val stepFrames = stepSec * sr
        val total = p.totalFrames()
        var f = 0.0
        while (f <= total) {
            val x = paddingPx + ((f - viewStartFrame) / viewFramesPerPixel).toFloat()
            if (x >= paddingPx && x <= w - paddingPx) {
                canvas.drawLine(x, 0f, x, h.toFloat(), pGrid)
            }
            f += stepFrames
        }
    }

    private fun drawWaveformBlocks(
        canvas: Canvas,
        track: ProjectTrack,
        startX: Float,
        centerY: Float,
        halfH: Float,
        viewWidth: Int,
        color: Int
    ) {
        val clip = track.clip
        val peaks = clip.peaks ?: return
        val blockCount = peaks.size / 2
        if (blockCount == 0) return

        val blockWidthPx = 6f
        val blockGapPx = 2f
        val blockSize = AudioClip.PEAK_BLOCK_SIZE

        val clipStartFrame = track.startOffsetFrames
        // Длина клипа без PCM в памяти: если pcm пуст, берём длину из пиков (блоки × 256 фреймов)
        val clipFrameCount = if (clip.pcm.isEmpty()) (clip.peaks?.size ?: 0) / 2 * AudioClip.PEAK_BLOCK_SIZE else clip.frameCount()
        val clipEndFrame = clipStartFrame + clipFrameCount

        val visibleWidth = viewWidth - 2 * paddingPx
        if (visibleWidth <= 0) return
        val visibleFrames = visibleWidth * viewFramesPerPixel
        val viewStart = viewStartFrame
        val viewEnd = viewStart + visibleFrames

        // Пересечение клипа с видимой областью (в кадрах проекта)
        val visClipStart = maxOf(clipStartFrame.toDouble(), viewStart.coerceAtLeast(0.0)).toInt()
        val visClipEnd = minOf(clipEndFrame.toDouble(), viewEnd.coerceAtLeast(0.0)).toInt()
        if (visClipEnd <= visClipStart) return

        // Локальные фреймы клипа и индексы блоков пиков
        val localStart = visClipStart - clipStartFrame
        val localEnd = visClipEnd - clipStartFrame
        val blockStartIdx = localStart / blockSize
        val blockEndIdx = localEnd / blockSize

        var maxAmp = 0.001f
        for (i in peaks.indices) {
            val v = kotlin.math.abs(peaks[i])
            if (v > maxAmp) maxAmp = v
        }
        val gain = (1.0f / maxAmp).coerceIn(1.0f, 4.0f)

        // Сколько пикселей экрана занимает один блок пиков (256 фреймов).
        // При сильном зуме-ауте блоки сжимаются в доли пикселя — рисовать каждый отдельным
        // drawRect бессмысленно и слишком медленно. Объединяем соседние блоки,
        // чтобы не более одного прямоугольника на пиксель экрана.
        val pxPerBlock = blockSize / viewFramesPerPixel
        val step = if (pxPerBlock >= 1.0) 1 else kotlin.math.ceil(1.0 / pxPerBlock).toInt().coerceAtLeast(1)

        val blockDrawWidthPx = (pxPerBlock * step).coerceAtLeast(1.0).toFloat()

        pWaveBlock.color = color

        for (b in blockStartIdx..blockEndIdx step step) {
            if (b < 0 || b >= blockCount) continue

            // Ищем максимальную амплитуру среди step соседних блоков
            var blockMaxAmp = 0f
            for (s in 0 until step) {
                val bb = b + s
                if (bb >= blockCount) break
                val mn = peaks[bb * 2]
                val mx = peaks[bb * 2 + 1]
                val a = maxOf(kotlin.math.abs(mn), kotlin.math.abs(mx))
                if (a > blockMaxAmp) blockMaxAmp = a
            }

            val projectBlockStartFrame = clipStartFrame + b * blockSize
            val screenX = paddingPx + ((projectBlockStartFrame - viewStart) / viewFramesPerPixel).toFloat()
            if (screenX < paddingPx || screenX > viewWidth - paddingPx) continue

            val amp = (blockMaxAmp * gain).coerceIn(0f, 1f)
            val topY = centerY - (amp * halfH)
            val botY = centerY + (amp * halfH)
            canvas.drawRect(screenX, topY, screenX + blockDrawWidthPx, botY, pWaveBlock)
        }
    }
    
    fun refreshProject(p: AudioProject?) {
        project = p
        // trackRects.clear() // <-- Очищаем кэш прямоугольников
        invalidate()       // <-- Принудительная перерисовка
    }

    fun getCursorFrame(): Int = cursorFrame

    private val pProjectBound = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFAAAAAA.toInt() // Яркий серый
        strokeWidth = 3f * resources.displayMetrics.density
        style = Paint.Style.STROKE
    }

    fun setInitialPlayhead(frame: Int) {
        playheadFrame = frame
        cursorFrame = frame
        invalidate()
    }

    /** Начать перетаскивание указанного трека из диалога ambiguous (вызов из активности). */
    fun startDragging(track: ProjectTrack, startTouchX: Float) {
        activeTrack = track
        draggingTrack = track
        dragStartOffset = track.startOffsetFrames
        dragStartTouchX = startTouchX
        invalidate()
    }
}
