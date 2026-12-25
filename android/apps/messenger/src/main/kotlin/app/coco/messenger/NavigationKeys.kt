package app.coco.messenger

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** Home: the cloud inbox with its drawer when registered, the phone's own SMS list otherwise. */
@Serializable data object Conversations : NavKey

/** A conversation on this phone's SMS database (while signed out). */
@Serializable data class Thread(val threadId: Long, val address: String) : NavKey

/** A conversation in the cloud: one contact on one line. */
@Serializable data class CloudThread(val lineId: Int, val addressKey: String, val address: String, val trash: Boolean = false) : NavKey

@Serializable data class NewMessage(val address: String = "", val body: String = "", val lineId: Int = -1) : NavKey

@Serializable data object Settings : NavKey

/** Everything about the Coco account, behind its row in Settings. */
@Serializable data object Account : NavKey

/** Coco Auth sign-in; afterwards this phone is registered with the messenger server. */
@Serializable data object SignIn : NavKey
