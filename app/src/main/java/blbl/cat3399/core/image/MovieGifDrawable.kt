package blbl.cat3399.core.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import blbl.cat3399.core.log.AppLog

/**
 * 自己驱动的 GIF Drawable —— 用 API 1 就存在的 [Movie]，不依赖 `AnimatedImageDrawable`。
 *
 * 为什么先画到离屏软件 [Bitmap] 再 `canvas.drawBitmap(..., bounds, paint)`：
 * - 在 Android 6 (API 23) 等旧版系统的硬件加速 `Canvas` 上直接调用 `Movie.draw(canvas, ...)`，
 *   DisplayList 缓存或 Skia 硬件路径会导致画面停留在首帧不动或无法缩放对齐 `bounds`。
 * - 先在软件 `Canvas(frameBitmap)` 中执行 `movie.draw()`，再通过 `canvas.drawBitmap()` 绘制到
 *   宿主硬件 `Canvas` 上，既绕过旧版系统 `Movie` 硬件加速缺陷，又自动适配 `bounds` 缩放与 Matrix。
 */
internal class MovieGifDrawable(
    private val movie: Movie,
    fallbackDurationMs: Int = MIN_PERIOD_MS,
) : Drawable(),
    Animatable,
    View.OnAttachStateChangeListener {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tick =
        Runnable {
            if (running) invalidateSelf()
        }

    private var frameBitmap: Bitmap? = null
    private var frameCanvas: Canvas? = null
    private var startMs = -1L
    private var running = true
    private var failed = false
    private val periodMs = movie.duration().takeIf { it > 0 } ?: fallbackDurationMs.coerceAtLeast(MIN_PERIOD_MS)

    override fun draw(canvas: Canvas) {
        if (failed) return
        try {
            val w = movie.width()
            val h = movie.height()
            if (w <= 0 || h <= 0) return

            val bitmap = ensureFrameBitmap(w, h)
            val offscreen = frameCanvas ?: return

            val now = SystemClock.uptimeMillis()
            if (startMs < 0L) startMs = now
            val relMs = if (running) ((now - startMs) % periodMs).toInt() else 0
            movie.setTime(relMs)

            bitmap.eraseColor(Color.TRANSPARENT)
            movie.draw(offscreen, 0f, 0f, null)

            if (!bounds.isEmpty) {
                canvas.drawBitmap(bitmap, null, bounds, paint)
            } else {
                canvas.drawBitmap(bitmap, 0f, 0f, paint)
            }

            if (running) {
                unscheduleSelf(tick)
                scheduleSelf(tick, now + FRAME_MS)
            }
        } catch (t: Throwable) {
            // 画在 View 的 onDraw 里，抛出去会整页崩溃 —— 记一次就停，退化成不显示。
            failed = true
            running = false
            AppLog.w(TAG, "gif draw failed ${movie.width()}x${movie.height()}", t)
        }
    }

    private fun ensureFrameBitmap(width: Int, height: Int): Bitmap {
        val current = frameBitmap
        if (current != null && !current.isRecycled && current.width == width && current.height == height) {
            return current
        }
        val created = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        frameBitmap = created
        frameCanvas = Canvas(created)
        return created
    }

    override fun start() {
        if (failed) return
        running = true
        if (startMs < 0L) startMs = SystemClock.uptimeMillis()
        unscheduleSelf(tick)
        invalidateSelf()
    }

    override fun stop() {
        running = false
        unscheduleSelf(tick)
    }

    override fun isRunning(): Boolean = running

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = movie.width()

    override fun getIntrinsicHeight(): Int = movie.height()

    override fun onViewAttachedToWindow(v: View) {
        startMs = -1L
        start()
    }

    override fun onViewDetachedFromWindow(v: View) {
        stop()
    }

    private companion object {
        private const val TAG = "MovieGifDrawable"

        /** 驱动间隔。GIF 常见帧延迟在 50~120ms，100ms 足够不跳帧，又不至于抢主线程。 */
        private const val FRAME_MS = 100L
        private const val MIN_PERIOD_MS = 100
    }
}
