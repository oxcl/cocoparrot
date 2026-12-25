package app.coco.core.model

import kotlinx.serialization.Serializable

/**
 * The server-defined drawer every Coco product returns from `GET …/views` and every app renders the same way
 * (core:ui ServerDrawer): groups in display order, each with views and per-viewer unread counts. Products add
 * optional fields; a client ignores what it doesn't use.
 */
@Serializable
data class SidebarResponse(
  val groups: List<SidebarGroup> = emptyList(),
  /** Mail: tier ids and names, for "move to…" menus and pickers. */
  val tiers: List<SidebarTier> = emptyList(),
) {
  val allViews: List<SidebarView> get() = groups.flatMap { it.views }

  fun view(id: String): SidebarView? = allViews.firstOrNull { it.id == id }

  /** Unread count the server reports for view [id] (null = none or no count). */
  fun unreadOf(id: String): Int? = view(id)?.unread
}

/** A drawer section; an empty [name] means no heading. */
@Serializable
data class SidebarGroup(val id: String, val name: String = "", val views: List<SidebarView> = emptyList())

@Serializable
data class SidebarView(
  val id: String,
  val name: String,
  /** Icon name chosen by the server (messenger); mail maps by [id]. */
  val icon: String? = null,
  /** Unread items for this viewer; null when the view has no count. */
  val unread: Int? = null,
  val count: Int? = null,
  /** False for a view that can't be used right now (e.g. a phone line that went offline); it is shown dimmed. */
  val enabled: Boolean = true,
  /** Mail: the view is an importance tier. */
  val tier: Boolean = false,
  /** Messenger: the phone line this view lists. */
  val line: SidebarLine? = null,
) {
  /** The number on the drawer badge. */
  val badge: Int get() = unread ?: count ?: 0
}

@Serializable
data class SidebarLine(
  val id: Int,
  val deviceName: String,
  val number: String? = null,
  val online: Boolean,
  val lastSeenAt: Long = 0,
  val canSend: Boolean = true,
)

@Serializable
data class SidebarTier(val id: String, val name: String)
