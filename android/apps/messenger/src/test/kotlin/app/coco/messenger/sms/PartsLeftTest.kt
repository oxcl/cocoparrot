package app.coco.messenger.sms

import org.junit.Assert.assertEquals
import org.junit.Test

class PartsLeftTest {
  /** What each answer decides, for a message of three parts. */
  private fun decisions(vararg answers: Pair<Int, Boolean>): List<Boolean?> {
    var left: String? = "0,1,2"
    return answers.map { (part, ok) -> PartsLeft.after(left, part, ok).also { left = it.first }.second }
  }

  @Test fun sentOnceEveryPartIs() = assertEquals(listOf(null, null, true), decisions(2 to true, 0 to true, 1 to true))

  @Test fun failedAsSoonAsOnePartIs_whateverComesLater() = assertEquals(listOf(null, false, null), decisions(0 to true, 1 to false, 2 to true))

  @Test fun anAnswerThatComesTwiceCountsOnce() = assertEquals(listOf(null, null, null, true), decisions(0 to true, 0 to true, 1 to true, 2 to true))
}
