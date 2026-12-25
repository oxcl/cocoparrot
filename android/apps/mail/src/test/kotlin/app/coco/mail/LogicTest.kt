package app.coco.mail

import app.coco.core.network.CocoJson
import app.coco.core.network.pathSegment
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.*
import org.junit.Test

class LogicTest {
    @Test fun liveEvents() {
        assertEquals(LiveEvent.Mailbox(3), parseLive("""{"type":"mailbox","accountId":3,"changed":2,"deleted":0}"""))
        assertEquals(LiveEvent.Drafts, parseLive("""{"type":"drafts"}"""))
        assertEquals(LiveEvent.Accounts, parseLive("""{"type":"accounts"}"""))
        assertNull(parseLive("pong"))
        assertNull(parseLive("""{"type":"future-thing"}"""))
        assertNull(parseLive("garbage{"))
    }

    @Test fun aRefreshKeepsTheOlderMailAndTheOneBeingRead() {
        fun mail(id: String, date: Long, unread: Int = 1) = MailItem(account_id = 1, id = id, internal_date = date, unread = unread)
        fun ids(l: List<MailItem>) = l.map { it.id }
        val shown = listOf(mail("e", 50), mail("d", 40), mail("c", 30), mail("b", 20), mail("a", 10))
        // f arrived, e was read elsewhere, d is gone; c ends the page.
        val page = InboxPage(listOf(mail("f", 60), mail("e", 50, unread = 0), mail("c", 30)), hasMore = true)
        assertEquals(listOf("f", "e", "c", "b", "a"), ids(joinPage(shown, page, open = null)))
        assertEquals(0, joinPage(shown, page, open = null)[1].unread)
        assertEquals(listOf("f", "e", "d", "c", "b", "a"), ids(joinPage(shown, page, open = "1/d")))
        // Everything there is fits on the page: nothing older is left.
        assertEquals(listOf("f"), ids(joinPage(shown, InboxPage(listOf(mail("f", 60))), open = null)))
        assertEquals(emptyList<String>(), ids(joinPage(shown, InboxPage(), open = null)))
    }

    @Test fun inboxPageDecodes() {
        val p = CocoJson.decodeFromString<InboxPage>(
            """{"items":[{"account_id":1,"account_email":"a@b.c","id":"abc/+=","thread_id":"t","internal_date":1700000000000,
               "subject":null,"from_addr":"Bob <bob@x.com>","to_addr":"a@b.c","snippet":"hi","unread":1,"tier":"people","extra":true}],"hasMore":true}""")
        assertTrue(p.hasMore)
        assertEquals(1, p.items[0].unread)
        assertNull(p.items[0].subject)
        assertEquals("Bob", senderName(p.items[0].from_addr))
    }

    @Test fun fullMessageDecodes() {
        val m = CocoJson.decodeFromString<FullMessage>(
            """{"id":"1","labels":["INBOX","UNREAD"],"subject":"s","from":"a","to":"b","cc":"","date":"d","messageId":"<x@y>","text":"t","html":null,
               "attachments":[{"filename":"a.pdf","mimeType":"application/pdf","size":10,"attachmentId":"att/1"}]}""")
        assertTrue(m.unread); assertFalse(m.starred)
        assertEquals("att/1", m.attachments[0].attachmentId)
    }

    @Test fun accounts() {
        val a = CocoJson.decodeFromString(ListSerializer(Account.serializer()), """[{"id":1,"email":"e","watch_expiration":null,"status":"needs_reconnect","provider":"proton","tier":null}]""")
        assertEquals("needs_reconnect", a[0].status)
    }

    @Test fun idsAreFullyEncoded() {
        assertEquals("a%2Fb%2Bc%3D%20d", pathSegment("a/b+c= d"))
    }

    @Test fun senderNames() {
        assertEquals("Ann Lee", senderName("\"Ann Lee\" <ann@x.com>"))
        assertEquals("ann@x.com", senderName("<ann@x.com>"))
        assertEquals("ann@x.com", senderName("ann@x.com"))
        assertEquals("(unknown)", senderName(null))
    }

    @Test fun sendRequestOmitsNullsButKeepsDefaults() {
        val s = CocoJson.encodeToString(SendRequest.serializer(), SendRequest(1, "a@b.c", subject = "s", text = "t"))
        assertTrue(s.contains("\"account\":1")); assertFalse(s.contains("inReplyTo"))
    }

    @Test fun connectResults() {
        val c = CocoJson.decodeFromString<ConnectResult>("""{"status":"captcha","id":"abc","url":"https://verify.proton.me/x"}""")
        assertEquals("captcha", c.status); assertEquals("abc", c.id)
        assertEquals(7, CocoJson.decodeFromString<ConnectResult>("""{"status":"ok","accountId":7,"email":"a@b.c"}""").accountId)
        val body = CocoJson.encodeToString(ProtonLoginRequest.serializer(), ProtonLoginRequest(id = "abc", code = "123456"))
        assertFalse(body.contains("password")); assertTrue(body.contains("\"code\":\"123456\""))
        val imap = CocoJson.encodeToString(ImapRequest.serializer(), ImapRequest("a@b.c", "pw", port = 143, security = "starttls"))
        assertTrue(imap.contains("\"port\":143")); assertFalse(imap.contains("smtpHost"))
    }

    @Test fun connectDeepLinks() {
        val ok = parseConnectLink("cocomail://connected?status=ok&email=a%2Bb%40gmail.com")!!
        assertTrue(ok.ok); assertEquals("a+b@gmail.com", ok.email)
        val bad = parseConnectLink("cocomail://connected?status=error&message=Consent%20was%20cancelled")!!
        assertFalse(bad.ok); assertEquals("Consent was cancelled", bad.message)
        assertNull(parseConnectLink("https://evil.example/connected?status=ok"))
        assertNull(parseConnectLink("cocomail://other?status=ok"))
        assertNull(parseConnectLink(null))
        assertEquals("https://x/auth/google/connect?ticket=t",
            CocoJson.decodeFromString<ConnectStartResponse>("""{"url":"https://x/auth/google/connect?ticket=t","expiresInSec":300}""").url)
    }

    @Test fun nativeFolders() {
        val l = CocoJson.decodeFromString<FolderList>("""{"folders":[
            {"id":"INBOX","name":"Inbox","kind":"system","label":"INBOX"},
            {"id":"CATEGORY_SOCIAL","name":"Social","kind":"category"},
            {"id":"AQMk=_x","name":"Work/Invoices","kind":"folder","parentId":"AQMk=_w","unread":3,"total":9}]}""").folders
        assertEquals("INBOX", l[0].label); assertNull(l[1].label)
        assertEquals("Invoices", l[2].title); assertEquals(1, l[2].depth); assertEquals(3, l[2].unread)
        val p = CocoJson.decodeFromString<InboxPage>("""{"items":[],"next":"abc","hasMore":true}""")
        assertEquals("abc", p.next)
        assertEquals("AQMk%3D_x", pathSegment("AQMk=_x"))
    }

    @Test fun serverDefinedViews() {
        val r = CocoJson.decodeFromString<ViewsResponse>("""{"groups":[
            {"id":"attention","name":"","views":[{"id":"inbox","name":"Inbox","unread":4},{"id":"archive","name":"Archive","unread":null}]},
            {"id":"importance","name":"Importance","views":[{"id":"urgent","name":"Urgent","unread":0,"tier":true}]}],
            "tiers":[{"id":"urgent","name":"Urgent"}],"future":1}""")
        assertEquals(2, r.groups.size); assertEquals("", r.groups[0].name)
        assertEquals(4, r.groups[0].views[0].unread); assertNull(r.groups[0].views[1].unread)
        assertTrue(r.groups[1].views[0].tier)
    }

    @Test fun pgpClearSignedIsStripped() {
        val body = "-----BEGIN PGP SIGNED MESSAGE-----\r\nHash: SHA512\r\n\r\nPush notification test from Claude\r\n- -dash line\r\n-----BEGIN PGP SIGNATURE-----\r\n\r\nwrsEARYK\r\n=O6JE\r\n-----END PGP SIGNATURE-----\r\n"
        assertEquals("Push notification test from Claude\r\n-dash line", stripPgpSigned(body))
        assertEquals("hello", stripPgpSigned("-----BEGIN PGP SIGNED MESSAGE----- Hash: SHA512 hello -----BEGIN PGP SIGNATURE----- wrsE"))
        assertEquals("plain - text", stripPgpSigned("plain - text"))
        assertTrue(isPgpSigned(body)); assertFalse(isPgpSigned("hi")); assertFalse(isPgpSigned(null))
    }

    @Test fun fallbackSidebarHasInbox() {
        assertEquals("inbox", FALLBACK_SIDEBAR.allViews.first().id)
        assertEquals(DEFAULT_VIEW.key, FALLBACK_SIDEBAR.allViews.first().id)
    }

    @Test fun draftAndRoutesSurviveSerialization() {
        // Navigation 3 keys must be serializable (saved state).
        val d = Draft("d1", 3, to = "a@b.c", subject = "Re: hi", text = "body", files = listOf(DraftFile("f", "a.pdf", "application/pdf", 3, FileSource(3, "m", "att"))))
        assertEquals(d, CocoJson.decodeFromString<Draft>(CocoJson.encodeToString(Draft.serializer(), d)))
        val r: Route = Route.Compose(d)
        assertEquals(r, CocoJson.decodeFromString(Route.serializer(), CocoJson.encodeToString(Route.serializer(), r)))
    }

    @Test fun replyRequestIsThreaded() {
        val m = FullMessage(subject = "Lunch", from = "Bob <bob@x.com>", messageId = "<1@x>", references = "<0@x>", threadId = "t", reply = ReplyAddresses("list@x.com"))
        val r = replyRequest(4, m, "yes")
        assertEquals("Re: Lunch", r.subject); assertEquals("list@x.com", r.to); assertEquals("<0@x>", r.references); assertEquals("<1@x>", r.inReplyTo); assertEquals("t", r.threadId)
        assertEquals("RE: Lunch", replyRequest(4, m.copy(subject = "RE: Lunch"), "x").subject) // no "Re: RE:"
    }

    @Test fun aReplyFromTheNotificationComesFromTheAddressTheMailCameTo() {
        val m = CocoJson.decodeFromString<FullMessage>("""{"id":"1","from":"hr@x.com","alias":{"address":"jh-desk@b.c","enabled":true,"tier":null,"count":1}}""")
        assertEquals("jh-desk@b.c", replyRequest(1, m, "yes").from)
        assertNull(replyRequest(4, m.copy(alias = null), "yes").from)
    }

    @Test fun aliasesDecodeWithEitherBooleanStyle() {
        val a = CocoJson.decodeFromString<AliasList>("""{"domain":"mydomain.example","catchAll":1,"aliases":[
            {"address":"shop@mydomain.example","enabled":1,"tier":null,"note":"shopping","count":3,"last_at":1700000000000,"unread":2},
            {"address":"old@mydomain.example","enabled":false,"tier":"noise","note":null,"count":0,"last_at":null,"unread":null}]}""")
        assertTrue(a.catchAll); assertEquals(2, a.aliases.size)
        assertTrue(a.aliases[0].enabled); assertNull(a.aliases[0].tier); assertEquals(2, a.aliases[0].unread)
        assertFalse(a.aliases[1].enabled); assertEquals("noise", a.aliases[1].tier)
        assertTrue(CocoJson.decodeFromString<AliasList>("""{"domain":"d","catchAll":true,"aliases":[]}""").catchAll)
        assertFalse(CocoJson.decodeFromString<AliasList>("""{"domain":"d","catchAll":"0","aliases":[]}""").catchAll)
    }
}
