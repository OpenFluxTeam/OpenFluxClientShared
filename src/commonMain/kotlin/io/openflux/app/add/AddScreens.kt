package io.openflux.app.add

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import io.openflux.app.components.Banner
import io.openflux.app.components.ConfirmDialog
import io.openflux.app.components.Field
import io.openflux.app.components.PrimaryButton
import io.openflux.app.components.ProgressLine
import io.openflux.app.components.QrView
import io.openflux.app.components.ShareLinkActions
import io.openflux.app.components.RowItem
import io.openflux.app.components.ScreenScaffold
import io.openflux.app.components.SecondaryButton
import io.openflux.app.components.Section
import io.openflux.app.components.Tone
import io.openflux.app.components.ValueRow
import io.openflux.app.components.LocalToaster
import io.openflux.app.home.profileLine
import io.openflux.app.nav.Dest
import io.openflux.app.profiles.ProfileActions
import io.openflux.app.servers.isOwnNode
import io.openflux.app.servers.title
import io.openflux.app.shell.LocalNavigator
import io.openflux.app.shell.rememberScreenModel
import io.openflux.app.theme.AppTheme
import io.openflux.desktop.model.Profile
import io.openflux.desktop.model.AccountKind
import io.openflux.desktop.model.CoreConfig
import io.openflux.app.shell.buildExtras
import io.openflux.desktop.model.KEY_CHOICE_TITLE
import io.openflux.desktop.model.TransportType
import io.openflux.desktop.model.managed
import io.openflux.desktop.service.LocalAppContainer
import io.openflux.desktop.service.PlatformKind
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** A key, a link or a file (spec 7.1). */
@Composable
fun AddKeyScreen(scan: Boolean = false) {
    val container = LocalAppContainer.current
    val navigator = LocalNavigator.current
    val m = rememberScreenModel { AddKeyModel(container, it).also { k -> if (scan) k.fromQr() } }
    val platform = container.platform
    val profiles by container.profiles.profiles.collectAsState()
    val sessions by container.accounts.sessions.collectAsState()
    val settings by container.settings.settings.collectAsState()
    val preview = m.result as? KeyResult.Profile
    val existing = preview?.let { m.existingProfile(it.config, profiles) }
    var confirmUpdate by remember(preview) { mutableStateOf(false) }
    // The service's keys, links and words come from the build that has it (BuildExtras), while the platform lets it.
    val service = buildExtras?.takeIf { platform.serviceInApp }
    LaunchedEffect(m) {
        container.pendingKey.collect { k -> if (k != null) { container.pendingKey.value = null; m.onText(k) } }
    }
    ScreenScaffold(
        if (service != null) KEY_CHOICE_TITLE else io.openflux.app.shell.LINK_ONLY_TITLE,
        onBack = { navigator.back() },
        bottomBar = {
            val r = m.result
            val ok = (r is KeyResult.Profile) || (r is KeyResult.Bot) || (r is KeyResult.Subscription && r.canAdd)
            if (r is KeyResult.Profile) {
                Column(Modifier.fillMaxWidth().padding(AppTheme.spacing.page), verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.s)) {
                    if (existing == null) {
                        PrimaryButton("Добавить и подключиться", { if (m.add(connect = true) != null) navigator.open(Dest.Home) }, Modifier.fillMaxWidth())
                        SecondaryButton("Только добавить", { m.add()?.let(navigator::replaceTop) }, Modifier.fillMaxWidth())
                    } else {
                        PrimaryButton("Открыть профиль", { navigator.replaceTop(Dest.Profile(existing.id)) }, Modifier.fillMaxWidth())
                        if (m.canUpdate(r.config, existing)) {
                            SecondaryButton("Обновить профиль", { confirmUpdate = true }, Modifier.fillMaxWidth())
                        }
                    }
                }
            } else if (ok) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(AppTheme.spacing.page)) {
                    PrimaryButton(
                        service?.keyButton(r) ?: "Добавить профиль",
                        { m.add()?.let(navigator::replaceTop) },
                        Modifier.fillMaxWidth(),
                        enabled = !m.busy,
                    )
                }
            }
        },
    ) {
        if (service != null) service.KeyField(m)
        else Field(m.text, { m.onText(it) }, "Ссылка", placeholder = "openflux://…", singleLine = false, mono = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.s), verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.s)) {
            SecondaryButton("Вставить", m::paste, leading = Icons.Rounded.ContentPaste)
            SecondaryButton("Файл", m::fromFile, leading = Icons.Rounded.Description)
            if (platform.cameraScanSupported) SecondaryButton("Сканировать QR", m::fromQr, leading = Icons.Rounded.QrCodeScanner)
            SecondaryButton("QR из картинки", m::fromQrImage, leading = Icons.Rounded.QrCodeScanner)
        }
        when (val r = m.result) {
            KeyResult.Empty -> Unit
            KeyResult.Checking -> ProgressLine("Читаю…")
            is KeyResult.Invalid -> Banner(r.message, Tone.Danger)
            is KeyResult.Profile -> Section("Профиль") {
                ValueRow("Название", r.config.name.ifBlank { "без названия" })
                ValueRow("Транспорты", r.config.transports.mapNotNull { TransportType.fromCli(it.type)?.title }.distinct().joinToString(", ").ifEmpty { "—" })
                ValueRow("Шифрование", if (r.config.secret.isNotEmpty()) "AES-256-GCM" else "нет ключа")
                if (r.config.transports.any { it.type == TransportType.MAILRU.cliName } &&
                    sessions[AccountKind.Mailru]?.let { !it.expired && it.cookies.isNotEmpty() } != true
                ) Text("Для транспорта Mail.ru может понадобиться вход в свой аккаунт.", style = AppTheme.type.bodySmall)
                if (platform.kind == PlatformKind.Desktop && settings.fullTunnel && r.config.transports.any { it.type == TransportType.TELEMOST.cliName }) {
                    Text(CoreConfig.TELEMOST_TUN, style = AppTheme.type.bodySmall)
                }
            }
            is KeyResult.Bot, is KeyResult.Subscription -> service?.KeyPreview(r)
        }
    }
    if (confirmUpdate) {
        ConfirmDialog(
            title = "Обновить параметры подключения?",
            text = "Транспорты будут взяты из этой ссылки. Название профиля сохранится.",
            confirm = "Обновить",
            onConfirm = { confirmUpdate = false; m.add(update = true)?.let(navigator::replaceTop) },
            onDismiss = { confirmUpdate = false },
        )
    }
}

/** Share (spec 7.2): what to give away. */
@Composable
fun ShareRoot() {
    val container = LocalAppContainer.current
    val navigator = LocalNavigator.current
    val actions = remember(container) { ProfileActions(container) }
    val profiles by container.profiles.profiles.collectAsState()
    val shareable = profiles.filter { actions.canShare(it) }
    ScreenScaffold("Поделиться") {
        if (shareable.isEmpty()) {
            Text(
                buildExtras?.takeIf { container.platform.serviceInApp }?.nothingToShare ?: "Пока нечем делиться. Поставьте свою ноду в «Серверах» или добавьте подключение через ＋.",
                style = AppTheme.type.body, color = AppTheme.colors.textSecondary,
            )
            return@ScreenScaffold
        }
        val groups = listOf(
            "Мои серверы" to shareable.filter { it.isOwnNode && it.phpNode == null },
            "Хостинг" to shareable.filter { it.phpNode != null },
            "Остальные" to shareable.filter { !it.isOwnNode },
        ).filter { it.second.isNotEmpty() }
        for ((title, list) in groups) {
            Section(title) {
                for (p in list) RowItem(p.name, subtitle = profileLine(p), onClick = { navigator.open(Dest.Give(p.id)) })
            }
        }
        Text("Ноду, которой ещё нет на этом устройстве, можно отдать с её экрана в «Серверах».", style = AppTheme.type.bodySmall, color = AppTheme.colors.textMuted)
    }
}

/** Giving one profile away: QR, link, one line of warning (spec 7.2). */
@Composable
fun GiveScreen(dest: Dest.Give) {
    val container = LocalAppContainer.current
    val navigator = LocalNavigator.current
    val toaster = LocalToaster.current
    val actions = remember(container) { ProfileActions(container) }
    val profiles by container.profiles.profiles.collectAsState()
    val p: Profile = profiles.firstOrNull { it.id == dest.profile } ?: return
    val link by produceState<Result<String>?>(null, p) { value = actions.link(p) }
    ScreenScaffold(p.name, onBack = { navigator.back() }) {
        when (val l = link) {
            null -> ProgressLine("Собираю ссылку…")
            else -> l.fold(
                onSuccess = { text ->
                    QrView(text, container.platform)
                    ShareLinkActions(text)
                    Text(
                        if (p.stream) "По этой ссылке подключится любой, у кого она есть."
                        else "По этой ссылке подключится любой. Одновременно работает одно устройство — второе вытеснит первое.",
                        style = AppTheme.type.bodySmall, color = AppTheme.colors.textSecondary,
                    )
                },
                onFailure = { Banner(it.message ?: "Этим профилем нельзя поделиться", Tone.Danger) },
            )
        }
    }
}
