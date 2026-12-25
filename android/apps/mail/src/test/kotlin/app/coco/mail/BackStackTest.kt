package app.coco.mail

import org.junit.Assert.assertEquals
import org.junit.Test

class BackStackTest {
  @Test fun everyDestination_survivesTheSavedStateRoundTrip() {
    val stack = listOf(
      Route.Inbox,
      Route.Detail(MailItem(account_id = 3, account_email = "me@x.y", id = "m1", subject = "Hi", internal_date = 1_700_000_000_000)),
      Route.Compose(Draft(account = 3, to = "a@b.c", subject = "Re: Hi", text = "> quoted", inReplyTo = "<m1@x>", threadId = "t1")),
      Route.CocoAccount,
      Route.Aliases(Account(id = 3, email = "me@x.y", provider = "domain")),
      Route.AddAccount,
      Route.AddDomain,
      Route.Proton("p@proton.me"),
      Route.Imap(),
    )
    assertEquals(stack, decodeBackStack(encodeBackStack(stack)))
  }

  @Test fun nothingSavedOrUnreadable_startsAtTheInbox() {
    assertEquals(listOf(Route.Inbox), decodeBackStack(null))
    assertEquals(listOf(Route.Inbox), decodeBackStack("not json"))
    assertEquals(listOf(Route.Inbox), decodeBackStack("[]"))
    // The inbox is always the bottom of the stack.
    assertEquals(listOf(Route.Inbox), decodeBackStack(encodeBackStack(listOf(Route.AddAccount))))
  }
}
