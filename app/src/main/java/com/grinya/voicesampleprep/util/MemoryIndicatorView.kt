package com.grinya.voicesampleprep.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import java.util.Locale

class MemoryIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAAFFFFFF.toInt() // Полупрозрачный белый
        textSize = 10f * resources.displayMetrics.density
        typeface = android.graphics.Typeface.MONOSPACE
    }

    private val handler = Handler(Looper.getMainLooper())
    private val updateRunnable = object : Runnable {
        override fun run() {
            invalidate()
            handler.postDelayed(this, 1000) // Обновляем раз в секунду
        }
    }

    init {
        // Без фона (прозрачный)
        setBackgroundColor(0x00000000)
        handler.post(updateRunnable)
        minimumHeight = (12 * resources.displayMetrics.density).toInt()
        minimumWidth = (80 * resources.displayMetrics.density).toInt()
    }

    override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val runtime = Runtime.getRuntime()
    val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
    val maxMb = runtime.maxMemory() / (1024 * 1024)
    val text = String.format(Locale.US, "%d/%d MB", usedMb, maxMb)
    canvas.drawText(text, 2f, paint.textSize, paint)
}

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacks(updateRunnable)
    }
}
