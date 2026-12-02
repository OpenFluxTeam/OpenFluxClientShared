package io.openflux.app

import io.openflux.desktop.FakeBrowser
import io.openflux.desktop.testAccounts
import io.openflux.app.nav.Dest
import io.openflux.app.servers.NodeEditorModel
import io.openflux.app.servers.NodeVerifier
import io.openflux.app.servers.ServerLink
import io.openflux.desktop.model.AccountKind
import io.openflux.desktop.model.ConnectionState
import io.openflux.desktop.model.ExitAddress
import io.openflux.desktop.model.InstalledChannel
import io.openflux.desktop.model.NodeMode
import io.openflux.desktop.model.NodeTransport
import io.openflux.desktop.model.ProfileSource
import io.openflux.desktop.model.SshTarget
import io.openflux.desktop.model.InstalledScript
import io.openflux.desktop.model.ScriptParam
import io.openflux.desktop.model.ScriptSettingsCodec
import io.openflux.desktop.model.TransportType
import io.openflux.desktop.model.YandexTelemost
import io.openflux.app.servers.NodeScript
import io.openflux.desktop.service.InMemoryScriptRepository
import io.openflux.desktop.service.ScriptRepository
import kotlin.io.encoding.Base64
import io.openflux.desktop.service.AppContainer
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NodeEditorModelTest {
    private val doc = "https://docs.yandex.ru/edit/d/" + "a".repeat(20)
    private val server = FakeServer("a.example")
    private val fake = FakeNodeService(server)
    private val conn = ScriptedConnection().apply { address = { ExitAddress.Known("a.example") } }
    /** Installed scripts with their package bytes, as the platform repositories keep them. */
    private class Scripts(private val inner: InMemoryScriptRepository = InMemoryScriptRepository()) : ScriptRepository by inner {
        val bytes = mutableMapOf<String, ByteArray>()
        override fun packageBytes(id: String) = bytes[id]?.let { it to ByteArray(0) }
    }
    private val scripts = Scripts()
    private val browser = FakeBrowser()
    private val c: AppContainer = testContainer(
        node = fake, connection = conn, scripts = scripts,
        accounts = testAccounts(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), browser = browser),
    )
    private val authorKey = "ab".repeat(32)

    private fun installScript(id: String, file: String = "$id.flux") {
        scripts.upsert(
            InstalledScript(
                id = id, name = "MTS Link", pubkeyHex = authorKey, fingerprint = "f", fileName = file,
                params = listOf(ScriptParam("room", "Комната", scope = "profile"), ScriptParam("speed", scope = "settings")),
            ),
        )
        scripts.bytes[id] = "flux-$id".encodeToByteArray()
    }
    private val link = ServerLink(c)
    private val id = "a.example:22:root"

    private var yandexCookies = ""
    private var mailruCookies = ""

    private suspend fun TestScope.editor(channel: String? = null): NodeEditorModel {
        link.connect(SshTarget("a.example", 22, "root", password = "pw", hostKey = "SHA256:a.example"))
        return NodeEditorModel(c, link, id, channel, this, NodeVerifier(c, now = { testScheduler.currentTime }), yandexCookies = { yandexCookies }, mailruCookies = { mailruCookies })
    }

    private fun installedNode(): InstalledChannel {
        val ch = InstalledChannel("of-x", "active", 8445, "ctx", listOf(NodeTransport("vyandex", doc)), "l4", "k".repeat(64))
        server.channels[ch.id] = ch
        return ch
    }

    @Test
    fun quickInstallMakesADirectNodeSavesItsProfileAndProvesIt() = runTest {
        val m = editor()
        m.install(); advanceUntilIdle()
        val made = server.channels.values.single()
        assertEquals(emptyList(), made.transports, "direct only")
        val p = c.profiles.profiles.value.single()
        assertEquals(ProfileSource.Node, p.source)
        assertEquals("Нода a.example", p.name)
        assertEquals(p.id, c.settings.settings.value.selectedProfileId)
        assertEquals(Dest.Node(id, made.id), m.done)
        assertNull(m.error)
        assertTrue(conn.state.value is ConnectionState.Connected, "the check connected through it")
    }

    @Test
    fun installCreatesTelemostAfterSignInAndUsesTheReturnedLink() = runTest {
        val conference = "https://telemost.yandex.ru/j/88936358186517"
        browser.onOpen = { address ->
            if (address == AccountKind.Yandex.signInUrl) {
                url = "https://disk.yandex.ru/client/disk"
                jar = mapOf("Session_id" to "test-session")
            }
        }
        browser.script = { """{"state":"done","url":"$conference?source=telemost"}""" }
        val m = editor()
        m.edit { it.copy(telemost = true) }

        m.install(); advanceUntilIdle()

        assertNull(m.error)
        assertEquals(listOf(AccountKind.Yandex.signInUrl, YandexTelemost.SITE), browser.opened.map { it.first })
        assertEquals(listOf(NodeTransport("telemost", conference)), server.channels.values.single().transports)
        assertTrue(c.profiles.profiles.value.single().carriers.any { it.type == TransportType.TELEMOST && it.value == conference })
        assertTrue(fake.cookiesSent.isEmpty())
    }

    @Test
    fun applyingTelemostCanBeCancelledAndRetried() = runTest {
        val ch = installedNode()
        val m = editor(ch.id)
        m.load(); advanceUntilIdle()
        browser.onOpen = { close() }
        m.edit { it.copy(telemost = true) }

        assertNull(m.applyProblem)
        m.apply(); advanceUntilIdle()

        assertEquals(listOf(AccountKind.Yandex.signInUrl), browser.opened.map { it.first })
        assertEquals(ch, server.channels.getValue(ch.id))
        assertTrue(m.draft.needsTelemostConference)
        assertNull(m.error)

        val conference = "https://telemost.yandex.ru/j/88936358186517"
        browser.onOpen = { address ->
            if (address == AccountKind.Yandex.signInUrl) {
                url = "https://disk.yandex.ru/client/disk"
                jar = mapOf("Session_id" to "test-session")
            }
        }
        browser.script = { """{"state":"done","url":"$conference"}""" }
        m.apply(); advanceUntilIdle()

        assertNull(m.error)
        assertEquals(listOf(NodeTransport("vyandex", doc), NodeTransport("telemost", conference)), server.channels.getValue(ch.id).transports)
        assertEquals(conference, m.draft.telemostLink)
        assertTrue(fake.cookiesSent.isEmpty())
    }

    /** Telemost and Avito go as they are (Avito's rooms made first); a script goes with this device's package. */
    @Test
    fun aNodeWithEveryKindOfTransport() = runTest {
        installScript("mtslink")
        val m = editor()
        m.edit {
            it.copy(
                telemost = true, telemostLink = "https://telemost.yandex.ru/j/88936358186517?x=1", avito = true,
                scripts = listOf(NodeScript("mtslink", "https://my.mts-link.ru/j/1", mapOf("speed" to "fast"))),
            )
        }
        m.install(); advanceUntilIdle()
        assertNull(m.error)
        val made = server.channels.values.single()
        assertEquals(listOf("telemost", "avito", "script"), made.transports.map { it.type })
        assertEquals("https://telemost.yandex.ru/j/88936358186517", made.transports[0].url)
        assertTrue(browser.opened.isEmpty(), "an existing conference is reused")
        assertEquals("avito-rooms", made.transports[1].url, "rooms made before the install")
        val s = made.transports[2]
        assertEquals("mtslink", s.script)
        assertEquals(authorKey, s.pubkey)
        assertEquals("flux-mtslink", Base64.decode(s.pkg).decodeToString(), "this device's package")
        assertEquals(mapOf("speed" to "fast", "room" to "https://my.mts-link.ru/j/1"), ScriptSettingsCodec.decode(s.params), "the primary value rides in the settings, as the app runs it")

        val p = c.profiles.profiles.value.single()
        val extra = p.extras.single { it.type == TransportType.SCRIPT }
        assertEquals("mtslink", extra.scriptId)
        assertEquals("https://my.mts-link.ru/j/1", extra.value)
        assertEquals(mapOf("speed" to "fast"), extra.settings)
        assertTrue(p.session)
        assertTrue(p.carriers.any { it.type == TransportType.TELEMOST } && p.carriers.any { it.type == TransportType.AVITO })
    }

    @Test
    fun aScriptThisDeviceCannotSendIsSaidBeforeInstalling() = runTest {
        installScript("bare", file = "bare.js")
        val m = editor()
        m.edit { it.copy(scripts = listOf(NodeScript("bare"))) }
        m.install(); advanceUntilIdle()
        assertTrue(m.error.orEmpty().contains("bare"), m.error)
        assertTrue(server.channels.isEmpty())

        m.edit { it.copy(scripts = listOf(NodeScript("gone"))) }
        m.install(); advanceUntilIdle()
        assertTrue(m.error.orEmpty().contains("не установлен"), m.error)
    }

    @Test
    fun anInstalledNodesScriptsAreReadBackAndKeptInItsProfile() = runTest {
        installScript("mtslink")
        val ch = InstalledChannel(
            "of-s", "active", 8445, "ctx",
            listOf(NodeTransport("mailru", "https://cloud.mail.ru/public/aa/bb"), NodeTransport("script", "v1", script = "mtslink", params = ScriptSettingsCodec.encode(mapOf("room" to "v1", "speed" to "slow")))),
            "l4", "k".repeat(64),
        )
        server.channels[ch.id] = ch
        val m = editor(ch.id)
        m.load(); advanceUntilIdle()
        assertEquals(listOf(NodeScript("mtslink", "v1", mapOf("room" to "v1", "speed" to "slow"))), m.draft.scripts)
        m.edit { it.copy(scripts = it.scripts.map { s -> s.copy(value = "v2") }) }
        assertEquals(1, m.changes)
        m.apply(); advanceUntilIdle()
        assertNull(m.error)
        val sent = server.channels.getValue("of-s").transports.single { it.type == "script" }
        assertEquals("v2", ScriptSettingsCodec.decode(sent.params)["room"], "the new value replaces the old one in the settings")
        m.connectHere(); advanceUntilIdle()
        val p = c.profiles.profiles.value.single()
        assertEquals(listOf("mtslink"), p.extras.filter { it.type == TransportType.SCRIPT }.map { it.scriptId })
    }

    @Test
    fun aPlanProblemIsShownAndNothingIsInstalled() = runTest {
        val m = editor()
        fake.failPlan = "на сервере нет systemd"
        m.install(); advanceUntilIdle()
        assertEquals("на сервере нет systemd", m.error)
        assertTrue(server.channels.isEmpty())
        assertTrue(c.profiles.profiles.value.isEmpty())
        assertNull(m.done)
    }

    @Test
    fun aWrongSudoPasswordIsSaidAtTheButton() = runTest {
        server.sudo = "password"; server.sudoPassword = "right"
        val m = editor()
        assertTrue(m.needsSudo)
        m.sudoInput = "wrong"
        m.install(); advanceUntilIdle()
        assertEquals("sudo не принял пароль", m.error)
        assertTrue(server.channels.isEmpty())
    }

    @Test
    fun aFailedCheckKeepsTheNodeAndOffersRemoval() = runTest {
        conn.address = { ExitAddress.Known("198.51.100.1") }
        val m = editor()
        m.install(); advanceUntilIdle()
        assertEquals("Запрос вышел с адреса 198.51.100.1, а не с адреса сервера", m.verifyFailed)
        assertEquals(1, server.channels.size)
        m.removeFailed(); advanceUntilIdle()
        assertTrue(server.channels.isEmpty())
        assertTrue(c.profiles.profiles.value.isEmpty())
    }

    @Test
    fun editingLoadsCountsAndDiscards() = runTest {
        installedNode()
        val m = editor("of-x")
        m.load(); advanceUntilIdle()
        assertEquals(true, m.draft.volga)
        m.edit { it.copy(mode = NodeMode.L3) }
        assertEquals(1, m.changes)
        m.discard()
        assertEquals(0, m.changes)
    }

    @Test
    fun applyChangesTheServerAndTheProfileHere() = runTest {
        installedNode()
        val m = editor("of-x")
        m.load(); advanceUntilIdle()
        val before = m.adopt()
        m.edit { it.copy(mode = NodeMode.L3, cups = true) }
        m.apply(); advanceUntilIdle()
        assertNull(m.error)
        val now = server.channels.getValue("of-x")
        assertEquals("l3", now.mode)
        assertEquals(listOf("vyandex", "cupsonline"), now.transports.map { it.type })
        val p = c.profiles.profiles.value.single()
        assertEquals(before.id, p.id, "the same profile, updated")
        assertTrue(p.carriers.any { it.type == TransportType.CUPSONLINE })
        assertEquals(0, m.changes)
    }

    @Test
    fun aFailedApplyKeepsTheDraft() = runTest {
        installedNode()
        val m = editor("of-x")
        m.load(); advanceUntilIdle()
        m.edit { it.copy(mode = NodeMode.L3) }
        fake.dropNext = true
        m.apply(); advanceUntilIdle()
        assertNotNull(m.error)
        assertEquals(1, m.changes)
        assertEquals("l4", server.channels.getValue("of-x").mode)
    }

    @Test
    fun aNewNameStaysOnThisDevice() = runTest {
        installedNode()
        val m = editor("of-x")
        m.load(); advanceUntilIdle()
        m.adopt()
        fake.log.clear()
        m.edit { it.copy(name = "Амстердам") }
        m.apply(); advanceUntilIdle()
        assertFalse(fake.log.any { it.endsWith("setTransports") })
        assertEquals("Амстердам", c.profiles.profiles.value.single().name)
        assertEquals(0, m.changes)
    }

    @Test
    fun removingDeletesTheNodeAndItsProfile() = runTest {
        installedNode()
        val m = editor("of-x")
        m.load(); advanceUntilIdle()
        m.adopt()
        var gone = false
        m.remove { gone = true }; advanceUntilIdle()
        assertTrue(gone)
        assertTrue(server.channels.isEmpty())
        assertTrue(c.profiles.profiles.value.isEmpty())
    }

    @Test
    fun theYandexSignInGoesToTheNode() = runTest {
        installedNode()
        val m = editor("of-x")
        m.load(); advanceUntilIdle()
        m.pushYandexSignIn(); advanceUntilIdle()
        assertEquals("Сначала войдите в Яндекс: Настройки → Сервисы", m.error)
        yandexCookies = "Session_id=s; yandex_login=ivan"
        m.pushYandexSignIn(); advanceUntilIdle()
        assertEquals(AccountKind.Yandex, m.signInConsent.asking?.kind, "the first sign-in for a node waits for the person's yes")
        assertEquals(emptyList(), fake.cookiesSent)
        m.signInConsent.accept(); advanceUntilIdle()
        assertEquals(listOf("Session_id=s; yandex_login=ivan"), fake.cookiesSent)
        assertNull(m.error)
        m.pushYandexSignIn(); advanceUntilIdle()
        assertNull(m.signInConsent.asking, "asked once per service")
        assertEquals(2, fake.cookiesSent.size)
    }

    @Test
    fun noYesNoSignInLeaves() = runTest {
        installedNode()
        val m = editor("of-x")
        m.load(); advanceUntilIdle()
        yandexCookies = "Session_id=s; yandex_login=ivan"
        m.pushYandexSignIn(); advanceUntilIdle()
        m.signInConsent.decline(); advanceUntilIdle()
        assertEquals(emptyList(), fake.cookiesSent)
        assertNull(m.signInConsent.asking)
        m.pushYandexSignIn(); advanceUntilIdle()
        assertEquals(AccountKind.Yandex, m.signInConsent.asking?.kind, "a no is asked again next time")
    }

    @Test
    fun theMailruSignInGoesToTheNode() = runTest {
        val ch = InstalledChannel("of-m", "active", 8446, "ctx", listOf(NodeTransport("mailru", "https://cloud.mail.ru/public/abcd/efgh")), "l4", "k".repeat(64))
        server.channels[ch.id] = ch
        val m = editor("of-m")
        m.load(); advanceUntilIdle()
        m.pushMailruSignIn(); advanceUntilIdle()
        assertEquals("Сначала войдите в Mail.ru: Настройки → Сервисы", m.error)
        mailruCookies = "Mpop=p; t=t"
        m.pushMailruSignIn(); advanceUntilIdle()
        assertEquals(AccountKind.Mailru, m.signInConsent.asking?.kind)
        m.signInConsent.accept(); advanceUntilIdle()
        assertEquals(listOf("Mpop=p; t=t"), fake.cookiesSent)
        assertNull(m.error)
    }

    @Test
    fun aDocumentMadeHereTakesItsSignInToANewNode() = runTest {
        val m = editor()
        m.createYandexDocument(); advanceUntilIdle()
        m.install(); advanceUntilIdle()
        assertEquals(emptyList(), fake.cookiesSent, "nothing installs before the yes")
        m.signInConsent.accept(); advanceUntilIdle()
        assertNull(m.error)
        assertEquals(listOf("Session_id=s; yandex_login=ivan"), fake.cookiesSent)
    }

    @Test
    fun selectedYandexTransportsShareOneAutomaticallyCreatedDocument() = runTest {
        val m = editor()
        m.edit { it.copy(volga = true, yandexDocs = true) }
        m.install(); advanceUntilIdle()

        assertEquals(doc, m.draft.yandexDoc)
        assertEquals(AccountKind.Yandex, m.signInConsent.asking?.kind)
        assertTrue(server.channels.isEmpty())
        m.signInConsent.accept(); advanceUntilIdle()

        assertEquals(listOf(NodeTransport("vyandex", doc), NodeTransport("yandex", doc)), server.channels.values.single().transports)
    }

    @Test
    fun aPartialInvitationContainsOnlyCheckedCarriersAndKeepsTheNodeContext() = runTest {
        val ch = installedNode().let { it.copy(transports = it.transports + NodeTransport("cupsonline", "rooms")) }
        server.channels[ch.id] = ch
        val model = editor(ch.id)
        model.load(); advanceUntilIdle()
        conn.onConnect = { profile, mode ->
            assertEquals(1, profile.carriers.size, "each check must use just one route")
            if (profile.transport == TransportType.CUPSONLINE) ConnectionState.Failed(profile, "комната недоступна")
            else ConnectionState.Connected(profile, mode!!, 0)
        }

        model.checkConnectionLink(); advanceUntilIdle()
        assertEquals(listOf("vyandex"), model.connectionLinkCheck?.passed?.map { it.type })
        model.deliverConnectionLink(share = false); advanceUntilIdle()

        val invitation = c.shareCodec.decode(c.platform.clipboardText()!!)
        assertEquals(listOf("vyandex"), invitation.transports.map { it.type })
        assertEquals(ch.context, invitation.context)
    }

    @Test
    fun telemostRetryAfterReopeningUsesTheSameRequestId() = runTest {
        browser.onOpen = { address ->
            if (address == AccountKind.Yandex.signInUrl) {
                url = "https://disk.yandex.ru/client/disk"
                jar = mapOf("Session_id" to "test-session")
            }
        }
        browser.script = { """{"state":"fail","error":"связь прервалась"}""" }
        val first = editor()
        first.edit { it.copy(telemost = true) }
        first.install(); advanceUntilIdle()
        val requestId = first.draft.telemostRequestId
        assertTrue(requestId.isNotBlank())
        assertTrue(server.channels.isEmpty())

        val restored = editor()
        assertEquals(requestId, restored.draft.telemostRequestId)
        assertTrue(restored.draft.needsTelemostConference)
        browser.script = { script ->
            assertTrue(requestId in script)
            """{"state":"done","url":"https://telemost.yandex.ru/j/88936358186517"}"""
        }
        restored.install(); advanceUntilIdle()
        assertNull(restored.error)
        assertEquals(listOf(NodeTransport("telemost", "https://telemost.yandex.ru/j/88936358186517")), server.channels.values.single().transports)
    }

    @Test
    fun theSignInGoesOnlyWithTheDocumentItMade() = runTest {
        installedNode()
        val m = editor("of-x")
        m.load(); advanceUntilIdle()
        m.createYandexDocument(); advanceUntilIdle()
        m.edit { it.copy(yandexDoc = "https://docs.yandex.ru/edit/d/" + "b".repeat(20)) }
        m.checkDocument(); advanceUntilIdle()
        m.apply(); advanceUntilIdle()
        assertNull(m.error)
        assertEquals(emptyList(), fake.cookiesSent, "another document goes without the sign-in made for the first")
    }

    @Test
    fun aNodeWithoutAProfileHereGetsOneFromTheServersKey() = runTest {
        installedNode()
        val m = editor("of-x")
        m.load(); advanceUntilIdle()
        assertNull(m.localProfile)
        val p = m.adopt()
        assertEquals(ProfileSource.Node, p.source)
        assertEquals(p, m.localProfile)
        assertEquals(p.id, m.adopt().id, "found again, not made twice")
    }
}
