package app.coco.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Ported from mail's CodesTest (the detection moved here so messenger notifications get "Copy code" too). */
class OneTimeCodeTest {
  @Test fun finds() {
    assertEquals("483920", OneTimeCode.find("Your verification code is 483920. Don't share it."))
    assertEquals("123456", OneTimeCode.find("Use 123 456 as your code"))
    assertEquals("7741", OneTimeCode.find("Security code: 7741"))
    assertEquals("552190", OneTimeCode.find("552190 is your Example login code"))
    assertEquals("482913", OneTimeCode.find("G-482913 is your Google verification code."))
  }

  /** A code in a mail as the list knows it: the subject names a code too, and the account's number stands before it. */
  @Test fun findsInAMail() = assertEquals(
    "853500",
    OneTimeCode.find("Example Account verification\nHi Sam! For your account 68*****389, your verification code is: 853500 Don't share this code"),
  )

  @Test fun ignores() {
    assertNull(OneTimeCode.find("Your order is shipping: 88421907"))
    assertNull(OneTimeCode.find("Lunch at 12:30 on 2024-05-01, see you there"))
    assertNull(OneTimeCode.find(null))
    assertNull(OneTimeCode.find("   "))
  }

  @Test fun htmlToText() {
    assertEquals("hello world", TextCleanup.htmlToText("<p>hello&nbsp;<b>world</b></p><style>x{}</style>"))
    assertEquals("a b", TextCleanup.htmlToText("<script>alert(1)</script>a<br>b"))
    assertEquals("a b", TextCleanup.htmlToText("a<!-- <b>x</b> > y -->b<STYLE type='x'>c</Style>"))
    assertEquals("1 < 2 & <3", TextCleanup.htmlToText("<p>1 < 2 &amp; <3</p>"))
    assertEquals("a", TextCleanup.htmlToText("a<img src='x"))
  }

  @Test fun entities() {
    assertEquals("We couldn't take \$5 & more", TextCleanup.decodeEntities("We couldn&#39;t take \$5 &amp; more"))
    assertEquals("plain", TextCleanup.decodeEntities("plain"))
    assertEquals("é", TextCleanup.decodeEntities("&#xE9;"))
    // No such character: left as written.
    assertEquals("&#99999999; &#x110000;", TextCleanup.decodeEntities("&#99999999; &#x110000;"))
  }

  @Test fun snippet() {
    assertEquals("a b c", TextCleanup.snippet("  a\n\n b\tc "))
    assertEquals(600, TextCleanup.snippet("x".repeat(1000)).length)
  }
}
