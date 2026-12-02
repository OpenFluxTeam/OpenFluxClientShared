package io.openflux.app.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.openflux.app.components.IconAction
import io.openflux.app.components.SecondaryButton
import io.openflux.app.components.Section
import io.openflux.app.components.Segmented
import io.openflux.app.components.Status
import io.openflux.app.components.StatusDot
import io.openflux.app.text.Fmt
import io.openflux.app.theme.AppTheme
import io.openflux.desktop.model.ConnectionState
import io.openflux.desktop.model.Profile
import io.openflux.desktop.model.SessionSpec
import io.openflux.desktop.model.TransportMetrics
import io.openflux.desktop.model.TransportRoutingMode
import io.openflux.desktop.model.isActive
import io.openflux.desktop.model.profile
import io.openflux.desktop.service.LocalAppContainer

/**
 * Hiddify-style transport selector and live telemetry panel:
 * lets the user switch between Manual / Aggregate / Balancer routing,
 * inspect per-transport ping and live speed, and run active ping or speed probes.
 */
@Composable
fun TransportPanel(m: HomeModel, profile: Profile, state: ConnectionState) {
    val container = LocalAppContainer.current
    val traffic by container.connection.traffic.collectAsState()
    val scripts by container.scripts.scripts.collectAsState()
    val specs = profile.sessionSpecs()
    val runningThis = state.isActive && state.profile?.id == profile.id
    val connectedThis = state is ConnectionState.Connected && state.profile.id == profile.id
    val metricsByName = traffic.transports.associateBy { it.name }
    val activeMode = if (runningThis && traffic.live) traffic.routingMode else profile.routingMode
    val selectedName = when {
        activeMode == TransportRoutingMode.MANUAL && runningThis && traffic.selectedTransport.isNotBlank() -> traffic.selectedTransport
        activeMode == TransportRoutingMode.MANUAL -> profile.selectedTransport.ifBlank { specs.firstOrNull()?.name.orEmpty() }
        else -> traffic.selectedTransport
    }

    Section("Транспорты") {
        Column(
            Modifier.fillMaxWidth().padding(AppTheme.spacing.l),
            verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.m),
        ) {
            Segmented(
                options = TransportRoutingMode.entries,
                selected = activeMode,
                onSelect = { mode -> m.setRoutingMode(profile, mode) },
                label = { it.label },
            )
            Text(
                activeMode.description,
                style = AppTheme.type.bodySmall,
                color = AppTheme.colors.textSecondary,
            )
            if (connectedThis) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.s),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.s),
                ) {
                    SecondaryButton("Пинг всех", { m.pingTransports() }, leading = Icons.Rounded.Refresh)
                    SecondaryButton("Тест скорости", { m.speedTestTransport() }, leading = Icons.Rounded.Speed)
                }
            }
        }
        specs.forEachIndexed { index, spec ->
            HorizontalDivider(color = AppTheme.colors.border.copy(alpha = 0.6f))
            val liveMetric = metricsByName[spec.name]
            val active = when {
                liveMetric != null -> liveMetric.active
                runningThis -> spec.name in traffic.activeCarriers
                else -> false
            }
            val isSelected = activeMode == TransportRoutingMode.MANUAL && selectedName == spec.name
            TransportCardRow(
                label = profile.carrierLabel(spec.name, scripts),
                spec = spec,
                metric = liveMetric,
                mode = activeMode,
                running = runningThis,
                connected = connectedThis,
                active = active,
                selected = isSelected,
                onSelect = { m.setRoutingMode(profile, TransportRoutingMode.MANUAL, spec.name) },
                onPing = { m.pingTransports(spec.name) },
                onSpeedTest = { m.speedTestTransport(spec.name) },
            )
        }
    }
}

@Composable
private fun TransportCardRow(
    label: String,
    spec: SessionSpec,
    metric: TransportMetrics?,
    mode: TransportRoutingMode,
    running: Boolean,
    connected: Boolean,
    active: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onPing: () -> Unit,
    onSpeedTest: () -> Unit,
) {
    val c = AppTheme.colors
    val dot = when {
        !running || metric == null -> Status.Off
        metric.probing -> Status.Busy
        active -> Status.On
        metric.connected && metric.heard -> Status.On
        metric.connected -> Status.Busy
        else -> Status.Error
    }
    val badgeText = when {
        active && mode == TransportRoutingMode.BALANCER -> "Лучший"
        active && mode == TransportRoutingMode.AGGREGATE -> "В объединении"
        active || selected -> "Выбран"
        metric != null && metric.connected && metric.heard -> "Готов"
        metric != null && metric.connected -> "Ожидание"
        running && metric != null -> "Отключён"
        else -> null
    }
    val bg = if (selected || active) c.accentSoft else c.surface
    Row(
        Modifier
            .fillMaxWidth()
            .background(bg)
            .clickable(onClick = onSelect)
            .padding(horizontal = AppTheme.spacing.l, vertical = AppTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.m),
    ) {
        StatusDot(dot)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.s)) {
                Text(
                    label,
                    style = AppTheme.type.title,
                    color = if (selected || active) c.accentText else c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (badgeText != null) {
                    val pillBg = if (active) c.success.copy(alpha = 0.16f) else c.surfaceHigh
                    val pillFg = if (active) c.success else c.textSecondary
                    Text(
                        badgeText,
                        style = AppTheme.type.caption,
                        color = pillFg,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(pillBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            val meta = buildString {
                append(spec.type.cliName)
                if (metric != null && running) {
                    append(" · ↓ ").append(Fmt.speed(metric.rxBytesPerSec))
                    append(" · ↑ ").append(Fmt.speed(metric.txBytesPerSec))
                } else {
                    append(" · приоритет ").append(spec.priority)
                }
            }
            Text(meta, style = AppTheme.type.bodySmall, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (metric != null && (metric.probing || metric.probeDownBytesPerSec > 0 || metric.probeUpBytesPerSec > 0)) {
                val probeText = if (metric.probing) {
                    "Тест скорости…"
                } else {
                    "Тест: ↓ ${Fmt.speed(metric.probeDownBytesPerSec)} · ↑ ${Fmt.speed(metric.probeUpBytesPerSec)}"
                }
                Text(probeText, style = AppTheme.type.mono, color = c.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        PingPill(
            pingMs = if (running) (metric?.pingMs ?: -1L) else -1L,
            enabled = connected,
            onClick = onPing,
        )
        if (connected) {
            IconAction(
                icon = Icons.Rounded.Speed,
                description = "Тест скорости $label",
                onClick = onSpeedTest,
                enabled = metric?.probing != true,
            )
        }
    }
}

@Composable
private fun PingPill(pingMs: Long, enabled: Boolean, onClick: () -> Unit) {
    val c = AppTheme.colors
    val color = when {
        pingMs < 0 -> c.textMuted
        pingMs < 100 -> c.success
        pingMs < 300 -> c.warning
        else -> c.danger
    }
    val label = if (pingMs >= 0) "$pingMs мс" else "—"
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .clip(shape)
            .background(c.surfaceHigh)
            .border(1.dp, color.copy(alpha = if (pingMs >= 0) 0.45f else 0.25f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = AppTheme.type.mono.copy(fontWeight = FontWeight.SemiBold),
            color = color,
        )
    }
}
