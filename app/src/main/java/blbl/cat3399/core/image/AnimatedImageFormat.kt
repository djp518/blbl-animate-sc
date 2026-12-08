package blbl.cat3399.core.image

/**
 * 动图字节判定。**只看 magic bytes，不看 URL 后缀** —— 后缀可能被 CDN 改写或缺失。
 *
 * 抽成独立 object 是为了能直接在 JVM 单测里测（[blbl.cat3399.core.image.ImageLoader] 的
 * 静态初始化会碰 Android 类，单测里不能加载它）。
 */
internal object AnimatedImageFormat {
    /** `GIF87a` / `GIF89a` */
    fun isGif(bytes: ByteArray): Boolean =
        bytes.size >= 6 &&
            bytes[0].u == 0x47 && // 'G'
            bytes[1].u == 0x49 && // 'I'
            bytes[2].u == 0x46 && // 'F'
            bytes[3].u == 0x38 && // '8'
            (bytes[4].u == 0x37 || bytes[4].u == 0x39) && // '7' | '9'
            bytes[5].u == 0x61 // 'a'

    /** `RIFF....WEBP` —— 静态与动画 WebP 的前缀一样，只能确定"是 WebP"。 */
    fun isWebp(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            bytes[0].u == 0x52 && // 'R'
            bytes[1].u == 0x49 && // 'I'
            bytes[2].u == 0x46 && // 'F'
            bytes[3].u == 0x46 && // 'F'
            bytes[8].u == 0x57 && // 'W'
            bytes[9].u == 0x45 && // 'E'
            bytes[10].u == 0x42 && // 'B'
            bytes[11].u == 0x50 // 'P'

    /** 检查 WebP 的 `VP8X` chunk 是否包含 Animation 标志位 (`0x02`)。 */
    fun isAnimatedWebp(bytes: ByteArray): Boolean {
        if (!isWebp(bytes)) return false
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val chunkSize = le32(bytes, offset + 4)
            if (chunkSize < 0) return false
            val isVp8x =
                bytes[offset].u == 0x56 && // 'V'
                    bytes[offset + 1].u == 0x50 && // 'P'
                    bytes[offset + 2].u == 0x38 && // '8'
                    bytes[offset + 3].u == 0x58 // 'X'
            if (isVp8x) {
                if (chunkSize < 4 || offset + 9 > bytes.size) return false
                return (bytes[offset + 8].u and 0x02) != 0
            }
            val paddedSize = chunkSize + (chunkSize and 1)
            val next = offset.toLong() + 8L + paddedSize.toLong()
            if (next > bytes.size.toLong()) return false
            offset = next.toInt()
        }
        return false
    }

    /**
     * 统计 GIF 中 Image Descriptor (`0x2C`) 数量是否 >= 2。
     * 部分旧版 Android (如 Android 6) 上 `Movie.duration()` 对 0ms 延迟帧的 GIF 会返回 0，
     * 通过帧数判断可避免把真正的多帧 GIF 误判为静态图。
     */
    fun hasMultipleGifFrames(bytes: ByteArray): Boolean = countGifFrames(bytes, limit = 2) >= 2

    fun countGifFrames(bytes: ByteArray, limit: Int = Int.MAX_VALUE): Int {
        if (!isGif(bytes) || bytes.size < 13) return 0
        var offset = 6
        val packed = bytes[10].u
        offset += 7 // Logical Screen Descriptor
        if ((packed and 0x80) != 0) {
            val gctSize = 3 * (1 shl ((packed and 0x07) + 1))
            offset += gctSize
        }
        var frames = 0
        while (offset < bytes.size) {
            when (bytes[offset].u) {
                0x3B -> return frames // Trailer
                0x21 -> {
                    // Extension Introducer
                    if (offset + 2 > bytes.size) return frames
                    offset += 2 // introducer + label
                    offset = skipGifSubBlocks(bytes, offset)
                }

                0x2C -> {
                    // Image Descriptor (10 bytes)
                    if (offset + 10 > bytes.size) return frames
                    frames++
                    if (frames >= limit) return frames
                    val imgPacked = bytes[offset + 9].u
                    offset += 10
                    if ((imgPacked and 0x80) != 0) {
                        val lctSize = 3 * (1 shl ((imgPacked and 0x07) + 1))
                        offset += lctSize
                    }
                    if (offset >= bytes.size) return frames
                    offset += 1 // LZW Minimum Code Size
                    offset = skipGifSubBlocks(bytes, offset)
                }

                else -> return frames
            }
        }
        return frames
    }

    private fun skipGifSubBlocks(bytes: ByteArray, startOffset: Int): Int {
        var offset = startOffset
        while (offset < bytes.size) {
            val blockSize = bytes[offset].u
            offset += 1
            if (blockSize == 0) return offset
            offset += blockSize
        }
        return bytes.size
    }

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].u) or
            (bytes[offset + 1].u shl 8) or
            (bytes[offset + 2].u shl 16) or
            (bytes[offset + 3].u shl 24)

    private val Byte.u: Int
        get() = toInt() and 0xFF
}
