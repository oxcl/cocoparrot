package app.coco.mail

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WrapHtmlTest {
  @Test fun everyMailIsMadeToFitTheScreen() {
    for (dark in listOf(false, true)) assertTrue(wrapHtml("<p>x</p>", dark).contains("table{width:100%!important"))
  }

  /** Mailchimp's pictures say max-width:1200px themselves, which made the whole mail as wide as they are. */
  @Test fun aMailsOwnWidthsNeverPassTheScreen() {
    val page = wrapHtml("""<style>@media only screen and (max-width: 480px){.a{max-width:300px !important}}</style><img style="max-width:1200px"><td style='min-width: 600px;'>""")
    assertTrue(page.contains("@media only screen and (max-width: 480px){.a{max-width:min(300px,100%) !important}}"))
    assertTrue(page.contains("""<img style="max-width:min(1200px,100%)">"""))
    assertTrue(page.contains("min-width:min(600px,100%);"))
  }

  @Test fun whatIsWiderAllTheSameCanBeScrolledTo() {
    val css = wrapHtml("<p>x</p>").substringAfter("<style>").substringBefore("</style>")
    assertFalse(css, "hidden" in css)
    assertTrue(css, "html:root,html:root>body{overflow:visible!important}" in css)
  }

  @Test fun darkInvertsTheMailAndTurnsImagesBack() {
    val dark = wrapHtml("<img src=a>", dark = true)
    assertTrue(dark.contains("img,video,canvas{filter:brightness(.8) invert(1)"))
    assertFalse(wrapHtml("<img src=a>").contains("invert"))
  }

  /** A filter on the root element leaves its background as it is: light text would stand on a light page. */
  @Test fun theDarkPageIsDarkItself_andOnlyTheBodyIsInverted() {
    val css = wrapHtml("x", dark = true)
    assertTrue(css.contains("background:#2a2926!important}body{color:#5c4f2e;filter:invert(1)"))
    assertFalse(Regex("html\\{[^}]*filter").containsMatchIn(css))
  }

  @Test fun aMailsOwnDarkDesignIsLeftOut() {
    val mail = "<style>@media (Prefers-Color-Scheme : dark){body{background:#000}}</style>"
    for (dark in listOf(false, true)) assertFalse(Regex("scheme\\s*:\\s*dark", RegexOption.IGNORE_CASE).containsMatchIn(wrapHtml(mail, dark)))
  }

  /** The body keeps its own width: 100% of the page plus its 8px margins pushes the last letters of every line off it. */
  @Test fun theBodyFitsInsideItsMargins() {
    val css = wrapHtml("<p>x</p>").substringAfter("<style>").substringBefore("</style>")
    val widths = Regex("([^{}]+)\\{([^}]*)\\}").findAll(css).filter { "body" in it.groupValues[1] && Regex("(^|;)width:").containsMatchIn(it.groupValues[2]) }
    assertTrue(css, widths.none())
  }
}
