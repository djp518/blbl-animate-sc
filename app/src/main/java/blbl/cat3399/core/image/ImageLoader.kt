package blbl.cat3399.core.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.widget.ImageView
import androidx.collection.LruCache
import blbl.cat3399.R
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.WeakHashMap

object ImageLoader {
    private const val TAG = "ImageLoader"

    /** 动图解码的字节上限。评论区 GIF 实测多在几百 KB，8MB 是很宽松的兜底。 */
    private const val MAX_ANIMATED_BYTES = 8 * 1024 * 1024
    private val placeholder = ColorDrawable(0xFF2A2A2A.toInt())
    private val inFlight = WeakHashMap<ImageView, Job>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val cache = object : LruCache<String, Bitmap>(maxCacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /**
     * @param allowAnimated 允许播放动图（GIF / 动画 WebP）。仅对「用户可能发 GIF」的场景打开
     *   （目前是评论区图片）；头像 / 封面一律 false —— 那些不会是动图，多一次解码尝试是浪费。
     */
    fun loadInto(
        view: ImageView,
        url: String?,
        allowAnimated: Boolean = false,
    ) {
        val normalized = normalizeImageUrl(url)

        if (normalized == null) {
            view.setTag(R.id.tag_image_loader_url, null)
            inFlight.remove(view)?.cancel()
            detachAnimated(view)
            if (view.drawable !== placeholder) view.setImageDrawable(placeholder)
            return
        }

        val lastUrl = view.getTag(R.id.tag_image_loader_url) as? String
        if (lastUrl == normalized) {
            // If we already have a non-placeholder image for the same URL, keep it to prevent
            // flicker on rebind (e.g. switching tabs triggers notifyItemRangeChanged).
            val drawable = view.drawable
            if (drawable != null && drawable !== placeholder) {
                inFlight.remove(view)?.cancel()
                if (drawable is Animatable && !drawable.isRunning) {
                    runCatching { drawable.start() }
                }
                return
            }
            // If the same URL is already loading, keep the current placeholder.
            val inFlightJob = inFlight[view]
            if (inFlightJob != null && inFlightJob.isActive) return
        } else {
            view.setTag(R.id.tag_image_loader_url, normalized)
            inFlight.remove(view)?.cancel()
        }

        val cached = cache.get(normalized)
        if (cached != null) {
            detachAnimated(view)
            view.setImageBitmap(cached)
            return
        }

        detachAnimated(view)
        if (view.drawable !== placeholder) view.setImageDrawable(placeholder)
        val job = scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { BiliClient.getBytes(normalized) }
                if (allowAnimated) {
                    // 动图**不进 Bitmap 缓存**：Drawable 带播放状态，缓存复用要处理 start/stop
                    // 与生命周期，收益不抵复杂度；一屏最多一张（大图查看器）到三张（列表缩略图）。
                    val animated = withContext(Dispatchers.Default) { decodeAnimated(bytes) }
                    if (animated != null) {
                        AppLog.d(
                            TAG,
                            "animated decoded url=$normalized type=${animated.javaClass.simpleName} " +
                                "${animated.intrinsicWidth}x${animated.intrinsicHeight}",
                        )
                        if ((view.getTag(R.id.tag_image_loader_url) as? String) == normalized) {
                            bindAnimated(view, animated, normalized)
                        }
                        return@launch
                    }
                }
                val bmp = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                if (bmp != null) {
                    cache.put(normalized, bmp)
                    if ((view.getTag(R.id.tag_image_loader_url) as? String) == normalized) {
                        view.setImageBitmap(bmp)
                    }
                }
            } catch (t: Throwable) {
                AppLog.w(TAG, "load failed url=$normalized", t)
            }
        }
        inFlight[view] = job
    }

    /**
     * 把字节解成可播放的动图；不是动图或解码失败返回 null，交给静态路径。
     *
     * GIF 优先走 [MovieGifDrawable]（离屏软件 Bitmap + 自己驱动，兼容 Android 6 硬件加速）。
     * 动画 WebP 在 API >= 28 走 [AnimatedImageDrawable]，在 API < 28 (含 Android 6) 走
     * [WebpAnimatedDrawable]。
     */
    private fun decodeAnimated(bytes: ByteArray): Drawable? {
        // 超过上限就不按动图播：[Movie] 会把整份数据留在内存里，超大 GIF 有 OOM 风险，
        // 宁可退化成静态首帧也不要把播放页搞崩。
        if (bytes.size > MAX_ANIMATED_BYTES) {
            AppLog.w(TAG, "animated skipped: too large ${bytes.size}B > ${MAX_ANIMATED_BYTES}B")
            return null
        }

        if (AnimatedImageFormat.isGif(bytes)) {
            val movie =
                runCatching { Movie.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                    ?: runCatching { Movie.decodeStream(ByteArrayInputStream(bytes)) }.getOrNull()
            if (movie == null) {
                AppLog.w(TAG, "gif movie decode failed size=${bytes.size}")
                return null
            }
            if (movie.width() <= 0 || movie.height() <= 0) {
                AppLog.w(
                    TAG,
                    "gif invalid size=${bytes.size} ${movie.width()}x${movie.height()}",
                )
                return null
            }
            val durationMs = movie.duration()
            if (durationMs <= 0) {
                val frameCount = AnimatedImageFormat.countGifFrames(bytes)
                if (frameCount < 2) {
                    AppLog.d(TAG, "gif single-frame size=${bytes.size} ${movie.width()}x${movie.height()}")
                    return null
                }
                return MovieGifDrawable(movie, fallbackDurationMs = frameCount * 100)
            }
            return MovieGifDrawable(movie)
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            if (!AnimatedImageFormat.isAnimatedWebp(bytes)) return null
            val parsed = WebpAnimationParser.parse(bytes) ?: return null
            return WebpAnimatedDrawable.create(parsed)
        }

        return try {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeDrawable(source) as? AnimatedImageDrawable
        } catch (t: Throwable) {
            AppLog.w(TAG, "animated decode failed", t)
            null
        }
    }

    /**
     * 挂上动图并起播。**顺序是硬要求**：先 `setImageDrawable` 再起播。
     *
     * [AnimatedImageDrawable] 连第一帧都要靠 `scheduleSelf()` 推进，而 scheduleSelf 最终走
     * `Drawable.Callback.scheduleDrawable()` —— drawable 还没挂到 View 上时 callback 是 null，
     * `start()` 会被静默丢弃，症状正是「占位正确、内容全透明」。
     * 挂上之后还用 post 起播，确保 View 已经 attach 到窗口（拿到 ViewRootImpl 的 Choreographer）。
     */
    private fun bindAnimated(
        view: ImageView,
        drawable: Drawable,
        url: String,
    ) {
        view.setImageDrawable(drawable)
        if (drawable is View.OnAttachStateChangeListener) {
            view.addOnAttachStateChangeListener(drawable)
        }
        AppLog.d(TAG, "animated bound url=$url ${drawable.intrinsicWidth}x${drawable.intrinsicHeight}")
        view.post {
            if ((view.getTag(R.id.tag_image_loader_url) as? String) != url) return@post
            if (view.drawable !== drawable) return@post
            when (drawable) {
                is Animatable -> runCatching { drawable.start() }
                else -> drawable.invalidateSelf()
            }
        }
    }

    /** 换图 / 清空前把上一张动图收干净：摘监听、停动画，避免旧动图在后台继续占调度。 */
    private fun detachAnimated(view: ImageView) {
        val previous = view.drawable ?: return
        if (previous is View.OnAttachStateChangeListener) {
            view.removeOnAttachStateChangeListener(previous)
        }
        if (previous is Animatable) {
            runCatching { previous.stop() }
        }
    }

    private fun normalizeImageUrl(url: String?): String? {
        val raw = url?.trim().takeIf { !it.isNullOrBlank() } ?: return null
        if (raw.startsWith("//")) return "https:$raw"
        if (!raw.startsWith("http://")) return raw

        val host = raw.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
        val isBiliCdn =
            host == "hdslb.com" ||
                host.endsWith(".hdslb.com") ||
                host == "bilibili.com" ||
                host.endsWith(".bilibili.com") ||
                host == "bilivideo.com" ||
                host.endsWith(".bilivideo.com") ||
                host == "bilivideo.cn" ||
                host.endsWith(".bilivideo.cn")
        return if (isBiliCdn) raw.replaceFirst("http://", "https://") else raw
    }

    private fun maxCacheBytes(): Int {
        val maxMemory = Runtime.getRuntime().maxMemory().toInt()
        return maxMemory / 16
    }
}
