package app.coco.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.StarBorder
import app.coco.core.model.SidebarView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CocoIconsTest {
  @Test fun forName_knowsTheSharedVocabulary_caseInsensitive() {
    assertEquals(Icons.Outlined.Inbox, CocoIcons.forName("Inbox"))
    assertEquals(Icons.Outlined.StarBorder, CocoIcons.forName("starred"))
    assertEquals(Icons.Outlined.SimCard, CocoIcons.forName("line"))
    assertNull(CocoIcons.forName("unknown"))
    assertNull(CocoIcons.forName(null))
  }

  @Test fun forView_prefersTheServersIcon_thenTheId_thenTierOrFolder() {
    assertEquals(Icons.Outlined.SimCard, CocoIcons.forView(SidebarView(id = "inbox", name = "Line 1", icon = "sim")))
    assertEquals(Icons.Outlined.Inbox, CocoIcons.forView(SidebarView(id = "inbox", name = "Inbox")))
    assertEquals(Icons.AutoMirrored.Outlined.Label, CocoIcons.forView(SidebarView(id = "receipts", name = "Receipts", tier = true)))
    assertEquals(Icons.Outlined.Folder, CocoIcons.forView(SidebarView(id = "Work/Invoices", name = "Invoices")))
  }
}
