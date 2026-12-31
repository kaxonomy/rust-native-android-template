package dev.rustnative.starter

import android.animation.ValueAnimator
import android.app.UiModeManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import dev.rustnative.platform.AndroidServices
import dev.rustnative.platform.Capability
import dev.rustnative.platform.ServicePolicy
import dev.rustnative.renderer.Environment
import dev.rustnative.renderer.Event
import dev.rustnative.renderer.NativeSession
import dev.rustnative.renderer.NativeViews
import dev.rustnative.renderer.Op

class MainActivity : AppCompatActivity() {
    private val session by viewModels<NativeSession>()
    private lateinit var views: NativeViews
    private lateinit var host: FrameLayout
    private lateinit var services: AndroidServices
    private var reducedMotion = false
    private var pendingPresentation: Bundle? = null
    private var failure: AlertDialog? = null
    private val back =
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                restorePreview()
                session.send(Event.Back)
            }

            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                if (reducedMotion || !ValueAnimator.areAnimatorsEnabled()) return
                val scale = 1f - 0.04f * backEvent.progress.coerceIn(0f, 1f)
                host.scaleX = scale
                host.scaleY = scale
            }

            override fun handleOnBackCancelled() = restorePreview()

            private fun restorePreview() {
                host.scaleX = 1f
                host.scaleY = 1f
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        host =
            FrameLayout(this).apply {
                id = R.id.native_host
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
        setContentView(host)
        ViewCompat.setOnApplyWindowInsetsListener(host) { view, insets ->
            val edges =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout() or
                        WindowInsetsCompat.Type.ime()
                )
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        val enabled = buildSet {
            if (BuildConfig.DEMO) {
                add(Capability.Haptic)
                add(Capability.Share)
                add(Capability.Keyboard)
            }
            if (BuildConfig.DEMO && BuildConfig.NETWORK) {
                add(Capability.Connectivity)
                add(Capability.DeviceInfo)
            }
        }
        services =
            AndroidServices(this, ServicePolicy(enabled = enabled)) { reply ->
                session.send(Event.Platform(reply))
            }
        views = NativeViews(this, host, session::send, session::hasPendingEdit, services::dispatch)
        onBackPressedDispatcher.addCallback(this, back)
        val link = if (savedInstanceState == null) incomingLink(intent) else ""
        pendingPresentation = savedInstanceState?.getBundle(PRESENTATION)
        attach(savedInstanceState?.getByteArray(STATE), link)
    }

    private fun attach(saved: ByteArray?, link: String) {
        val config = resources.configuration
        val environment =
            Environment(
                getString(R.string.app_name),
                applicationInfo.dataDir + "/files",
                config.locales[0].toLanguageTag(),
                (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES,
                Build.VERSION.SDK_INT >= 34 &&
                    getSystemService(UiModeManager::class.java).contrast > 0f,
                !ValueAnimator.areAnimatorsEnabled(),
                "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_TYPE}",
                BuildConfig.MODULES,
                link,
            )
        session.attach(
            environment,
            saved,
            { frame ->
                frame.operations.filterIsInstance<Op.SetTheme>().lastOrNull()?.theme?.let { theme ->
                    reducedMotion = theme.reducedMotion
                    host.setBackgroundColor(android.graphics.Color.BLACK or theme.colors.first())
                    WindowCompat.getInsetsController(window, host).apply {
                        isAppearanceLightStatusBars = !theme.dark
                        isAppearanceLightNavigationBars = !theme.dark
                    }
                }
                views.apply(frame)
                if (frame.base == 0) {
                    views.restorePresentation(pendingPresentation)
                    pendingPresentation = null
                    // Count native initialization and layout in time to fully drawn.
                    host.doOnPreDraw { reportFullyDrawn() }
                }
                back.isEnabled = frame.canGoBack
            },
            ::showFailure,
        )
        if (Build.VERSION.SDK_INT >= 31) {
            session.send(
                Event.Appearance(
                    getColor(android.R.color.system_accent1_200) and 0xffffff,
                    getColor(android.R.color.system_accent1_700) and 0xffffff,
                )
            )
        }
    }

    private fun showFailure() {
        views.clear()
        back.isEnabled = false
        if (isFinishing || isDestroyed || failure?.isShowing == true) return
        failure =
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.startup_failed, getString(R.string.app_name)))
                .setPositiveButton(R.string.retry) { _, _ -> attach(null, "") }
                .setNegativeButton(R.string.close) { _, _ -> finish() }
                .setCancelable(false)
                .show()
    }

    private fun incomingLink(intent: Intent): String {
        if (!BuildConfig.LINKS || intent.action != Intent.ACTION_VIEW) return ""
        val uri = intent.data ?: return ""
        if (uri.scheme != packageName || uri.encodedAuthority != "open") return ""
        if (uri.query != null || uri.fragment != null) return ""
        return uri.encodedPath
            ?.takeIf { it.length <= 512 && it.all { c -> c == '/' || c in 'a'..'z' } }
            .orEmpty()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incomingLink(intent).takeIf { it.isNotEmpty() }?.let { session.send(Event.Link(it)) }
    }

    override fun onStart() {
        super.onStart()
        session.send(Event.Foreground(true))
    }

    override fun onStop() {
        session.send(Event.Foreground(false))
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putByteArray(STATE, session.snapshot)
        outState.putBundle(PRESENTATION, pendingPresentation ?: views.savePresentation())
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        session.detach()
        services.close()
        failure?.dismiss()
        views.clear()
        super.onDestroy()
    }

    private companion object {
        const val STATE = "native.snapshot"
        const val PRESENTATION = "native.presentation"
    }
}
