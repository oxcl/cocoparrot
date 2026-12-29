package app.coco.messenger

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** Home: the conversations, with their drawer, and the search. */
@Serializable data object Conversations : NavKey

/** One contact on one line; [lineId] is PHONE without an account. */
@Serializable data class Chat(val lineId: Int, val addressKey: String, val address: String, val trash: Boolean = false) : NavKey

@Serializable data class NewMessage(val address: String = "", val body: String = "", val lineId: Int = -1) : NavKey

/** The texts to be sent later. */
@Serializable data object ShowScheduled : NavKey

/** [group]: the one to open at once ([SettingsGroups]). */
@Serializable data class Settings(val group: String? = null) : NavKey

/** Setting up the server, for something that needs one. */
@Serializable data object SetUp : NavKey

/** How another phone, with its SIM cards, is added. */
@Serializable data object AddPhone : NavKey

/** Everything about the Coco account, behind its row in Settings. */
@Serializable data object Account : NavKey

