package app.coco.jobs.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The owner's photo for CVs, made ready on the phone: any kind of picture becomes an upright JPEG in the shape it has on a CV. */
object Photos {
  /** Three wide, four high, sharp when printed 2.5 cm wide and small enough to go into every PDF. */
  const val WIDTH = 720
  const val HEIGHT = 960
  private const val QUALITY = 90
  /** The server refuses smaller ones: they look blurred on paper. */
  private const val NARROWEST = 300

  /** Reads what the photo picker returned. Throws with the reason when it can't be used. */
  suspend fun read(context: Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
    val picture = try {
      ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        // A photo of a phone has many times the pixels that are needed.
        val spare = minOf(info.size.width / WIDTH, info.size.height / HEIGHT)
        if (spare > 1) decoder.setTargetSampleSize(spare)
      }
    } catch (_: Exception) {
      error("This picture can't be read")
    }
    val part = shape(picture.width, picture.height)
    check(part.width >= NARROWEST) { "The picture is too small for a CV" }
    val scale = minOf(1f, WIDTH / part.width.toFloat())
    val cut = Bitmap.createBitmap(picture, part.left, part.top, part.width, part.height)
    val ready = Bitmap.createScaledBitmap(cut, (part.width * scale).toInt(), (part.height * scale).toInt(), true)
    ByteArrayOutputStream().also { ready.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray()
  }

  /** The largest part of a picture in a CV photo's shape: from the middle, and of a high one rather the upper part, where the head is. */
  fun shape(width: Int, height: Int): Part {
    val w = minOf(width, height * WIDTH / HEIGHT)
    val h = minOf(height, width * HEIGHT / WIDTH)
    return Part((width - w) / 2, (height - h) / 4, w, h)
  }

  data class Part(val left: Int, val top: Int, val width: Int, val height: Int)
}
