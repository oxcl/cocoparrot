package app.coco.calendar.data

import app.coco.calendar.core.CalendarSettings
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventAlerts
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.EventMark
import app.coco.core.network.CocoJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** A row that changed, on its way to or from the server. */
sealed interface Change<out T> {
  val id: String
  val updatedAt: Long

  data class Put<T>(override val id: String, override val updatedAt: Long, val row: T) : Change<T>
  data class Delete(override val id: String, override val updatedAt: Long) : Change<Nothing>
}

/** One of the four kinds of synced rows: its table and its JSON. */
class Rows<T>(val table: String, private val idField: String, private val json: Json, private val serializer: KSerializer<T>, val id: (T) -> String, val updatedAt: (T) -> Long) {
  fun encode(row: T): String = json.encodeToString(serializer, row)
  fun decode(text: String): T = CocoJson.decodeFromString(serializer, text)
  fun put(row: T) = Change.Put(id(row), updatedAt(row), row)

  fun toJson(change: Change<T>): JsonElement = when (change) {
    is Change.Put -> json.encodeToJsonElement(serializer, change.row)
    is Change.Delete -> buildJsonObject {
      put(idField, change.id)
      put("deleted", true)
      put("updatedAt", change.updatedAt)
    }
  }

  fun fromJson(e: JsonElement): Change<T> {
    val o = e.jsonObject
    return if (o["deleted"]?.jsonPrimitive?.booleanOrNull == true) Change.Delete(o.getValue(idField).jsonPrimitive.content, o.getValue("updatedAt").jsonPrimitive.long)
    else put(CocoJson.decodeFromJsonElement(serializer, e))
  }

  companion object {
    /** In events, own alerts and marks null says something ("the calendar's alerts"), so it is sent. */
    private val withNulls = Json(CocoJson) { explicitNulls = true }

    // A calendar's optional fields are left out when they are null.
    val Calendars = Rows("calendars", "id", CocoJson, EventCalendar.serializer(), { it.id }, { it.updatedAt })
    val Events = Rows("events", "id", withNulls, Event.serializer(), { it.id }, { it.updatedAt })
    val Alerts = Rows("event_alerts", "key", withNulls, EventAlerts.serializer(), { it.key }, { it.updatedAt })
    val Marks = Rows("event_marks", "key", withNulls, EventMark.serializer(), { it.key }, { it.updatedAt })
  }
}

/** Rows of the four kinds. */
data class RowSet(
  val calendars: List<Change<EventCalendar>> = emptyList(),
  val events: List<Change<Event>> = emptyList(),
  val alerts: List<Change<EventAlerts>> = emptyList(),
  val marks: List<Change<EventMark>> = emptyList(),
) {
  val size get() = calendars.size + events.size + alerts.size + marks.size
  val isEmpty get() = size == 0
}

/** What has changed here and still has to reach the server. [session] is the sign-in it belongs to. */
data class Dirty(val rows: RowSet, val session: Int) {
  val size get() = rows.size
  val isEmpty get() = rows.isEmpty
}

/** What the server answered: its [rows] and [settings], the revision they are up to, and what it refused. */
data class Remote(val rows: RowSet, val settings: CalendarSettings?, val cursor: Long, val rejected: List<Rejected> = emptyList())
