package com.supervisor515.mywiki

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supervisor515.mywiki.ui.Actions
import com.supervisor515.mywiki.ui.MainScreen
import com.supervisor515.mywiki.ui.WikiTheme

class MainActivity : ComponentActivity() {
    /**
     * 폰의 굵은 글꼴 설정(+300)을 Compose에 그대로 맡기면 가변 글꼴에 두 번 더해져 모든 글이 가장 굵어진다.
     * 이 화면에서는 끄고, 대신 [WikiTheme]가 제목과 본문의 차이를 지키며 한 단계씩만 굵게 한다.
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        if (Build.VERSION.SDK_INT >= 31) {
            applyOverrideConfiguration(Configuration().apply { fontWeightAdjustment = 0 })
        }
    }

    private fun boldTextOn(): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val adjustment = applicationContext.resources.configuration.fontWeightAdjustment
        return adjustment != Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED && adjustment > 0
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val connection = (application as MyWikiApp).container.connection
        val actions = Actions(
            signIn = connection::signIn,
            cancelSignIn = connection::cancelSignIn,
            signOut = connection::signOut,
            dismissPlanNotice = connection::dismissPlanNotice,
            chooseModel = connection::chooseModel,
            reloadModels = connection::loadModels,
            runTrial = connection::runTrial,
            testRefresh = connection::testRefresh,
            openUrl = ::openUrl,
        )
        setContent {
            WikiTheme(boldText = boldTextOn()) {
                MainScreen(
                    connection = connection.state.collectAsStateWithLifecycle().value,
                    trial = connection.trial.collectAsStateWithLifecycle().value,
                    version = BuildConfig.VERSION_NAME,
                    actions = actions,
                )
            }
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            // 브라우저가 없으면 열 수 있는 것이 없다.
        }
    }
}
