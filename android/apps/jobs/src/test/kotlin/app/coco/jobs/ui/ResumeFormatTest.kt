package app.coco.jobs.ui

import app.coco.jobs.data.Basics
import app.coco.jobs.data.ChosenEntry
import app.coco.jobs.data.ChosenSkills
import app.coco.jobs.data.EDUCATION
import app.coco.jobs.data.Entry
import app.coco.jobs.data.JOB
import app.coco.jobs.data.Language
import app.coco.jobs.data.PROJECT
import app.coco.jobs.data.ProfileResponse
import app.coco.jobs.data.Resume
import app.coco.jobs.data.Skill
import app.coco.jobs.data.SkillGroup
import org.junit.Assert.assertEquals
import org.junit.Test

class ResumeFormatTest {
  private val profile = ProfileResponse(
    Basics(languages = listOf(Language("l", "German", "B2")), skillGroups = listOf(SkillGroup("g", "Other", listOf(Skill("git", "Git"), Skill("bash", "Bash"))))),
    entries = listOf(Entry("job", JOB), Entry("app", PROJECT), Entry("hidden", EDUCATION, onCv = false)),
  )
  private fun resume(vararg sections: String) = Resume(
    "r", sections = sections.toList(), entries = listOf("gone", "app", "hidden", "job").map { ChosenEntry(it) }, skillGroups = listOf(ChosenSkills("g", "Tools", listOf("bash", "gone"))),
  )

  @Test fun aResumeShowsWhatIsStillThereInItsOrder() {
    assertEquals(listOf("app", "job"), entriesOn(resume(), profile).map { it.id })
    assertEquals(listOf(SkillGroup("g", "Tools", listOf(Skill("bash", "Bash")))), skillsOn(resume().skillGroups, profile.basics.skillGroups))
    // What is chosen shows without being named; languages only when they are.
    assertEquals(listOf("projects", "experience", "skills"), sectionsOn(resume(), profile))
    assertEquals(listOf("skills", "languages", "projects", "experience"), sectionsOn(resume("intro", "skills", "education", "languages"), profile))
  }

  @Test fun movingUpPassesOnlyWhatIsShown() {
    val r = resume("skills", "education", "experience", "projects")
    val moved = raisedSection(r, sectionsOn(r, profile), "experience")
    assertEquals(listOf("experience", "skills", "projects"), sectionsOn(moved, profile))
    assertEquals(listOf("experience", "skills", "education", "projects"), moved.sections)
    assertEquals(listOf(3, 1, 2), listOf(1, 2, 3).raised(3, 1))
  }

  @Test fun skillsKeepTheirIdsWhenRenamedOrMoved() {
    val before = listOf(Skill("1", "Git"), Skill("2", "Next.js", "nextdotjs"))
    assertEquals("Git\nNext.js | nextdotjs", skillLines(before))
    assertEquals(before, skillsIn(skillLines(before), before))
    assertEquals(listOf(Skill("2", "next.js"), Skill("1", "Git 3", "git")), skillsIn("next.js\n\n Git 3 | Git ", before))
    val added = skillsIn("Git\nNext.js\nVue", before)
    assertEquals(listOf("1", "2"), added.map { it.id }.take(2))
    assertEquals(3, added.map { it.id }.distinct().size)
  }
}
