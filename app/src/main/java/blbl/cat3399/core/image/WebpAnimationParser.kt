package blbl.cat3399.core.image

import java.io.ByteArrayOutputStream

/**
 * 轻量级动画 WebP (`RIFF....WEBP` + `VP8X` + `ANIM` + `ANMF`) 容器解析器。
 *
 * 用于 Android < 28 (API 21~27，含 Android 6) 设备：系统在该版本没有 `AnimatedImageDrawable`，
 * 但 `BitmapFactory` 可以解码单帧 WebP。这里将每个 `ANMF` 帧提取并重新封装为合法的单帧 WebP，
 * 交由 [WebpAnimatedDrawable] 逐帧合成与播放。
 */
internal object WebpAnimationParser {
    data class Frame(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val durationMs: Int,
        val disposeToBackground: Boolean,
        val noAlphaBlend: Boolean,
        val webpBytes: ByteArray,
    )

    data class ParsedWebp(
        val canvasWidth: Int,
        val canvasHeight: Int,
        val backgroundColor: Int,
        val loopCount: Int,
        val frames: List<Frame>,
    )

    fun parse(bytes: ByteArray): ParsedWebp? {
        if (!AnimatedImageFormat.isWebp(bytes)) return null
        var offset = 12
        var canvasWidth = 0
        var canvasHeight = 0
        var hasAnimation = false
        var backgroundColor = 0
        var loopCount = 0
        val frames = ArrayList<Frame>()

        while (offset + 8 <= bytes.size) {
            val tag = chunkTag(bytes, offset)
            val chunkSize = le32(bytes, offset + 4)
            if (chunkSize < 0) return null
            val payloadOffset = offset + 8
            val payloadEnd = payloadOffset.toLong() + chunkSize.toLong()
            if (payloadEnd > bytes.size.toLong()) return null

            when (tag) {
                "VP8X" -> {
                    if (chunkSize < 10) return null
                    val flags = bytes[payloadOffset].u
                    hasAnimation = (flags and 0x02) != 0
                    canvasWidth = le24(bytes, payloadOffset + 4) + 1
                    canvasHeight = le24(bytes, payloadOffset + 7) + 1
                }

                "ANIM" -> {
                    if (chunkSize >= 6) {
                        backgroundColor = le32(bytes, payloadOffset)
                        loopCount = le16(bytes, payloadOffset + 4)
                    }
                }

                "ANMF" -> {
                    if (chunkSize > 16) {
                        val frameX = le24(bytes, payloadOffset) * 2
                        val frameY = le24(bytes, payloadOffset + 3) * 2
                        val frameW = le24(bytes, payloadOffset + 6) + 1
                        val frameH = le24(bytes, payloadOffset + 9) + 1
                        val rawDuration = le24(bytes, payloadOffset + 12)
                        val durationMs = if (rawDuration <= 10) DEFAULT_FRAME_DURATION_MS else rawDuration
                        val flags = bytes[payloadOffset + 15].u
                        val disposeToBackground = (flags and 0x01) != 0
                        val noAlphaBlend = (flags and 0x02) != 0
                        val subPayloadStart = payloadOffset + 16
                        val subPayloadSize = payloadEnd.toInt() - subPayloadStart
                        val singleWebp =
                            wrapSingleFrameWebp(
                                source = bytes,
                                start = subPayloadStart,
                                length = subPayloadSize,
                                frameWidth = frameW,
                                frameHeight = frameH,
                            )
                        if (singleWebp != null) {
                            frames.add(
                                Frame(
                                    x = frameX,
                                    y = frameY,
                                    width = frameW,
                                    height = frameH,
                                    durationMs = durationMs,
                                    disposeToBackground = disposeToBackground,
                                    noAlphaBlend = noAlphaBlend,
                                    webpBytes = singleWebp,
                                ),
                            )
                        }
                    }
                }
            }

            val paddedSize = chunkSize + (chunkSize and 1)
            val next = payloadOffset.toLong() + paddedSize.toLong()
            if (next > bytes.size.toLong()) break
            offset = next.toInt()
        }

        if (!hasAnimation || canvasWidth <= 0 || canvasHeight <= 0 || frames.size < 2) {
            return null
        }
        return ParsedWebp(
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            backgroundColor = backgroundColor,
            loopCount = loopCount,
            frames = frames,
        )
    }

    private fun wrapSingleFrameWebp(
        source: ByteArray,
        start: Int,
        length: Int,
        frameWidth: Int,
        frameHeight: Int,
    ): ByteArray? {
        if (length < 8) return null
        var offset = start
        val end = start + length
        var hasAlph = false
        var hasImageChunk = false
        while (offset + 8 <= end) {
            val tag = chunkTag(source, offset)
            val size = le32(source, offset + 4)
            if (size < 0) return null
            val padded = size + (size and 1)
            val next = offset.toLong() + 8L + padded.toLong()
            if (next > end.toLong()) return null
            if (tag == "ALPH") hasAlph = true
            if (tag == "VP8 " || tag == "VP8L") hasImageChunk = true
            offset = next.toInt()
        }
        if (!hasImageChunk) return null

        val out = ByteArrayOutputStream(length + 32)
        // Placeholder RIFF header (12 bytes)
        out.write(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()))
        writeLe32(out, 0)
        out.write(byteArrayOf('W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte()))

        if (hasAlph) {
            // ALPH chunk requires a VP8X header with alpha flag (0x10).
            out.write(byteArrayOf('V'.code.toByte(), 'P'.code.toByte(), '8'.code.toByte(), 'X'.code.toByte()))
            writeLe32(out, 10)
            out.write(0x10)
            out.write(0)
            out.write(0)
            out.write(0)
            writeLe24(out, frameWidth - 1)
            writeLe24(out, frameHeight - 1)
        }

        out.write(source, start, length)
        val result = out.toByteArray()
        val riffSize = result.size - 8
        result[4] = (riffSize and 0xFF).toByte()
        result[5] = ((riffSize ushr 8) and 0xFF).toByte()
        result[6] = ((riffSize ushr 16) and 0xFF).toByte()
        result[7] = ((riffSize ushr 24) and 0xFF).toByte()
        return result
    }

    private fun chunkTag(bytes: ByteArray, offset: Int): String =
        String(
            charArrayOf(
                bytes[offset].u.toChar(),
                bytes[offset + 1].u.toChar(),
                bytes[offset + 2].u.toChar(),
                bytes[offset + 3].u.toChar(),
            ),
        )

    private fun le16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].u) or (bytes[offset + 1].u shl 8)

    private fun le24(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].u) or (bytes[offset + 1].u shl 8) or (bytes[offset + 2].u shl 16)

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].u) or
            (bytes[offset + 1].u shl 8) or
            (bytes[offset + 2].u shl 16) or
            (bytes[offset + 3].u shl 24)

    private fun writeLe24(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
    }

    private fun writeLe32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private val Byte.u: Int
        get() = toInt() and 0xFF

    private const val DEFAULT_FRAME_DURATION_MS = 100
}
