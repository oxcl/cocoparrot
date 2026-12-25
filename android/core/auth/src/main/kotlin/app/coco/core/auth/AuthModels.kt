package app.coco.core.auth

import app.coco.core.model.LenientBool
import app.coco.core.model.LenientTimestamp
import kotlinx.serialization.Serializable

/** A Coco account as Coco Auth describes it (docs/auth/API.md). */
@Serializable
data class AuthUser(
  val id: Long,
  val username: String,
  /** owner | member | agent */
  val kind: String = "member",
  val apps: List<String> = emptyList(),
  @Serializable(with = LenientBool::class) val mfa: Boolean = false,
  @Serializable(with = LenientBool::class) val disabled: Boolean = false,
  @Serializable(with = LenientTimestamp::class) val createdAt: Long = 0,
)

@Serializable
data class ClientInfo(val kind: String = "android", val name: String)

@Serializable
data class LoginRequest(val username: String, val password: String, val app: String, val client: ClientInfo)

@Serializable
data class MfaRequest(val mfaToken: String, val code: String)

@Serializable
data class AppCodeRequest(val refreshToken: String, val app: String)

@Serializable
data class AppCode(val code: String)

@Serializable
data class AppCodeLogin(val code: String, val app: String, val client: ClientInfo)

@Serializable
data class RefreshRequest(val refreshToken: String)

@Serializable
data class SessionRef(val id: String)

@Serializable
data class TokenResponse(
  val accessToken: String,
  val refreshToken: String,
  val tokenType: String = "Bearer",
  /** Seconds the access token is valid for. */
  val expiresIn: Long,
  val session: SessionRef? = null,
  val user: AuthUser? = null,
)

/** Answer to `POST /v1/login`: tokens, or a second step. */
@Serializable
data class LoginResponse(
  val mfaRequired: Boolean = false,
  val mfaToken: String? = null,
  val methods: List<String> = emptyList(),
  val accessToken: String? = null,
  val refreshToken: String? = null,
  val tokenType: String = "Bearer",
  val expiresIn: Long = 0,
  val session: SessionRef? = null,
  val user: AuthUser? = null,
) {
  fun tokens(): TokenResponse? =
    if (accessToken != null && refreshToken != null) TokenResponse(accessToken, refreshToken, tokenType, expiresIn, session, user) else null
}

/** One signed-in device / browser / CLI (`GET /v1/sessions`). */
@Serializable
data class AuthSession(
  val id: String,
  val app: String? = null,
  val clientKind: String? = null,
  val clientName: String? = null,
  @Serializable(with = LenientTimestamp::class) val createdAt: Long = 0,
  @Serializable(with = LenientTimestamp::class) val lastUsedAt: Long = 0,
  @Serializable(with = LenientBool::class) val current: Boolean = false,
)

@Serializable
data class SessionsResponse(val sessions: List<AuthSession> = emptyList())

@Serializable
data class MeResponse(val user: AuthUser, val session: AuthSession? = null)

@Serializable
data class PasswordChange(val currentPassword: String, val newPassword: String)
