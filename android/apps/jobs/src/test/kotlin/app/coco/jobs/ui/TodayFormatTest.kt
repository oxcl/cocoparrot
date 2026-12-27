package app.coco.jobs.ui

import app.coco.jobs.data.JobRef
import app.coco.jobs.data.QUESTION
import app.coco.jobs.data.WORK_FAILED
import org.junit.Assert.assertEquals
import org.junit.Test

class TodayFormatTest {
  @Test fun aCardSaysWhichJobAndWhy() {
    assertEquals("Kotlin developer for the maps team\nExample Maps", jobAndCompany(QUESTION.job!!))
    assertEquals("A job on example.org", jobAndCompany(JobRef("j9", url = "https://example.org/9")))
    assertEquals("The form asks for numbers", itemText(QUESTION))
    assertEquals("Research: the site can't be read", itemText(WORK_FAILED))
  }
}
