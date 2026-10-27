package top.lighilit.watch_data_sync

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/** Standalone image file (.jpg, .png, etc.): sent as a single image page. */
@DocumentBackend(MimeType.IMAGE)
internal class ImageFormat : DocumentFormat {
    override val description = R.string.backend_image
    override val richText = true
    override val chaptered = false
    override val skipImages = false
    override val positionUnit = PositionUnit.PAGE

    override fun source(context: Context, uri: Uri, name: String, cache: DocumentCache?): TextSource =
        ImageSource { context.contentResolver.openFileDescriptor(uri, "r") ?: throw OpenLocalFileException(name) }

    override fun source(file: File, name: String, context: Context?): TextSource =
        ImageSource { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }

    override fun readText(input: InputStream, name: String): String =
        error("Image files have no text")
}

/** One image page: the whole file is a single image. */
private class ImageSource(private val open: () -> ParcelFileDescriptor) : TextSource {
    override fun readPart(startOffset: Int, maxChars: Int): SourcePart? = null

    override fun imageCount(): Int = 1

    override fun imagesAt(offset: Int, pageSize: Int): List<ReadingImage> {
        if (offset / pageSize != 0) return emptyList()
        open().use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { input ->
                val bytes = input.readBytes()
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                val (width, height) = if (options.outWidth > 0) options.outWidth to options.outHeight else 0 to 0
                return listOf(ReadingImage("image", bytes, "image/jpeg", "", width, height))
            }
        }
    }
}
