package io.openflux.app.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.openflux.app.shell.buildExtras
import io.openflux.desktop.model.SUBSCRIPTION_SOURCE_LABEL
import io.openflux.app.components.IconBubble
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import io.openflux.app.components.Banner
import io.openflux.app.components.Brand
import io.openflux.app.components.Chip
import io.openflux.app.components.Collapsible
import io.openflux.app.components.ConfirmDialog
import io.openflux.app.components.ConnectionMark
import io.openflux.app.components.ConnectLook
import androidx.compose.foundation.layout.height
import io.openflux.app.components.Field
import io.openflux.app.components.IconAction
import io.openflux.app.components.LocalToaster
import io.openflux.app.components.PrimaryButton
import io.openflux.app.components.RowItem
import io.openflux.app.components.Segmented
import io.openflux.app.servers.ExitNodeBody
import io.openflux.app.components.ScreenScaffold
import io.openflux.app.components.SecondaryButton
import io.openflux.app.components.Section
import io.openflux.app.components.Sheet
import io.openflux.app.components.Status
import io.openflux.app.components.StatusDot
import io.openflux.app.components.Tone
import io.openflux.app.components.ValueRow
import io.openflux.app.nav.Dest
import io.openflux.app.profiles.ProfileActions
import io.openflux.app.servers.SignInConsent
import io.openflux.app.servers.SignInConsentDialog
import io.openflux.app.servers.isOwnNode
import io.openflux.app.servers.serverIdOf
import io.openflux.app.servers.title
import io.openflux.app.shell.LocalNavigator
import io.openflux.app.shell.LocalOpenAdd
import io.openflux.app.text.Fmt
import io.openflux.app.theme.AppTheme
import io.openflux.desktop.model.ConnectionMode
import io.openflux.desktop.model.ConnectionState
import io.openflux.desktop.model.ExitAddress
import io.openflux.desktop.model.KnownServer
import io.openflux.desktop.model.Profile
import io.openflux.desktop.model.TransportType
import io.openflux.desktop.model.editableNode
import io.openflux.desktop.model.isActive
import io.openflux.desktop.model.managed
import io.openflux.desktop.model.profile
import io.openflux.desktop.service.LocalAppContainer
import io.openflux.desktop.service.PlatformKind
import io.openflux.desktop.service.isPhone
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A profile's transports in a few words, in the new interface's names. */
fun profileLine(p: Profile): String {
    val names = p.carriers.map { it.type.title }.distinct().joinToString(", ")
    return if (p.stream) "Без сервера · $names" else names
}

/** The person's server a node profile dials, if it is in their list. */
fun serverOf(p: Profile, known: List<KnownServer>): String? {
    val dial = p.carriers.firstOrNull { it.type == TransportType.DIRECT }?.value?.trim() ?: return null
    val host = dial.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
    return known.firstOrNull { it.host.equals(host, ignoreCase = true) }?.let(::serverIdOf)
}

private fun ConnectionState.look(): ConnectLook = when (this) {
    is ConnectionState.Connected -> ConnectLook.On
    is ConnectionState.Failed -> ConnectLook.Error
    ConnectionState.Idle -> ConnectLook.Off
    else -> ConnectLook.Busy
}

private fun ConnectionState.title(): String = statusLine(this)

/** Home (spec 6): the button, what it connects, a few switches, one banner, and the details on request. */
@Composable
fun HomeRoot() {
    val container = LocalAppContainer.current
    val m = remember(container) { HomeModel(container) }
    val profiles by container.profiles.profiles.collectAsState()
    val settings by container.settings.settings.collectAsState()
    val state by container.connection.state.collectAsState()
    var picker by rememberSaveable { mutableStateOf(false) }
    val chosen = m.selected(profiles)
    ScreenScaffold(null, scroll = false) {
        if (profiles.isEmpty()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = AppTheme.spacing.s), verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.l)) {
                Brand(Modifier.padding(top = AppTheme.spacing.s), large = true)
                StartPanel()
            }
            return@ScreenScaffold
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = AppTheme.spacing.s),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.l),
        ) {
            Brand(Modifier.padding(top = AppTheme.spacing.s), large = true)
            Main(m, chosen, state, onPick = { picker = true })
        }
    }
    if (picker) {
        Sheet(onDismiss = { picker = false }, title = "Выбрать подключение") {
            Column(Modifier.padding(horizontal = AppTheme.spacing.l), verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.m)) {
                ConnectionList(m, profiles, chosen, onClose = { picker = false })
            }
        }
    }
}

/** No connections yet (spec 6): the ways to start. */
@Composable
private fun StartPanel() {
    val navigator = LocalNavigator.current
    // The OpenFlux service's word comes first where the build has the service (BuildExtras) and the platform lets it.
    val service = buildExtras?.takeIf { LocalAppContainer.current.platform.serviceInApp }
    if (service != null && service.StartNotice()) return
    Text("Приступим", style = AppTheme.type.screenTitle, color = AppTheme.colors.text)
    Text("Все способы — под кнопкой ＋", style = AppTheme.type.body, color = AppTheme.colors.textSecondary)
    Section(null) {
        if (service != null) service.StartRows()
        else RowItem("Ссылка или QR-код", subtitle = "Профиль openflux:// от владельца сервера", onClick = { navigator.open(Dest.AddKey) })
        RowItem("Свой сервер", subtitle = "VDS по SSH: нода поставится сама", onClick = { navigator.open(Dest.AddServer) })
    }
}

@Composable
private fun Main(m: HomeModel, chosen: Profile?, state: ConnectionState, onPick: () -> Unit) {
    val container = LocalAppContainer.current
    val navigator = LocalNavigator.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsState()
    val status by container.accounts.status.collectAsState()
    val subscription = buildExtras?.subscriptionState()
    val platform = container.platform
    val exitMode = settings.mode == ConnectionMode.Exit && state.isActive
    // Read when the state or the subscription changes, not on a clock: a ticking value redraws the whole window.
    val now = remember(state, subscription) { platform.now() }
    // The exit node's controls, QR and link live here too: a switch under the button while nothing runs. A running
    // node or client hides it: the switch could not leave either, their own button stops them.
    var exitTab by rememberSaveable { mutableStateOf(false) }
    val showExit = exitMode || (exitTab && !state.isActive)
    val modeSwitch: (@Composable () -> Unit)? = if (!state.isActive && platform.exitNodeSupported) {
        { Segmented(listOf(false, true), showExit, { exitTab = it }, label = { if (it) "Выходная нода" else "Клиент" }) }
    } else null
    if (showExit) {
        ExitNodeBody(underButton = modeSwitch)
        return
    }

    val label = when (state) {
        is ConnectionState.Connecting -> if (state.awaitingVpnPermission) "Ожидаю разрешения VPN…" else "Отменить подключение"
        is ConnectionState.Disconnecting -> "Отключается…"
        else -> if (state.isActive) "Отключить" else "Подключить"
    }
    SwitchBlock(state.look(), label, m::toggle, state.title(), state as? ConnectionState.Connected, state, under = modeSwitch)
    val activeProfile = state.profile?.takeIf { state.isActive }
    if (activeProfile != null && activeProfile.id != chosen?.id) {
        Text(
            if (state is ConnectionState.Connected) "Подключено через ${activeProfile.name}" else "Профиль подключения: ${activeProfile.name}",
            style = AppTheme.type.body,
            color = AppTheme.colors.text,
        )
    }
    if (chosen != null) {
        Section(if (activeProfile != null && activeProfile.id != chosen.id) "Выбранный профиль" else "Подключение") {
            RowItem(
                chosen.name,
                subtitle = profileLine(chosen),
                leading = { IconBubble(profileIcon(chosen), status = profileDot(state, chosen.id)) },
                trailing = { Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = AppTheme.colors.textSecondary) },
                onClick = onPick,
            )
        }
    }
    if (chosen != null && !exitMode && state.isActive && (state as? ConnectionState.Connecting)?.awaitingVpnPermission != true && state.profile?.id != chosen.id) {
        SecondaryButton("Переключиться на «${chosen.name}»", { m.switchTo(chosen) })
    }
    if (!exitMode && (platform.fullTunnelSupported || (platform.systemProxySupported && !settings.fullTunnel))) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.s, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
            if (platform.fullTunnelSupported) {
                Chip(if (platform.kind.isPhone) "VPN: весь трафик" else "Весь трафик", settings.fullTunnel, { m.setFullTunnel(!settings.fullTunnel) })
            }
            if (platform.systemProxySupported && !settings.fullTunnel) {
                Chip("Системный прокси", settings.systemProxy, { m.setSystemProxy(!settings.systemProxy) })
            }
        }
    }
    when (val b = m.banner(state, settings, chosen, status, subscription, now)) {
        is HomeBanner.Failed -> Banner(
            b.message, Tone.Danger,
            action = if (b.vpnPermissionDenied) "Запросить разрешение снова" else "Повторить",
            onAction = m::toggle,
            secondAction = "Журнал",
            onSecondAction = { navigator.open(Dest.Logs) },
        )
        HomeBanner.NeedsAdmin -> Banner(
            "Для «Весь трафик» нужны права администратора", Tone.Warning, action = "Перезапустить",
            onAction = { if (!platform.restartElevated()) toaster.show("Не удалось перезапустить: разрешите запуск в окне Windows") },
        )
        is HomeBanner.Account -> Banner(
            if (b.needsCheck) "${b.kind.label} просит пройти проверку" else "Вход в ${b.kind.label} истёк", Tone.Warning,
            action = "Войти заново",
            onAction = { scope.launch { runCatching { container.accounts.signIn(b.kind) }.onFailure { toaster.show(it.message ?: "Вход не выполнен") } } },
        )
        is HomeBanner.Subscription -> buildExtras?.SubscriptionBanner(b)
        HomeBanner.ThisDevice -> Banner("Это устройство работает как нода", Tone.Info, action = "Открыть", onAction = { navigator.open(Dest.ThisDevice) })
        null -> Unit
    }
    // A connection from the bot that the bot no longer serves: the way to a new one.
    if (chosen != null) buildExtras?.takeIf { platform.serviceInApp }?.GoneLinkBanner(chosen)
    if (chosen != null && !exitMode) Details(m, chosen, state)
    if (chosen != null && chosen.session && !exitMode) TransportPanel(m, chosen, state)
}

/**
 * The button and what it says under it, one for the client and the exit node: the button, [under] right below it
 * (Home's Клиент / Выходная нода), [title] in a few words and, while [connected], the time and the speed. [speeds]
 * off leaves the speed out unless the core reports it (an exit node's traffic).
 */
@Composable
fun SwitchBlock(
    look: ConnectLook,
    label: String,
    onClick: () -> Unit,
    title: String,
    connected: ConnectionState.Connected?,
    state: ConnectionState,
    speeds: Boolean = true,
    under: (@Composable () -> Unit)? = null,
) {
    val container = LocalAppContainer.current
    val platform = container.platform
    val traffic by container.connection.traffic.collectAsState()
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.xs),
    ) {
        ConnectionMark(look)
        PrimaryButton(
            label,
            onClick,
            Modifier.semantics {
                contentDescription = label
                stateDescription = title
            },
            enabled = state !is ConnectionState.Disconnecting && (state as? ConnectionState.Connecting)?.awaitingVpnPermission != true,
        )
    }
    under?.invoke()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.s)) {
        Text(
            title,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = AppTheme.type.title, color = AppTheme.colors.text, textAlign = TextAlign.Center,
        )
        AnimatedVisibility(connected != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            val since = connected?.since ?: 0L
            FlowRow(horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.s, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.s)) {
                // When it connected, not a ticking timer: nothing on Home changes by itself every second.
                StatPill(Icons.Rounded.Schedule, "с " + Fmt.clock(since, platform.utcOffsetSeconds))
                if (speeds || traffic.live) {
                    StatPill(Icons.Rounded.ArrowDownward, Fmt.speed(traffic.downBytesPerSec), "Входящая скорость")
                    StatPill(Icons.Rounded.ArrowUpward, Fmt.speed(traffic.upBytesPerSec), "Исходящая скорость")
                }
            }
        }
    }
}

/** The connection's facts, folded (spec 6, item 5). */
@Composable
private fun Details(m: HomeModel, p: Profile, state: ConnectionState) {
    val container = LocalAppContainer.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsState()
    val traffic by container.connection.traffic.collectAsState()
    val socks by container.connection.socksAddress.collectAsState()
    val address by container.connection.exitAddress.collectAsState()
    val android = container.platform.kind.isPhone
    val consent = remember(container) { SignInConsent(container.settings) }
    SignInConsentDialog(consent)
    fun copy(what: String, text: String) { container.platform.setClipboardText(text); toaster.show("$what скопирован") }
    Section(null) {
        Collapsible("Сведения") {
            val on = state is ConnectionState.Connected && state.profile?.id == p.id
            if (on && traffic.activeCarriers.isNotEmpty()) {
                ValueRow("Сейчас через", traffic.activeCarriers.mapNotNull { TransportType.fromCli(it)?.title }.distinct().joinToString(", "))
            }
            ValueRow("Шифрование", if (p.secret.isNotEmpty()) "AES-256-GCM" else "нет ключа")
            if (!settings.fullTunnel) {
                val socksAddr = socks ?: "127.0.0.1:${settings.socksPort}"
                ValueRow("SOCKS5", socksAddr, mono = true, onCopy = { copy("Адрес", socksAddr) })
                if (!android) {
                    val http = "127.0.0.1:${settings.socksPort + 1}"
                    ValueRow("HTTP-прокси", http, mono = true, onCopy = { copy("Адрес", http) })
                }
            }
            val ip = when (val a = address) {
                ExitAddress.Unknown -> "—"
                ExitAddress.Checking -> "проверяю…"
                is ExitAddress.Known -> a.ip
                is ExitAddress.Unavailable -> "не удалось: ${a.reason}"
                is ExitAddress.NotCheckable -> a.reason
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                ValueRow("Внешний IP", ip, Modifier.weight(1f))
                IconAction(Icons.Rounded.Refresh, "Проверить ещё раз", container.connection::refreshExitAddress, enabled = on)
            }
            if (on) ValueRow("За сессию", Fmt.bytes(traffic.totalDown + traffic.totalUp))
            if (on && !traffic.live) ValueRow("Статистика", "ядро не сообщает")
            for (kind in m.pushable(p, state)) {
                RowItem("Передать вход в ${kind.label} ноде", onClick = {
                    consent.withConsent(kind) {
                        scope.launch {
                            runCatching { container.connection.pushAccountToExit(kind) }
                                .onSuccess { toaster.show("Вход в ${kind.label} передан ноде") }
                                .onFailure { toaster.show(it.message ?: "Не удалось передать вход") }
                        }
                    }
                })
            }
        }
    }
}

/** A small tile of one fact under the switch: the time connected, the speed down or up. */
@Composable
private fun StatPill(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, label: String? = null) {
    val c = AppTheme.colors
    val shape = RoundedCornerShape(AppTheme.shapes.large)
    Row(
        Modifier.clip(shape).background(c.surface).border(1.dp, c.border, shape).padding(horizontal = AppTheme.spacing.m, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = label, tint = c.accentText, modifier = Modifier.size(16.dp))
        Text(text, style = AppTheme.type.mono, color = c.text)
    }
}

/** A connection's icon: a server for one's own node, the globe for the rest. */
private fun profileIcon(p: Profile) = if (p.isOwnNode) Icons.Rounded.Dns else Icons.Rounded.Public

/** Everything one can connect to, grouped (spec 6.1); the drawer's and the wide window's list. */
@Composable
fun ConnectionList(m: HomeModel, profiles: List<Profile>, chosen: Profile?, onClose: () -> Unit) {
    val container = LocalAppContainer.current
    val openAdd = LocalOpenAdd.current
    val navigator = LocalNavigator.current
    val state by container.connection.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val touch = container.platform.kind.isPhone
    val shown = if (query.isBlank()) profiles else profiles.filter { p ->
        p.name.contains(query.trim(), ignoreCase = true) || p.carriers.any { it.value.contains(query.trim(), ignoreCase = true) }
    }
    if (profiles.size > 4) Field(query, { query = it }, "Поиск по названию или адресу")
    if (shown.isEmpty()) Text("Ничего не найдено", style = AppTheme.type.body, color = AppTheme.colors.textSecondary)
    for ((title, list) in m.groups(shown)) {
        Section(title) {
            if (title == SUBSCRIPTION_SOURCE_LABEL) buildExtras?.SubscriptionGroupRow()
            for (p in list) {
                ProfileRow(p, selected = p.id == chosen?.id, dot = profileDot(state, p.id), touch = touch, onChoose = { m.choose(p); onClose() }, onNavigate = onClose)
            }
        }
    }
    SecondaryButton("Добавить", { onClose(); openAdd() }, Modifier.fillMaxWidth(), leading = Icons.Rounded.Add)
}

@Composable
private fun ProfileRow(p: Profile, selected: Boolean, dot: Status, touch: Boolean, onChoose: () -> Unit, onNavigate: () -> Unit) {
    val container = LocalAppContainer.current
    val navigator = LocalNavigator.current
    val toaster = LocalToaster.current
    val actions = remember(container) { ProfileActions(container) }
    val settings by container.settings.settings.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var deleteAsk by remember { mutableStateOf(false) }
    RowItem(
        p.name,
        subtitle = profileLine(p),
        leading = { IconBubble(profileIcon(p), status = dot) },
        selected = selected,
        onClick = onChoose,
        onLongClick = if (touch) ({ menu = true }) else null,
        trailing = {
            Box {
                IconAction(Icons.Rounded.MoreVert, "Действия", { menu = true })
                DropdownMenu(menu, { menu = false }) {
                    fun go(d: Dest) { menu = false; onNavigate(); navigator.open(d) }
                    DropdownMenuItem({ Text("Сведения") }, { go(Dest.Profile(p.id)) })
                    if (!p.managed) DropdownMenuItem({ Text("Изменить") }, { go(Dest.ProfileEdit(p.id)) })
                    if (actions.canShare(p)) DropdownMenuItem({ Text("Поделиться") }, { go(Dest.Give(p.id)) })
                    if (p.phpNode != null) DropdownMenuItem({ Text("Открыть ноду") }, { go(Dest.Hosting(p.id)) })
                    else if (p.isOwnNode) serverOf(p, settings.knownServers)?.let { id -> DropdownMenuItem({ Text("Открыть сервер") }, { go(Dest.Server(id)) }) }
                    if (!p.isOwnNode && p.editableNode) DropdownMenuItem({ Text("Это моя нода") }, {
                        menu = false; actions.markOwn(p); toaster.show("«${p.name}» теперь в «Мои серверы»")
                    })
                    if (!p.managed) DropdownMenuItem({ Text("Дублировать") }, { menu = false; actions.duplicate(p)?.let { toaster.show("Копия: ${it.name}") } })
                    if (!p.managed) DropdownMenuItem({ Text("Удалить", color = AppTheme.colors.danger) }, { menu = false; deleteAsk = true })
                }
            }
        },
    )
    if (deleteAsk) {
        ConfirmDialog(
            title = "Удалить «${p.name}»?",
            text = if (p.isOwnNode) "Профиль пропадёт с этого устройства. Сама нода продолжит работать." else "Профиль пропадёт с этого устройства.",
            confirm = "Удалить",
            onConfirm = { deleteAsk = false; actions.delete(p) },
            onDismiss = { deleteAsk = false },
            danger = true,
        )
    }
}
