package app.coco.mail

import app.coco.core.calendar.Calendar
import org.junit.Assert.assertEquals
import org.junit.Test

/** The lines the screens write about accounts, aliases and empty lists. */
class ScreenTextTest {
  @Test fun anAccountSaysItsProviderTierAndState() {
    assertEquals("gmail · work · connected", accountLine(Account(id = 1, email = "a@b.c", provider = "gmail", tier = "work", status = "ok")))
    assertEquals("imap · needs reconnect", accountLine(Account(id = 2, email = "a@b.c", provider = "imap", status = "error")))
  }

  @Test fun anAliasSaysWhatIsKnownOfIt() {
    assertEquals("0 mails · domain default", aliasLine(Alias(address = "a@b.c"), null, Calendar.Gregorian))
    assertEquals("3 mails · 2 unread · Work · disabled", aliasLine(Alias(address = "a@b.c", count = 3, unread = 2, enabled = false), "Work", Calendar.Gregorian))
  }

  @Test fun aRowSaysWhichAddressTheMailCameTo() {
    val mail = MailItem(account_id = 1, account_email = "a@b.c", id = "m", to_addr = "Someone <list@else.where>")
    assertEquals("a@b.c", mailboxOf(mail, domain = false))
    val domain = mail.copy(account_email = "b.c", to_addr = "x@y.z, Shop <Shop@B.c>")
    assertEquals("shop@b.c", mailboxOf(domain, domain = true))
    assertEquals("b.c", mailboxOf(domain.copy(to_addr = null), domain = true))
  }

  @Test fun anEmptyListSaysWhichAndWhy() {
    assertEquals("No mail in Inbox.", emptyText(DEFAULT_VIEW, offline = false))
    assertEquals("Nothing from Inbox is saved on this phone.", emptyText(DEFAULT_VIEW, offline = true))
  }

  @Test fun aDraftOnItsWaySaysHowFarItGot() {
    assertEquals(null, draftState("draft"))
    assertEquals("Waiting for a connection", draftState("waiting"))
  }

  /** An answer to an own domain's mail never shows another account's address. */
  @Test fun aDomainsMailIsAnsweredFromTheAddressItCameTo() {
    val accounts = listOf(Account(id = 2, email = "private@mail.test", provider = "google"), Account(id = 1, email = "b.c", provider = "domain"))
    val item = MailItem(account_id = 1, id = "m", from_addr = "hr@x.y", to_addr = "jh-desk@b.c")
    fun by(account: Int, item: MailItem, m: FullMessage) = Draft(to = "hr@x.y", threadId = "t").sentBy(accounts, account, item, m)
    val answer = Draft(account = 1, to = "hr@x.y", threadId = "t", from = "jh-desk@b.c")
    assertEquals(answer, by(1, item.copy(to_addr = "list@else.where"), FullMessage(alias = ReceivedAt("jh-desk@b.c"))))
    assertEquals(answer, by(1, item, FullMessage())) // a copy saved without the alias
    assertEquals(answer, by(1, item.copy(from_addr = "jh-desk@b.c", to_addr = "hr@x.y"), FullMessage())) // a mail sent from it
    assertEquals(null, by(1, item.copy(to_addr = "someone@evilb.c"), FullMessage()).account) // unknown: to be chosen
    assertEquals(Draft(account = 2, to = "hr@x.y", threadId = "t"), by(2, item.copy(account_id = 2), FullMessage()))
  }
}
