package io.openflux.app.add

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.openflux.app.nav.Dest
import io.openflux.desktop.model.Profile
import io.openflux.desktop.model.ProfileSource
import io.openflux.desktop.model.managed
import io.openflux.desktop.model.ShareConfig
import io.openflux.desktop.model.ShareLinkCodec
import io.openflux.desktop.model.SubStatus
import io.openflux.desktop.model.SubscriptionInvite
import io.openflux.desktop.service.AppContainer
import io.openflux.desktop.service.KeyPreview
import io.openflux.desktop.model.SubscriptionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import io.openflux.desktop.model.BotException
import io.openflux.desktop.model.OpenFluxBot
import io.openflux.desktop.service.BotAccountManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import io.openflux.app.shell.buildExtras

/** What the pasted text turned out to be. */
sealed interface KeyResult {
    data object Empty : KeyResult
    data object Checking : KeyResult
    data class Subscription(val preview: KeyPreview) : KeyResult {
        val canAdd: Boolean get() = preview.document.status == SubStatus.ACTIVE
    }
    data class Profile(val config: ShareConfig, val link: String) : KeyResult
    /** A connection link from the OpenFlux bot: what it resolved to now. */
    data class Bot(val link: String, val connection: io.openflux.desktop.service.BotConnection) : KeyResult
    data class Invalid(val message: String) : KeyResult
}

/**
 * "Ключ, ссылка или файл" (spec 7.1): one field that reads a subscription key or an `openflux://` profile link,
 * from typing, the clipboard, a file or a QR code; a short preview; one button. Text opened from outside comes
 * through [AppContainer.pendingKey] and is taken once.
 */
@Stable
class AddKeyModel(private val container: AppContainer, private val scope: CoroutineScope) {
    var text by mutableStateOf("")
        private set
    var result by mutableStateOf<KeyResult>(KeyResult.Empty)
        private set
    var busy by mutableStateOf(false)
        private set
    private var source = ProfileSource.Link
    private var job: Job? = null

    fun existingProfile(config: ShareConfig, profiles: List<Profile> = container.profiles.profiles.value): Profile? {
        val imported = runCatching { Profile.fromShare(config, "", 0, ProfileSource.Link) }.getOrNull() ?: return null
        return profiles.firstOrNull {
            !it.managed && it.stream == imported.stream && it.session == imported.session && it.secret == imported.secret &&
                ((it.context.isNotEmpty() && it.context == imported.context && it.secret.isNotEmpty()) ||
                    it.carriers.map { carrier -> carrier.type to carrier.value.trim() } ==
                    imported.carriers.map { carrier -> carrier.type to carrier.value.trim() })
        }
    }

    fun canUpdate(config: ShareConfig, existing: Profile): Boolean {
        if (existing.source != ProfileSource.Link && existing.source != ProfileSource.Qr) return false
        val imported = runCatching { Profile.fromShare(config, "", 0, ProfileSource.Link) }.getOrNull() ?: return false
        return existing.carriers.map { Triple(it.type, it.value.trim(), it.priority) } !=
            imported.carriers.map { Triple(it.type, it.value.trim(), it.priority) } || existing.codec != imported.codec
    }

    init {
        container.pendingKey.value?.let { onText(it) }
        container.pendingKey.value = null
    }

    fun onText(value: String, from: ProfileSource = ProfileSource.Link) {
        text = value
        source = from
        job?.cancel()
        val t = firstLine(value)
        // The service's keys and links are read by the build that has the service (BuildExtras), and only while the
        // platform lets it: elsewhere only a profile link is read, and no request leaves.
        val extras = buildExtras?.takeIf { container.platform.serviceInApp }
        if (extras != null) {
            extras.readKey(this, t)
            return
        }
        val profileLink = t.startsWith(ShareLinkCodec.PREFIX)
        result = when {
            t.isEmpty() -> KeyResult.Empty
            profileLink -> KeyResult.Checking
            else -> KeyResult.Invalid(NOT_A_PROFILE_LINK)
        }
        if (!profileLink) return
        job = scope.launch {
            delay(250) // typing, not pasting: wait for the end of it
            result = try {
                readProfileLink(t)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KeyResult.Invalid(e.message ?: "Не удалось прочитать ссылку")
            }
        }
    }

    /** [onText] of a build with the OpenFlux service: a subscription key and the bot's link are read too. */
    internal fun readServiceKey(t: String) {
        result = when {
            t.isEmpty() -> KeyResult.Empty
            t.startsWith(ShareLinkCodec.PREFIX) || SubscriptionInvite.looksLike(t) || OpenFluxBot.looksLike(t) -> KeyResult.Checking
            else -> KeyResult.Invalid("Это не ключ подписки, не ссылка openflux:// и не ссылка из бота")
        }
        if (result !is KeyResult.Checking) return
        job = scope.launch {
            delay(250) // typing, not pasting: wait for the end of it
            result = try {
                when {
                    OpenFluxBot.looksLike(t) -> KeyResult.Bot(t, container.botApi.resolve(OpenFluxBot.connectToken(t)!!))
                    SubscriptionInvite.looksLike(t) -> KeyResult.Subscription(container.subscription.previewKey(t))
                    else -> readProfileLink(t)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SubscriptionException) {
                KeyResult.Invalid(e.message ?: "Не удалось проверить ключ")
            } catch (e: BotException) {
                KeyResult.Invalid(if (e.notFound) BotAccountManager.GONE else e.message ?: "Бот не ответил")
            } catch (e: Exception) {
                KeyResult.Invalid(e.message ?: "Не удалось прочитать ссылку")
            }
        }
    }

    fun paste() {
        val clip = container.platform.clipboardText().orEmpty().trim()
        if (clip.isEmpty()) { text = ""; result = KeyResult.Invalid("В буфере обмена пусто"); return }
        onText(clip)
    }

    private suspend fun readProfileLink(text: String): KeyResult.Profile {
        val config = container.shareCodec.decode(text)
        if (config.transports.isEmpty() || config.transports.any { io.openflux.desktop.model.TransportType.fromCli(it.type) == null }) {
            throw IllegalArgumentException("Ссылка не содержит поддерживаемых OpenFlux транспортов")
        }
        return KeyResult.Profile(config, text)
    }

    fun fromFile() {
        scope.launch {
            val path = container.platform.pickFile("Файл с ключом или ссылкой", listOf("txt", "json", "conf", "openflux", "key")) ?: return@launch
            val t = container.platform.readTextFile(path)?.trim()
            if (t.isNullOrEmpty()) result = KeyResult.Invalid("Файл пустой или слишком большой") else onText(t)
        }
    }

    /** A QR code: the camera where there is one, else a picture file, else the clipboard's picture. */
    fun fromQr() {
        val platform = container.platform
        scope.launch {
            val t = try {
                if (platform.cameraScanSupported) platform.scanQr()
                else platform.pickFile("QR-код", listOf("png", "jpg", "jpeg", "bmp", "gif"))?.let(platform::qrFromFile)
                    ?: if (platform.clipboardImageSupported) platform.qrFromClipboardImage() else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (t.isNullOrBlank()) result = KeyResult.Invalid("QR-код не найден") else onText(t.trim(), ProfileSource.Qr)
        }
    }

    /** Adds what was read; where to go next (the new profile, or the subscription), or null. */
    fun add(connect: Boolean = false, update: Boolean = false): Dest? = when (val r = result) {
        is KeyResult.Profile -> {
            val existing = existingProfile(r.config)
            val p = when {
                existing == null -> Profile.fromShare(r.config, container.profiles.newId(), container.platform.now(), source)
                update && canUpdate(r.config, existing) -> Profile.fromShare(r.config, existing.id, existing.createdAt, existing.source)
                    .copy(name = existing.name, icon = existing.icon, routingMode = existing.routingMode)
                else -> existing
            }
            if (p != existing) container.profiles.upsert(p)
            if (connect) io.openflux.app.shell.connectAsClient(container, p)
            else container.settings.update { it.copy(selectedProfileId = p.id) }
            Dest.Profile(p.id)
        }
        is KeyResult.Bot, is KeyResult.Subscription -> buildExtras?.addKey(this, r)
        else -> null
    }

    /** [add] of what only a build with the OpenFlux service reads. */
    internal fun addServiceKey(r: KeyResult): Dest? = when (r) {
        is KeyResult.Bot -> {
            busy = true
            scope.launch {
                try {
                    val p = container.bot.addLink(r.link)
                    container.settings.update { it.copy(selectedProfileId = p.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    result = KeyResult.Invalid(e.message ?: "Не удалось добавить подключение из бота")
                } finally {
                    busy = false
                }
            }
            Dest.Account
        }
        is KeyResult.Subscription -> {
            if (!r.canAdd) null
            else {
                busy = true
                scope.launch {
                    try {
                        container.subscription.addKey(r.preview)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        result = KeyResult.Invalid(e.message ?: "Не удалось подключить подписку")
                    } finally {
                        busy = false
                    }
                }
                Dest.Account
            }
        }
        else -> null
    }

    companion object {
        /** What anything but a profile link is told where the app knows no service (PlatformServices.serviceInApp). */
        const val NOT_A_PROFILE_LINK = "Это не ссылка на профиль openflux://"
    }

    private fun firstLine(t: String) = t.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
}
