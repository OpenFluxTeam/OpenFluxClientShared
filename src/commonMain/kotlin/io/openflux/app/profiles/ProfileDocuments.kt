package io.openflux.app.profiles

import androidx.compose.runtime.Composable
import io.openflux.app.components.TextAction
import io.openflux.desktop.model.DocumentKind
import io.openflux.desktop.model.TransportType

// The profile editor's part that signs in to a service to make a document. Only a full build names it
// (io.openflux.app.shell.FullBuildExtras).

/** "в Яндексе", "в Облаке Mail.ru": where a document is made. */
val io.openflux.desktop.model.AccountKind.where: String
    get() = when (this) {
        io.openflux.desktop.model.AccountKind.Yandex -> "Яндексе"
        io.openflux.desktop.model.AccountKind.Mailru -> "Облаке Mail.ru"
        else -> label
    }

/** "Создать документ в Яндексе" under a transport of [type] that lives in a document. */
@Composable
internal fun FullMakeDocumentAction(m: ProfileEditorModel, index: Int, type: TransportType) {
    val kind = DocumentKind.of(type) ?: return
    TextAction("Создать ${kind.label} в ${kind.account.where}", { m.makeDocument(index) })
}
