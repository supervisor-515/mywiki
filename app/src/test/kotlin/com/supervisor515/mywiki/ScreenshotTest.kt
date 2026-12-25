package com.supervisor515.mywiki

import android.content.Context
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.supervisor515.mywiki.core.ai.Model
import com.supervisor515.mywiki.core.tidy.Tone
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.WikiDatabase
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.signin.SignInStatus
import com.supervisor515.mywiki.tidy.LabRunner
import com.supervisor515.mywiki.tidy.Tidying
import com.supervisor515.mywiki.ui.Actions
import com.supervisor515.mywiki.ui.MainScreen
import com.supervisor515.mywiki.ui.Navigator
import com.supervisor515.mywiki.ui.Route
import com.supervisor515.mywiki.ui.Tab
import com.supervisor515.mywiki.ui.WikiTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PHONE = "ko-rKR-w390dp-h844dp-xhdpi"

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class ScreenshotTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @get:Rule(order = 0) val closing: Closing = Closing(scope) { database }
    @get:Rule(order = 1) val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database: WikiDatabase = openWikiDatabase(context, "settings.db", closing.executor)
    private val store = WikiStore(database.dao())
    private val model = WikiModel(store, Photos(context.filesDir), Tidying(store, FakeAssistant(), scope), scope)

    private val signedOut = ConnectionState(account = AccountState.SignedOut(null, registered = false))
    private val signedIn = ConnectionState(
        account = AccountState.SignedIn("tester@example.com", planEnabled = true),
        models = listOf(Model("a", "GPT Fast"), Model("b", "GPT Smart")),
    )
    private fun shot(
        name: String,
        connection: ConnectionState = signedOut,
        route: Route = Route.Root(Tab.SETTINGS),
        lab: LabRunner? = null,
        welcomed: Boolean = true,
        boldText: Boolean = false,
        before: () -> Unit = {},
    ) {
        compose.setContent {
            WikiTheme(boldText) {
                val nav = remember { Navigator().apply { if (route is Route.Root) root(route.tab) else open(route) } }
                MainScreen(connection, "0.1.1", Actions(), model, navigator = nav, lab = lab, welcomed = welcomed)
            }
        }
        compose.waitUntil(5_000) { compose.waitForIdle(); model.wiki.value != null }
        before()
        compose.waitForIdle()
        captureScreenRoboImage(
            "src/test/screenshots/$name.png",
            RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.005f)),
        )
    }

    @Test fun signedOut() = shot("settings_signed_out")

    @Test @Config(qualifiers = "+night") fun signedOutDark() = shot("settings_signed_out_dark")

    @Test fun waiting() = shot("settings_waiting", signedOut.copy(signIn = SignInStatus.Waiting))

    @Test fun failed() = shot(
        "settings_failed",
        ConnectionState(
            account = AccountState.SignedOut("tester@example.com", registered = true),
            signIn = SignInStatus.Failed(SignInStatus.Reason.DIFFERENT_ACCOUNT, "sub"),
        ),
    )

    @Test fun signedIn() = shot("settings_signed_in", signedIn)

    @Test @Config(qualifiers = "+night") fun signedInDark() = shot("settings_signed_in_dark", signedIn)

    @Test @Config(qualifiers = "ko-rKR-w360dp-h780dp-xhdpi", fontScale = 2f)
    fun signedInLarge() = shot("settings_signed_in_large", signedIn)

    @Test fun planOff() = shot(
        "settings_plan_off", signedIn.copy(account = AccountState.SignedIn("tester@example.com", false)),
    )

    @Test fun boldText() = shot("settings_bold_text", signedIn, boldText = true)

    @Test fun lab() {
        val lab = LabRunner(File(context.filesDir, "lab.json"), FakeAssistant(), scope) { Tone.NORMAL }
        shot("lab", signedIn, route = Route.Lab, lab = lab) {
            lab.run(2)
            compose.waitUntil(10_000) { compose.waitForIdle(); lab.state.value.results.size == 2 && lab.state.value.running == null }
            lab.mark(lab.state.value.results.first().copy(better = true))
        }
    }

    @Test fun welcome() = shot("welcome", route = Route.Root(Tab.HOME), welcomed = false)

    @Test fun restoreFromWelcome() {
        compose.setContent {
            WikiTheme { MainScreen(signedOut, "0.1.1", Actions(setWelcomed = { welcomed.value = true }), model, welcomed = welcomed.value, navigator = nav) }
        }
        compose.waitUntil(5_000) { compose.waitForIdle(); model.wiki.value != null }
        compose.onNodeWithText("백업에서 되살리기").performClick()
        compose.onNodeWithText("백업").assertExists()
        org.junit.Assert.assertEquals(Route.Backup, nav.top.route)
    }

    private val welcomed = androidx.compose.runtime.mutableStateOf(false)
    private val nav = Navigator()

    @Test @Config(qualifiers = "ko-rKR-w360dp-h780dp-xhdpi", fontScale = 2f)
    fun welcomeSignInLarge() = shot("welcome_sign_in_large", route = Route.Root(Tab.HOME), welcomed = false) {
        compose.onNodeWithText("다음").performClick()
    }

    @Test fun modelChoice() {
        shot("settings_model_choice", signedIn) { compose.onNodeWithText("알아서 고르기").performClick() }
        compose.onNodeWithText("GPT Smart").assertExists()
    }
}
