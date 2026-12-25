package app.coco.messenger

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** Home: the conversations, with their drawer, and the search. */
@Serializable data object Conversations : NavKey

/** One contact on one line; [lineId] is PHONE without an account. */
@Serializable data class Chat(val lineId: Int, val addressKey: String, val address: String, val trash: Boolean = false) : NavKey

@Serializable data class NewMessage(val address: String = "", val body: String = "", val lineId: Int = -1) : NavKey

@Serializable data object Settings : NavKey

/** Everything about the Coco account, behind its row in Settings. */
@Serializable data object Account : NavKey

/** Coco Auth sign-in; behind "Sync" in Settings; afterwards this phone is registered with the messenger server. */
@Serializable data object SignIn : NavKey
