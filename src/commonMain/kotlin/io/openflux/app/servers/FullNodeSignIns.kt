package io.openflux.app.servers

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import io.openflux.app.components.TextAction
import io.openflux.app.components.Toggle
import io.openflux.desktop.model.InstalledChannel
import io.openflux.desktop.model.TransportType

// The node screen's parts that sign in to a service or hand a node a sign-in. Only a full build names them
// (io.openflux.app.shell.FullBuildExtras); there the screen's model is a FullNodeEditorModel.

@Composable
internal fun FullNodeSignInMenu(m: NodeEditorModel, info: InstalledChannel, close: () -> Unit) {
    val full = m as? FullNodeEditorModel ?: return
    if (info.transportTypes.any { it == TransportType.VYANDEX || it == TransportType.YANDEX }) {
        DropdownMenuItem({ Text("Передать вход в Яндекс ноде") }, { close(); full.pushYandexSignIn() })
    }
    if (info.transportTypes.any { it == TransportType.MAILRU }) {
        DropdownMenuItem({ Text("Передать вход в Mail.ru ноде") }, { close(); full.pushMailruSignIn() })
    }
}

/** "Создать …" under the link of a document transport of [type]. */
@Composable
internal fun FullNodeDocumentAction(m: NodeEditorModel, type: TransportType, editable: Boolean) {
    val full = m as? FullNodeEditorModel ?: return
    when (type) {
        TransportType.BOARDS -> TextAction("Создать доску", full::createBoard, enabled = editable)
        TransportType.TELEMOST -> TextAction("Создать в Телемосте", full::createTelemost, enabled = editable)
        else -> TextAction("Создать в Яндексе", full::createYandexDocument, enabled = editable)
    }
}

/** The Mail.ru transport of a node: its document opens only for a signed-in account. */
@Composable
internal fun FullNodeMailru(m: NodeEditorModel, d: NodeDraft, editable: Boolean) {
    val full = m as? FullNodeEditorModel ?: return
    Toggle(TransportType.MAILRU.title, d.mailru, { on -> m.edit { it.copy(mailru = on) } }, enabled = editable)
    if (d.mailru) {
        LinkRow(d.mailruLink, { v -> m.edit { it.copy(mailruLink = v) } }, "Публичная ссылка Mail.ru") {
            TextAction("Создать в Облаке Mail.ru", full::createMailruDocument, enabled = editable)
        }
    }
}

@Composable
internal fun FullNodeSignInConsent(m: NodeEditorModel) {
    val full = m as? FullNodeEditorModel ?: return
    SignInConsentDialog(full.signInConsent)
}
