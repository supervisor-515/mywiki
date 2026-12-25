package com.supervisor515.mywiki

import android.content.Context
import androidx.compose.runtime.remember
import androidx.test.core.app.ApplicationProvider
import com.supervisor515.mywiki.data.Photos
import com.supervisor515.mywiki.data.WikiStore
import com.supervisor515.mywiki.data.openWikiDatabase
import com.supervisor515.mywiki.ui.Navigator
import com.supervisor515.mywiki.ui.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.supervisor515.mywiki.core.ai.Answer
import com.supervisor515.mywiki.core.ai.Model
import com.supervisor515.mywiki.core.ai.Usage
import com.supervisor515.mywiki.signin.SignInStatus
import com.supervisor515.mywiki.ui.Actions
import com.supervisor515.mywiki.ui.MainScreen
import com.supervisor515.mywiki.ui.Tab
import com.supervisor515.mywiki.ui.WikiTheme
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
    @get:Rule val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = openWikiDatabase(context, "settings.db")
    private val model = WikiModel(WikiStore(database.dao()), Photos(context.filesDir), scope)

    @After fun close() {
        scope.cancel()
        database.close()
    }

    private val signedOut = ConnectionState(account = AccountState.SignedOut(null, registered = false))
    private val signedIn = ConnectionState(
        account = AccountState.SignedIn("tester@example.com", planEnabled = true),
        models = listOf(Model("a", "GPT Fast"), Model("b", "GPT Smart")),
    )
    private val result = TrialState(
        text = "김치찌개\n\n1. 개요\n묵은지 반 포기와 돼지고기 앞다리살 300g으로 끓이는 찌개다.\n\n" +
            "2. 조리법\n40분을 끓이면 딱 좋다. 참치를 넣은 것보다 훨씬 낫다. 참치 입장은 듣지 못했다.",
        model = "GPT Fast", seconds = 6.4, answer = Answer("", Usage(312, 0, 1480, 1210)),
    )

    private fun shot(
        name: String,
        connection: ConnectionState = signedOut,
        trial: TrialState = TrialState(),
        tab: Tab = Tab.SETTINGS,
        inTrial: Boolean = false,
        boldText: Boolean = false,
        before: () -> Unit = {},
    ) {
        compose.setContent {
            WikiTheme(boldText) {
                val nav = remember { Navigator().apply { root(tab); if (inTrial) open(Route.Trial) } }
                MainScreen(connection, trial, "0.1.1", Actions(), model, navigator = nav)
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

    @Test fun trial() = shot("trial_result", signedIn, result, inTrial = true)

    @Test fun trialBoldText() = shot("trial_result_bold_text", signedIn, result, inTrial = true, boldText = true)

    @Test @Config(qualifiers = "+night") fun trialLimitDark() = shot(
        "trial_limit_dark", signedIn,
        TrialState(problem = Problem(ProblemKind.USAGE_LIMIT, "subscription_sharing_usage_limit_exceeded")),
        inTrial = true,
    )

    @Test fun modelChoice() {
        shot("settings_model_choice", signedIn) { compose.onNodeWithText("알아서 고르기").performClick() }
        compose.onNodeWithText("GPT Smart").assertExists()
    }
}
