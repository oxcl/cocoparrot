package app.coco.assistant

import app.coco.assistant.call.Attention
import app.coco.assistant.call.CallState
import app.coco.assistant.call.CallState.Turn
import app.coco.assistant.call.Phase
import app.coco.assistant.call.Problem
import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Role
import app.coco.core.network.CocoJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallStateTest {
  private fun CallState.hear(json: String) = after(CocoJson.decodeFromString(CallEvent.serializer(), json))
  private fun CallState.speaking(role: String, text: String) = hear("""{"type":"speaking","role":"$role","text":"$text"}""")
  private fun CallState.said(role: String, text: String) = hear("""{"type":"said","role":"$role","text":"$text"}""")

  @Test fun `turns grow while someone speaks and become the whole, also when both speak`() {
    var s = CallState().hear("""{"type":"unfinished","text":"What time"}""").hear("""{"type":"ignored"}""")
    assertEquals(listOf(Turn(Role.User, "What time", live = true)), s.turns)
    s = s.speaking("assistant", "One.").said("user", "What time is it?").speaking("assistant", "Two.").said("assistant", "One. Two.").said("user", "Thanks")
    assertEquals(listOf(Turn(Role.User, "What time is it?"), Turn(Role.Assistant, "One. Two."), Turn(Role.User, "Thanks")), s.turns)
  }

  @Test fun `it works until it speaks, and one lost sentence doesn't end it`() {
    var s = CallState().hear("""{"type":"working"}""")
    assertTrue(s.working)
    s = s.speaking("assistant", "Yes.").hear("""{"type":"error","reason":"unheard"}""")
    assertEquals(listOf(false, CallState.Note.Again, Phase.Live), listOf(s.working, s.note, s.phase))
    assertEquals(null, s.said("user", "Again").note)
  }

  @Test fun `over another app it listens on only while it is being talked with`() {
    var now = 0L
    val attention = Attention { now }
    now = 5_000
    assertEquals(false, attention.isOver())
    attention.heard(finished = false)
    now = 20_000 // a long question
    attention.heard(finished = true)
    now = 24_000
    assertEquals(false, attention.isOver())
    attention.renew() // the answer
    now = 28_000
    attention.heard(finished = true)
    now = 32_000
    attention.heard(finished = true) // more talk without an answer doesn't keep it awake
    now = 34_000
    assertEquals(true, attention.isOver())
  }

  @Test fun `a used-up plan ends it, and the first one stays`() {
    val ended = CallState().hear("""{"type":"unfinished","text":"Hi"}""").hear("""{"type":"error","reason":"limit","until":5}""").ended(Problem.Offline)
    assertEquals(Phase.Ended, ended.phase)
    assertEquals(Problem.Limit(5), ended.problem)
    assertEquals(listOf(Turn(Role.User, "Hi")), ended.turns)
  }
}
