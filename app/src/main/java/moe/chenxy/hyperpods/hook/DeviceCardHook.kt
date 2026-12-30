package moe.chenxy.hyperpods.hook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.libxposed.api.XposedInterface
import moe.chenxy.hyperpods.BuildConfig
import moe.chenxy.hyperpods.utils.HostReflection
import moe.chenxy.hyperpods.utils.HyperPodsBroadcasts
import moe.chenxy.hyperpods.utils.SystemUiContext
import moe.chenxy.hyperpods.utils.data.HyperPodsAction
import java.util.UUID

object DeviceCardHook {
    private data class MacReply(
        val mac: String?,
        val modelNumber: String?,
        val deviceName: String?,
        val systemUiPanel: Boolean,
    )

    fun install(framework: XposedInterface, classLoader: ClassLoader) {
        val handler = Handler(Looper.getMainLooper())
        val pendingClicks = mutableMapOf<String, (MacReply?) -> Unit>()
        var activePanel: SystemUiHeadphonePanel? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                context ?: return
                if (!HyperPodsBroadcasts.isTrusted(context, this, HyperPodsBroadcasts.BLUETOOTH)) return
                val request = intent?.getStringExtra("request_id") ?: return
                pendingClicks.remove(request)?.invoke(
                    MacReply(
                        mac = intent.getStringExtra("mac"),
                        modelNumber = intent.getStringExtra("model_number"),
                        deviceName = intent.getStringExtra("device_name"),
                        systemUiPanel = intent.getBooleanExtra("system_ui_panel", false),
                    ),
                )
            }
        }
        var registered = false
        var panelController: Any? = null
        installHook("device-card panel") {
            val panel = Class.forName("miui.systemui.controlcenter.panel.main.MainPanelController", false, classLoader)
            HostReflection.methods(panel, "onCreate").forEach { method ->
                framework.intercept(method) { chain ->
                    val result = chain.proceed()
                    panelController = chain.thisObject
                    result
                }
            }
            listOf("exitOrHide", "onDestroy").forEach { methodName ->
                runCatching { HostReflection.methods(panel, methodName) }.getOrNull().orEmpty().forEach { method ->
                    framework.intercept(method) { chain ->
                        handler.post { activePanel?.dismissPanel(animated = false) }
                        chain.proceed()
                    }
                }
            }
        }

        val wrapper = Class.forName("miui.systemui.devicecenter.devices.DeviceInfoWrapper", false, classLoader)
        val clicked = HostReflection.method(wrapper, "performClicked", Context::class.java)
        // Invokers can outlive an interception. Chains cannot be retained by the reply or timeout.
        val original = framework.getInvoker(clicked).setType(XposedInterface.Invoker.Type.ORIGIN)
        framework.intercept(clicked) { chain ->
            val instance = chain.thisObject
            val context = chain.args[0] as Context
            val info = HostReflection.call(instance, "getDeviceInfo")
            if (HostReflection.call(info, "getDeviceType") != "third_headset" ||
                Looper.myLooper() != Looper.getMainLooper()) return@intercept chain.proceed()
            val id = HostReflection.call(info, "getId") as String
            val hostContext = SystemUiContext.resolve(context)
            if (!registered) {
                hostContext.registerReceiver(receiver,
                    IntentFilter(HyperPodsAction.ACTION_PODS_MAC_RECEIVED), null, handler,
                    Context.RECEIVER_EXPORTED)
                registered = true
            }
            val request = UUID.randomUUID().toString()
            lateinit var timeout: Runnable
            pendingClicks[request] = { reply ->
                handler.removeCallbacks(timeout)
                val matched = id.equals(reply?.mac, ignoreCase = true)
                try {
                    if (matched) {
                        val shownInSystemUi = reply?.systemUiPanel == true && runCatching {
                            activePanel?.dismissPanel(animated = false)
                            val podsResources = hostContext.createPackageContext(BuildConfig.APPLICATION_ID, 0).resources
                            lateinit var overlay: SystemUiHeadphonePanel
                            overlay = SystemUiHeadphonePanel(
                                hostContext = hostContext,
                                podsResources = podsResources,
                                initialName = reply.deviceName,
                                initialModelNumber = reply.modelNumber,
                                onCollapseControlCenter = {
                                    panelController?.let { controller ->
                                        runCatching { HostReflection.call(controller, "exitOrHide") }
                                            .onFailure { Log.w("Art_Chen", "Unable to collapse Control Center", it) }
                                    }
                                },
                                onClosed = {
                                    if (activePanel === overlay) activePanel = null
                                },
                            )
                            activePanel = overlay
                            overlay.showPanel()
                        }.onFailure {
                            activePanel?.dismissPanel(animated = false)
                            activePanel = null
                            Log.w("Art_Chen", "SystemUI overlay unavailable; falling back to panel activity", it)
                        }.isSuccess
                        if (!shownInSystemUi) {
                            hostContext.startActivity(Intent("com.hxlh50k.pods.action.show_headphone_panel")
                                .setPackage(BuildConfig.APPLICATION_ID).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            panelController?.let { HostReflection.call(it, "exitOrHide") }
                        }
                    } else {
                        original.invoke(instance, context)
                    }
                } catch (error: Throwable) {
                    Log.e("Art_Chen", "Unable to open headset controls", error)
                    if (matched) runCatching { original.invoke(instance, context) }
                        .onFailure { Log.e("Art_Chen", "Unable to restore the original device-card click", it) }
                }
            }
            timeout = Runnable { pendingClicks.remove(request)?.invoke(null) }
            try {
                if (!handler.postDelayed(timeout, 500)) {
                    pendingClicks.remove(request)
                    return@intercept chain.proceed()
                }
                HyperPodsBroadcasts.send(hostContext, Intent(HyperPodsAction.ACTION_GET_PODS_MAC)
                    .putExtra("request_id", request), HyperPodsBroadcasts.BLUETOOTH)
            } catch (error: Throwable) {
                handler.removeCallbacks(timeout)
                pendingClicks.remove(request)
                Log.e("Art_Chen", "Unable to request headset identity", error)
                return@intercept chain.proceed()
            }
            null
        }
        // ART speed AOT can inline the short final performClicked method directly into deviceClick.
        deoptimizeClickCallers(framework, classLoader)
    }

    internal fun deoptimizeClickCallers(framework: XposedInterface, classLoader: ClassLoader) {
        installHook("device-card click deoptimization") {
            val controller = Class.forName(
                "miui.systemui.devicecenter.DeviceCenterController", false, classLoader)
            HostReflection.methods(controller, "deviceClick").forEach { method ->
                if (!framework.deoptimize(method)) {
                    Log.w("Art_Chen", "Unable to deoptimize ${controller.name}.${method.name}")
                }
            }
        }
    }
}
