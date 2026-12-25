package de.robin.wlantouchpad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot
import kotlin.math.min

/**
 * Touchpad-Fläche: 1 Finger bewegt, Tippen klickt links, Tippen mit 2 Fingern klickt rechts,
 * 2 Finger scrollen, Tippen und sofort wieder halten zieht.
 */
class TouchpadView(context: Context) : View(context) {
    interface Listener {
        fun onMove(dx: Int, dy: Int)
        fun onButton(button: Int, down: Boolean)
        fun onScroll(v: Int, h: Int)
    }

    var listener: Listener? = null
    var speed = 1.5f

    private enum class Mode { IDLE, TAP, MOVE, SECOND_TAP, DRAG, TWO_FINGERS, SCROLL, IGNORE }

    private var mode = Mode.IDLE
    private var activeId = 0
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastTime = 0L
    private var lastTapTime = -1_000L
    private var twoFingerTap = false
    private var restX = 0f
    private var restY = 0f

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val startDrag = Runnable { if (mode == Mode.SECOND_TAP) beginDrag() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1D2126") }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#39414A")
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4A535D")
        textSize = 18 * density
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        val inset = density
        val radius = 16 * density
        for (paint in arrayOf(fill, border)) {
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, paint)
        }
        canvas.drawText("Touchpad", width / 2f, height / 2f, hint)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Wischen am Rand soll den Zeiger bewegen und nicht die Zurück-Geste auslösen.
        if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }

    /** Bricht die laufende Geste ab und lässt eine gehaltene Taste los. */
    fun cancelGesture() {
        removeCallbacks(startDrag)
        if (mode == Mode.DRAG) listener?.onButton(LEFT, false)
        mode = if (mode == Mode.IDLE) Mode.IDLE else Mode.IGNORE
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onFirstDown(event)
            MotionEvent.ACTION_POINTER_DOWN -> onOtherDown(event)
            MotionEvent.ACTION_MOVE -> onMove(event)
            MotionEvent.ACTION_POINTER_UP -> onOtherUp(event)
            MotionEvent.ACTION_UP -> onLastUp(event)
            MotionEvent.ACTION_CANCEL -> {
                cancelGesture()
                mode = Mode.IDLE
            }
        }
        return true
    }

    private fun onFirstDown(event: MotionEvent) {
        cancelGesture()
        activeId = event.getPointerId(0)
        restX = 0f
        restY = 0f
        startAt(event.x, event.y, event.eventTime)
        if (event.eventTime - lastTapTime <= DOUBLE_TAP_MS) {
            mode = Mode.SECOND_TAP
            postDelayed(startDrag, TAP_MS)
        } else {
            mode = Mode.TAP
        }
    }

    private fun onOtherDown(event: MotionEvent) {
        if (mode == Mode.DRAG) return // weitere Finger stören das Ziehen nicht
        removeCallbacks(startDrag)
        if (event.pointerCount == 2 && mode != Mode.IGNORE) {
            twoFingerTap = mode != Mode.MOVE
            mode = Mode.TWO_FINGERS
            restX = 0f
            restY = 0f
            startAt(centerX(event), centerY(event), event.eventTime)
        } else {
            mode = Mode.IGNORE
        }
    }

    private fun onMove(event: MotionEvent) {
        when (mode) {
            Mode.TAP, Mode.SECOND_TAP, Mode.MOVE, Mode.DRAG -> {
                val index = event.findPointerIndex(activeId)
                if (index < 0) return
                val x = event.getX(index)
                val y = event.getY(index)
                if (mode == Mode.TAP || mode == Mode.SECOND_TAP) {
                    if (hypot(x - downX, y - downY) <= slop) return
                    if (mode == Mode.SECOND_TAP) beginDrag() else mode = Mode.MOVE
                    startAt(x, y, event.eventTime)
                    return
                }
                movePointer(x, y, event.eventTime)
            }
            Mode.TWO_FINGERS, Mode.SCROLL -> {
                val x = centerX(event)
                val y = centerY(event)
                if (mode == Mode.TWO_FINGERS) {
                    if (hypot(x - downX, y - downY) <= slop) return
                    mode = Mode.SCROLL
                    startAt(x, y, event.eventTime)
                    return
                }
                scroll(x, y)
            }
            Mode.IDLE, Mode.IGNORE -> Unit
        }
    }

    private fun onOtherUp(event: MotionEvent) {
        when (mode) {
            Mode.TWO_FINGERS -> {
                if (twoFingerTap && event.eventTime - event.downTime <= TWO_FINGER_TAP_MS) click(RIGHT)
                mode = Mode.IGNORE
            }
            Mode.SCROLL -> mode = Mode.IGNORE
            Mode.DRAG -> if (event.getPointerId(event.actionIndex) == activeId) {
                // Mit dem verbliebenen Finger ohne Sprung weiterziehen
                val index = if (event.actionIndex == 0) 1 else 0
                activeId = event.getPointerId(index)
                startAt(event.getX(index), event.getY(index), event.eventTime)
            }
            else -> Unit
        }
    }

    private fun onLastUp(event: MotionEvent) {
        removeCallbacks(startDrag)
        when (mode) {
            Mode.TAP, Mode.SECOND_TAP -> if (event.eventTime - event.downTime <= TAP_MS) {
                click(LEFT)
                lastTapTime = event.eventTime
            }
            Mode.DRAG -> listener?.onButton(LEFT, false)
            else -> Unit
        }
        mode = Mode.IDLE
    }

    private fun beginDrag() {
        removeCallbacks(startDrag)
        mode = Mode.DRAG
        listener?.onButton(LEFT, true)
    }

    private fun click(button: Int) {
        listener?.onButton(button, true)
        listener?.onButton(button, false)
    }

    private fun startAt(x: Float, y: Float, time: Long) {
        downX = x
        downY = y
        lastX = x
        lastY = y
        lastTime = time
    }

    private fun movePointer(x: Float, y: Float, time: Long) {
        val dx = (x - lastX) / density
        val dy = (y - lastY) / density
        val velocity = hypot(dx, dy) / (time - lastTime).coerceAtLeast(1) // dp pro ms
        val gain = speed * (0.8f + min(1.2f, velocity * 0.8f))
        restX += dx * gain
        restY += dy * gain
        lastX = x
        lastY = y
        lastTime = time
        emit { a, b -> listener?.onMove(a, b) }
    }

    private fun scroll(x: Float, y: Float) {
        // Der Inhalt folgt den Fingern: nach unten wischen scrollt nach oben.
        restX -= (x - lastX) / density * WHEEL_PER_DP
        restY += (y - lastY) / density * WHEEL_PER_DP
        lastX = x
        lastY = y
        emit { a, b -> listener?.onScroll(b, a) }
    }

    /** Gibt ganze Schritte weiter und merkt sich den Rest. */
    private inline fun emit(send: (Int, Int) -> Unit) {
        val a = restX.toInt()
        val b = restY.toInt()
        if (a == 0 && b == 0) return
        restX -= a
        restY -= b
        send(a, b)
    }

    private fun centerX(event: MotionEvent) = (event.getX(0) + event.getX(1)) / 2
    private fun centerY(event: MotionEvent) = (event.getY(0) + event.getY(1)) / 2

    private companion object {
        const val LEFT = 1
        const val RIGHT = 2
        const val TAP_MS = 200L
        const val TWO_FINGER_TAP_MS = 300L
        const val DOUBLE_TAP_MS = 250L
        const val WHEEL_PER_DP = 3f // 120 Einheiten (eine Raste) pro 40 dp
    }
}
