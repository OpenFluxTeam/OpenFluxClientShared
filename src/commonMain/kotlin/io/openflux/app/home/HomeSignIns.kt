package io.openflux.app.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import io.openflux.app.components.Banner
import io.openflux.app.components.LocalToaster
import io.openflux.app.components.RowItem
import io.openflux.app.components.Tone
import io.openflux.app.servers.SignInConsent
import io.openflux.app.servers.SignInConsentDialog
import io.openflux.desktop.model.ConnectionState
import io.openflux.desktop.model.Profile
import io.openflux.desktop.service.LocalAppContainer
import io.openflux.desktop.service.exitSignIns
import kotlinx.coroutines.launch

// Home's parts that know the services' saved sign-ins. Only a full build names them
// (io.openflux.app.shell.FullBuildExtras).

/** The service of [profile] whose saved sign-in stopped working. */
@Composable
internal fun fullAccountAlert(m: HomeModel, profile: Profile): HomeBanner? {
    val status by LocalAppContainer.current.accounts.status.collectAsState()
    return m.accountAlert(profile, status)
}

@Composable
internal fun FullAccountBanner(b: HomeBanner.Account) {
    val container = LocalAppContainer.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    Banner(
        if (b.needsCheck) "${b.kind.label} просит пройти проверку" else "Вход в ${b.kind.label} истёк", Tone.Warning,
        action = "Войти заново",
        onAction = { scope.launch { runCatching { container.accounts.signIn(b.kind) }.onFailure { toaster.show(it.message ?: "Вход не выполнен") } } },
    )
}

/** «Сведения»: handing the connected node a saved sign-in, after the person's yes. */
@Composable
internal fun FullPushSignInRows(m: HomeModel, p: Profile, state: ConnectionState) {
    val container = LocalAppContainer.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val consent = remember(container) { SignInConsent(container.settings) }
    SignInConsentDialog(consent)
    for (kind in m.pushable(p, state)) {
        RowItem("Передать вход в ${kind.label} ноде", onClick = {
            consent.withConsent(kind) {
                scope.launch {
                    runCatching {
                        val exit = container.connection.exitSignIns ?: throw UnsupportedOperationException("Передать вход ноде здесь нельзя")
                        exit.pushAccountToExit(kind)
                    }
                        .onSuccess { toaster.show("Вход в ${kind.label} передан ноде") }
                        .onFailure { toaster.show(it.message ?: "Не удалось передать вход") }
                }
            }
        })
    }
}
