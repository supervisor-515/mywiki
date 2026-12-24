package com.supervisor515.mywiki

import android.content.ActivityNotFoundException
import android.content.Intent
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
            WikiTheme {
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
