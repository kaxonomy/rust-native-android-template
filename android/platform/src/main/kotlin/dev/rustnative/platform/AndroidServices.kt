package dev.rustnative.platform

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Activity-scoped adapter. Construct in onCreate and call dispatch and close on the main thread.
 */
class AndroidServices(
    private val activity: ComponentActivity,
    private val policy: ServicePolicy,
    private val result: (ServiceReply) -> Unit,
) : AutoCloseable {
    private enum class Prompt {
        Permission,
        Picker,
        Camera,
    }

    private data class PendingPrompt(val kind: Prompt, val ticket: Int)

    private class Work(val ticket: Int, val discard: () -> Unit) {
        val cancelled = AtomicBoolean()
        lateinit var task: Runnable
    }

    private var closed = false
    private var pendingPrompt: PendingPrompt? = null
    private var work: Work? = null
    private var draining: Prompt? = null
    private val main = Handler(Looper.getMainLooper())
    private val lifetime =
        object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = close()
        }

    init {
        requireMain()
        draining =
            activity.savedStateRegistry.consumeRestoredStateForKey(STATE)?.getString(PROMPT)?.let {
                name ->
                Prompt.entries.firstOrNull { it.name == name }
            }
        activity.savedStateRegistry.registerSavedStateProvider(STATE) {
            Bundle().apply { putString(PROMPT, (pendingPrompt?.kind ?: draining)?.name) }
        }
        activity.lifecycle.addObserver(lifetime)
    }

    private val permission =
        if (registers(Capability.Permission, Prompt.Permission)) {
            activity.activityResultRegistry.register(
                "$STATE.permission",
                activity,
                ActivityResultContracts.RequestPermission(),
            ) { granted ->
                promptResult(Prompt.Permission) {
                    if (granted) Outcome.Flag(true) else Outcome.Failed(Failure.Denied)
                }
            }
        } else null

    private val picker =
        if (registers(Capability.PickFile, Prompt.Picker)) {
            activity.activityResultRegistry.register(
                "$STATE.picker",
                activity,
                ActivityResultContracts.GetContent(),
            ) { uri ->
                promptResult(Prompt.Picker) {
                    val value = uri?.toString()
                    when {
                        value == null -> Outcome.Failed(Failure.Cancelled)
                        contentAuthority(value) == null -> Outcome.Failed(Failure.Invalid)
                        else -> Outcome.Text(value)
                    }
                }
            }
        } else null

    private val camera =
        if (registers(Capability.Camera, Prompt.Camera)) {
            val contract =
                object : ActivityResultContracts.TakePicture() {
                    override fun createIntent(context: Context, input: Uri): Intent =
                        super.createIntent(context, input).apply {
                            clipData = ClipData.newRawUri(null, input)
                            addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            )
                        }
                }
            activity.activityResultRegistry.register("$STATE.camera", activity, contract) { saved ->
                promptResult(Prompt.Camera) {
                    if (saved) Outcome.Done else Outcome.Failed(Failure.Cancelled)
                }
            }
        } else null

    fun dispatch(call: ServiceCall) {
        requireMain()
        val rejection =
            if (closed || activity.isFinishing || activity.isDestroyed) Failure.Cancelled
            else policy.check(call)
        if (rejection != null) {
            reply(call.ticket, Outcome.Failed(rejection))
            return
        }

        val ticket = call.ticket
        val outcome =
            try {
                when (val service = call.service) {
                    is Service.Permission -> requestPermission(ticket, service.name)
                    is Service.Notify -> postNotification(activity, policy, ticket, service)
                    is Service.Clipboard -> copy(service.text)
                    Service.Haptic ->
                        Outcome.Flag(
                            activity.window.decorView.performHapticFeedback(
                                HapticFeedbackConstants.CONTEXT_CLICK
                            )
                        )
                    is Service.PickFile ->
                        launch(ticket, Prompt.Picker, picker, service.mime.lowercase(Locale.ROOT))
                    is Service.Camera -> capture(ticket, service.destination)
                    is Service.Share -> share(service.text)
                    is Service.OpenUrl ->
                        startExternal(
                            Intent(Intent.ACTION_VIEW, service.url.toUri())
                                .addCategory(Intent.CATEGORY_BROWSABLE)
                        )
                    is Service.Keyboard -> keyboard(service.show)
                    is Service.SystemBars -> systemBars(service.lightIcons)
                    Service.DeviceInfo -> Outcome.Text("Android API ${Build.VERSION.SDK_INT}")
                    Service.Connectivity -> queryConnectivity(activity)
                    is Service.Background -> {
                        val enqueue = policy.jobs.getValue(service.job)
                        schedule(ticket) {
                            enqueue()
                            Outcome.Done
                        }
                    }
                    is Service.SecurePut -> {
                        val context = activity.applicationContext
                        val key = service.key
                        val value = service.value.copyOf()
                        schedule(ticket, discard = { value.fill(0) }) {
                            SecureStore(context).put(key, value)
                        }
                    }
                    is Service.SecureGet -> {
                        val context = activity.applicationContext
                        schedule(ticket) { SecureStore(context).get(service.key) }
                    }
                    is Service.SecureDelete -> {
                        val context = activity.applicationContext
                        schedule(ticket) { SecureStore(context).delete(service.key) }
                    }
                }
            } catch (_: ActivityNotFoundException) {
                Outcome.Failed(Failure.Unsupported)
            } catch (_: PackageManager.NameNotFoundException) {
                Outcome.Failed(Failure.Unavailable)
            } catch (_: SecurityException) {
                Outcome.Failed(Failure.Denied)
            } catch (_: IllegalStateException) {
                Outcome.Failed(Failure.Unavailable)
            } catch (_: IllegalArgumentException) {
                Outcome.Failed(Failure.Invalid)
            }
        if (outcome != null) reply(ticket, outcome)
    }

    override fun close() {
        requireMain()
        if (closed) return
        closed = true
        activity.lifecycle.removeObserver(lifetime)
        activity.savedStateRegistry.unregisterSavedStateProvider(STATE)
        permission?.unregister()
        picker?.unregister()
        camera?.unregister()

        val pendingTicket = pendingPrompt?.ticket
        pendingPrompt = null
        val running = work
        work = null
        if (running != null) {
            running.cancelled.set(true)
            if (executor.remove(running.task)) running.discard()
        }
        pendingTicket?.let { reply(it, Outcome.Failed(Failure.Cancelled)) }
        running?.let { reply(it.ticket, Outcome.Failed(Failure.Cancelled)) }
    }

    @Suppress("DEPRECATION")
    private fun requestPermission(ticket: Int, name: String): Outcome? {
        val packageManager = activity.packageManager
        val info =
            try {
                packageManager.getPermissionInfo(name, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return Outcome.Failed(Failure.Unsupported)
            }
        if (
            info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE !=
                PermissionInfo.PROTECTION_DANGEROUS
        ) {
            return Outcome.Failed(Failure.Unsupported)
        }
        if (!declaresPermission(name)) return Outcome.Failed(Failure.Missing)
        if (activity.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED) {
            return Outcome.Flag(true)
        }
        return launch(ticket, Prompt.Permission, permission, name)
    }

    @Suppress("DEPRECATION")
    private fun declaresPermission(name: String): Boolean =
        activity.packageManager
            .getPackageInfo(activity.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
            ?.contains(name) == true

    private fun copy(text: String): Outcome {
        val clipboard =
            activity.getSystemService(ClipboardManager::class.java)
                ?: return Outcome.Failed(Failure.Unavailable)
        clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
        return Outcome.Done
    }

    @Suppress("DEPRECATION")
    private fun capture(ticket: Int, destination: String): Outcome? {
        val authority =
            contentAuthority(destination, forCamera = true)
                ?: return Outcome.Failed(Failure.Invalid)
        val provider =
            activity.packageManager.resolveContentProvider(authority, 0)
                ?: return Outcome.Failed(Failure.Missing)
        if (
            provider.packageName != activity.packageName ||
                provider.exported ||
                !provider.grantUriPermissions
        ) {
            return Outcome.Failed(Failure.Denied)
        }
        return launch(ticket, Prompt.Camera, camera, destination.toUri())
    }

    private fun share(text: String): Outcome {
        val send =
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        return startExternal(Intent.createChooser(send, null))
    }

    private fun startExternal(intent: Intent): Outcome {
        externalFailure()?.let {
            return Outcome.Failed(it)
        }
        activity.startActivity(intent)
        return Outcome.Done
    }

    @Suppress("DEPRECATION")
    private fun keyboard(show: Boolean): Outcome {
        if (!resumed()) return Outcome.Failed(Failure.Unavailable)
        val focus = activity.currentFocus
        if (show && (focus == null || !focus.isAttachedToWindow || !focus.onCheckIsTextEditor())) {
            return Outcome.Failed(Failure.Unavailable)
        }
        val decor = activity.window.decorView
        if (Build.VERSION.SDK_INT >= 30) {
            val controller =
                decor.windowInsetsController ?: return Outcome.Failed(Failure.Unavailable)
            if (show) controller.show(WindowInsets.Type.ime())
            else controller.hide(WindowInsets.Type.ime())
            return Outcome.Done
        }
        val manager =
            activity.getSystemService(InputMethodManager::class.java)
                ?: return Outcome.Failed(Failure.Unavailable)
        val requested =
            if (show) manager.showSoftInput(focus, InputMethodManager.SHOW_IMPLICIT)
            else manager.hideSoftInputFromWindow(decor.windowToken, 0)
        return if (requested) Outcome.Done else Outcome.Failed(Failure.Unavailable)
    }

    @Suppress("DEPRECATION")
    private fun systemBars(lightIcons: Boolean): Outcome {
        val decor = activity.window.decorView
        if (Build.VERSION.SDK_INT >= 30) {
            val mask =
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            val controller =
                decor.windowInsetsController ?: return Outcome.Failed(Failure.Unavailable)
            controller.setSystemBarsAppearance(if (lightIcons) 0 else mask, mask)
        } else {
            val mask =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            val flags = decor.systemUiVisibility
            decor.systemUiVisibility = if (lightIcons) flags and mask.inv() else flags or mask
        }
        return Outcome.Done
    }

    private fun <I> launch(
        ticket: Int,
        kind: Prompt,
        launcher: ActivityResultLauncher<I>?,
        input: I,
    ): Outcome? {
        if (launcher == null) return Outcome.Failed(Failure.Unsupported)
        externalFailure()?.let {
            return Outcome.Failed(it)
        }
        pendingPrompt = PendingPrompt(kind, ticket)
        try {
            launcher.launch(input)
        } catch (failure: RuntimeException) {
            pendingPrompt = null
            throw failure
        }
        return null
    }

    private fun promptResult(kind: Prompt, outcome: () -> Outcome) {
        if (closed) return
        if (draining == kind) {
            draining = null
            return
        }
        val pending = pendingPrompt ?: return
        if (pending.kind != kind) return
        pendingPrompt = null
        reply(pending.ticket, outcome())
    }

    private fun registers(capability: Capability, kind: Prompt): Boolean =
        capability in policy.enabled || draining == kind

    private fun externalFailure(): Failure? =
        when {
            !resumed() -> Failure.Unavailable
            pendingPrompt != null || draining != null -> Failure.Busy
            else -> null
        }

    private fun resumed(): Boolean =
        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun schedule(ticket: Int, discard: () -> Unit = {}, action: () -> Outcome): Outcome? {
        if (work != null) {
            discard()
            return Outcome.Failed(Failure.Busy)
        }
        val running = Work(ticket, discard)
        val caller = WeakReference(this)
        val handler = main
        work = running
        running.task = Runnable {
            val outcome =
                try {
                    if (running.cancelled.get()) Outcome.Failed(Failure.Cancelled) else action()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    Outcome.Failed(Failure.Cancelled)
                } catch (_: Exception) {
                    Outcome.Failed(Failure.Unavailable)
                } finally {
                    discard()
                }
            if (
                running.cancelled.get() ||
                    !handler.post {
                        val services = caller.get()
                        if (services != null && services.work === running) {
                            services.work = null
                            services.reply(ticket, outcome)
                        } else if (outcome is Outcome.Bytes) {
                            outcome.value.fill(0)
                        }
                    }
            ) {
                if (outcome is Outcome.Bytes) outcome.value.fill(0)
            }
        }
        try {
            executor.execute(running.task)
        } catch (_: RejectedExecutionException) {
            work = null
            discard()
            return Outcome.Failed(Failure.Busy)
        }
        return null
    }

    private fun reply(ticket: Int, outcome: Outcome) = result(ServiceReply(ticket, outcome))

    private companion object {
        const val STATE = "dev.rustnative.platform.services"
        const val PROMPT = "prompt"

        val executor by lazy {
            ThreadPoolExecutor(
                    1,
                    1,
                    30,
                    TimeUnit.SECONDS,
                    ArrayBlockingQueue(8),
                    { task -> Thread(task, "native-platform") },
                )
                .apply { allowCoreThreadTimeOut(true) }
        }

        fun requireMain() {
            check(Looper.myLooper() == Looper.getMainLooper())
        }
    }
}
