package dev.icode.mobile.data.phone

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import dev.icode.mobile.domain.phone.PhoneMark
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Orange circles and arrows over the screen. They take no touch: the user presses what is under them. */
internal object PhoneShowOverlay {
    private const val ORANGE = 0xFFFF7A00.toInt()
    private const val SHOWN_MILLIS = 10_000L

    /** Draws [marks] until the user touches the screen, 10 seconds pass, or the turn is stopped. True on a touch. */
    @SuppressLint("ClickableViewAccessibility")
    suspend fun show(service: AccessibilityService, marks: List<PhoneMark>): Boolean {
        val touched = CompletableDeferred<Unit>()
        val manager = service.getSystemService(WindowManager::class.java)
        val drawing = Marks(service, marks)
        // An empty one-pixel window that only hears that the screen was touched somewhere else.
        val ear = View(service)
        try {
            withContext(Dispatchers.Main) {
                manager.addView(
                    drawing,
                    params(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    ).apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS },
                )
                ear.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_OUTSIDE || event.actionMasked == MotionEvent.ACTION_DOWN) touched.complete(Unit)
                    false
                }
                manager.addView(ear, params(1, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL))
            }
            return withTimeoutOrNull(SHOWN_MILLIS) { touched.await() } != null
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                runCatching { manager.removeViewImmediate(drawing) }
                runCatching { manager.removeViewImmediate(ear) }
            }
        }
    }

    private fun params(size: Int, flags: Int) = WindowManager.LayoutParams(
        size,
        size,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or flags,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private class Marks(service: AccessibilityService, private val marks: List<PhoneMark>) : View(service) {
        private val dp = resources.displayMetrics.density
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ORANGE
            style = Paint.Style.STROKE
            strokeWidth = 4 * dp
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ORANGE }
        private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13 * dp
            isFakeBoldText = true
        }

        override fun onDraw(canvas: Canvas) {
            val origin = IntArray(2).also(::getLocationOnScreen)
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            marks.forEachIndexed { index, mark ->
                val x = mark.from.centerX.toFloat()
                val y = mark.from.centerY.toFloat()
                // Round a small button; a wide row gets an oval of its own shape.
                val halfWidth = (mark.from.width / 2f + 6 * dp).coerceIn(22 * dp, width * 0.45f)
                val halfHeight = (mark.from.height / 2f + 6 * dp).coerceIn(22 * dp, 80 * dp)
                val to = mark.to
                if (mark.arrow && to != null) {
                    arrow(canvas, x, y, to.centerX.toFloat(), to.centerY.toFloat())
                } else {
                    canvas.drawOval(RectF(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight), line)
                }
                val number = if (marks.size > 1) "${index + 1}. " else ""
                label(canvas, number + mark.label, x, y, if (mark.arrow) 12 * dp else halfHeight)
            }
        }

        private fun arrow(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
            if (hypot(x2 - x1, y2 - y1) < 1f) return
            canvas.drawLine(x1, y1, x2, y2, line)
            val angle = atan2(y2 - y1, x2 - x1)
            val head = 16 * dp
            val path = Path().apply {
                moveTo(x2 - head * cos(angle - 0.5f), y2 - head * sin(angle - 0.5f))
                lineTo(x2, y2)
                lineTo(x2 - head * cos(angle + 0.5f), y2 - head * sin(angle + 0.5f))
            }
            canvas.drawPath(path, line)
        }

        /** Small white words on orange, under the mark, or above it near the bottom edge; never off screen. */
        private fun label(canvas: Canvas, text: String, x: Float, y: Float, clear: Float) {
            if (text.isBlank()) return
            val wide = words.measureText(text) + 16 * dp
            val tall = 24 * dp
            val left = (x - wide / 2).coerceIn(0f, (width - wide).coerceAtLeast(0f))
            val below = y + clear + 6 * dp
            val top = if (below + tall < height - 48 * dp) below else y - clear - 6 * dp - tall
            canvas.drawRoundRect(RectF(left, top, left + wide, top + tall), 8 * dp, 8 * dp, back)
            canvas.drawText(text, left + 8 * dp, top + 17 * dp, words)
        }
    }
}
