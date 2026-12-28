package app.coco.messenger.mms

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.telephony.SmsManager
import java.io.ByteArrayOutputStream
import java.io.IOException

/** How large an MMS of this SIM's network may be. */
class MmsLimits(val bytes: Int, val side: Int) {
  companion object {
    fun of(config: Bundle) = MmsLimits(
      bytes = config.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE).takeIf { it > 0 } ?: (300 * 1024),
      // Many networks still say 640, but only the size in bytes matters to them.
      side = maxOf(1280, config.getInt(SmsManager.MMS_CONFIG_MAX_IMAGE_WIDTH), config.getInt(SmsManager.MMS_CONFIG_MAX_IMAGE_HEIGHT)).coerceAtMost(2560),
    )
  }
}

/**
 * Makes pictures small enough for an MMS. They are always written anew, so what the camera noted in them (the place, above
 * all) isn't sent along. Only a GIF that fits stays as it is, since it may move.
 */
object MmsPictures {
  /** The most in one message: more of them would share too little room. */
  const val MOST = 5
  private const val SMALLEST = 480
  private val QUALITIES = intArrayOf(88, 75, 60)

  fun fit(context: Context, pictures: List<Uri>, room: Int, side: Int): List<MmsPart> {
    var left = room
    return pictures.mapIndexed { i, uri ->
      // What one doesn't need is there for the others.
      val part = try {
        fit(context, uri, i, left / (pictures.size - i), side)
      } catch (e: IOException) {
        throw IOException("One of the pictures can't be opened.", e)
      }
      left -= part.data.size
      part
    }
  }

  private fun fit(context: Context, uri: Uri, index: Int, room: Int, side: Int): MmsPart {
    if (context.contentResolver.getType(uri) == "image/gif") {
      val gif = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
      if (gif.size <= room) return MmsPart("image/gif", "picture$index.gif", gif, null)
    }
    var picture = decode(context, uri, side)
    while (true) {
      for (quality in QUALITIES) {
        val jpeg = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        if (jpeg.size() <= room) return MmsPart("image/jpeg", "picture$index.jpg", jpeg.toByteArray(), null)
      }
      val longest = maxOf(picture.width, picture.height)
      if (longest <= SMALLEST) throw IllegalArgumentException("Too much for one message. Send fewer pictures at once.")
      val next = maxOf(SMALLEST, longest * 3 / 4)
      picture = Bitmap.createScaledBitmap(picture, maxOf(1, picture.width * next / longest), maxOf(1, picture.height * next / longest), true)
    }
  }

  /** The right way up, on white where it is see-through (a JPEG can't be). */
  private fun decode(context: Context, uri: Uri, side: Int): Bitmap {
    val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      val longest = maxOf(info.size.width, info.size.height)
      if (longest > side) decoder.setTargetSize(maxOf(1, info.size.width * side / longest), maxOf(1, info.size.height * side / longest))
    }
    if (!decoded.hasAlpha()) return decoded
    return Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ARGB_8888).also {
      Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(decoded, 0f, 0f, null) }
    }
  }
}
