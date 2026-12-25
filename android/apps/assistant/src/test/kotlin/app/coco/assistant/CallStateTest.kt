package app.coco.assistant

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

  @Test fun `turns grow while someone speaks and become the whole sentence, also when both speak`() {
    var s = CallState(phase = Phase.Live).speaking("user", " What").speaking("user", " time")
    assertEquals(listOf(Turn(Role.User, "What time", live = true)), s.turns)
    s = s.speaking("assistant", "It").said("user", "What time is it?").speaking("assistant", " is noon").said("assistant", "It is noon.").speaking("user", "Thanks")
    assertEquals(listOf(Turn(Role.User, "What time is it?"), Turn(Role.Assistant, "It is noon."), Turn(Role.User, "Thanks", live = true)), s.turns)
  }

  @Test fun `an empty turn leaves nothing behind`() = assertTrue(CallState().said("user", " ").turns.isEmpty())

  @Test fun `an error ends the call and the first one stays`() {
    val ended = CallState(phase = Phase.Live).speaking("user", "Hi").hear("""{"type":"error","reason":"limit","until":5}""").ended(Problem.Lost)
    assertEquals(Phase.Ended, ended.phase)
    assertEquals(Problem.Limit(5), ended.problem)
    assertEquals(listOf(Turn(Role.User, "Hi")), ended.turns)
  }
}
