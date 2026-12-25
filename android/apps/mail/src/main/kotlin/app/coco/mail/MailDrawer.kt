package app.coco.mail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoIcons
import app.coco.core.ui.DrawerEntry
import app.coco.core.ui.ServerDrawer

/**
 * The shared server drawer (core:ui ServerDrawer) with two tabs: Smart (the server's cross-account views, tiers and
 * folders) and Accounts (each account's own folders). Settings is pinned to the bottom.
 */
@Composable
fun SideMenu(vm: AppViewModel, close: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val expanded = remember { mutableStateListOf<Int>() }
    // The list on the screen; the search and the settings are none.
    val open = vm.list.view.takeIf { vm.tab == INBOX || vm.tab == ALL_MAIL }
    fun pick(v: View) { vm.selectView(v); close() }
    fun folderIcon(k: String) = CocoIcons.forName(k) ?: Icons.Outlined.Delete
    ServerDrawer(
        subtitle = vm.account.user?.username,
        sidebar = vm.sidebar,
        // Smart views are server ids; a view inside an account is shown on the Accounts tab.
        selectedId = open?.takeIf { it.account == null }?.key,
        onSelect = { pick(View(it.id, it.name)) },
        icon = { if (it.id == ALL_VIEW.key) Icons.Outlined.MailOutline else CocoIcons.forView(it) }, // as on its tab
        onSettings = { close(); vm.showTab(SETTINGS) },
        headerActions = {
            FilledTonalIconToggleButton(tab == 0, { tab = 0 }) { Icon(Icons.Default.Dashboard, "Smart views") }
            Spacer(Modifier.width(8.dp))
            FilledTonalIconToggleButton(tab == 1, { tab = 1 }) { Icon(Icons.Default.AlternateEmail, "Accounts") }
        },
        content = if (tab == 0) null else {
            {
                if (vm.accounts.isEmpty()) Text("No accounts yet", Modifier.padding(24.dp))
                vm.accounts.forEach { a ->
                    val unfolded = a.id in expanded
                    DrawerEntry(
                        label = a.email,
                        icon = Icons.Outlined.AccountCircle,
                        selected = open?.account == a.id && !unfolded,
                        onClick = { if (unfolded) expanded.remove(a.id) else { expanded.add(a.id); vm.loadFolders(a.id) } },
                        subtitle = a.provider + if (a.status != "ok") " · needs reconnect" else "",
                        subtitleIsError = a.status != "ok",
                        copies = a.email,
                        trailing = { Icon(if (unfolded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null) },
                    )
                    if (unfolded) {
                        val fs = vm.folders[a.id]
                        if (fs == null) Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
                        else {
                            if (a.provider == "domain") DrawerEntry("Aliases", Icons.Default.AlternateEmail, selected = false, indent = 16.dp, onClick = { close(); vm.push(Route.Aliases(a)) })
                            fs.forEach { f ->
                                // our normalised folders use the fast local list; everything else is fetched live from the provider
                                val view = if (f.label != null) View(f.label, "${f.title} · ${a.email}", a.id) else View(f.id, "${f.title} · ${a.email}", a.id, folderId = f.id)
                                val icon = when {
                                    f.label != null -> folderIcon(f.label)
                                    f.kind == "category" -> Icons.Outlined.Category
                                    f.kind == "label" -> Icons.AutoMirrored.Outlined.Label
                                    f.id == "IMPORTANT" -> Icons.Outlined.PriorityHigh
                                    f.id == "CHAT" -> Icons.AutoMirrored.Outlined.Chat
                                    else -> Icons.Outlined.Folder
                                }
                                DrawerEntry(f.title, icon, selected = open == view, badge = f.unread ?: 0, indent = 16.dp + (f.depth * 12).dp, onClick = { pick(view) })
                            }
                        }
                    }
                }
            }
        },
    )
}
