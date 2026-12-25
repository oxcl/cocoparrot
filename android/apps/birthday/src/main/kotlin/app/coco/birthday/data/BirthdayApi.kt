package app.coco.birthday.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody

/**
 * HTTP client for the birthday Worker (docs/birthday/API.md). Every call carries the Coco Auth access token from
 * [auth]; errors are core:network ApiExceptions. [serverUrl] is read per request.
 */
class BirthdayApi(
  serverUrl: () -> String,
  auth: BearerTokenProvider?,
  engine: HttpClientEngine = CocoHttp.engine(),
) : AutoCloseable {
  private val http = CocoHttp.client(
    baseUrl = { serverUrl().trimEnd('/') + "/api/v1/" },
    engine = engine,
    auth = auth,
    requestTimeoutMs = 30_000,
  )

  suspend fun people(): PeopleResponse = http.get("people").body()

  suspend fun createPerson(person: PersonDto): PersonDto = http.post("people") { setBody(person) }.body()

  suspend fun updatePerson(id: String, person: PersonDto): PersonDto = http.put("people/$id") { setBody(person) }.body()

  suspend fun deletePerson(id: String) {
    http.delete("people/$id")
  }

  suspend fun importPeople(people: List<PersonDto>): ImportResult = http.post("people/import") { setBody(ImportRequest(people)) }.body()

  suspend fun settings(): SettingsDto = http.get("settings").body()

  suspend fun saveSettings(settings: SettingsDto): SettingsDto = http.put("settings") { setBody(settings) }.body()

  override fun close() = http.close()
}
