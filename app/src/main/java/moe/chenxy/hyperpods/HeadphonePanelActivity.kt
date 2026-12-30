package moe.chenxy.hyperpods

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.delay
import moe.chenxy.hyperpods.ui.AppTheme
import moe.chenxy.hyperpods.ui.components.*
import moe.chenxy.hyperpods.utils.*
import moe.chenxy.hyperpods.utils.data.*
import java.util.function.Consumer

class HeadphonePanelActivity : ComponentActivity() {
    private var blurListener: Consumer<Boolean>? = null
    private var panelBackground: GradientDrawable? = null
    private var blurEnabled = false
    private var dismissing = false
    private var dismissAnimator: ValueAnimator? = null
    private var lastPanelBlurPx = -1
    private var lastBehindBlurPx = -1
    private var lastDimAmount = -1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Suppress the system close transition so our in-window fade/scale exit does not cut or double-animate.
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        setFinishOnTouchOutside(true)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                dismissPanel(animated = true)
            }
        })
        val metrics = windowManager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val density = resources.displayMetrics.density
        val size = HeadphonePanelLayout.size(
            metrics.bounds.width() - insets.left - insets.right,
            metrics.bounds.height() - insets.top - insets.bottom, density)
        window.setGravity(Gravity.CENTER)
        window.setLayout((size.widthDp * density).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
        window.decorView.clipToOutline = true
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND or WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val listener = Consumer<Boolean> { enabled -> applyGlass(enabled) }
        blurListener = listener
        windowManager.addCrossWindowBlurEnabledListener(mainExecutor, listener)
        applyGlass(windowManager.isCrossWindowBlurEnabled)
        setContent { AppTheme(colorMode = 2) { Panel(this, size.maxHeightDp) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (dismissing && !isFinishing && !isDestroyed) {
            cancelDismissAnimation()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        if (dismissing) true else super.dispatchTouchEvent(ev)

    override fun finish() {
        dismissPanel(animated = true)
    }

    internal fun dismissPanel(animated: Boolean) {
        if (isFinishing || isDestroyed) return
        if (dismissing) {
            if (!animated) finishImmediately()
            return
        }
        val decorView = window.decorView
        val shouldAnimate = HeadphonePanelMotion.shouldAnimateExit(
            animated = animated,
            animatorsEnabled = ValueAnimator.areAnimatorsEnabled(),
            windowVisible = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && decorView.isAttachedToWindow,
            hasWindowSize = decorView.width > 0 && decorView.height > 0,
        )
        if (!shouldAnimate) {
            finishImmediately()
            return
        }
        dismissing = true
        decorView.pivotX = decorView.width / 2f
        decorView.pivotY = decorView.height / 2f
        val density = resources.displayMetrics.density
        dismissAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = HeadphonePanelMotion.EXIT_DURATION_MS
            interpolator = PathInterpolator(0.3f, 0f, 0.4f, 1f)
            addUpdateListener { animator ->
                val progress = animator.animatedValue as Float
                applyExitFrame(HeadphonePanelMotion.exitFrame(progress, blurEnabled, density))
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    dismissAnimator = null
                    if (!cancelled) finishImmediately()
                }
            })
            start()
        }
    }

    internal fun finishImmediately() {
        dismissAnimator?.cancel()
        dismissAnimator = null
        dismissing = true
        if (!isFinishing) super.finish()
    }

    private fun cancelDismissAnimation() {
        dismissAnimator?.cancel()
        dismissAnimator = null
        dismissing = false
        val decorView = window.decorView
        decorView.resetPivot()
        decorView.alpha = 1f
        decorView.scaleX = 1f
        decorView.scaleY = 1f
        applyGlass(blurEnabled)
    }

    private fun applyExitFrame(frame: HeadphonePanelMotion.Frame) {
        val decorView = window.decorView
        decorView.alpha = frame.alpha
        decorView.scaleX = frame.scale
        decorView.scaleY = frame.scale
        if (lastPanelBlurPx != frame.panelBlurRadiusPx) {
            lastPanelBlurPx = frame.panelBlurRadiusPx
            window.setBackgroundBlurRadius(frame.panelBlurRadiusPx)
        }
        // Fade only DecorView's BackgroundBlurDrawable layer so panelBackground is not double-faded by decorView.alpha.
        setBlurLayerAlpha(frame.panelBlurAlpha)
        if (lastBehindBlurPx != frame.behindBlurRadiusPx || lastDimAmount != frame.dimAmount) {
            lastBehindBlurPx = frame.behindBlurRadiusPx
            lastDimAmount = frame.dimAmount
            window.attributes = window.attributes.apply {
                blurBehindRadius = frame.behindBlurRadiusPx
                dimAmount = frame.dimAmount
            }
        }
    }

    private fun setBlurLayerAlpha(alpha: Int) {
        val background = window.decorView.background as? LayerDrawable ?: return
        if (background.numberOfLayers < 2) return
        val blurLayer = background.getDrawable(0)
        if (blurLayer !== panelBackground) blurLayer.alpha = alpha
    }

    private fun applyGlass(enabled: Boolean) {
        blurEnabled = enabled
        if (dismissing) return
        val density = resources.displayMetrics.density
        val resting = HeadphonePanelMotion.restingFrame(enabled, density)
        val background = GradientDrawable().apply {
            cornerRadius = 40 * density
            setColor(if (enabled) Color.argb(105, 112, 112, 120) else Color.rgb(66, 66, 72))
            setStroke(density.toInt().coerceAtLeast(1), Color.argb(66, 255, 255, 255))
        }
        panelBackground = background
        window.setBackgroundDrawable(background)
        lastPanelBlurPx = resting.panelBlurRadiusPx
        lastBehindBlurPx = resting.behindBlurRadiusPx
        lastDimAmount = resting.dimAmount
        window.setBackgroundBlurRadius(resting.panelBlurRadiusPx)
        setBlurLayerAlpha(resting.panelBlurAlpha)
        window.attributes = window.attributes.apply {
            blurBehindRadius = resting.behindBlurRadiusPx
            dimAmount = resting.dimAmount
        }
        Log.i("PODS-Panel", if (enabled) "Native window blur enabled" else
            "Cross-window blur unavailable; using readable opaque panel")
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finishImmediately()
    }

    override fun onDestroy() {
        dismissAnimator?.cancel()
        dismissAnimator = null
        blurListener?.let(windowManager::removeCrossWindowBlurEnabledListener)
        blurListener = null
        super.onDestroy()
    }
}

@Composable
private fun Panel(activity: HeadphonePanelActivity, maxHeightDp: Float) {
    var info by remember { mutableStateOf<AACPManager.Companion.AirPodsInformation?>(null) }
    var name by remember { mutableStateOf<String?>(null) }
    var battery by remember { mutableStateOf(BatteryParams()) }
    var diagnostics by remember { mutableStateOf<Bundle?>(null) }
    var values by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var hostPending by remember { mutableStateOf(false) }
    var modeState by remember { mutableStateOf(PanelModeState()) }
    var request by remember { mutableIntStateOf(0) }
    DisposableEffect(activity) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!HyperPodsBroadcasts.isTrusted(context, this, HyperPodsBroadcasts.BLUETOOTH)) return
                when (intent.action) {
                    HyperPodsAction.ACTION_PODS_CONNECTED -> {
                        info = HyperPodsBroadcasts.readParcelable(
                            intent, "device_info", AACPManager.Companion.AirPodsInformation::class.java)
                        name = intent.getStringExtra("device_name")
                    }
                    HyperPodsAction.ACTION_PODS_DISCONNECTED -> activity.dismissPanel(animated = true)
                    HyperPodsAction.ACTION_PODS_BATTERY_CHANGED ->
                        HyperPodsBroadcasts.readParcelable(intent, "status", BatteryParams::class.java)?.let { battery = it }
                    HyperPodsAction.ACTION_PODS_DIAGNOSTICS -> {
                        diagnostics = intent.getBundleExtra("diagnostics")
                        modeState = modeState.report(diagnostics?.getInt("noise_mode_reported", 0) ?: 0)
                    }
                    HyperPodsAction.ACTION_PODS_SETTINGS_STATE -> {
                        val bundle = intent.getBundleExtra("settings") ?: return
                        values = bundle.keySet().filter { it in PodsSettings.identifiers }.associateWith { bundle.getInt(it) }
                        val waiting = intent.getStringArrayListExtra("pending").orEmpty() +
                            intent.getStringArrayListExtra("unconfirmed").orEmpty()
                        hostPending = PodsSettings.NOISE_MODE in waiting
                    }
                    HyperPodsAction.ACTION_PODS_SETTING_RESULT -> {
                        if (intent.getStringExtra("key") == PodsSettings.NOISE_MODE &&
                            !intent.getBooleanExtra("pending", false)) {
                            if (!intent.getBooleanExtra("success", false)) modeState = modeState.fail()
                        }
                    }
                }
            }
        }
        activity.registerReceiver(receiver, IntentFilter().apply {
            listOf(HyperPodsAction.ACTION_PODS_CONNECTED, HyperPodsAction.ACTION_PODS_DISCONNECTED,
                HyperPodsAction.ACTION_PODS_BATTERY_CHANGED,
                HyperPodsAction.ACTION_PODS_DIAGNOSTICS, HyperPodsAction.ACTION_PODS_SETTINGS_STATE,
                HyperPodsAction.ACTION_PODS_SETTING_RESULT).forEach(::addAction)
        }, Context.RECEIVER_EXPORTED)
        HyperPodsBroadcasts.send(activity, Intent(HyperPodsAction.ACTION_PODS_UI_INIT), HyperPodsBroadcasts.BLUETOOTH)
        onDispose { activity.unregisterReceiver(receiver) }
    }
    LaunchedEffect(request) {
        if (request > 0) {
            delay(6500)
            if (modeState.requested != null) modeState = modeState.fail()
        }
    }
    val model = info?.modelNumber?.let(AirPodsModels::getModelByModelNumber)
    HeadphonePanelContent(
        activity = activity,
        name = info?.name?.takeIf { it.isNotBlank() } ?: name,
        battery = battery,
        model = model,
        diagnostics = diagnostics,
        modeState = modeState,
        hostPending = hostPending,
        allowedModes = if (PodsSettings.supports(PodsSettings.NOISE_MODE, model))
            PodsSettings.allowedNoiseModes(model, values) else emptySet(),
        maxHeightDp = maxHeightDp,
        connected = info != null,
        onMode = { mode ->
            modeState = modeState.select(mode)
            request++
            HyperPodsBroadcasts.send(activity, Intent(HyperPodsAction.ACTION_ANC_SELECT)
                .putExtra("status", mode), HyperPodsBroadcasts.BLUETOOTH)
        },
        onMore = {
            activity.startActivity(Intent(activity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            activity.finishImmediately()
        },
        onClose = { activity.dismissPanel(animated = true) },
    )
}
