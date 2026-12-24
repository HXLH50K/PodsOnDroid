package miui.systemui.devicecenter

import miui.systemui.devicecenter.devices.DeviceInfoWrapper

/** Minimal fixture for DeviceCardHook JVM tests. */
class DeviceCenterController {
    fun deviceClick(wrapper: DeviceInfoWrapper, view: Any?, activeBg: Int, defaultBg: Int, starter: Any?) {
        wrapper.performClicked(view as android.content.Context)
    }
}
