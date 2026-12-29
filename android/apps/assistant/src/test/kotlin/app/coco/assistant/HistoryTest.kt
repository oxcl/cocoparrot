package app.coco.assistant

import app.coco.assistant.data.History
import app.coco.assistant.voice.Line
import app.coco.core.store.JdbcSqlDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryTest {
  @Test fun `keeps what was said, newest first, until it is deleted`() = runBlocking {
    val history = History(JdbcSqlDb(History.SCHEMA), CoroutineScope(Dispatchers.Default))
    history.keep("silent", 1, listOf(Line(false, "Hello?")))
    history.keep("a", 2, listOf(Line(true, "Hi")))
    history.keep("b", 3, listOf(Line(true, "Psst", stranger = true), Line(true, "Tea?"), Line(false, "Yes, two cups", heard = "Yes")))
    history.keep("a", 2, listOf(Line(true, "Hi"), Line(false, "Hello")))
    val all = history.all.first { it?.size == 2 && it[1].lines.size == 2 }!!
    assertEquals(listOf("b", "a"), all.map { it.id })
    assertEquals(listOf("Tea?", "Hi"), all.map { it.title })
    assertEquals("Yes", all[0].lines[2].heard)
    history.delete(listOf("b"))
    assertEquals("a", history.all.first { it?.size == 1 }!!.single().id)
  }
}
