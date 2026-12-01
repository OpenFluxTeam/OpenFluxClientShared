package io.openflux.app.servers

import androidx.compose.runtime.Stable
import io.openflux.desktop.model.AccountCookies
import io.openflux.desktop.model.AccountKind
import io.openflux.desktop.model.DocumentKind
import io.openflux.desktop.model.InstalledChannel
import io.openflux.desktop.model.NodeDocuments
import io.openflux.desktop.model.NodeWizardException
import io.openflux.desktop.model.TransportType
import io.openflux.desktop.service.AccountException
import io.openflux.desktop.service.AppContainer
import kotlinx.coroutines.CoroutineScope

/**
 * The node editor of a build that signs in to the services whose documents carry the tunnel (the desktop, Android):
 * it makes a node's documents with the saved account and hands the node that sign-in, after the person's yes.
 * The App Store build has none of this (io.openflux.app.shell.BuildExtras): it uses [NodeEditorModel] as it is.
 */
@Stable
class FullNodeEditorModel(
    container: AppContainer,
    link: ServerLink,
    serverId: String,
    channelId: String?,
    scope: CoroutineScope,
    verifier: NodeVerifier = NodeVerifier(container),
    private val yandexCookies: () -> String = {
        AccountCookies.header(container.accounts.validSession(AccountKind.Yandex)?.cookies.orEmpty())
    },
    private val mailruCookies: () -> String = {
        AccountCookies.header(container.accounts.validSession(AccountKind.Mailru)?.cookies.orEmpty())
    },
) : NodeEditorModel(container, link, serverId, channelId, scope, verifier) {
    /** The Yandex sign-in the document was made with, and that document: the sign-in goes to the node only with it. */
    private var pendingCookies = ""
    private var pendingCookiesDoc = ""

    /** The person's yes before a sign-in first leaves for a node; the screen shows its ask (SignInConsentDialog). */
    val signInConsent = SignInConsent(container.settings)

    /**
     * True when [cookies] are a sign-in the person has not yet agreed to hand nodes: the ask is then shown,
     * and [again] runs on a yes.
     */
    override fun needsConsent(cookies: String, again: () -> Unit): Boolean {
        val kind = signInKind(cookies) ?: return false
        if (signInConsent.given(kind)) return false
        signInConsent.withConsent(kind, again)
        return true
    }

    override fun signInSent(channel: String, cookies: String) {
        signInKind(cookies)?.let { recordNodeSignIn(container, serverId, channel, it) }
    }

    override fun signInDone() {
        pendingCookies = ""
    }

    /** Gives the node the Yandex sign-in saved in the app (Settings → Сервисы), for its Yandex document. */
    fun pushYandexSignIn() {
        val info = installed ?: return
        val cookies = yandexCookies()
        if (!NodeDocuments.signedIn(cookies)) { error = "Сначала войдите в Яндекс: Настройки → Сервисы"; return }
        if (info.transportTypes.none { it == TransportType.VYANDEX || it == TransportType.YANDEX }) {
            error = "У ноды нет транспорта Яндекса"
            return
        }
        if (needsConsent(cookies, ::pushYandexSignIn)) return
        run("Передаю вход в Яндекс ноде…") {
            installed = pushSignIn(info, cookies)
            recordNodeSignIn(container, serverId, info.id, AccountKind.Yandex)
            notice = "Вход в Яндекс передан ноде"
        }
    }

    /**
     * The sign-in to the node's document of its service, merged on the node without a restart (the channel's
     * other document keeps its sign-in). A wizard without pushSignIn (an older core here) sends it the old way.
     */
    private suspend fun pushSignIn(info: InstalledChannel, cookies: String): InstalledChannel = try {
        link.call(serverId) { pushSignIn(info.id, info.transports, sudo(), cookies) }
    } catch (e: NodeWizardException) {
        if (e.message?.contains("не поддерживается") != true) throw e
        link.call(serverId) { setTransports(info.id, info.transports, sudo(), cookies, null) }
    }

    /** Gives the node the Mail.ru sign-in saved in the app (Settings → Сервисы): Mail.ru opens its document only for a signed-in user. */
    fun pushMailruSignIn() {
        val info = installed ?: return
        val cookies = mailruCookies()
        if (!NodeDocuments.signedInMailru(cookies)) { error = "Сначала войдите в Mail.ru: Настройки → Сервисы"; return }
        if (info.transportTypes.none { it == TransportType.MAILRU }) {
            error = "У ноды нет транспорта Mail.ru"
            return
        }
        if (needsConsent(cookies, ::pushMailruSignIn)) return
        run("Передаю вход в Mail.ru ноде…") {
            installed = pushSignIn(info, cookies)
            recordNodeSignIn(container, serverId, info.id, AccountKind.Mailru)
            notice = "Вход в Mail.ru передан ноде"
        }
    }

    /** Makes the node's Yandex document in the built-in browser (signing in to Yandex there) and checks it. */
    fun createYandexDocument() = run("Открываю Яндекс во встроенном браузере…") {
        val doc = container.nodeWizard.createDocument(NodeDocuments.fileName(draft.name, host, container.platform.now())) { busyText = it }
        if (NodeDocuments.signedIn(doc.cookieHeader)) {
            pendingCookies = doc.cookieHeader
            pendingCookiesDoc = NodeDocuments.clean(doc.url) ?: doc.url
        }
        draft = draft.copy(yandexDoc = doc.url, volga = draft.volga || !draft.yandexDocs)
        checkDocumentNow(doc.url)
    }


    fun createMailruDocument() = run("Создаю документ в Облаке Mail.ru…") {
        val url = accountDocument { container.accounts.createDocument(AccountKind.Mailru, it) } ?: return@run
        draft = draft.copy(mailru = true, mailruLink = url)
    }

    fun createBoard() = run("Создаю доску в Яндексе…") {
        val url = accountDocument { container.accounts.createDocument(DocumentKind.YandexBoard, it) } ?: return@run
        draft = draft.copy(board = true, boardLink = url)
    }

    /** The node's Telemost conference: the Telemost page opens in the built-in browser and the person makes it there. */
    fun createTelemost() = run("Открываю Телемост во встроенном браузере…") {
        val url = accountDocument { container.accounts.createDocument(DocumentKind.TelemostConference, it) } ?: return@run
        draft = draft.copy(telemost = true, telemostLink = url)
    }

    private suspend fun accountDocument(make: suspend (String) -> String): String? = try {
        make(NodeDocuments.fileName(draft.name, host, container.platform.now()))
    } catch (e: AccountException) {
        if (e.cancelled) null else throw NodeWizardException(e.message ?: "Не получилось создать документ")
    }


    /**
     * The sign-in goes along with a Yandex document (only the one it made) or, failing that, with a Mail.ru
     * document: the app's saved Mail.ru account, since Mail.ru no longer opens a public document anonymously.
     */
    override fun cookiesFor(d: NodeDraft): String {
        if (d.needsYandexDoc && pendingCookiesDoc.isNotEmpty() && d.yandexDoc == pendingCookiesDoc) return pendingCookies
        return if (d.mailru && d.mailruLink.isNotBlank()) mailruCookies().takeIf(NodeDocuments::signedInMailru).orEmpty() else ""
    }

    /** Whose sign-in a Cookie header is, as the core routes it: Session_id is Yandex's, Mpop Mail.ru's. */
    private fun signInKind(cookies: String): AccountKind? = when {
        cookies.isEmpty() -> null
        NodeDocuments.signedIn(cookies) -> AccountKind.Yandex
        NodeDocuments.signedInMailru(cookies) -> AccountKind.Mailru
        else -> null
    }
}
