package app.blitzfiles.view.audio

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import app.blitzfiles.core.openForReading
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

private const val SCHEME = "blitz"

/** A file's name, any bytes, as an address for the player. */
fun addressOf(path: ByteArray): Uri =
    Uri.fromParts(SCHEME, String(path, Charsets.ISO_8859_1), null)

fun pathOf(address: Uri) = address.schemeSpecificPart.toByteArray(Charsets.ISO_8859_1)

/** Reads a local file through the engine's read-only descriptor. Nothing else can be opened. */
@OptIn(UnstableApi::class)
class FdSource : DataSource {
    private var file: ParcelFileDescriptor? = null
    private var channel: FileChannel? = null
    private var address: Uri? = null
    private var left = 0L

    override fun addTransferListener(transferListener: TransferListener) {}

    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.uri.scheme != SCHEME) throw IOException("not a file")
        val opened = openForReading(pathOf(dataSpec.uri)) ?: throw IOException("can't open")
        file = opened
        address = dataSpec.uri
        val from = FileInputStream(opened.fileDescriptor).channel
        channel = from
        from.position(dataSpec.position)
        val rest = maxOf(0, from.size() - dataSpec.position)
        left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) rest
            else minOf(dataSpec.length, rest)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left <= 0) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), left).toInt()
        val got = channel?.read(ByteBuffer.wrap(buffer, offset, want)) ?: -1
        if (got < 0) return C.RESULT_END_OF_INPUT
        left -= got
        return got
    }

    override fun getUri() = address

    override fun close() {
        address = null
        channel = null
        file?.close()
        file = null
    }
}
