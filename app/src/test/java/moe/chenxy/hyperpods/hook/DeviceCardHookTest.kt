package moe.chenxy.hyperpods.hook

import android.content.Context
import io.github.libxposed.api.XposedInterface
import miui.systemui.devicecenter.DeviceCenterController
import miui.systemui.devicecenter.devices.DeviceInfoWrapper
import org.junit.Test
import org.mockito.Mockito.*
import java.lang.reflect.Executable
import java.lang.reflect.Method

class DeviceCardHookTest {
    @Suppress("UNCHECKED_CAST")
    private fun mockFramework(deoptimizeResult: Boolean = true): XposedInterface {
        val framework = mock(XposedInterface::class.java)
        val builder = mock(XposedInterface.HookBuilder::class.java)
        val handle = mock(XposedInterface.HookHandle::class.java)
        val invoker = mock(XposedInterface.Invoker::class.java) as XposedInterface.Invoker<*, Method>
        `when`(framework.hook(any(Executable::class.java))).thenReturn(builder)
        `when`(builder.setExceptionMode(any(XposedInterface.ExceptionMode::class.java))).thenReturn(builder)
        `when`(builder.intercept(any(XposedInterface.Hooker::class.java))).thenReturn(handle)
        `when`(framework.getInvoker(any(Method::class.java))).thenReturn(invoker)
        `when`(invoker.setType(any(XposedInterface.Invoker.Type::class.java))).thenAnswer { invoker }
        `when`(framework.deoptimize(any(Executable::class.java))).thenReturn(deoptimizeResult)
        return framework
    }

    @Test fun hooksPerformClickedAndDeoptimizesDeviceClickCaller() {
        val framework = mockFramework(deoptimizeResult = true)
        val clicked = DeviceInfoWrapper::class.java.getDeclaredMethod("performClicked", Context::class.java)
        val deviceClick = DeviceCenterController::class.java.declaredMethods.single { it.name == "deviceClick" }

        DeviceCardHook.install(framework, DeviceInfoWrapper::class.java.classLoader!!)

        verify(framework).hook(clicked)
        verify(framework).deoptimize(deviceClick)
    }

    @Test fun missingDeviceCenterControllerDoesNotBlockPerformClickedHook() {
        val framework = mockFramework(deoptimizeResult = true)
        val clicked = DeviceInfoWrapper::class.java.getDeclaredMethod("performClicked", Context::class.java)
        val loader = object : ClassLoader(DeviceInfoWrapper::class.java.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == DeviceCenterController::class.java.name) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }

        DeviceCardHook.install(framework, loader)

        verify(framework).hook(clicked)
        verify(framework, never()).deoptimize(any(Executable::class.java))
    }

    @Test fun failedDeoptimizeDoesNotAbortInstallation() {
        val framework = mockFramework(deoptimizeResult = false)
        val clicked = DeviceInfoWrapper::class.java.getDeclaredMethod("performClicked", Context::class.java)
        val deviceClick = DeviceCenterController::class.java.declaredMethods.single { it.name == "deviceClick" }

        DeviceCardHook.install(framework, DeviceInfoWrapper::class.java.classLoader!!)

        verify(framework).hook(clicked)
        verify(framework).deoptimize(deviceClick)
    }
}
