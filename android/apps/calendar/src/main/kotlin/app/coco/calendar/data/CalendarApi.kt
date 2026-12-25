package app.coco.calendar.data

import app.coco.calendar.core.CalendarSettings
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.Response
import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.network.pathSegment
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * HTTP client for the calendar Worker (docs/calendar/API.md). Every call carries the Coco Auth access token from [auth];
 * errors are core:network ApiExceptions. [serverUrl] is read per request. After anything that changes data on the server
 * ([respond], [importIcs], [refresh]) sync, so this phone has it too.
 */
class CalendarApi(
  serverUrl: () -> String,
  auth: BearerTokenProvider?,
  engine: HttpClientEngine = OkHttp.create(),
) : AutoCloseable {
  // Reading external calendars takes the server a while.
  private val http = CocoHttp.client(baseUrl = { serverUrl().trimEnd('/') + "/api/v1/" }, engine = engine, auth = auth, requestTimeoutMs = 60_000)

  /** The rows are the API's JSON, or tombstones. */
  suspend fun sync(request: SyncBody): SyncAnswer = http.post("sync") { setBody(request) }.body()

  suspend fun saveSettings(settings: CalendarSettings): CalendarSettings = http.put("settings") { setBody(settings) }.body()

  /** Answers an external invitation at its provider, for the whole series of a repeating one. */
  suspend fun respond(eventId: String, response: Response) {
    http.post("events/${pathSegment(eventId)}/respond") { setBody(RespondBody(response)) }
  }

  /** What is in an .ics file; stores nothing. */
  suspend fun parseIcs(ics: String): ParsedIcs = http.post("ics/parse") { setBody(IcsBody(ics)) }.body()

  /** Puts an .ics file's events into an own calendar (the default one when null). */
  suspend fun importIcs(ics: String, calendarId: String? = null): ImportResult = http.post("ics/import") { setBody(IcsBody(ics, calendarId)) }.body()

  /** An event (its series) as an .ics file. */
  suspend fun eventIcs(eventId: String): String = http.get("events/${pathSegment(eventId)}/ics").bodyAsText()

  /** Reads the external calendars and the birthdays now; a calendar that failed has `error`. */
  suspend fun refresh(): List<EventCalendar> = http.post("refresh") { setBody(emptyMap<String, String>()) }.body<CalendarList>().calendars

  /** This phone, signed in: keeps its push token, time zone and session known to the server. */
  suspend fun registerDevice(request: DeviceRequest): DeviceResponse = http.post("devices") { setBody(request) }.body()

  suspend fun removeDevice(id: String) {
    http.delete("devices/${pathSegment(id)}")
  }

  /** When this phone's next alarm is due: the server pushes then, in case the phone dropped it. */
  suspend fun setWake(at: Long?) {
    http.put("wake") { setBody(buildJsonObject { put("at", at) }) }
  }

  suspend fun testPush(): TestPushResult = http.post("test-push") { setBody(emptyMap<String, String>()) }.body()

  override fun close() = http.close()
}

@Serializable data class SyncBody(val cursor: Long, val calendars: List<JsonElement>, val events: List<JsonElement>, val alerts: List<JsonElement>, val marks: List<JsonElement>)

@Serializable data class SyncAnswer(
  val cursor: Long,
  val more: Boolean = false,
  val settings: CalendarSettings? = null,
  val calendars: List<JsonElement> = emptyList(),
  val events: List<JsonElement> = emptyList(),
  val alerts: List<JsonElement> = emptyList(),
  val marks: List<JsonElement> = emptyList(),
  val rejected: List<Rejected> = emptyList(),
)

/** A change the server refused; its own version of the row is in the same answer. */
@Serializable data class Rejected(val kind: String, val id: String, val error: String)

@Serializable data class RespondBody(val response: Response)

@Serializable data class IcsBody(val ics: String, val calendarId: String? = null)

/** [events] have no id and no calendar; [notes] say what could not be read. */
@Serializable data class ParsedIcs(val method: String? = null, val events: List<Event> = emptyList(), val notes: List<String> = emptyList())

@Serializable data class ImportResult(
  val created: Int = 0,
  val updated: Int = 0,
  val removed: Int = 0,
  val eventIds: List<String> = emptyList(),
  val notes: List<String> = emptyList(),
)

@Serializable data class CalendarList(val calendars: List<EventCalendar> = emptyList())

@Serializable data class DeviceRequest(val installationId: String, val name: String, val fcmToken: String? = null, val timeZone: String)

@Serializable data class DeviceResponse(val deviceId: String)

@Serializable data class TestPushResult(val devices: Int, val delivered: Int)
