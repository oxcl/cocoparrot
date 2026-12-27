package app.coco.mail

import app.coco.core.auth.AesGcmTokenCipher
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.SecureTokenStore
import app.coco.core.auth.ServerUrls
import app.coco.core.auth.SignInStep
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.network.ApiException
import io.ktor.client.request.get
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.KeyGenerator

/**
 * End-to-end check of the real client code against the real backends: Coco Auth sign-in, then the mail API with the
 * bearer token. Skipped unless COCOMAIL_USER and COCOMAIL_PASS are set (never committed); COCO_AUTH_URL and
 * COCOMAIL_URL override the servers. Uses only the member's own throwaway accounts; accounts with 2FA are skipped.
 */
class LiveApiTest {
    private fun api(): MailApi {
        val u = System.getenv("COCOMAIL_USER"); val p = System.getenv("COCOMAIL_PASS")
        assumeTrue("set COCOMAIL_USER/COCOMAIL_PASS to run", !u.isNullOrBlank() && !p.isNullOrBlank())
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = SecureTokenStore(
            MemoryKeyValueStore(), AesGcmTokenCipher { key },
        )
        store.servers = ServerUrls(System.getenv("COCO_AUTH_URL") ?: "https://auth.cocoparrot.com", System.getenv("COCOMAIL_URL") ?: "https://mail.cocoparrot.com")
        val account = CocoAccount(store, app = "mail", clientName = "LiveApiTest")
        val step = runBlocking { account.signIn(u!!, p!!) }
        assumeTrue("this account needs a 2FA code; use one without for the live test", step is SignInStep.Done)
        return MailApi({ account.servers.serverUrl }, account)
    }

    @Test fun readWriteRoundTrip() = runBlocking {
        val api = api()
        val me = api.me(); println("me=$me")
        assertTrue("read" in me.scopes)
        val accts = api.accounts(); println("accounts=${accts.map { it.email }}")
        assertTrue(accts.isNotEmpty())
        println("views=${api.views().groups.map { g -> g.name to g.views.map { it.id } }}")

        // pagination: second page must not repeat the first
        val p1 = api.inbox("all", limit = 10)
        assertTrue(p1.items.isNotEmpty())
        if (p1.hasMore) {
            val p2 = api.inbox("all", before = p1.items.last().internal_date, limit = 10)
            assertTrue(p2.items.none { n -> p1.items.any { it.account_id == n.account_id && it.id == n.id } })
        }
        // every message in the first page opens (incl. ids with odd characters) and decodes
        for (it in p1.items) { val m = api.message(it.account_id, it.id); assertNotNull(m.labels) }

        // send between two throwaway accounts, then watch it arrive
        val from = accts.first { it.provider == "proton" }; val to = accts.first { it.provider == "google" }
        val subject = "CLAUDE android live test ${System.currentTimeMillis()}"
        val note = DraftFile("note", "note.txt", "text/plain", 8)
        val draft = Draft(newDraftId(), from.id, to = to.email, subject = subject, text = "hello from the android client test")
        val file = java.io.File.createTempFile("note", ".txt").apply { writeText("attached"); deleteOnExit() }
        val rev = api.saveDraft(draft.id, draft, 0, null)
        api.uploadDraftFile(draft.id, note.id, file)
        api.saveDraft(draft.id, draft.copy(files = listOf(note)), rev, null)
        api.sendDraft(draft.id)
        println("sent: $subject")
        var found: MailItem? = null
        repeat(36) {
            if (found == null) { runCatching { api.sync(to.id) }; Thread.sleep(5000)
                found = api.inbox("all", limit = 10).items.firstOrNull { it.subject == subject } }
        }
        val got = found ?: fail("sent mail never arrived").let { return@runBlocking }
        val m = api.message(got.account_id, got.id)
        // Proton adds a PGP signature attachment (note.txt.sig) when mailing non-Proton recipients, so look the file up by name.
        val received = m.attachments.first { it.filename == "note.txt" }
        assertEquals("attached", String(api.attachment(got.account_id, got.id, received.attachmentId)))
        // seen / star round trip
        api.setSeen(got.account_id, got.id, true); api.setSeen(got.account_id, got.id, false)
        api.modify(got.account_id, got.id, add = listOf("STARRED"))
        assertTrue(api.message(got.account_id, got.id).starred)
        api.modify(got.account_id, got.id, remove = listOf("STARRED"))
        assertFalse(api.message(got.account_id, got.id).starred)
        Unit
    }

    @Test fun webSocketDeliversEvents() = runBlocking {
        val api = api()
        val accts = api.accounts()
        // The server refuses /ws (403) for logins restricted to specific accounts; nothing to test then.
        val refused = try { api.http.get("ws"); false } catch (e: ApiException) { e.isForbidden }
        assumeTrue("/ws refused for this login", !refused)
        val ev = withTimeout(120_000) {
            val f = async { liveEvents(api).first() }
            Thread.sleep(3000)
            api.send(SendRequest(accts.first { it.provider == "proton" }.id, accts.first { it.provider == "google" }.email, subject = "CLAUDE ws test", text = "ws"))
            f.await()
        }
        println("ws event: $ev")
        assertNotNull(ev)
    }
}
