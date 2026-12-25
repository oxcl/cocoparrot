package app.coco.calendar.data

import app.coco.calendar.core.CalendarSettings
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.Response
import app.coco.calendar.core.WeekStart
import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.network.pathSegment
import app.coco.core.push.PushRegistration
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * HTTP client for the calendar Worker (docs/calendar/API.md). Every call carries the Coco Auth access token from [auth];
 * errors are core:network ApiExceptions. [serverUrl] is read per request. After anything that changes data on the server
 * ([respond], [refresh]) sync, so this phone has it too.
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

  /** The rest of the settings stays. */
  suspend fun saveWeekStart(day: WeekStart) {
    http.put("settings") { setBody(WeekStartBody(day)) }
  }

  /** Answers an external invitation at its provider, for the whole series of a repeating one. */
  suspend fun respond(eventId: String, response: Response) {
    http.post("events/${pathSegment(eventId)}/respond") { setBody(RespondBody(response)) }
  }

  /** Reads the external calendars and the birthdays now; a calendar that failed has `error`. */
  suspend fun refresh(): List<EventCalendar> = http.post("refresh") { setBody(emptyMap<String, String>()) }.body<CalendarList>().calendars

  /** This phone, signed in: keeps how to reach it, its time zone and session known to the server. */
  suspend fun registerDevice(request: DeviceRequest): DeviceResponse = http.post("devices") { setBody(request) }.body()

  /** How the server reaches this phone from now on; "409 push_unsupported" if it can't deliver that. Answers what it can. */
  suspend fun setPush(push: PushRegistration): List<String> = http.put("push") { setBody(push) }.body<PushResponse>().pushTransports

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

@Serializable data class WeekStartBody(val weekStart: WeekStart)

@Serializable data class RespondBody(val response: Response)

@Serializable data class CalendarList(val calendars: List<EventCalendar> = emptyList())

/** [push] left out: the server keeps how it reached this phone before. */
@Serializable data class DeviceRequest(val installationId: String, val name: String, val timeZone: String, val push: PushRegistration? = null)

/** [pushTransports]: the ids of the push transports this server can deliver. */
@Serializable data class DeviceResponse(val deviceId: String, val pushTransports: List<String>)

@Serializable data class PushResponse(val pushTransports: List<String>)

@Serializable data class TestPushResult(val devices: Int, val delivered: Int, val waiting: Int)
