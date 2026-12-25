package app.coco.core.auth

import app.coco.core.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The sign-in state machine behind CocoSignInScreen: the account another Coco app on this phone uses ([phone]), or username + password, then (if the account has two-step
 * verification) a code. [afterSignIn] runs the product's own setup (e.g. messenger registers this phone); if it fails
 * the account is signed out again and its error shown.
 */
class SignInController(
  private val account: CocoAccount,
  private val scope: CoroutineScope,
  private val appName: String,
  private val phone: PhoneSignIn? = null,
  private val afterSignIn: suspend (AuthUser) -> Unit = {},
) {
  enum class Step { Credentials, Code, Done }

  data class State(
    val step: Step = Step.Credentials,
    val busy: Boolean = false,
    val error: String? = null,
    /** "totp", "recovery": what the code step accepts. */
    val methods: List<String> = emptyList(),
    val user: AuthUser? = null,
    /** Looking for accounts on this phone: nothing to show yet. */
    val looking: Boolean = false,
    val phoneAccounts: List<PhoneAccount> = emptyList(),
  )

  private val _state = MutableStateFlow(State(looking = phone != null))
  val state: StateFlow<State> = _state.asStateFlow()

  private var mfaToken: String? = null

  /** Looks for the accounts the other Coco apps on this phone are signed in to, on this app's Coco Auth. */
  suspend fun findPhoneAccounts() {
    val found = phone?.accounts(account.servers.authUrl).orEmpty()
    _state.update { it.copy(looking = false, phoneAccounts = found) }
  }

  fun continueAs(from: PhoneAccount) {
    val phone = phone ?: return
    if (_state.value.busy) return
    run {
      val code = try {
        phone.code(from, account.app)
      } catch (e: ApiException) {
        // That app is signed out itself: its account is no use any more.
        if (e.code == "invalid_grant") _state.update { it.copy(phoneAccounts = it.phoneAccounts - from) }
        throw e
      }
      finish(account.signInWithCode(code))
    }
  }

  fun signIn(username: String, password: String) {
    if (_state.value.busy) return
    if (username.isBlank() || password.isEmpty()) {
      _state.update { it.copy(error = "Enter your username and password.") }
      return
    }
    run {
      when (val step = account.signIn(username, password)) {
        is SignInStep.Done -> finish(step.user)
        is SignInStep.NeedsCode -> {
          mfaToken = step.mfaToken
          _state.update { it.copy(step = Step.Code, methods = step.methods, busy = false) }
        }
      }
    }
  }

  fun submitCode(code: String) {
    val token = mfaToken ?: return backToCredentials()
    if (_state.value.busy) return
    if (code.isBlank()) {
      _state.update { it.copy(error = "Enter the code from your authenticator app.") }
      return
    }
    run { finish(account.completeSignIn(token, code)) }
  }

  fun backToCredentials(error: String? = null) {
    mfaToken = null
    _state.value = State(error = error, phoneAccounts = _state.value.phoneAccounts)
  }

  fun dismissError() = _state.update { it.copy(error = null) }

  private suspend fun finish(user: AuthUser) {
    try {
      afterSignIn(user)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      account.signOut()
      throw e
    }
    mfaToken = null
    _state.update { it.copy(step = Step.Done, busy = false, user = user, error = null) }
  }

  private fun run(block: suspend () -> Unit) {
    _state.update { it.copy(busy = true, error = null) }
    scope.launch {
      try {
        block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        val message = AuthErrors.describe(e, appName)
        val expired = (e as? ApiException)?.code == "mfa_expired"
        if (expired) backToCredentials(message) else _state.update { it.copy(busy = false, error = message) }
      }
    }
  }
}
