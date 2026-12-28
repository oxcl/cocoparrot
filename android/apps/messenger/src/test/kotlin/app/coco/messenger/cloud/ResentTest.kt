package app.coco.messenger.cloud

import app.coco.messenger.data.Attachment
import org.junit.Assert.assertEquals
import org.junit.Test

class ResentTest {
  private fun message(id: String, body: String, date: Long, status: String, fromMe: Boolean = true) =
    CloudMessage(id, date, body, if (fromMe) 2 else 1, fromMe, status, spam = false, trashed = false)

  private fun shown(messages: List<CloudMessage>, pending: List<PendingSend> = emptyList()): List<String> {
    val info = ConversationInfo("1:5", 1, "SIM", true, true, true, "5", "5", 0, 0, false, false, false)
    return withoutResent(ThreadResponse(info, messages, pending, false)).let { t -> t.messages.map { it.id } + t.pending.map { it.id } }
  }

  @Test fun aFailedTextGoesWhenItWasSentAgain() {
    assertEquals(listOf("b"), shown(listOf(message("a", "hi", 1, "failed"), message("b", "hi", 2, "sent"))))
    assertEquals(listOf("b"), shown(listOf(message("a", "hi", 1, "failed"), message("b", "hi", 2, "failed"))))
    assertEquals(listOf("p"), shown(listOf(message("a", "hi", 1, "failed")), listOf(PendingSend("p", "hi", "pending", createdAt = 2))))
    assertEquals(listOf("a"), shown(listOf(message("a", "hi", 2, "failed")), listOf(PendingSend("p", "hi", "failed", createdAt = 1))))
  }

  @Test fun aFailedPictureStays_untilItIsSentItself() {
    assertEquals(listOf("d:-1", "d:-2"), shown(listOf(message("d:-1", "", 1, "failed"), message("d:-2", "", 2, "sent"))))
    assertEquals(listOf("d:1", "d:-2"), shown(listOf(message("d:1", "Picture", 1, "failed"), message("d:-2", "Picture", 2, "sent"))))
  }

  @Test fun aFailedPictureOfTheWeb_isShownOnce_asItsPhoneHasIt() {
    val picture = listOf(Attachment("image/png", id = "x"))
    val waiting = PendingSend("p", "hi", "failed", createdAt = 1_500, attachments = picture)
    assertEquals(listOf("d:-1"), shown(listOf(message("d:-1", "Picture\nhi", 1_000, "failed")), listOf(waiting)))
    assertEquals(listOf("d:-1", "p"), shown(listOf(message("d:-1", "Picture\nyo", 2_000, "failed")), listOf(waiting)))
    assertEquals(listOf("d:-1"), shown(listOf(message("d:-1", "to a group", 2_000, "failed")), listOf(waiting.copy(body = "to a group", attachments = emptyList()))))
  }

  @Test fun anMmsShowsWhatWasWritten_withoutTheLineAboutItsPictures() {
    val m = message("d:-1", "2 pictures\nhi\nyou", 1, "sent")
    assertEquals("2 pictures\nhi\nyou", m.text)
    assertEquals("hi\nyou", m.copy(attachments = List(2) { Attachment("image/png", id = "$it") }).text)
    assertEquals("", m.copy(body = "Picture", attachments = listOf(Attachment("image/png", id = "x"))).text)
  }

  @Test fun everythingElseStays() {
    val all = listOf(message("a", "hi", 1, "sent"), message("b", "hi", 2, "failed"), message("c", "hi", 3, "received", fromMe = false), message("d", "yo", 4, "sent"))
    assertEquals(listOf("a", "b", "c", "d"), shown(all))
  }
}
