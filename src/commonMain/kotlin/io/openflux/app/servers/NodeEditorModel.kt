package io.openflux.app.servers

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.openflux.app.nav.Dest
import io.openflux.desktop.model.AccountCookies
import io.openflux.desktop.model.AccountKind
import io.openflux.desktop.model.ConnectionMode
import io.openflux.desktop.model.ConnectionState
import io.openflux.desktop.model.DocumentKind
import io.openflux.desktop.model.InstalledChannel
import io.openflux.desktop.model.NodeDocuments
import io.openflux.desktop.model.NodeWizardException
import io.openflux.desktop.model.Profile
import io.openflux.desktop.model.ProfileSource
import io.openflux.desktop.model.TransportType
import io.openflux.desktop.model.ExtraTransport
import io.openflux.desktop.model.NodeTransport
import io.openflux.desktop.model.NodeTransports
import io.openflux.desktop.model.ScriptSettingsCodec
import io.openflux.desktop.model.ShareConfig
import io.openflux.desktop.model.ShareTransport
import io.openflux.desktop.model.profile
import kotlin.io.encoding.Base64
import io.openflux.desktop.service.AccountException
import io.openflux.desktop.service.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid

/**
 * One node on a server, made or changed (spec 5.3): the same editor for both. A new node ([channelId] null) is
 * installed with [install] and then proven by connecting through it; an installed one is read with [load],
 * changed in a draft, and [apply] sends the change to the server (set-transports keeps its key, port and
 * context, so links handed out keep working) and updates its profile on this device.
 *
 * One action at a time; [busy] says what is running, [error] why the last one failed. The draft survives a
 * failure. The node's profile here is found by its key or made from the key the server gives ([adopt]).
 */
@Stable
class NodeEditorModel(
    private val container: AppContainer,
    private val link: ServerLink,
    val serverId: String,
    private val channelId: String?,
    private val scope: CoroutineScope,
    private val verifier: NodeVerifier = NodeVerifier(container),
    private val yandexCookies: () -> String = {
        AccountCookies.header(container.accounts.validSession(AccountKind.Yandex)?.cookies.orEmpty())
    },
    private val mailruCookies: () -> String = {
        AccountCookies.header(container.accounts.validSession(AccountKind.Mailru)?.cookies.orEmpty())
    },
) {
    @Serializable
    private data class SavedDraft(val draft: NodeDraft, val base: NodeDraft?)

    data class CarrierCheck(val carrier: ShareTransport, val passed: Boolean, val pingMs: Long?)

    data class ConnectionLinkCheck(val config: ShareConfig, val checks: List<CarrierCheck>, val checkedAt: Long) {
        val passed: List<ShareTransport> get() = checks.filter { it.passed }.map { it.carrier }
        val partial: Boolean get() = passed.size != config.transports.size
    }

    val creating: Boolean get() = channelId == null && installedId == null

    private var installedId: String? = channelId
    private val draftStoreKey = "node-draft:$serverId:${channelId.orEmpty()}"
    private val initialDraft = NodeDraft(name = defaultName(null))

    var installed by mutableStateOf<InstalledChannel?>(null)
        private set
    var original by mutableStateOf<NodeDraft?>(null)
        private set
    var draft by mutableStateOf(if (creating) restoreDraft(null) ?: initialDraft else initialDraft)
        private set

    private var busyText by mutableStateOf<String?>(null)
    /** What is running now, in one line; null when idle. */
    val busy: String? get() = verifier.stage ?: busyText
    var error by mutableStateOf<String?>(null)
        private set
    /** A short note of what just worked ("Применено"). */
    var notice by mutableStateOf<String?>(null)
        private set
    /** Why the new node's check failed; the node stays installed until the person decides. */
    var verifyFailed by mutableStateOf<String?>(null)
        private set
    var verified by mutableStateOf<NodeVerifier.Result?>(null)
        private set
    var connectionLinkCheck by mutableStateOf<ConnectionLinkCheck?>(null)
        private set
    var connectionLinkCheckPending by mutableStateOf(false)
        private set
    var checkingConnectionLink by mutableStateOf(false)
        private set
    var connectionLinkProgress by mutableStateOf<String?>(null)
        private set
    var preparingTransports by mutableStateOf(false)
        private set
    /** Set when a new node is installed and proven (or kept anyway): the screen becomes this node's. */
    var done by mutableStateOf<Dest.Node?>(null)
        private set
    /** Why the document check from this device was skipped (Yandex asked this device for a captcha). */
    var documentWarning by mutableStateOf<String?>(null)
        private set

    /** The sudo password typed on this screen; the login password is used when the server takes it. */
    var sudoInput by mutableStateOf("")
    val needsSudo: Boolean get() = link.needsSudo(serverId)

    /** The Yandex sign-in the document was made with, and that document: the sign-in goes to the node only with it. */
    private var pendingCookies = ""
    private var pendingCookiesDoc = ""
    private var candidate: Profile? = null
    private var job: Job? = null

    /** The person's yes before a sign-in first leaves for a node; the screen shows its ask (SignInConsentDialog). */
    val signInConsent = SignInConsent(container.settings)

    /**
     * True when [cookies] are a sign-in the person has not yet agreed to hand nodes: the ask is then shown,
     * and [again] runs on a yes.
     */
    private fun needsConsent(cookies: String, again: () -> Unit): Boolean {
        val kind = signInKind(cookies) ?: return false
        if (signInConsent.given(kind)) return false
        signInConsent.withConsent(kind, again)
        return true
    }

    private fun needsProvisionConsent(d: NodeDraft, again: () -> Unit): Boolean =
        signInsFor(d).any { needsConsent(it, again) }

    private val host: String get() = hostOf(serverId)
    /** The server's address, for the node's "address:port". */
    val serverHost: String get() = host

    val changes: Int get() = original?.let { draft.changes(it) } ?: 0
    /** Why "Применить" cannot run now; null when it can. */
    val applyProblem: String? get() = original?.let { draft.applyProblem(it) }
    val hasUnsaved: Boolean get() = if (creating) draft != initialDraft else changes > 0

    /** This node's profile on this device: the one with its key, or one dialing its address. */
    val localProfile: Profile?
        get() {
            val info = installed ?: return null
            val dials = setOf("$host:${info.port}", "[$host]:${info.port}")
            return container.profiles.profiles.value.firstOrNull { p ->
                (info.key.isNotEmpty() && p.secret == info.key) ||
                    (p.secret.isNotBlank() && p.carriers.any { it.type == TransportType.DIRECT && it.value.trim() in dials })
            }
        }

    fun edit(transform: (NodeDraft) -> NodeDraft) {
        if (job?.isActive == true || signInConsent.asking != null) return
        draft = transform(draft)
        error = null
        notice = null
    }

    fun discard() {
        draft = original ?: initialDraft
        forgetDraft()
        error = null
    }

    fun clearNotice() {
        notice = null
    }

    // ---- an installed node ----

    fun load() = run("Читаю ноду на сервере…") {
        val id = installedId ?: return@run
        val info = link.call(serverId, retry = true) { showChannel(id, sudo()) }
        installed = info
        connectionLinkCheck = null
        val o = NodeDraft.of(info, localProfile?.name ?: defaultName(id))
        draft = if (original == null) restoreDraft(o) ?: o else o
        original = o
    }

    fun apply() {
        if (job?.isActive == true || signInConsent.asking != null) return
        val o = original ?: return
        val d = draft
        if (!d.serverChanged(o)) {
            renameHere(d.name)
            original = o.copy(name = d.name)
            notice = "Сохранено"
            return
        }
        d.applyProblem(o)?.let { error = it; return }
        if (needsProvisionConsent(d, ::apply)) return
        run("Применяю на сервере…") {
            val id = installedId ?: return@run
            val ready = provisionTransports(d) ?: return@run
            if (needsProvisionConsent(ready, ::apply)) return@run
            val signIns = signInsFor(ready)
            val transports = withPackages(ready.toTransports())
            val now = link.call(serverId) { setTransports(id, transports, sudo(), signIns.firstOrNull().orEmpty(), ready.mode) }
            pendingCookies = ""
            installed = now
            connectionLinkCheck = null
            refreshProfile(now, ready.name)
            val fresh = NodeDraft.of(now, ready.name)
            original = fresh
            draft = fresh
            forgetDraft()
            forwardAdditionalSignIns(now, signIns)
            notice = "Применено"
            connectionLinkCheckPending = true
        }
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

    /** Deletes the node from the server, and its profile here (it would only fail to connect). */
    fun remove(onGone: () -> Unit) = run("Удаляю ноду с сервера…") {
        val id = installedId ?: return@run
        val local = localProfile
        link.call(serverId) { remove(id, sudo()) }
        local?.let { container.profiles.delete(it.id) }
        onGone()
    }

    /** This node's profile here, made from the server's key when there is none yet. */
    suspend fun adopt(): Profile {
        localProfile?.let { return it }
        val info = installed ?: throw NodeWizardException("Нода ещё не прочитана")
        if (info.key.isEmpty()) throw NodeWizardException("Сервер не отдал ключ ноды: откройте сервер заново")
        val name = draft.name.trim().ifEmpty { defaultName(info.id) }
        val text = link.call(serverId) { channelShareLink(name, info.key, host, info.port, info.transports, info.context) }
        val made = Profile.fromShare(container.shareCodec.decode(text), container.profiles.newId(), container.platform.now(), ProfileSource.Node)
            .copy(icon = "ic_terminal", name = name)
            .withScripts(info.transports)
        container.profiles.upsert(made)
        return made
    }

    /** Connects this device through the node. */
    fun connectHere() = run("Подключаюсь через ноду…") {
        val p = adopt()
        io.openflux.app.shell.connectAsClient(container, p)
        notice = "Подключаюсь через «${p.name}»"
    }

    fun checkConnectionLink() = run("Готовлю проверку транспортов…") {
        connectionLinkCheckPending = false
        if (hasUnsaved) return@run
        connectionLinkCheck = null
        val profile = adopt()
        val config = profile.toShare().getOrElse { throw NodeWizardException("Из этой ноды нельзя собрать ссылку для подключения") }
        val addresses = link.call(serverId) { resolve(host) }
        val connection = container.connection
        val state = connection.state.value
        val previous = (state as? ConnectionState.Connected)?.takeIf { it.mode == ConnectionMode.Client }?.profile
        if (state !is ConnectionState.Idle && state !is ConnectionState.Failed && previous?.id != profile.id) {
            throw NodeWizardException("Отключите текущее подключение, чтобы проверить эту ноду")
        }
        val carriers = config.transports.filterNot { it.type == TransportType.DIRECT.cliName }
            .ifEmpty { config.transports }
        checkingConnectionLink = true
        val checks = mutableListOf<CarrierCheck>()
        try {
            for ((index, carrier) in carriers.withIndex()) {
                val type = TransportType.fromCli(carrier.type) ?: continue
                val isolated = Profile.fromShare(
                    config.copy(transports = listOf(carrier)), "${profile.id}-verify-$index", profile.createdAt, profile.source,
                )
                connectionLinkProgress = "Проверяю ${type.shortLabel} · ${index + 1} из ${carriers.size}"
                val result = try {
                    verifier.verify(isolated, addresses, type, isolatedCarrier = true)
                    val ping = connection.traffic.value.transports.firstOrNull { it.name == type.cliName }?.pingMs?.takeIf { it >= 0 }
                    CarrierCheck(carrier, true, ping)
                } catch (_: NodeWizardException) {
                    CarrierCheck(carrier, false, null)
                } finally {
                    if (connection.state.value.profile?.id == isolated.id) connection.disconnect()
                }
                checks += result
            }
            connectionLinkCheck = ConnectionLinkCheck(config.copy(transports = carriers), checks.toList(), container.platform.now())
        } finally {
            checkingConnectionLink = false
            connectionLinkProgress = null
            if (previous != null && connection.state.value.profile?.id != previous.id) {
                connection.connect(previous, ConnectionMode.Client)
            }
        }
    }

    fun deliverConnectionLink(share: Boolean) = run("Готовлю ссылку для подключения…") {
        if (hasUnsaved) return@run
        val proof = connectionLinkCheck ?: return@run
        val passed = proof.passed.takeIf { it.isNotEmpty() } ?: return@run
        if (proof.partial && proof.config.negotiate && proof.config.context.isBlank()) {
            throw NodeWizardException("У ноды нет контекста для частичной ссылки. Обновите состояние ноды и повторите проверку.")
        }
        val text = container.shareCodec.encode(proof.config.copy(transports = passed))
        if (!share || !container.platform.shareText(text)) {
            container.platform.setClipboardText(text)
            notice = "Ссылка для подключения скопирована"
        }
    }

    // ---- a new node ----

    fun install() {
        if (job?.isActive == true || signInConsent.asking != null) return
        draft.problem()?.let { error = it; return }
        if (needsProvisionConsent(draft, ::install)) return
        run("Готовлю ноду…") {
            val ready = provisionTransports(draft) ?: return@run
            if (needsProvisionConsent(ready, ::install)) return@run
            val signIns = signInsFor(ready)
            val transports = withPackages(ready.toTransports())
            val ch = link.call(serverId) { newChannel() }
            busyText = "Спрашиваю сервер, что изменится…"
            val plan = link.call(serverId, retry = true) { plan(ch.id, transports, signIns.isNotEmpty(), ready.autoUpdate, ready.mode) }
            busyText = "Устанавливаю ноду: ядро, настройки, запуск…"
            val signIn = signIns.firstOrNull().orEmpty()
            link.call(serverId) { apply(ch, transports, plan.port, ready.autoUpdate, sudo(), signIn, ready.mode) }
            signInKind(signIn)?.let { recordNodeSignIn(container, serverId, ch.id, it) }
            pendingCookies = ""
            installedId = ch.id
            val name = ready.name.trim().ifEmpty { defaultName(ch.id) }
            forgetDraft()
            val info = link.call(serverId) { showChannel(ch.id, sudo()) }
            installed = info
            original = ready
            val text = link.call(serverId) { shareLink(name, ch.key, host, plan.port, transports) }
            val p = Profile.fromShare(container.shareCodec.decode(text), container.profiles.newId(), container.platform.now(), ProfileSource.Node)
                .copy(icon = "ic_terminal", name = name)
                .withScripts(transports)
            container.profiles.upsert(p)
            container.settings.update { it.copy(selectedProfileId = p.id) }
            candidate = p
            forwardAdditionalSignIns(info, signIns)
            prove(p)
        }
    }

    fun retryVerify() {
        val p = candidate ?: return
        run("Проверяю ноду…") { prove(p) }
    }

    fun stopWaiting() {
        if (checkingConnectionLink) job?.cancel() else verifier.stopWaiting()
    }

    fun cancelPreparation() {
        if (preparingTransports) job?.cancel()
    }

    /** Keeps the new node though the check did not pass. */
    fun keepAnyway() {
        val id = installedId ?: return
        verifyFailed = null
        done = Dest.Node(serverId, id)
    }

    /** Removes the new node whose check failed, and its profile. */
    fun removeFailed() = run("Удаляю ноду с сервера…") {
        val id = installedId ?: return@run
        link.call(serverId) { remove(id, sudo()) }
        candidate?.let { container.profiles.delete(it.id) }
        candidate = null
        installedId = null
        verifyFailed = null
    }

    private suspend fun prove(p: Profile) {
        verifyFailed = null
        try {
            val addresses = link.call(serverId) { resolve(host) }
            verified = verifier.verify(p, addresses, primary = null)
            done = Dest.Node(serverId, installedId ?: return)
            connectionLinkCheckPending = true
        } catch (e: NodeWizardException) {
            verifyFailed = e.message ?: "Проверка не прошла"
        }
    }

    // ---- documents ----

    /** Makes the node's Yandex document in the built-in browser (signing in to Yandex there) and checks it. */
    fun createYandexDocument() = run("Открываю Яндекс во встроенном браузере…") {
        try {
            createYandexDocumentNow()
        } catch (e: AccountException) {
            if (!e.cancelled) throw e
        }
    }

    private suspend fun createYandexDocumentNow() {
        val doc = container.nodeWizard.createDocument(NodeDocuments.fileName(draft.name, host, container.platform.now())) { busyText = it }
        if (NodeDocuments.signedIn(doc.cookieHeader)) {
            pendingCookies = doc.cookieHeader
            pendingCookiesDoc = NodeDocuments.clean(doc.url) ?: doc.url
        }
        draft = draft.copy(yandexDoc = doc.url, volga = draft.volga || !draft.yandexDocs)
        rememberDraft()
        checkDocumentNow(doc.url)
    }

    /** Checks a pasted Yandex document the way the node will open it. */
    fun checkDocument() = run("Проверяю документ…") { checkDocumentNow(draft.yandexDoc) }

    private suspend fun checkDocumentNow(url: String) {
        val clean = NodeDocuments.clean(url) ?: throw NodeWizardException("Нужна ссылка на документ Яндекса вида https://docs.yandex.ru/edit/d/…")
        draft = draft.copy(yandexDoc = clean)
        documentWarning = try {
            container.nodeWizard.checkDocument(clean)
            null
        } catch (e: NodeWizardException) {
            if (!e.captcha) throw e
            "Яндекс попросил проверку у этого устройства: документ проверит сама нода"
        }
    }

    fun createMailruDocument() = run("Создаю документ в Облаке Mail.ru…") {
        val url = accountDocument { container.accounts.createDocument(AccountKind.Mailru, it) } ?: return@run
        draft = draft.copy(mailru = true, mailruLink = url)
    }

    fun createBoard() = run("Создаю доску в Яндексе…") {
        val url = accountDocument { container.accounts.createDocument(DocumentKind.YandexBoard, it) } ?: return@run
        draft = draft.copy(board = true, boardLink = url)
    }

    fun createTelemost() = run("Создаю конференцию Телемоста…") {
        val url = createTelemostLink() ?: return@run
        draft = draft.copy(telemost = true, telemostLink = url, telemostRequestId = "")
        rememberDraft()
    }

    private suspend fun createTelemostLink(): String? {
        val requestId = draft.telemostRequestId.ifEmpty { Uuid.random().toString() }
        draft = draft.copy(telemostRequestId = requestId)
        rememberDraft()
        return accountDocument { container.accounts.createDocument(DocumentKind.TelemostConference, requestId) }
    }

    /** New Avito Code rooms now (made by the server, as on applying), so their code can be seen, copied or kept. */
    fun createAvitoRooms() = run("Создаю комнаты Avito…") {
        val rooms = link.call(serverId) { this.createAvitoRooms() }
        draft = draft.copy(avito = true, avitoRooms = rooms)
    }

    /** New cups.online rooms now, the same way. */
    fun createCupsRooms() = run("Создаю комнаты cups.online…") {
        val rooms = link.call(serverId) { this.createCupsRooms() }
        draft = draft.copy(cups = true, cupsRooms = rooms)
    }

    private suspend fun accountDocument(make: suspend (String) -> String): String? = try {
        make(NodeDocuments.fileName(draft.name, host, container.platform.now()))
    } catch (e: AccountException) {
        if (e.cancelled) null else throw NodeWizardException(e.message ?: "Не получилось создать документ")
    }

    // ---- helpers ----

    private fun sudo(): String {
        if (sudoInput.isNotEmpty()) link.setSudo(serverId, sudoInput)
        val s = link.sudo(serverId)
        if (needsSudo && s.isEmpty()) throw NodeWizardException("Введите пароль sudo", sudo = true)
        return s
    }

    private suspend fun provisionTransports(d: NodeDraft): NodeDraft? {
        if (!d.needsProvisioning) return d
        preparingTransports = true
        try {
            return createMissingTransports(d)
        } finally {
            preparingTransports = false
        }
    }

    private suspend fun createMissingTransports(d: NodeDraft): NodeDraft? {
        rememberDraft()
        var r = d
        if (r.needsNewYandexDoc) {
            busyText = "Создаю общий документ Яндекса…"
            try {
                createYandexDocumentNow()
            } catch (e: AccountException) {
                if (e.cancelled) return null
                throw e
            }
            r = r.copy(yandexDoc = draft.yandexDoc)
        }
        if (r.needsMailruDocument) {
            busyText = "Создаю документ в Облаке Mail.ru…"
            val url = accountDocument { container.accounts.createDocument(DocumentKind.MailruDocument, it) } ?: return null
            r = r.copy(mailruLink = url)
            draft = draft.copy(mailruLink = url)
            rememberDraft()
        }
        if (r.needsBoard) {
            busyText = "Создаю доску в Яндексе…"
            val url = accountDocument { container.accounts.createDocument(DocumentKind.YandexBoard, it) } ?: return null
            r = r.copy(boardLink = url)
            draft = draft.copy(boardLink = url)
            rememberDraft()
        }
        if (r.needsTelemostConference) {
            busyText = "Создаю конференцию Телемоста…"
            val url = createTelemostLink() ?: return null
            r = r.copy(telemostLink = url, telemostRequestId = "")
            draft = draft.copy(telemostLink = url, telemostRequestId = "")
            rememberDraft()
        }
        if (r.cups && r.cupsRooms.isEmpty()) {
            busyText = "Создаю комнаты cups.online…"
            val rooms = link.call(serverId) { this.createCupsRooms() }
            r = r.copy(cupsRooms = rooms)
            draft = draft.copy(cupsRooms = rooms)
            rememberDraft()
        }
        if (r.avito && r.avitoRooms.isEmpty()) {
            busyText = "Создаю комнаты Avito…"
            val rooms = link.call(serverId) { this.createAvitoRooms() }
            r = r.copy(avitoRooms = rooms)
            draft = draft.copy(avitoRooms = rooms)
            rememberDraft()
        }
        return r
    }

    private fun restoreDraft(base: NodeDraft?): NodeDraft? {
        val text = container.platform.loadSecret(draftStoreKey) ?: return null
        val saved = runCatching { Json.decodeFromString<SavedDraft>(text) }.getOrNull() ?: return null
        if ((base == null) != (saved.base == null)) return null
        if (base != null && saved.base?.serverChanged(base) == true) return null
        return saved.draft
    }

    private fun rememberDraft() {
        if (container.platform.secretStoreSupported) {
            container.platform.saveSecret(draftStoreKey, Json.encodeToString(SavedDraft(draft, original)))
        }
    }

    private fun forgetDraft() {
        if (container.platform.secretStoreSupported) container.platform.deleteSecret(draftStoreKey)
    }

    /**
     * The JS transports as the node gets them: this device's package (it goes to the server each time, so the node
     * runs the version the app has), the author's key, and the primary parameter folded into the settings line the
     * way the app runs it (CoreConfig).
     */
    private fun withPackages(ts: List<NodeTransport>): List<NodeTransport> = ts.map { t ->
        if (t.type != TransportType.SCRIPT.cliName) return@map t
        val installed = container.scripts.byId(t.script)?.takeIf(NodeTransports::nodeCanRun)
            ?: throw NodeWizardException("JS-транспорт ${t.script} не установлен на этом устройстве как подписанный пакет .flux")
        val bytes = container.scripts.packageBytes(t.script)?.first
            ?: throw NodeWizardException("Пакет JS-транспорта ${installed.name.ifBlank { t.script }} не читается: переустановите его")
        val settings = ScriptSettingsCodec.decode(t.params) + (installed.primaryParam?.key?.let { mapOf(it to t.url) } ?: emptyMap())
        t.copy(
            pubkey = installed.pubkeyHex,
            pkg = Base64.encode(bytes),
            params = if (settings.isEmpty()) "" else ScriptSettingsCodec.encode(settings),
        )
    }

    /** The link cannot carry a JS transport: the node's profile gets them here, as the node runs them. */
    private fun Profile.withScripts(ts: List<NodeTransport>): Profile {
        val scripts = ts.filter { it.type == TransportType.SCRIPT.cliName && it.script.isNotEmpty() }
        if (scripts.isEmpty()) return this
        val installed = scripts.associate { it.script to container.scripts.byId(it.script) }
        val extras = scripts.map { t ->
            val primary = installed[t.script]?.primaryParam?.key
            ExtraTransport(
                TransportType.SCRIPT, t.url, priority = SCRIPT_PRIORITY, scriptId = t.script,
                settings = ScriptSettingsCodec.decode(t.params).filterKeys { it != primary },
            )
        }
        return copy(session = true, extras = this.extras.filterNot { it.type == TransportType.SCRIPT } + extras)
    }

    /**
     * The sign-in goes along with a Yandex document (only the one it made) or, failing that, with a Mail.ru
     * document: the app's saved Mail.ru account, since Mail.ru no longer opens a public document anonymously.
     */
    private fun signInsFor(d: NodeDraft): List<String> = buildList {
        if (d.needsYandexDoc && pendingCookies.isNotEmpty() && d.yandexDoc == pendingCookiesDoc) add(pendingCookies)
        if (d.mailru && d.mailruLink.isNotBlank()) {
            mailruCookies().takeIf(NodeDocuments::signedInMailru)?.let(::add)
        }
    }

    private suspend fun forwardAdditionalSignIns(info: InstalledChannel, signIns: List<String>) {
        for (cookies in signIns.drop(1)) {
            // This call merges a provider's sign-in into the existing cookie store.
            link.call(serverId) { pushSignIn(info.id, info.transports, sudo(), cookies) }
            signInKind(cookies)?.let { recordNodeSignIn(container, serverId, info.id, it) }
        }
    }

    /** Whose sign-in a Cookie header is, as the core routes it: Session_id is Yandex's, Mpop Mail.ru's. */
    private fun signInKind(cookies: String): AccountKind? = when {
        cookies.isEmpty() -> null
        NodeDocuments.signedIn(cookies) -> AccountKind.Yandex
        NodeDocuments.signedInMailru(cookies) -> AccountKind.Mailru
        else -> null
    }

    private fun renameHere(name: String) {
        val p = localProfile ?: return
        if (name.isNotBlank() && p.name != name.trim()) container.profiles.upsert(p.copy(name = name.trim()))
    }

    private suspend fun refreshProfile(now: InstalledChannel, name: String) {
        val p = localProfile ?: return
        val key = now.key.ifEmpty { p.secret }
        val text = link.call(serverId) { channelShareLink(name.trim().ifEmpty { p.name }, key, host, now.port, now.transports, now.context) }
        val fresh = Profile.fromShare(container.shareCodec.decode(text), p.id, p.createdAt, p.source)
            .copy(icon = p.icon, name = name.trim().ifEmpty { p.name })
            .withScripts(now.transports)
        container.profiles.upsert(fresh)
    }

    private fun defaultName(id: String?): String {
        val base = "Нода $host"
        val taken = container.profiles.profiles.value.any { it.name == base }
        return if (taken && id != null) "$base · $id" else base
    }

    private fun hostOf(id: String): String =
        container.settings.settings.value.knownServers.firstOrNull { serverIdOf(it) == id }?.host ?: id.substringBefore(':')

    private fun run(message: String, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        busyText = message
        error = null
        notice = null
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: NodeWizardException) {
                error = if (e.sudo && e.message != "Введите пароль sudo") "sudo не принял пароль" else e.message
            } catch (e: Exception) {
                error = e.message ?: "Не получилось"
            } finally {
                busyText = null
            }
        }
    }

    private companion object {
        /** The node's priority for its JS transports (provision.transportPriority). */
        const val SCRIPT_PRIORITY = 60
    }
}
