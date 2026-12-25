package app.coco.core.auth

import app.coco.core.network.SkipAuth
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody

/**
 * Coco Auth's HTTP API (`https://auth.cocoparrot.com`, docs/auth/API.md). [http] carries the account's bearer token
 * (CocoAccount builds it); the sign-in and refresh calls skip it.
 */
class AuthApi(private val http: HttpClient) {
  private fun HttpRequestBuilder.anonymous() = attributes.put(SkipAuth, true)

  suspend fun login(req: LoginRequest): LoginResponse = http.post("v1/login") { anonymous(); setBody(req) }.body()

  suspend fun loginMfa(req: MfaRequest): TokenResponse = http.post("v1/login/mfa") { anonymous(); setBody(req) }.body()

  /** A one-time code that signs this account in to another app on the phone. */
  suspend fun appCode(req: AppCodeRequest): AppCode = http.post("v1/app-codes") { anonymous(); setBody(req) }.body()

  suspend fun loginAppCode(req: AppCodeLogin): TokenResponse = http.post("v1/login/app-code") { anonymous(); setBody(req) }.body()

  suspend fun refresh(refreshToken: String): TokenResponse =
    http.post("v1/token") { anonymous(); setBody(RefreshRequest(refreshToken)) }.body()

  suspend fun logout() {
    http.post("v1/logout")
  }

  suspend fun me(): MeResponse = http.get("v1/me").body()

  /** Whose [accessToken] is, before the account has it. */
  suspend fun me(accessToken: String): MeResponse = http.get("v1/me") { anonymous(); bearerAuth(accessToken) }.body()

  suspend fun sessions(): List<AuthSession> = http.get("v1/sessions").body<SessionsResponse>().sessions

  suspend fun revokeSession(id: String) {
    http.delete("v1/sessions/${app.coco.core.network.pathSegment(id)}")
  }

  suspend fun changePassword(current: String, new: String) {
    http.post("v1/password") { setBody(PasswordChange(current, new)) }
  }
}
