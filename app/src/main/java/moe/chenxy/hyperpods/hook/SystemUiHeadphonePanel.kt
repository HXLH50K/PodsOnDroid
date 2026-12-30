package moe.chenxy.hyperpods.hook

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import moe.chenxy.hyperpods.BuildConfig
import moe.chenxy.hyperpods.R
import moe.chenxy.hyperpods.utils.AACPManager
import moe.chenxy.hyperpods.utils.AirPodsBase
import moe.chenxy.hyperpods.utils.AirPodsModels
import moe.chenxy.hyperpods.utils.HeadphonePanelLayout
import moe.chenxy.hyperpods.utils.HeadphonePanelMotion
import moe.chenxy.hyperpods.utils.HyperPodsBroadcasts
import moe.chenxy.hyperpods.utils.PanelMediaVolume
import moe.chenxy.hyperpods.utils.PanelModeState
import moe.chenxy.hyperpods.utils.PodsSettings
import moe.chenxy.hyperpods.utils.StatusFreshness
import moe.chenxy.hyperpods.utils.data.BatteryParams
import moe.chenxy.hyperpods.utils.data.HyperPodsAction
import moe.chenxy.hyperpods.utils.data.PodBatteryParams
import java.util.function.Consumer
import kotlin.math.roundToInt

/**
 * Control Center headphone panel hosted inside SystemUI as TYPE_STATUS_BAR_SUB_PANEL (layer 181000)
 * so it floats directly over NotificationShade (layer 171000) without collapsing Control Center.
 */
internal class SystemUiHeadphonePanel(
    private val hostContext: Context,
    private val podsResources: Resources,
    initialName: String?,
    initialModelNumber: String?,
    private val onCollapseControlCenter: () -> Unit,
    private val onClosed: () -> Unit,
) : Dialog(hostContext, android.R.style.Theme_Translucent_NoTitleBar) {

    companion object {
        private const val TAG = "PODS-Panel"
        private const val TYPE_STATUS_BAR_SUB_PANEL = 2017
        private const val ACTION_CLOSE_SYSTEM_DIALOGS = "android.intent.action.CLOSE_SYSTEM_DIALOGS"
        private const val PANEL_SECONDARY = 0xA6FFFFFF.toInt()
        private const val PANEL_CONTROL = 0x30000000
        private const val SELECTED_PILL_BG = 0xEBFFFFFF.toInt()
        private const val SELECTED_FG = 0xFF414147.toInt()
        private const val CHARGING_GREEN = 0xFF86E983.toInt()
        private const val VOLUME_ACTIVE_TINT = 0xFF55555A.toInt()
        private val MODE_LABELS = intArrayOf(
            R.string.off,
            R.string.noise_cancellation_title,
            R.string.dashboard_transparency,
            R.string.adaptive_title,
        )
        private val MODE_ICONS = intArrayOf(
            R.drawable.dashboard_mode_off,
            R.drawable.dashboard_mode_anc,
            R.drawable.dashboard_mode_transparency,
            R.drawable.dashboard_mode_adaptive,
        )
    }

    private class BatterySlot(
        val container: LinearLayout,
        val icon: ImageView,
        val percent: TextView,
        val charging: ImageView,
    )

    private class ModeSlot(
        val mode: Int,
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView,
    )

    private class MaxHeightScrollView(context: Context, private val maxHeightPx: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val capped = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, capped)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val windowManager = requireNotNull(hostContext.getSystemService(WindowManager::class.java))
    private val mediaVolume = PanelMediaVolume(requireNotNull(hostContext.getSystemService(AudioManager::class.java)))
    private val density = hostContext.resources.displayMetrics.density
    private val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private var blurListener: Consumer<Boolean>? = null
    private var panelBackground: GradientDrawable? = null
    private var blurEnabled = false
    private var entering = false
    private var dismissing = false
    private var cleanedUp = false
    private var enterAnimator: ValueAnimator? = null
    private var dismissAnimator: ValueAnimator? = null
    private var lastPanelBlurPx = -1
    private var lastBehindBlurPx = -1
    private var lastDimAmount = -1f

    private var info: AACPManager.Companion.AirPodsInformation? = null
    private var deviceName: String? = initialName
    private var fallbackModelNumber: String? = initialModelNumber
    private var battery = BatteryParams()
    private var diagnostics: Bundle? = null
    private var settingValues: Map<String, Int> = emptyMap()
    private var hostPending = false
    private var modeState = PanelModeState()
    private var volumeReading: PanelMediaVolume.Reading? = null
    private var volumeErrorRes: Int? = null
    private var trackingVolume = false

    private var receiversRegistered = false
    private var backCallbackRegistered = false
    private val backCallback = OnBackInvokedCallback { dismissPanel(animated = true) }

    private lateinit var titleView: TextView
    private lateinit var leftBattery: BatterySlot
    private lateinit var rightBattery: BatterySlot
    private lateinit var caseBattery: BatterySlot
    private lateinit var staleBatteryView: TextView
    private lateinit var heroImageView: ImageView
    private lateinit var connectionStatusView: TextView
    private lateinit var noiseSection: LinearLayout
    private lateinit var noiseRow: LinearLayout
    private lateinit var noiseStatusView: TextView
    private lateinit var noiseSpacer: View
    private val modeSlots = mutableListOf<ModeSlot>()
    private var renderedAllowedModes: Set<Int> = emptySet()
    private lateinit var volumeSeekBar: SeekBar
    private lateinit var volumeIconView: ImageView
    private lateinit var volumeMessageView: TextView

    private val modeTimeout = Runnable {
        if (modeState.requested != null) {
            modeState = modeState.fail()
            renderState()
        }
    }

    private val volumePoller = object : Runnable {
        override fun run() {
            if (cleanedUp) return
            pollMediaVolume()
            handler.postDelayed(this, 500L)
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (cleanedUp) return
            if (!HyperPodsBroadcasts.isTrusted(context, this, HyperPodsBroadcasts.BLUETOOTH)) return
            when (intent.action) {
                HyperPodsAction.ACTION_PODS_CONNECTED -> {
                    info = HyperPodsBroadcasts.readParcelable(
                        intent, "device_info", AACPManager.Companion.AirPodsInformation::class.java)
                    deviceName = intent.getStringExtra("device_name") ?: deviceName
                    renderState()
                }
                HyperPodsAction.ACTION_PODS_DISCONNECTED -> dismissPanel(animated = true)
                HyperPodsAction.ACTION_PODS_BATTERY_CHANGED -> {
                    HyperPodsBroadcasts.readParcelable(intent, "status", BatteryParams::class.java)?.let {
                        battery = it
                        renderState()
                    }
                }
                HyperPodsAction.ACTION_PODS_DIAGNOSTICS -> {
                    diagnostics = intent.getBundleExtra("diagnostics")
                    modeState = modeState.report(diagnostics?.getInt("noise_mode_reported", 0) ?: 0)
                    if (modeState.requested == null) handler.removeCallbacks(modeTimeout)
                    renderState()
                }
                HyperPodsAction.ACTION_PODS_SETTINGS_STATE -> {
                    val bundle = intent.getBundleExtra("settings") ?: return
                    settingValues = bundle.keySet().filter { it in PodsSettings.identifiers }
                        .associateWith { bundle.getInt(it) }
                    val waiting = intent.getStringArrayListExtra("pending").orEmpty() +
                        intent.getStringArrayListExtra("unconfirmed").orEmpty()
                    hostPending = PodsSettings.NOISE_MODE in waiting
                    renderState()
                }
                HyperPodsAction.ACTION_PODS_SETTING_RESULT -> {
                    if (intent.getStringExtra("key") == PodsSettings.NOISE_MODE &&
                        !intent.getBooleanExtra("pending", false)) {
                        if (!intent.getBooleanExtra("success", false)) {
                            handler.removeCallbacks(modeTimeout)
                            modeState = modeState.fail()
                            renderState()
                        }
                    }
                }
            }
        }
    }

    private val systemDismissReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!cleanedUp) dismissPanel(animated = false)
        }
    }

    fun showPanel() {
        val metrics = windowManager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val size = HeadphonePanelLayout.size(
            metrics.bounds.width() - insets.left - insets.right,
            metrics.bounds.height() - insets.top - insets.bottom,
            density,
        )
        val widthPx = (size.widthDp * density).toInt()
        val maxHeightPx = (size.maxHeightDp * density).toInt()

        val dialogWindow = requireNotNull(window)
        dialogWindow.requestFeature(Window.FEATURE_NO_TITLE)
        dialogWindow.setType(TYPE_STATUS_BAR_SUB_PANEL)
        dialogWindow.setFormat(PixelFormat.TRANSLUCENT)
        dialogWindow.setGravity(Gravity.CENTER)
        dialogWindow.setWindowAnimations(0)
        dialogWindow.clearFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        dialogWindow.addFlags(
            WindowManager.LayoutParams.FLAG_BLUR_BEHIND or
                WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setCancelable(true)
        setCanceledOnTouchOutside(true)

        val root = buildContent(maxHeightPx)
        setContentView(root)
        dialogWindow.setLayout(widthPx, WindowManager.LayoutParams.WRAP_CONTENT)
        dialogWindow.decorView.clipToOutline = true

        val listener = Consumer<Boolean> { enabled -> applyGlass(enabled) }
        blurListener = listener
        windowManager.addCrossWindowBlurEnabledListener(hostContext.mainExecutor, listener)
        applyGlass(windowManager.isCrossWindowBlurEnabled)

        registerReceivers()
        pollMediaVolume()
        renderState()
        handler.postDelayed(volumePoller, 500L)

        if (ValueAnimator.areAnimatorsEnabled()) {
            entering = true
            applyMotionFrame(HeadphonePanelMotion.enterFrame(0f, blurEnabled, density))
        }
        show()

        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        backCallbackRegistered = true

        if (entering) {
            val decorView = dialogWindow.decorView
            decorView.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (decorView.viewTreeObserver.isAlive) {
                        decorView.viewTreeObserver.removeOnPreDrawListener(this)
                    }
                    startEnterAnimation()
                    return true
                }
            })
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        if (dismissing) true else super.dispatchTouchEvent(ev)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (dismissing) return true
        if (event.action == MotionEvent.ACTION_OUTSIDE ||
            (event.action == MotionEvent.ACTION_DOWN && isOutsideDecor(event))) {
            dismissPanel(animated = true)
            return true
        }
        return super.onTouchEvent(event)
    }

    override fun cancel() {
        dismissPanel(animated = true)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        dismissPanel(animated = true)
    }

    fun dismissPanel(animated: Boolean) {
        if (cleanedUp) return
        if (dismissing) {
            if (!animated) finishDismiss()
            return
        }
        enterAnimator?.cancel()
        enterAnimator = null
        entering = false

        val decorView = window?.decorView
        val shouldAnimate = decorView != null && HeadphonePanelMotion.shouldAnimateExit(
            animated = animated,
            animatorsEnabled = ValueAnimator.areAnimatorsEnabled(),
            windowVisible = isShowing && decorView.isAttachedToWindow,
            hasWindowSize = decorView.width > 0 && decorView.height > 0,
        )
        if (!shouldAnimate) {
            finishDismiss()
            return
        }
        dismissing = true
        decorView.pivotX = decorView.width / 2f
        decorView.pivotY = decorView.height / 2f
        dismissAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = HeadphonePanelMotion.EXIT_DURATION_MS
            interpolator = PathInterpolator(0.3f, 0f, 0.4f, 1f)
            addUpdateListener { animator ->
                val progress = animator.animatedValue as Float
                applyMotionFrame(HeadphonePanelMotion.exitFrame(progress, blurEnabled, density))
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    dismissAnimator = null
                    if (!cancelled) finishDismiss()
                }
            })
            start()
        }
    }

    private fun startEnterAnimation() {
        if (cleanedUp || dismissing || !entering) return
        val decorView = window?.decorView ?: return
        if (decorView.width <= 0 || decorView.height <= 0) {
            entering = false
            applyMotionFrame(HeadphonePanelMotion.restingFrame(blurEnabled, density))
            return
        }
        decorView.pivotX = decorView.width / 2f
        decorView.pivotY = decorView.height / 2f
        enterAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = HeadphonePanelMotion.ENTER_DURATION_MS
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { animator ->
                val progress = animator.animatedValue as Float
                applyMotionFrame(HeadphonePanelMotion.enterFrame(progress, blurEnabled, density))
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    enterAnimator = null
                    entering = false
                    if (!dismissing && !cleanedUp) {
                        applyMotionFrame(HeadphonePanelMotion.restingFrame(blurEnabled, density))
                    }
                }
            })
            start()
        }
    }

    private fun finishDismiss() {
        if (cleanedUp) return
        cleanedUp = true
        dismissing = true
        entering = false
        enterAnimator?.cancel()
        enterAnimator = null
        dismissAnimator?.cancel()
        dismissAnimator = null
        handler.removeCallbacks(volumePoller)
        handler.removeCallbacks(modeTimeout)
        if (backCallbackRegistered) {
            runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback) }
            backCallbackRegistered = false
        }
        blurListener?.let {
            runCatching { windowManager.removeCrossWindowBlurEnabledListener(it) }
        }
        blurListener = null
        if (receiversRegistered) {
            runCatching { hostContext.unregisterReceiver(bluetoothReceiver) }
            runCatching { hostContext.unregisterReceiver(systemDismissReceiver) }
            receiversRegistered = false
        }
        runCatching {
            HyperPodsBroadcasts.send(
                hostContext,
                Intent(HyperPodsAction.ACTION_PODS_PANEL_CLOSED),
                HyperPodsBroadcasts.BLUETOOTH,
            )
        }
        runCatching { super.dismiss() }
        onClosed()
    }

    private fun isOutsideDecor(event: MotionEvent): Boolean {
        val decor = window?.decorView ?: return false
        val x = event.x.toInt()
        val y = event.y.toInt()
        return x < 0 || y < 0 || x >= decor.width || y >= decor.height
    }

    private fun applyMotionFrame(frame: HeadphonePanelMotion.Frame) {
        val dialogWindow = window ?: return
        val decorView = dialogWindow.decorView
        decorView.alpha = frame.alpha
        decorView.scaleX = frame.scale
        decorView.scaleY = frame.scale
        if (lastPanelBlurPx != frame.panelBlurRadiusPx) {
            lastPanelBlurPx = frame.panelBlurRadiusPx
            dialogWindow.setBackgroundBlurRadius(frame.panelBlurRadiusPx)
        }
        // Fade only DecorView's BackgroundBlurDrawable layer so panelBackground is not double-faded by decorView.alpha.
        setBlurLayerAlpha(frame.panelBlurAlpha)
        if (lastBehindBlurPx != frame.behindBlurRadiusPx || lastDimAmount != frame.dimAmount) {
            lastBehindBlurPx = frame.behindBlurRadiusPx
            lastDimAmount = frame.dimAmount
            dialogWindow.attributes = dialogWindow.attributes.apply {
                blurBehindRadius = frame.behindBlurRadiusPx
                dimAmount = frame.dimAmount
            }
        }
    }

    private fun setBlurLayerAlpha(alpha: Int) {
        val background = window?.decorView?.background as? LayerDrawable ?: return
        if (background.numberOfLayers < 2) return
        val blurLayer = background.getDrawable(0)
        if (blurLayer !== panelBackground) blurLayer.alpha = alpha
    }

    private fun applyGlass(enabled: Boolean) {
        blurEnabled = enabled
        if (dismissing || cleanedUp) return
        val dialogWindow = window ?: return
        val resting = HeadphonePanelMotion.restingFrame(enabled, density)
        val background = GradientDrawable().apply {
            cornerRadius = 40f * density
            setColor(if (enabled) Color.argb(105, 112, 112, 120) else Color.rgb(66, 66, 72))
            setStroke(density.toInt().coerceAtLeast(1), Color.argb(66, 255, 255, 255))
        }
        panelBackground = background
        dialogWindow.setBackgroundDrawable(background)
        if (!entering) {
            lastPanelBlurPx = resting.panelBlurRadiusPx
            lastBehindBlurPx = resting.behindBlurRadiusPx
            lastDimAmount = resting.dimAmount
            dialogWindow.setBackgroundBlurRadius(resting.panelBlurRadiusPx)
            setBlurLayerAlpha(resting.panelBlurAlpha)
            dialogWindow.attributes = dialogWindow.attributes.apply {
                blurBehindRadius = resting.behindBlurRadiusPx
                dimAmount = resting.dimAmount
            }
        }
        Log.i(TAG, if (enabled) "Native window blur enabled (SystemUI overlay)" else
            "Cross-window blur unavailable; using readable opaque panel (SystemUI overlay)")
    }

    private fun registerReceivers() {
        hostContext.registerReceiver(bluetoothReceiver, IntentFilter().apply {
            listOf(
                HyperPodsAction.ACTION_PODS_CONNECTED,
                HyperPodsAction.ACTION_PODS_DISCONNECTED,
                HyperPodsAction.ACTION_PODS_BATTERY_CHANGED,
                HyperPodsAction.ACTION_PODS_DIAGNOSTICS,
                HyperPodsAction.ACTION_PODS_SETTINGS_STATE,
                HyperPodsAction.ACTION_PODS_SETTING_RESULT,
            ).forEach(::addAction)
        }, null, handler, Context.RECEIVER_EXPORTED)
        hostContext.registerReceiver(systemDismissReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(ACTION_CLOSE_SYSTEM_DIALOGS)
        }, null, handler, Context.RECEIVER_EXPORTED)
        receiversRegistered = true
        HyperPodsBroadcasts.send(hostContext, Intent(HyperPodsAction.ACTION_PODS_UI_INIT), HyperPodsBroadcasts.BLUETOOTH)
    }

    private fun buildContent(maxHeightPx: Int): View {
        val scroll = MaxHeightScrollView(hostContext, maxHeightPx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, 40f * density)
                }
            }
            clipToOutline = true
        }

        val pad = dp(16)
        val column = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        // Header row: device name + close button
        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(8), dp(6), 0, 0)
        }
        titleView = TextView(hostContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = mediumTypeface
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeButton = FrameLayout(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            contentDescription = podsResources.getString(R.string.panel_close)
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissPanel(animated = true) }
            addView(ImageView(hostContext).apply {
                layoutParams = FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER)
                setImageDrawable(podsResources.getDrawable(R.drawable.panel_close, null))
                setColorFilter(PANEL_SECONDARY, PorterDuff.Mode.SRC_IN)
            })
        }
        header.addView(titleView)
        header.addView(closeButton)
        column.addView(header)

        // Battery row
        val batteryRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(8), 0, dp(8), 0)
        }
        leftBattery = createBatterySlot(marginEndDp = 12)
        rightBattery = createBatterySlot(marginEndDp = 12)
        caseBattery = createBatterySlot(marginEndDp = 0)
        batteryRow.addView(leftBattery.container)
        batteryRow.addView(rightBattery.container)
        batteryRow.addView(caseBattery.container)
        column.addView(batteryRow)

        staleBatteryView = TextView(hostContext).apply {
            text = podsResources.getString(R.string.panel_battery_retained)
            setTextColor(PANEL_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPaddingRelative(dp(8), dp(4), 0, 0)
            visibility = View.GONE
        }
        column.addView(staleBatteryView)

        // Hero earbud artwork
        val heroContainer = FrameLayout(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(172))
        }
        heroImageView = ImageView(hostContext).apply {
            layoutParams = FrameLayout.LayoutParams(dp(156), dp(156), Gravity.CENTER)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        heroContainer.addView(heroImageView)
        column.addView(heroContainer)

        // Connection status
        connectionStatusView = TextView(hostContext).apply {
            setTextColor(PANEL_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPaddingRelative(dp(8), dp(8), dp(8), dp(8))
            visibility = View.GONE
        }
        column.addView(connectionStatusView)

        // Noise control card
        noiseSection = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val noiseCard = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(PANEL_CONTROL, 24f)
            val cardPad = dp(12)
            setPadding(cardPad, cardPad, cardPad, cardPad)
        }
        noiseCard.addView(TextView(hostContext).apply {
            text = podsResources.getString(R.string.dashboard_noise)
            setTextColor(PANEL_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPaddingRelative(dp(4), 0, 0, dp(10))
        })
        noiseRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        noiseCard.addView(noiseRow)
        noiseSection.addView(noiseCard)

        noiseStatusView = TextView(hostContext).apply {
            setTextColor(PANEL_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPaddingRelative(dp(8), dp(8), dp(8), dp(8))
            visibility = View.GONE
        }
        noiseSection.addView(noiseStatusView)
        noiseSpacer = View(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8))
        }
        noiseSection.addView(noiseSpacer)
        column.addView(noiseSection)

        // Media volume card
        val volumeLabel = podsResources.getString(R.string.panel_media_volume)
        val volumeCard = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(PANEL_CONTROL, 24f)
            val cardPad = dp(16)
            setPadding(cardPad, cardPad, cardPad, cardPad)
        }
        volumeCard.addView(TextView(hostContext).apply {
            text = volumeLabel
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        })
        val sliderContainer = FrameLayout(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(48),
            ).apply { topMargin = dp(6) }
        }
        volumeSeekBar = SeekBar(hostContext).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setPadding(0, 0, 0, 0)
            background = null
            thumb = null
            splitTrack = false
            val track = GradientDrawable().apply {
                cornerRadius = 24f * density
                setColor(Color.argb(38, 255, 255, 255))
            }
            val fill = GradientDrawable().apply {
                cornerRadius = 24f * density
                setColor(Color.WHITE)
            }
            progressDrawable = LayerDrawable(arrayOf(
                track,
                ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL),
            )).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
            minHeight = dp(22)
            maxHeight = dp(22)
            contentDescription = volumeLabel
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    trackingVolume = true
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    trackingVolume = false
                    applyRequestedVolume(seekBar.progress)?.let { seekBar.progress = it }
                }

                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser && !trackingVolume) {
                        applyRequestedVolume(progress)?.let { seekBar.progress = it }
                    }
                }
            })
        }
        volumeIconView = ImageView(hostContext).apply {
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(12)
            }
            setImageDrawable(podsResources.getDrawable(R.drawable.panel_volume, null))
            setColorFilter(PANEL_SECONDARY, PorterDuff.Mode.SRC_IN)
        }
        sliderContainer.addView(volumeSeekBar)
        sliderContainer.addView(volumeIconView)
        volumeCard.addView(sliderContainer)

        volumeMessageView = TextView(hostContext).apply {
            setTextColor(PANEL_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            visibility = View.GONE
        }
        volumeCard.addView(volumeMessageView)
        column.addView(volumeCard)

        // More settings button
        val moreButton = TextView(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(24)
                bottomMargin = dp(8)
            }
            minHeight = dp(54)
            gravity = Gravity.CENTER
            background = roundedRect(PANEL_CONTROL, 24f)
            val buttonPad = dp(14)
            setPadding(buttonPad, buttonPad, buttonPad, buttonPad)
            text = podsResources.getString(R.string.panel_more)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = mediumTypeface
            isClickable = true
            isFocusable = true
            setOnClickListener {
                runCatching {
                    hostContext.startActivity(
                        Intent("com.hxlh50k.pods.action.show_airpods_ui")
                            .setPackage(BuildConfig.APPLICATION_ID)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    )
                }.onFailure { Log.e(TAG, "Unable to open P.O.D.S. settings from overlay", it) }
                dismissPanel(animated = false)
                onCollapseControlCenter()
            }
        }
        column.addView(moreButton)

        scroll.addView(column)
        return scroll
    }

    private fun createBatterySlot(marginEndDp: Int): BatterySlot {
        val container = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(marginEndDp) }
        }
        val icon = ImageView(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val percent = TextView(hostContext).apply {
            setTextColor(PANEL_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPaddingRelative(dp(3), 0, 0, 0)
        }
        val charging = ImageView(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
            setImageDrawable(podsResources.getDrawable(R.drawable.panel_charging, null))
            setColorFilter(CHARGING_GREEN, PorterDuff.Mode.SRC_IN)
            visibility = View.GONE
        }
        container.addView(icon)
        container.addView(percent)
        container.addView(charging)
        return BatterySlot(container, icon, percent, charging)
    }

    private fun renderState() {
        val modelNumber = info?.modelNumber ?: fallbackModelNumber
        val model = modelNumber?.let(AirPodsModels::getModelByModelNumber)
        val connected = info != null
        val ready = diagnostics?.getBoolean("ready") == true

        titleView.text = info?.name?.takeIf { it.isNotBlank() }
            ?: deviceName?.takeIf { it.isNotBlank() }
            ?: podsResources.getString(R.string.app_name)

        bindBattery(leftBattery, battery.left, model?.leftBudsRes ?: R.drawable.pods_earbud_left, R.string.dashboard_left)
        bindBattery(rightBattery, battery.right, model?.rightBudsRes ?: R.drawable.pods_earbud_right, R.string.dashboard_right)
        bindBattery(caseBattery, battery.case, model?.caseRes ?: R.drawable.airpods_pro_case_notification, R.string.dashboard_case)

        val reportedBatteries = listOf(battery.left, battery.right, battery.case)
        val batteryKeys = listOf("left_battery_at", "right_battery_at", "case_battery_at")
        val stale = reportedBatteries.indices.any { index ->
            StatusFreshness.battery(
                reportedBatteries[index],
                diagnostics?.getLong(batteryKeys[index]) ?: 0L,
                diagnostics?.getString("connection"),
            ) == StatusFreshness.State.RETAINED
        }
        staleBatteryView.visibility = if (stale) View.VISIBLE else View.GONE

        val heroSize = dp(if (model == null) 64 else 156)
        if (heroImageView.layoutParams.width != heroSize) {
            heroImageView.layoutParams = FrameLayout.LayoutParams(heroSize, heroSize, Gravity.CENTER)
        }
        heroImageView.setImageDrawable(podsResources.getDrawable(model?.budsRes ?: R.drawable.dashboard_headphones, null))

        if (!ready) {
            connectionStatusView.text = podsResources.getString(StatusFreshness.connectionStatus(diagnostics))
            connectionStatusView.visibility = View.VISIBLE
        } else {
            connectionStatusView.visibility = View.GONE
        }

        val allowedModes = if (PodsSettings.supports(PodsSettings.NOISE_MODE, model)) {
            PodsSettings.allowedNoiseModes(model, settingValues)
        } else {
            emptySet()
        }
        renderNoiseSection(allowedModes, ready && !hostPending && modeState.requested == null)
        renderVolume(connected)
    }

    private fun bindBattery(slot: BatterySlot, value: PodBatteryParams?, imageRes: Int, labelRes: Int) {
        val known = value?.isConnected == true && value.battery in 0..100
        val percent = if (known) podsResources.getString(R.string.panel_battery_percent, value!!.battery)
            else podsResources.getString(R.string.panel_battery_unknown)
        val charging = known && value?.isCharging == true
        val description = podsResources.getString(
            R.string.panel_battery_description,
            podsResources.getString(labelRes),
            percent,
        ) + if (charging) ", ${podsResources.getString(R.string.dashboard_charging)}" else ""
        slot.container.contentDescription = description
        slot.icon.setImageDrawable(podsResources.getDrawable(imageRes, null))
        slot.percent.text = percent
        slot.charging.visibility = if (charging) View.VISIBLE else View.GONE
    }

    private fun renderNoiseSection(allowedModes: Set<Int>, enabled: Boolean) {
        if (allowedModes.isEmpty()) {
            noiseSection.visibility = View.GONE
            return
        }
        noiseSection.visibility = View.VISIBLE
        if (allowedModes != renderedAllowedModes) {
            renderedAllowedModes = allowedModes
            noiseRow.removeAllViews()
            modeSlots.clear()
            val modes = MODE_LABELS.indices.map { it + 1 }.filter { it in allowedModes }
            modes.forEachIndexed { position, mode ->
                val index = mode - 1
                val pill = LinearLayout(hostContext).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, dp(10), 0, dp(10))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = if (position == 0) 0 else dp(2)
                        marginEnd = if (position == modes.lastIndex) 0 else dp(2)
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onNoiseModeSelected(mode) }
                }
                val icon = ImageView(hostContext).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                    setImageDrawable(podsResources.getDrawable(MODE_ICONS[index], null))
                }
                val label = TextView(hostContext).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    gravity = Gravity.CENTER_HORIZONTAL
                    text = podsResources.getString(MODE_LABELS[index])
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(6), 0, 0)
                }
                pill.addView(icon)
                pill.addView(label)
                noiseRow.addView(pill)
                modeSlots.add(ModeSlot(mode, pill, icon, label))
            }
        }
        modeSlots.forEach { slot ->
            val selected = modeState.reported == slot.mode
            val foreground = if (selected) SELECTED_FG else Color.WHITE
            slot.container.background = if (selected) roundedRect(SELECTED_PILL_BG, 18f) else null
            slot.container.isEnabled = enabled
            slot.container.isSelected = selected
            slot.container.alpha = if (enabled) 1f else 0.45f
            slot.icon.setColorFilter(foreground, PorterDuff.Mode.SRC_IN)
            slot.label.setTextColor(foreground)
        }
        val statusRes = when {
            modeState.failed -> R.string.panel_failed
            modeState.requested != null || hostPending -> R.string.panel_sending
            modeState.reported == null -> R.string.settings_reading
            else -> null
        }
        if (statusRes != null) {
            noiseStatusView.text = podsResources.getString(statusRes)
            noiseStatusView.visibility = View.VISIBLE
        } else {
            noiseStatusView.visibility = View.GONE
        }
    }

    private fun onNoiseModeSelected(mode: Int) {
        val ready = diagnostics?.getBoolean("ready") == true
        if (!ready || hostPending || modeState.requested != null) return
        modeState = modeState.select(mode)
        handler.removeCallbacks(modeTimeout)
        handler.postDelayed(modeTimeout, 6500L)
        renderState()
        HyperPodsBroadcasts.send(
            hostContext,
            Intent(HyperPodsAction.ACTION_ANC_SELECT).putExtra("status", mode),
            HyperPodsBroadcasts.BLUETOOTH,
        )
    }

    private fun pollMediaVolume() {
        try {
            volumeReading = mediaVolume.read()
            if (volumeErrorRes == R.string.panel_volume_unavailable) volumeErrorRes = null
        } catch (failure: IllegalStateException) {
            Log.e(TAG, "Media volume state unavailable", failure)
            volumeReading = null
            volumeErrorRes = R.string.panel_volume_unavailable
        } catch (failure: SecurityException) {
            Log.e(TAG, "Media volume access denied", failure)
            volumeReading = null
            volumeErrorRes = R.string.panel_volume_unavailable
        }
        renderVolume(connected = info != null)
    }

    private fun applyRequestedVolume(requested: Int): Int? {
        if (info != null) {
            try {
                val actual = mediaVolume.set(requested)
                volumeReading = actual
                volumeErrorRes = if (actual.level == requested) null else R.string.panel_volume_limited
            } catch (failure: RuntimeException) {
                Log.e(TAG, "Media volume request failed", failure)
                volumeErrorRes = R.string.panel_volume_unavailable
            }
            renderVolume(connected = true)
        }
        return volumeReading?.level
    }

    private fun renderVolume(connected: Boolean) {
        val value = volumeReading
        val enabled = connected && value?.adjustable == true
        volumeSeekBar.isEnabled = enabled
        volumeSeekBar.alpha = if (enabled) 1f else 0.45f
        volumeSeekBar.min = value?.minimum ?: 0
        volumeSeekBar.max = value?.maximum?.coerceAtLeast(volumeSeekBar.min + 1) ?: 1
        if (!volumeSeekBar.isPressed && !trackingVolume) {
            volumeSeekBar.progress = value?.level ?: 0
        }
        volumeIconView.setColorFilter(
            if ((value?.level ?: 0) > 0) VOLUME_ACTIVE_TINT else PANEL_SECONDARY,
            PorterDuff.Mode.SRC_IN,
        )
        val messageRes = volumeErrorRes ?: if (value?.adjustable == false) R.string.panel_volume_fixed else null
        if (messageRes != null) {
            volumeMessageView.text = podsResources.getString(messageRes)
            volumeMessageView.visibility = View.VISIBLE
        } else {
            volumeMessageView.visibility = View.GONE
        }
    }

    private fun roundedRect(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * density
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()
}
