package app.blitzfiles.view.pdf

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.File
import java.security.MessageDigest

private const val MOST_BYTES = 30L shl 20
private const val QUALITY = 80

/** First pages kept on disk as small WebP files. One thread at a time. */
internal class PreviewCache(private val folder: File) {
    /** Unknown until the folder has been read. */
    private var total = -1L

    fun key(path: ByteArray, size: Long, modified: Long): String {
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(path)
        digest.update("\u0000$size:$modified".toByteArray())
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Null unless the picture kept is large enough for a box of [width] by [height]. */
    fun read(key: String, width: Int, height: Int, anySize: Boolean = false): Bitmap? {
        val file = File(folder, "$key.webp")
        if (!file.isFile) return null
        var enough = true
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val wide = info.size.width
                val high = info.size.height
                enough = wide >= width - 1 || high >= height - 1
                val scale = minOf(1f, width.toFloat() / wide, height.toFloat() / high)
                decoder.setTargetSize(maxOf(1, (wide * scale).toInt()),
                    maxOf(1, (high * scale).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (e: Exception) {
            file.delete()
            return null
        }
        return bitmap.takeIf { enough || anySize }
    }

    fun write(key: String, bitmap: Bitmap) {
        try {
            folder.mkdirs()
            if (total < 0) total = entries().sumOf { it.bytes }
            val file = File(folder, "$key.webp")
            total -= file.length()
            file.outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, QUALITY, it)
            }
            total += file.length()
            if (total > MOST_BYTES) trim()
        } catch (e: Exception) {
            // Without the cache the picture is made again next time.
            total = -1
        }
    }

    private fun entries() = folder.listFiles().orEmpty()
        .map { CacheTrim.Entry(it.name, it.length(), it.lastModified()) }

    private fun trim() {
        val all = entries()
        for (name in CacheTrim.excess(all, MOST_BYTES)) File(folder, name).delete()
        total = -1
    }
}
