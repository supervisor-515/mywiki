package com.supervisor515.mywiki

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.supervisor515.mywiki.core.backup.DriveProblem
import com.supervisor515.mywiki.core.wiki.plain
import com.supervisor515.mywiki.tidy.TidyNotice
import com.supervisor515.mywiki.ui.Actions
import com.supervisor515.mywiki.ui.MainScreen
import com.supervisor515.mywiki.ui.Navigator
import com.supervisor515.mywiki.ui.Route
import com.supervisor515.mywiki.ui.resultRoute
import com.supervisor515.mywiki.ui.WikiTheme
import java.time.LocalDate
import kotlinx.coroutines.launch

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

    private val container get() = (application as MyWikiApp).container
    private val saveFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) container.backups.export({ contentResolver.openOutputStream(uri) }) { archive ->
            container.model.message.value = Message("문서 ${archive.documents.count { !it.gone }}개와 메모 ${archive.memos.size}개를 파일로 저장했어요")
        }
    }

    private val drivePermission = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        lifecycleScope.launch { connecting { container.google.answer(result.data)?.let(container.backups::connect) } }
    }

    private fun connectDrive() {
        lifecycleScope.launch {
            connecting {
                container.google.ask { container.backups.connect(it) }?.let { window ->
                    drivePermission.launch(IntentSenderRequest.Builder(window.intentSender).build())
                }
            }
        }
    }

    private suspend fun connecting(block: suspend () -> Unit) = try {
        block()
    } catch (e: DriveProblem) {
        container.backups.connectFailed(e)
    }

    /** 다른 앱에서 글을 받아 쓰기 화면을 열어야 한다. */
    private val openWriting = mutableStateOf(false)

    /** 알림을 눌러 이 메모의 정리 결과를 보러 왔다. */
    private val openResult = mutableStateOf<Long?>(null)

    override fun onStart() {
        super.onStart()
        container.visible = true
        container.commits.runIfDue()
    }

    override fun onStop() {
        container.visible = false
        container.backups.flush()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
        val connection = container.connection
        val actions = Actions(
            signIn = connection::signIn,
            cancelSignIn = connection::cancelSignIn,
            signOut = connection::signOut,
            dismissPlanNotice = connection::dismissPlanNotice,
            chooseModel = connection::chooseModel,
            reloadModels = connection::loadModels,
            openUrl = ::openUrl,
            export = { saveFile.launch("Autopedia ${LocalDate.now()}.zip") },
            connectDrive = ::connectDrive,
            share = ::share,
            setLook = container.prefs::setLook,
            setTidy = container.prefs::setTidy,
            setWelcomed = container.prefs::setWelcomed,
            togglePin = container.prefs::togglePin,
            recordView = container.prefs::recordView,
        )
        setContent {
            val look by container.prefs.look.collectAsStateWithLifecycle()
            val dark = if (look.theme == Theme.AUTO) isSystemInDarkTheme() else look.theme == Theme.DARK
            LaunchedEffect(dark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(style, style)
            }
            WikiTheme(boldTextOn(), dark, look.size / 100f) {
                val navigator = rememberSaveable(saver = Navigator.Saver) { Navigator() }
                if (openWriting.value) LaunchedEffect(Unit) {
                    openWriting.value = false
                    navigator.open(Route.Write)
                }
                openResult.value?.let { memoId ->
                    LaunchedEffect(memoId) {
                        openResult.value = null
                        navigator.open(resultRoute(memoId))
                    }
                }
                MainScreen(
                    connection = connection.state.collectAsStateWithLifecycle().value,
                    version = BuildConfig.VERSION_NAME,
                    actions = actions,
                    model = container.model,
                    look = look,
                    lab = container.lab,
                    backups = container.backups,
                    commits = container.commits,
                    tidy = container.prefs.tidy.collectAsStateWithLifecycle().value,
                    welcomed = container.prefs.welcomed.collectAsStateWithLifecycle().value,
                    browsing = container.prefs.browsing.collectAsStateWithLifecycle().value,
                    navigator = navigator,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        if (intent.action == TidyNotice.ACTION_RESULT) {
            openResult.value = intent.getLongExtra(TidyNotice.EXTRA_MEMO, 0).takeIf { it != 0L }
            return
        }
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        // 앱 안의 파일을 가리키는 주소로 다른 자료를 끌어내지 못하게 한다.
        }.filter { it.scheme == ContentResolver.SCHEME_CONTENT }
        val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_SUBJECT), intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
            .distinct().joinToString("\n")
        if (text.isBlank() && uris.isEmpty()) return
        container.model.receive(text, uris.take(20), contentResolver) { openWriting.value = true }
    }

    private fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, null))
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            // 브라우저가 없으면 열 수 있는 것이 없다.
        }
    }
}
