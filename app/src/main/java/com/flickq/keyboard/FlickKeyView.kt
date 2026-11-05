package com.flickq.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.sqrt

class FlickKeyView(
    context: Context,
    var spec: KeySpec,
    private val palette: KeyboardPalette,
    private val showHints: Boolean,
    private val swipeThresholdDp: Int,
    private val diagonalFlick: Boolean,
    private val onResolved: (KeySpec, String, FlickDirection) -> Unit
) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var downX = 0f
    private var downY = 0f
    private var latestX = 0f
    private var pressed = false
    private var longTriggered = false

    // Space-bar trackpad state.
    private var spaceTrackpadActive = false
    private var trackpadLastX = 0f
    private var trackpadAccumulator = 0f

    private val handler = Handler(Looper.getMainLooper())

    private val repeatRunnable = object : Runnable {
        override fun run() {
            if (pressed && spec.center == "@BACKSPACE") {
                onResolved(spec, "@BACKSPACE", FlickDirection.CENTER)
                longTriggered = true
                handler.postDelayed(this, 55L)
            }
        }
    }

    private fun isCursorKey(): Boolean = spec.center == "@CURSOR_LEFT" || spec.center == "@CURSOR_RIGHT"

    private val cursorRepeatRunnable = object : Runnable {
        override fun run() {
            if (!pressed || !isShown || !isCursorKey()) return
            // Set before dispatch: moving the cursor may rebuild/detach this view.
            longTriggered = true
            onResolved(spec, spec.center, FlickDirection.CENTER)
            if (pressed && isAttachedToWindow) handler.postDelayed(this, 65L)
        }
    }

    private val spaceTrackpadRunnable = Runnable {
        if (pressed && spec.center == "@SPACE") {
            spaceTrackpadActive = true
            trackpadLastX = latestX
            trackpadAccumulator = 0f
            // Restore normal key size while using the space bar as a touchpad.
            animate().scaleX(1f).scaleY(1f).setDuration(70L).start()
        }
    }

    init {
        isClickable = true
        isFocusable = false
        // Subtle software shadow: depth without a glossy/gradient look.
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    private fun hasVisibleHints(): Boolean {
        if (!showHints || spec.special) return false

        val latinLetter = spec.center.length == 1 &&
            spec.center[0].lowercaseChar() in 'a'..'z'

        return if (latinLetter) {
            val numeric = spec.up?.takeIf { it.length == 1 && it[0].isDigit() }
            numeric != null
        } else {
            listOf(
                spec.upLeft, spec.up, spec.upRight,
                spec.left, spec.right,
                spec.downLeft, spec.down, spec.downRight
            ).any { !it.isNullOrBlank() && !it.startsWith("@") }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gapX = context.dp(3.1f)
        val gapY = context.dp(3.5f)
        rect.set(gapX, gapY, width - gapX, height - gapY)

        val radius = context.dp(12.5f)

        // Flat fill + soft shadow only. No glossy highlight or gradient.
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(18, 0, 0, 0)
        paint.setShadowLayer(context.dp(2.6f), 0f, context.dp(1.2f), Color.argb(28, 0, 0, 0))
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.clearShadowLayer()

        paint.color = when {
            pressed -> palette.keyPressed
            spec.special -> palette.specialKey
            else -> palette.key
        }
        canvas.drawRoundRect(rect, radius, radius, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(.65f)
        paint.color = palette.border
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.FILL

        paint.textAlign = Paint.Align.CENTER
        paint.color = palette.text
        val baseSize = when {
            spec.label.length >= 9 -> 10.5f
            spec.label.length >= 5 -> 11.5f
            spec.label.length >= 3 -> 13.5f
            else -> 20f
        }
        paint.textSize = context.sp(baseSize)
        paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
        val hintsVisible = hasVisibleHints()
        val latinLetter = spec.center.length == 1 &&
            spec.center[0].lowercaseChar() in 'a'..'z'
        val baseline = height / 2f - (paint.ascent() + paint.descent()) / 2f +
            context.dp(if (hintsVisible && !latinLetter) 2.2f else 0f)

        if (spec.center == "@EMOJI") {
            drawMonochromeEmoji(canvas)
        } else {
            canvas.drawText(spec.label, width / 2f, baseline, paint)
        }

        if (hintsVisible) {
            paint.color = palette.hint

            if (latinLetter) {
                // English number hints stay centered above the key so the key label
                // itself does not look shifted when hint display is enabled.
                val numeric = spec.up?.takeIf { it.length == 1 && it[0].isDigit() }
                if (numeric != null) {
                    paint.textSize = context.sp(7.0f)
                    drawHint(canvas, numeric, width * .50f, height * .16f)
                }
            } else {
                paint.textSize = context.sp(8.0f)
                drawHint(canvas, spec.upLeft, width * .22f, height * .20f)
                drawHint(canvas, spec.up, width * .50f, height * .17f)
                drawHint(canvas, spec.upRight, width * .78f, height * .20f)
                drawHint(canvas, spec.left, width * .13f, height * .50f)
                drawHint(canvas, spec.right, width * .87f, height * .50f)
                drawHint(canvas, spec.downLeft, width * .22f, height * .82f)
                drawHint(canvas, spec.down, width * .50f, height * .86f)
                drawHint(canvas, spec.downRight, width * .78f, height * .82f)
            }
        }
    }

    private fun drawMonochromeEmoji(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) * .205f

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(1.8f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = palette.text

        canvas.drawCircle(cx, cy, radius, paint)

        paint.style = Paint.Style.FILL
        val eyeRadius = context.dp(1.35f)
        canvas.drawCircle(cx - radius * .38f, cy - radius * .25f, eyeRadius, paint)
        canvas.drawCircle(cx + radius * .38f, cy - radius * .25f, eyeRadius, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(1.8f)
        val smile = RectF(
            cx - radius * .48f,
            cy - radius * .05f,
            cx + radius * .48f,
            cy + radius * .58f
        )
        canvas.drawArc(smile, 15f, 150f, false, paint)

        paint.style = Paint.Style.FILL
    }

    private fun drawHint(canvas: Canvas, value: String?, x: Float, y: Float) {
        if (value.isNullOrBlank() || value.startsWith("@")) return
        val b = y - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(value, x, b, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = event.x
                downY = event.y
                latestX = event.x
                trackpadLastX = event.x
                trackpadAccumulator = 0f
                pressed = true
                longTriggered = false
                spaceTrackpadActive = false
                animate().scaleX(.985f).scaleY(.985f).setDuration(60L).start()
                invalidate()
                if (spec.center == "@BACKSPACE") handler.postDelayed(repeatRunnable, 430L)
                if (isCursorKey()) handler.postDelayed(cursorRepeatRunnable, 430L)
                if (spec.center == "@SPACE") handler.postDelayed(spaceTrackpadRunnable, 280L)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                latestX = event.x
                if (isCursorKey() && (event.x < 0f || event.x >= width || event.y < 0f || event.y >= height)) {
                    handler.removeCallbacks(cursorRepeatRunnable)
                    pressed = false
                    longTriggered = true
                    animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
                    invalidate()
                }
                if (spaceTrackpadActive && spec.center == "@SPACE") {
                    val delta = event.x - trackpadLastX
                    trackpadLastX = event.x
                    trackpadAccumulator += delta
                    val step = context.dp(12f).coerceAtLeast(1f)

                    while (trackpadAccumulator >= step) {
                        onResolved(spec, "@CURSOR_RIGHT", FlickDirection.RIGHT)
                        trackpadAccumulator -= step
                    }
                    while (trackpadAccumulator <= -step) {
                        onResolved(spec, "@CURSOR_LEFT", FlickDirection.LEFT)
                        trackpadAccumulator += step
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(cursorRepeatRunnable)
                handler.removeCallbacks(repeatRunnable)
                handler.removeCallbacks(spaceTrackpadRunnable)
                val dx = event.x - downX
                val dy = event.y - downY
                pressed = false
                animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
                invalidate()

                when {
                    spaceTrackpadActive -> {
                        // Long-press + slide was cursor mode, so do not insert a space.
                        spaceTrackpadActive = false
                    }
                    !longTriggered -> {
                        val dir = directionFor(dx, dy)
                        val token = spec.token(dir) ?: spec.center
                        onResolved(spec, token, dir)
                        performClick()
                    }
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(cursorRepeatRunnable)
                handler.removeCallbacks(repeatRunnable)
                handler.removeCallbacks(spaceTrackpadRunnable)
                pressed = false
                spaceTrackpadActive = false
                animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(cursorRepeatRunnable)
        handler.removeCallbacks(repeatRunnable)
        handler.removeCallbacks(spaceTrackpadRunnable)
        pressed = false
        spaceTrackpadActive = false
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun directionFor(dx: Float, dy: Float): FlickDirection {
        val distance = sqrt(dx * dx + dy * dy)
        val threshold = context.dp(swipeThresholdDp.toFloat())
        if (distance < threshold) return FlickDirection.CENTER

        var degrees = Math.toDegrees(atan2((-dy).toDouble(), dx.toDouble()))
        if (degrees < 0) degrees += 360.0

        // Only use 8-direction recognition on keys that actually have diagonal
        // outputs. Japanese 12-key kana keys are 4-direction keys, so using the
        // narrow 8-direction sectors made ↑う/く/す and ←を unnecessarily hard:
        // a slightly diagonal gesture resolved to an unmapped diagonal direction
        // and then fell back to the center character.
        val hasDiagonalOutput =
            spec.upLeft != null || spec.upRight != null ||
                spec.downLeft != null || spec.downRight != null

        if (!diagonalFlick || !hasDiagonalOutput) {
            return when {
                degrees >= 315 || degrees < 45 -> FlickDirection.RIGHT
                degrees < 135 -> FlickDirection.UP
                degrees < 225 -> FlickDirection.LEFT
                else -> FlickDirection.DOWN
            }
        }

        return when {
            degrees >= 337.5 || degrees < 22.5 -> FlickDirection.RIGHT
            degrees < 67.5 -> FlickDirection.UP_RIGHT
            degrees < 112.5 -> FlickDirection.UP
            degrees < 157.5 -> FlickDirection.UP_LEFT
            degrees < 202.5 -> FlickDirection.LEFT
            degrees < 247.5 -> FlickDirection.DOWN_LEFT
            degrees < 292.5 -> FlickDirection.DOWN
            else -> FlickDirection.DOWN_RIGHT
        }
    }
}
