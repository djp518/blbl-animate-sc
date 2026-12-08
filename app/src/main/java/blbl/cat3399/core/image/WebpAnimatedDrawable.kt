package blbl.cat3399.core.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import blbl.cat3399.core.log.AppLog

/**
 * 兼容 Android < 28 (含 Android 6) 的动画 WebP Drawable。
 */
internal class WebpAnimatedDrawable private constructor(
    private val parsed: WebpAnimationParser.ParsedWebp,
    private val decodedFrames: List<Bitmap>,
) : Drawable(),
    Animatable,
    View.OnAttachStateChangeListener {
    private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val clearPaint =
        Paint().apply {
            color = Color.TRANSPARENT
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
        }
    private val replacePaint =
        Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
        }
    private val tick =
        Runnable {
            if (!running) return@Runnable
            advanceFrame()
            invalidateSelf()
        }

    private val canvasBitmap =
        Bitmap.createBitmap(
            parsed.canvasWidth,
            parsed.canvasHeight,
            Bitmap.Config.ARGB_8888,
        )
    private val offscreenCanvas = Canvas(canvasBitmap)

    private var currentIndex = 0
    private var renderedIndex = -1
    private var running = true
    private var failed = false

    init {
        renderFrameAt(0)
    }

    override fun draw(canvas: Canvas) {
        if (failed) return
        try {
            if (renderedIndex != currentIndex) {
                renderFrameAt(currentIndex)
            }
            if (!bounds.isEmpty) {
                canvas.drawBitmap(canvasBitmap, null, bounds, drawPaint)
            } else {
                canvas.drawBitmap(canvasBitmap, 0f, 0f, drawPaint)
            }
            if (running) {
                val delayMs = parsed.frames[currentIndex].durationMs.toLong().coerceAtLeast(MIN_FRAME_MS)
                unscheduleSelf(tick)
                scheduleSelf(tick, SystemClock.uptimeMillis() + delayMs)
            }
        } catch (t: Throwable) {
            failed = true
            running = false
            AppLog.w(TAG, "webp draw failed ${parsed.canvasWidth}x${parsed.canvasHeight}", t)
        }
    }

    private fun advanceFrame() {
        val next = (currentIndex + 1) % parsed.frames.size
        if (next == 0) {
            canvasBitmap.eraseColor(Color.TRANSPARENT)
            renderedIndex = -1
        }
        currentIndex = next
    }

    private fun renderFrameAt(index: Int) {
        if (renderedIndex >= 0 && renderedIndex < parsed.frames.size) {
            val prev = parsed.frames[renderedIndex]
            if (prev.disposeToBackground) {
                offscreenCanvas.drawRect(
                    prev.x.toFloat(),
                    prev.y.toFloat(),
                    (prev.x + prev.width).toFloat(),
                    (prev.y + prev.height).toFloat(),
                    clearPaint,
                )
            }
        } else {
            canvasBitmap.eraseColor(Color.TRANSPARENT)
        }

        val frame = parsed.frames[index]
        val frameBitmap = decodedFrames[index]
        val paint = if (frame.noAlphaBlend) replacePaint else null
        offscreenCanvas.drawBitmap(frameBitmap, frame.x.toFloat(), frame.y.toFloat(), paint)
        renderedIndex = index
    }

    override fun start() {
        if (failed) return
        running = true
        unscheduleSelf(tick)
        invalidateSelf()
    }

    override fun stop() {
        running = false
        unscheduleSelf(tick)
    }

    override fun isRunning(): Boolean = running

    override fun setAlpha(alpha: Int) {
        drawPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        drawPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = parsed.canvasWidth

    override fun getIntrinsicHeight(): Int = parsed.canvasHeight

    override fun onViewAttachedToWindow(v: View) {
        start()
    }

    override fun onViewDetachedFromWindow(v: View) {
        stop()
    }

    companion object {
        private const val TAG = "WebpAnimatedDrawable"
        private const val MIN_FRAME_MS = 20L

        fun create(parsed: WebpAnimationParser.ParsedWebp): WebpAnimatedDrawable? {
            val decoded = ArrayList<Bitmap>(parsed.frames.size)
            for (frame in parsed.frames) {
                val bmp =
                    runCatching {
                        BitmapFactory.decodeByteArray(frame.webpBytes, 0, frame.webpBytes.size)
                    }.getOrNull() ?: return null
                decoded.add(bmp)
            }
            if (decoded.size < 2) return null
            return WebpAnimatedDrawable(parsed = parsed, decodedFrames = decoded)
        }
    }
}
