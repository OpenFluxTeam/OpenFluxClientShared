package io.openflux.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.openflux.app.shell.OpenFluxApp
import io.openflux.app.shell.Shell
import io.openflux.app.shell.WidthClass
import io.openflux.app.shell.widthClassOf
import io.openflux.app.platform.NoScrollbars
import io.openflux.app.platform.Shortcuts
import io.openflux.app.nav.AppNavigator
import io.openflux.app.theme.AppTheme
import io.openflux.desktop.service.LocalAppContainer
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ShellTest {
    @Test
    fun widthClasses() {
        assertEquals(WidthClass.Phone, widthClassOf(320.dp))
        assertEquals(WidthClass.Compact, widthClassOf(800.dp))
        assertEquals(WidthClass.Medium, widthClassOf(1200.dp))
        assertEquals(WidthClass.Expanded, widthClassOf(1600.dp))
    }

    @Test
    fun expandingTheRailDoesNotCloseTheDetailPane() = runComposeUiTest {
        val width = mutableStateOf(990.dp)
        val container = testContainer()
        val navigator = AppNavigator()
        setContent {
            AppTheme(false, false) {
                CompositionLocalProvider(LocalAppContainer provides container) {
                    Box(Modifier.requiredSize(width.value, 640.dp)) {
                        Shell(navigator, onAdd = {}) { wide -> Text(if (wide) "Две панели" else "Одна панель") }
                    }
                }
            }
        }
        onNodeWithText("Одна панель").assertIsDisplayed()
        runOnIdle { width.value = 1000.dp }
        onNodeWithText("Одна панель").assertIsDisplayed()
        runOnIdle { width.value = 1140.dp }
        onNodeWithText("Две панели").assertIsDisplayed()
    }

    @Test
    fun sectionsAndAddMenu() = runComposeUiTest {
        setContent { OpenFluxApp(testContainer(), NoScrollbars, Shortcuts()) }
        onNodeWithText("Поделиться").performClick()
        onNodeWithText("Пока нечем делиться", substring = true).assertIsDisplayed()
        onNodeWithContentDescription("Добавить").performClick()
        onNodeWithText("Свой сервер").assertIsDisplayed()
        onNodeWithText("Ключ, ссылка или файл").assertIsDisplayed()
    }

    @Test
    fun withoutSignInNeitherHomeNorAddOffersTheAccount() = runComposeUiTest {
        setContent { OpenFluxApp(testContainer(platform = TestPlatform().apply { accountSignInInApp = false }), NoScrollbars, Shortcuts()) }
        onNodeWithText("Приступим").assertIsDisplayed()
        onNodeWithText("Войти в аккаунт OpenFlux").assertDoesNotExist()
        onNodeWithText("Ключ или ссылка").assertIsDisplayed()
        onNodeWithContentDescription("Добавить").performClick()
        onNodeWithText("Ключ, ссылка или файл").assertIsDisplayed()
        onNodeWithText("Аккаунт OpenFlux").assertDoesNotExist()
    }

    @Test
    fun withoutTheServiceTheStartAndAddSpeakOnlyOfLinks() = runComposeUiTest {
        setContent { OpenFluxApp(testContainer(platform = TestPlatform().apply { serviceInApp = false; accountSignInInApp = false }), NoScrollbars, Shortcuts()) }
        onNodeWithText("Ссылка или QR-код").assertIsDisplayed()
        onNodeWithText("От друга или из сервиса").assertDoesNotExist()
        onNodeWithContentDescription("Добавить").performClick()
        onNodeWithText("Ссылка или файл").assertIsDisplayed()
        onNodeWithText("Ключ, ссылка или файл").assertDoesNotExist()
        onNodeWithText("Аккаунт OpenFlux").assertDoesNotExist()
    }

    @Test
    fun bottomBarFitsSmallScreen() = runComposeUiTest {
        setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, 1.3f)) {
                Box(Modifier.requiredSize(320.dp, 640.dp)) { OpenFluxApp(testContainer(), NoScrollbars, Shortcuts()) }
            }
        }
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        for (label in listOf("Главная", "Серверы", "Поделиться", "Настройки")) {
            onNode(hasContentDescription(label) and hasText(label) and tab).assertIsDisplayed()
        }
    }
}
