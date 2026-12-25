package app.coco.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who an answer goes to and what is in it, and what other apps ask to have written. */
class AnswersTest {
  private val item = MailItem(account_id = 1, id = "m1", from_addr = "Ann <ann@x.y>", subject = "Trip", thread_id = "t")
  private val mail = FullMessage(
    subject = "Trip", from = "Ann <ann@x.y>", to = "me@x.y, bob@x.y", messageId = "<1@x>", references = "<0@x>", text = "Hello\n\nBye",
    reply = ReplyAddresses("trips@x.y", Everyone("trips@x.y", "bob@x.y")), attachments = listOf(Attachment("a.pdf", "application/pdf", 9, "att")),
  )

  @Test fun anAnswerGoesWhereTheSenderWantsIt_overWhatItAnswers() {
    val d = replyTo(item, mail, all = false, sentAt = "Monday")
    assertEquals(listOf("trips@x.y", "", "Re: Trip", "<1@x>", "<0@x>", "t"), listOf(d.to, d.cc, d.subject, d.inReplyTo, d.references, d.threadId))
    assertEquals("" to Quote("reply", "Ann", "On Monday, Ann <ann@x.y> wrote:", "Hello\n\nBye"), d.text to d.quote)
    assertEquals("bob@x.y", replyTo(item, mail, all = true, sentAt = "").cc)
    assertEquals("RE: Trip", replyTo(item, mail.copy(subject = "RE: Trip"), all = false, sentAt = "").subject)
  }

  @Test fun aMailThatIsOnlyHtmlIsQuotedToo() {
    assertTrue(replyTo(item, mail.copy(text = null, html = "<p>One</p><p>Two</p>"), all = false, sentAt = "").quote!!.text.contains("One"))
  }

  @Test fun aForwardedMailTakesItsFilesAlong() {
    val d = forwardOf(item, mail, "Monday")
    assertEquals("Fwd: Trip", d.subject)
    assertEquals(FileSource(1, "m1", "att"), d.files.single().source)
    assertNull(d.inReplyTo)
    assertEquals("From: Ann <ann@x.y>\nDate: Monday\nSubject: Trip\nTo: me@x.y, bob@x.y", d.quote!!.head)
  }

  @Test fun quotesInAQuotedMailAreLevelsAndNotSigns() {
    assertEquals(
      listOf(QuotedPart(0, "Yes\n"), QuotedPart(1, "Shall we?\n"), QuotedPart(2, "When > then"), QuotedPart(0, "Ann")),
      quoteLevels("Yes\n\n> Shall we?\n>\n> > When > then\nAnn"),
    )
  }

  @Test fun mailtoLinks() {
    val d = parseMailto("mailto:ann@x.y,bob%40x.y?subject=Hi%20there&CC=c@x.y&body=a%0D%0Ab+c&to=d@x.y")!!
    assertEquals(listOf("ann@x.y,bob@x.y, d@x.y", "c@x.y", "Hi there", "a\nb+c"), listOf(d.to, d.cc, d.subject, d.text))
    assertEquals("", parseMailto("mailto:")!!.to)
    assertNull(parseMailto("https://x.y"))
    assertNull(parseMailto(null))
  }

  @Test fun recipients() {
    assertEquals(listOf("\"Doe, Jane\" <jane@x.y>", "bob@x.y"), splitAddresses("\"Doe, Jane\" <jane@x.y>, bob@x.y,"))
    for (good in listOf("a@b.co", "Ann <a@b.co>", " a@b.co ")) assertTrue(good, isRecipient(good))
    for (bad in listOf("ann", "a@b", "Ann <a>", "a b@c.de", "")) assertFalse(bad, isRecipient(bad))
  }

  @Test fun aMailFromAnOwnDomainNeedsAnAddressThere() {
    fun from(address: String?, domain: String? = "b.co") = missing(Draft(to = "ann@x.y", from = address), domain)
    assertEquals("Which address @b.co should it come from?", from(null))
    assertNull(from("jobs-2026@b.co"))
    assertNull(from(null, domain = null))
    for (bad in listOf("two words@b.co", "a@b@b.co", "-x@b.co", "me@evilb.co")) assertTrue(bad, from(bad)!!.contains(bad))
    assertEquals("“ann” is not an email address.", missing(Draft(to = "ann"), null))
    assertEquals(listOf("me", "me", ""), listOf(" Me@b.co ", "ME", " ").map { localPart(it, "b.co") })
  }

  @Test fun suggestions() {
    val people = listOf(Person("Doe, Jané", "jane@x.y"), Person("", "janitor@z.w"), Person("Bob", "bob@x.y"))
    assertEquals(listOf("jane@x.y", "janitor@z.w"), suggest(people, "jan", emptyList()).map { it.address })
    assertEquals(listOf("jane@x.y"), suggest(people, "JANE", emptyList()).map { it.address })
    assertEquals(listOf("bob@x.y"), suggest(people, "x.y", listOf("jane@x.y")).map { it.address })
    assertEquals(emptyList<Person>(), suggest(people, " ", emptyList()))
    assertEquals("\"Doe, Jané\" <jane@x.y>", people[0].written)
    assertTrue(isRecipient(people[0].written))
  }

  @Test fun theOthersOfAConversationGoAroundTheOpenedMail_andStayAsTheyAre() {
    val c = Conversation(OpenMail(item))
    c.place(listOf(item.copy(id = "m0"), item, item.copy(id = "m2")))
    assertEquals(listOf("1/m0", "1/m1", "1/m2"), c.all.map { it.key })
    val last = c.after.single().apply { unfolded = true }
    c.place(listOf(item, item.copy(id = "m2"), item.copy(id = "m3")))
    assertEquals(listOf("1/m1", "1/m2", "1/m3"), c.all.map { it.key })
    assertTrue(c.after.first() === last)
    c.place(emptyList()) // an answer without the opened mail says nothing about it
    assertEquals(3, c.all.size)
  }
}
