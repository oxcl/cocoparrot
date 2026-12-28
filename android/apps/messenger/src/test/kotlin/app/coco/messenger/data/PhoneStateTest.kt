package app.coco.messenger.data

import app.coco.core.store.JdbcSqlDb
import app.coco.messenger.sms.Trash
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How chats look and sound, what is blocked, reminders and the age of the trash, on a real SQLite. */
class PhoneStateTest {
  private fun <T> with(schema: List<String> = PhoneState.SCHEMA, block: (JdbcSqlDb) -> T): T {
    val db = JdbcSqlDb(schema)
    return try { block(db) } finally { db.close() }
  }

  private fun sms(id: Long, date: Long = id) = SmsMessage(id, 1, "1", "m", date, 1, true)

  /** A phone that updates has the same tables as a new one, and keeps what it had. */
  @Test fun theUpgradeFrom3KeepsEverything() {
    val old = listOf(
      "CREATE TABLE hidden(sms INTEGER PRIMARY KEY, date INTEGER NOT NULL, spam INTEGER NOT NULL, trashed INTEGER NOT NULL, told INTEGER NOT NULL)",
    ) + PhoneState.SCHEMA.filter { s -> listOf("conversation", "draft", "change", "scheduled", "trusted").any { "TABLE $it(" in s } }
    fun tables(db: JdbcSqlDb) = db.query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name") { it.string(0)!! }
      .associateWith { t -> db.query("PRAGMA table_info($t)") { it.string(1)!! } }
    val new = with { tables(it) }
    with(old) { db ->
      db.exec("INSERT INTO hidden VALUES (1, 1, 0, 1, 0), (2, 2, 1, 0, 0)")
      PhoneState.UPGRADES.getValue(4).forEach { db.exec(it) }
      assertEquals(new, tables(db))
      val hidden = PhoneState(db).hidden()
      assertTrue(System.currentTimeMillis() - hidden.getValue(1).trashedAt!! < 60_000)
      assertEquals(null, hidden.getValue(2).trashedAt)
    }
  }

  @Test fun theTrashIsDueAfter30Days_countedFromTheFirstDelete() = with { db ->
    val state = PhoneState(db)
    val day = TimeUnit.DAYS.toMillis(1)
    state.hide(listOf(sms(1), sms(2)), trashed = true, now = 100 * day)
    state.hide(listOf(sms(1)), trashed = true, now = 120 * day) // again: it was there already
    state.hide(listOf(sms(3)), spam = true, now = 100 * day)
    state.hide(listOf(sms(2)), trashed = false, now = 101 * day)
    state.hide(listOf(sms(2)), trashed = true, now = 102 * day)
    fun due(at: Long) = Trash.due(state.hidden().values, at).map { it.id }
    assertEquals(emptyList<Long>(), due(130 * day))
    assertEquals(listOf(1L), due(130 * day + 1))
    assertEquals(listOf(1L, 2L), due(133 * day).sorted())
  }

  @Test fun aChatLooksAsItWasMade_andAsEveryOtherOnceNothingIsSet() = with { db ->
    val state = PhoneState(db)
    state.setLook("1") { it.copy(color = "green", mutedUntil = ChatLook.ALWAYS) }
    state.setLook("1") { it.copy(sim = 2) }
    assertEquals(mapOf("1" to ChatLook("green", null, ChatLook.ALWAYS, 2)), PhoneState(db).looks.value)
    assertTrue(state.looks.value.getValue("1").isMuted())
    assertFalse(ChatLook(mutedUntil = 50).isMuted(50))
    state.setLook("1") { ChatLook() }
    assertEquals(emptyMap<String, ChatLook>(), state.looks.value)
  }

  @Test fun remindersAreOnePerMessage_andGoWithTheAccountTheyWereOf() = with { db ->
    val state = PhoneState(db)
    state.remind(Reminder("1", 5, PHONE, "+1", "a", 90))
    state.remind(Reminder("1", 5, PHONE, "+1", "a", 70))
    state.remind(Reminder("2", 5, 7, "+2", "b", 60))
    assertEquals(listOf(60L, 70L), PhoneState(db).reminders.value.map { it.at })
    state.release()
    assertEquals(listOf("a"), state.reminders.value.map { it.body })
    state.forgetReminder("1", 5)
    assertEquals(emptyList<Reminder>(), state.reminders.value)
  }
}
