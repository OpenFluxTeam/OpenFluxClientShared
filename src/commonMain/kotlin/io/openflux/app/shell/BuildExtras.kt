package io.openflux.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import io.openflux.app.home.FullAccountBanner
import io.openflux.app.home.FullPushSignInRows
import io.openflux.app.home.HomeModel
import io.openflux.app.home.fullAccountAlert
import io.openflux.app.profiles.FullMakeDocumentAction
import io.openflux.app.profiles.ProfileEditorModel
import io.openflux.app.servers.FullNodeDocumentAction
import io.openflux.app.servers.FullNodeEditorModel
import io.openflux.app.servers.FullNodeMailru
import io.openflux.app.servers.FullNodeSignInConsent
import io.openflux.app.servers.FullNodeSignInMenu
import io.openflux.app.servers.NodeDraft
import io.openflux.app.servers.NodeEditorModel
import io.openflux.app.servers.ServerLink
import io.openflux.app.servers.nodeSignInKeeper
import io.openflux.app.settings.FullServicesPage
import io.openflux.desktop.model.ConnectionState
import io.openflux.desktop.model.InstalledChannel
import io.openflux.desktop.model.TransportType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.navigation3.runtime.NavEntry
import io.openflux.app.account.AccountScreen
import io.openflux.app.account.SignInScreen
import io.openflux.app.add.AddKeyModel
import io.openflux.app.add.KeyResult
import io.openflux.app.add.NOTHING_TO_SHARE_WITH_SERVICE
import io.openflux.app.add.ServiceKeyField
import io.openflux.app.add.ServiceKeyPreview
import io.openflux.app.add.serviceKeyButton
import io.openflux.app.components.Banner
import io.openflux.app.components.Tone
import io.openflux.app.home.HomeBanner
import io.openflux.app.home.ServiceGoneLinkBanner
import io.openflux.app.home.ServiceStartNotice
import io.openflux.app.home.ServiceStartRows
import io.openflux.app.home.ServiceSubscriptionBanner
import io.openflux.app.home.ServiceSubscriptionGroupRow
import io.openflux.app.home.SubLook
import io.openflux.app.home.look
import io.openflux.app.home.serviceSubscriptionState
import io.openflux.app.nav.AppNavigator
import io.openflux.app.nav.Dest
import io.openflux.app.nav.ListDetail
import io.openflux.app.nav.Section
import io.openflux.app.nav.destEntry
import io.openflux.app.settings.FullAboutControls
import io.openflux.app.settings.FullAboutReleaseRow
import io.openflux.app.settings.FullAboutVersionRow
import io.openflux.app.settings.FullCoreFile
import io.openflux.app.settings.FullExperimentalPage
import io.openflux.app.settings.ScriptsScreen
import io.openflux.desktop.model.Profile
import io.openflux.desktop.model.SubscriptionState
import io.openflux.desktop.service.AppContainer

/**
 * What the desktop and Android builds have and the App Store build does not: the OpenFlux service (account,
 * subscription, the bot's links, buying), the catalogue of JS transports, the app's own updates, developer mode.
 *
 * The rest of the interface reaches all of it only through [buildExtras]. Where that is null (iOS) nothing refers
 * to this code, so the compiler leaves it and its texts out of the binary: an App Store app must not carry a paid
 * service's screens, a way to load code or a hidden mode, even unreachable (App Store 3.1.1, 2.5.2, 5.6).
 * There is no switch at run time: a build either has these or does not. The services behind these screens come
 * the same way: io.openflux.desktop.service.ServiceExtras.
 */
interface BuildExtras {
    // The shell.

    /** The screen of a destination only a full build has; null for any other. */
    fun entry(dest: Dest, navigator: AppNavigator): NavEntry<Dest>?

    /** What runs while the app is open: the app's own updates, and the script transports' with [experimental] on. */
    @Composable fun Background(container: AppContainer, experimental: Boolean)

    /** A new release of the app, in one line. */
    @Composable fun UpdateBanner()

    /** "Аккаунт OpenFlux" of the ＋ menu. */
    fun openAccount(container: AppContainer, navigator: AppNavigator)

    // "Ключ, ссылка или файл".

    /** Reads what was typed as the service's key or link, or a profile link. */
    fun readKey(m: AddKeyModel, text: String)

    /** Adds what the service gave; where to go after, or null. */
    fun addKey(m: AddKeyModel, r: KeyResult): Dest?

    @Composable fun KeyField(m: AddKeyModel)

    /** The button's words for what the service gave; null: the usual ones. */
    fun keyButton(r: KeyResult): String?

    @Composable fun KeyPreview(r: KeyResult)

    /** "Поделиться" with nothing to share. */
    val nothingToShare: String

    // Profiles.

    /** Over a profile the subscription brought. */
    @Composable fun ManagedBanner(withLink: Boolean)

    val managedShareRefusal: String

    /** Over a JS transport in the editor while the experimental features are off. */
    val experimentalOffNote: String

    // Home.

    /** The start panel's first word when the service has one: true when it took the panel. */
    @Composable fun StartNotice(): Boolean

    /** The start panel's ways in through the service. */
    @Composable fun StartRows()

    @Composable fun subscriptionState(): SubscriptionState?

    fun subscriptionLook(s: SubscriptionState, nowMillis: Long, offsetSeconds: Int): SubLook

    @Composable fun SubscriptionBanner(b: HomeBanner.Subscription)

    /** A connection from the bot that the bot no longer serves. */
    @Composable fun GoneLinkBanner(chosen: Profile)

    /** The subscription's own row above its locations. */
    @Composable fun SubscriptionGroupRow()

    // Settings.

    /** What the account's row is called where there is no sign-in. */
    val accountRowTitle: String

    @Composable fun ExperimentalPage()

    /** "Ядро" on the desktop: which file of the core runs. */
    @Composable fun CoreFile()

    /** "О программе": the version (ten taps turn developer mode on), the last release, the updates' controls. */
    @Composable fun AboutVersionRow()

    @Composable fun AboutReleaseRow()

    @Composable fun AboutControls()

    // The services whose documents carry the tunnel (Яндекс, Mail.ru): signing in to them in the built-in browser,
    // keeping the session, making documents with it and handing it to the person's own nodes. The App Store build
    // does none of it: it opens a document as anyone with its link does and never holds a session of a service.

    /** The built-in browser's pages over the app: a service's check, its sign-in, a JS transport's settings. */
    @Composable fun BrowserOverlays()

    /** While the app runs, nodes that got a sign-in from it get it again when it changes or they say it expired. */
    @Composable fun KeepNodeSignIns(container: AppContainer, link: ServerLink)

    /** Home: the service of [profile] whose saved sign-in stopped working. */
    @Composable fun accountAlert(m: HomeModel, profile: Profile): HomeBanner?

    @Composable fun AccountBanner(b: HomeBanner.Account)

    /** Home's «Сведения»: handing the connected node a saved sign-in. */
    @Composable fun PushSignInRows(m: HomeModel, p: Profile, state: ConnectionState)

    /** Settings → Сервисы. */
    @Composable fun ServicesPage()

    /** The profile editor: making the document a transport of [type] needs, with the service's account. */
    @Composable fun MakeDocumentAction(m: ProfileEditorModel, index: Int, type: TransportType)

    /** The node editor that makes documents and hands sign-ins. */
    fun nodeEditor(container: AppContainer, link: ServerLink, serverId: String, channelId: String?, scope: CoroutineScope): NodeEditorModel

    @Composable fun NodeSignInMenu(m: NodeEditorModel, info: InstalledChannel, close: () -> Unit)

    /** "Создать …" under the link of a node's document transport of [type]. */
    @Composable fun NodeDocumentAction(m: NodeEditorModel, type: TransportType, editable: Boolean)

    @Composable fun NodeMailru(m: NodeEditorModel, d: NodeDraft, editable: Boolean)

    @Composable fun NodeSignInConsent(m: NodeEditorModel)

    /** "Поделиться" where the system has no share sheet (the desktop): the common messengers and mail. */
    @Composable fun MessengerShare(link: String)
}

/** The full build's extras; null in a build without them. */
expect val buildExtras: BuildExtras?

/** Everything [BuildExtras] promises. Named only by the builds that have it (the `actual` of [buildExtras]). */
object FullBuildExtras : BuildExtras {
    override fun entry(dest: Dest, navigator: AppNavigator): NavEntry<Dest>? = when (dest) {
        Dest.Auth -> destEntry(dest) { SignInScreen() }
        Dest.Account -> destEntry(dest, ListDetail.detail(Section.Settings)) { AccountScreen() }
        Dest.Scripts -> destEntry(dest) { ScriptsScreen() }
        else -> null
    }

    @Composable
    override fun Background(container: AppContainer, experimental: Boolean) {
        LaunchedEffect(Unit) { container.updates.start() }
        LaunchedEffect(experimental) { if (experimental) runCatching { container.scriptUpdater.autoCheck() } }
    }

    @Composable override fun UpdateBanner() = UpdateLine()

    override fun openAccount(container: AppContainer, navigator: AppNavigator) {
        val signedIn = container.bot.state.value.session != null
        navigator.open(if (signedIn) Dest.Account else Dest.Auth)
    }

    override fun readKey(m: AddKeyModel, text: String) = m.readServiceKey(text)
    override fun addKey(m: AddKeyModel, r: KeyResult): Dest? = m.addServiceKey(r)
    @Composable override fun KeyField(m: AddKeyModel) = ServiceKeyField(m)
    override fun keyButton(r: KeyResult): String? = serviceKeyButton(r)
    @Composable override fun KeyPreview(r: KeyResult) = ServiceKeyPreview(r)
    override val nothingToShare: String get() = NOTHING_TO_SHARE_WITH_SERVICE

    @Composable
    override fun ManagedBanner(withLink: Boolean) {
        val navigator = LocalNavigator.current
        if (withLink) Banner("Приходит с подпиской, менять его нельзя", Tone.Info, action = "Подписка", onAction = { navigator.open(Dest.Account) })
        else Banner("Приходит с подпиской, менять его нельзя", Tone.Info)
    }

    override val managedShareRefusal: String get() = "Локациями подписки делиться нельзя"
    override val experimentalOffNote: String get() = "Экспериментальные функции выключены: с этим транспортом профиль не подключится."

    @Composable override fun StartNotice(): Boolean = ServiceStartNotice()
    @Composable override fun StartRows() = ServiceStartRows()
    @Composable override fun subscriptionState(): SubscriptionState? = serviceSubscriptionState()
    override fun subscriptionLook(s: SubscriptionState, nowMillis: Long, offsetSeconds: Int): SubLook = s.look(nowMillis, offsetSeconds)
    @Composable override fun SubscriptionBanner(b: HomeBanner.Subscription) = ServiceSubscriptionBanner(b)
    @Composable override fun GoneLinkBanner(chosen: Profile) = ServiceGoneLinkBanner(chosen)
    @Composable override fun SubscriptionGroupRow() = ServiceSubscriptionGroupRow()

    override val accountRowTitle: String get() = "Подключения OpenFlux"
    @Composable override fun ExperimentalPage() = FullExperimentalPage()
    @Composable override fun CoreFile() = FullCoreFile()
    @Composable override fun AboutVersionRow() = FullAboutVersionRow()
    @Composable override fun AboutReleaseRow() = FullAboutReleaseRow()
    @Composable override fun AboutControls() = FullAboutControls()

    @Composable
    override fun BrowserOverlays() {
        CaptchaOverlay()
        SignInOverlay()
        ScriptSettingsOverlay()
    }

    @Composable
    override fun KeepNodeSignIns(container: AppContainer, link: ServerLink) {
        val keeper = remember(link) { nodeSignInKeeper(container, link) }
        LaunchedEffect(keeper) {
            // Off the frame clock: its waits are real minutes, also under a UI test.
            withContext(Dispatchers.Default) { keeper.run(container.accounts.sessions) }
        }
    }

    @Composable override fun accountAlert(m: HomeModel, profile: Profile): HomeBanner? = fullAccountAlert(m, profile)
    @Composable override fun AccountBanner(b: HomeBanner.Account) = FullAccountBanner(b)
    @Composable override fun PushSignInRows(m: HomeModel, p: Profile, state: ConnectionState) = FullPushSignInRows(m, p, state)
    @Composable override fun ServicesPage() = FullServicesPage()
    @Composable override fun MakeDocumentAction(m: ProfileEditorModel, index: Int, type: TransportType) = FullMakeDocumentAction(m, index, type)

    override fun nodeEditor(container: AppContainer, link: ServerLink, serverId: String, channelId: String?, scope: CoroutineScope): NodeEditorModel =
        FullNodeEditorModel(container, link, serverId, channelId, scope)

    @Composable override fun NodeSignInMenu(m: NodeEditorModel, info: InstalledChannel, close: () -> Unit) = FullNodeSignInMenu(m, info, close)
    @Composable override fun NodeDocumentAction(m: NodeEditorModel, type: TransportType, editable: Boolean) = FullNodeDocumentAction(m, type, editable)
    @Composable override fun NodeMailru(m: NodeEditorModel, d: NodeDraft, editable: Boolean) = FullNodeMailru(m, d, editable)
    @Composable override fun NodeSignInConsent(m: NodeEditorModel) = FullNodeSignInConsent(m)
    @Composable override fun MessengerShare(link: String) = io.openflux.app.components.FullMessengerShare(link)
}
