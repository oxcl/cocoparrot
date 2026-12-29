package app.coco.messenger.data

import app.coco.core.common.MemoryKeyValueStore
import app.coco.messenger.cloud.Cloud
import org.junit.Assert.assertEquals
import org.junit.Test

class PrefsTest {
  @Test fun whatWasChosenIsThereAgain() {
    val kv = MemoryKeyValueStore()
    PrefsStore.init(kv)
    assertEquals(Prefs(), PrefsStore.current.value)
    val all = Prefs(1.25f, "dots", BubbleShape.Square, true, SwipeTo.Archive, true, 5, 3, 4, copyButton = false, copyCodes = true, shamsi = true)
    PrefsStore.change { all }
    PrefsStore.init(kv)
    assertEquals(all, PrefsStore.current.value)
    PrefsStore.change { it.copy(newSim = null) }
    PrefsStore.init(kv)
    assertEquals(null, PrefsStore.current.value.newSim)
    PrefsStore.showTextSize(9f)
    assertEquals(PrefsStore.TEXT_SIZES.endInclusive, PrefsStore.current.value.textSize)
    PrefsStore.change { Prefs() }
  }

  @Test fun anAnswerGoesFromTheFirstWishThatIsInThePhone() {
    assertEquals(2, Cloud.pickSim(listOf(1, 2), null, 7, 2, 1)) // 7 was taken out
    assertEquals(-1, Cloud.pickSim(listOf(1, 2), null, -1))
    assertEquals(7, Cloud.pickSim(emptyList(), 7)) // Android doesn't say which there are
  }
}
