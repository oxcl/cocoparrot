package app.coco.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant

/** Booleans as servers really send them: true/false, SQLite's 1/0, "1"/"true"; an object or array counts as true. */
object LenientBool : KSerializer<Boolean> {
  override val descriptor = PrimitiveSerialDescriptor("app.coco.LenientBool", PrimitiveKind.BOOLEAN)

  override fun deserialize(decoder: Decoder): Boolean {
    val e = (decoder as JsonDecoder).decodeJsonElement()
    if (e is JsonNull) return false
    if (e !is JsonPrimitive) return true
    return e.booleanOrNull ?: (e.content == "1" || e.content.equals("true", ignoreCase = true))
  }

  override fun serialize(encoder: Encoder, value: Boolean) = encoder.encodeBoolean(value)
}

/**
 * A point in time as milliseconds since the epoch, accepting milliseconds, seconds (values below 10^11) or an
 * ISO-8601 string. Unreadable values become 0.
 */
object LenientTimestamp : KSerializer<Long> {
  override val descriptor = PrimitiveSerialDescriptor("app.coco.LenientTimestamp", PrimitiveKind.LONG)

  fun parse(e: kotlinx.serialization.json.JsonElement?): Long {
    if (e !is JsonPrimitive || e is JsonNull) return 0
    val n = e.longOrNull ?: e.content.toDoubleOrNull()?.toLong()
    if (n != null) return if (n in 1 until 100_000_000_000L) n * 1000 else n
    return runCatching { Instant.parse(e.content).toEpochMilli() }.getOrDefault(0)
  }

  override fun deserialize(decoder: Decoder): Long = parse((decoder as JsonDecoder).decodeJsonElement())

  override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(value)
}
