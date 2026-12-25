package app.coco.core.alarm

import app.coco.core.store.SqlDb

/** Where the phone remembers what it has done about each due thing. */
interface AlarmStates {
  fun all(): List<AlarmState>
  fun put(state: AlarmState)
  fun remove(key: String)
}

/** [AlarmStates] in the app's own database: put [TABLE] in its schema. */
class SqlAlarmStates(private val db: SqlDb) : AlarmStates {
  override fun all(): List<AlarmState> =
    db.query("SELECT key, rings, last_ring_at, snoozed_until, dismissed FROM alarm_states") {
      AlarmState(it.string(0)!!, it.long(1).toInt(), it.long(2), it.string(3)?.toLong(), it.long(4) != 0L)
    }

  override fun put(state: AlarmState) =
    db.exec(
      "INSERT OR REPLACE INTO alarm_states (key, rings, last_ring_at, snoozed_until, dismissed) VALUES (?, ?, ?, ?, ?)",
      state.key, state.rings, state.lastRingAt, state.snoozedUntil, if (state.dismissed) 1 else 0,
    )

  override fun remove(key: String) = db.exec("DELETE FROM alarm_states WHERE key = ?", key)

  companion object {
    const val TABLE =
      "CREATE TABLE alarm_states (key TEXT PRIMARY KEY, rings INTEGER NOT NULL, last_ring_at INTEGER NOT NULL, snoozed_until INTEGER, dismissed INTEGER NOT NULL DEFAULT 0)"
  }
}
