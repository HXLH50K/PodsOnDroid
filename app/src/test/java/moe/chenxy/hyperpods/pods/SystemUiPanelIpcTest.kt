package moe.chenxy.hyperpods.pods

import android.app.BroadcastOptions
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import moe.chenxy.hyperpods.BuildConfig
import moe.chenxy.hyperpods.utils.AACPManager
import moe.chenxy.hyperpods.utils.HyperPodsBroadcasts
import moe.chenxy.hyperpods.utils.PhoneSystem
import moe.chenxy.hyperpods.utils.SystemIntegrations
import moe.chenxy.hyperpods.utils.SystemProfile
import moe.chenxy.hyperpods.utils.data.HyperPodsAction
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.*
import java.io.ByteArrayOutputStream

class SystemUiPanelIpcTest {
    private val controller = L2CAPController
    private val type = controller.javaClass
    private val device = mock(BluetoothDevice::class.java)
    private val socket = mock(BluetoothSocket::class.java)
    private val packages = mock(PackageManager::class.java)
    private var broadcastCount = 0
    private val context = object : ContextWrapper(null) {
        override fun getPackageManager(): PackageManager = packages
        override fun sendBroadcast(intent: Intent, receiverPermission: String?, options: Bundle?) {
            broadcastCount++
        }
    }
    private lateinit var broadcasts: MockedStatic<BroadcastOptions>
    private fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
    private fun receiver(): BroadcastReceiver = field("broadcastReceiver").get(controller) as BroadcastReceiver

    private fun setTrustedSender(systemUi: Boolean, app: Boolean) {
        // Under JVM returnDefaultValues, BroadcastReceiver.sentFromUid is 0.
        `when`(packages.getPackageUid(HyperPodsBroadcasts.SYSTEM_UI, 0)).thenReturn(if (systemUi) 0 else 10205)
        `when`(packages.getPackageUid(BuildConfig.APPLICATION_ID, 0)).thenReturn(if (app) 0 else 10317)
    }

    @Before fun setUp() {
        broadcastCount = 0
        `when`(device.address).thenReturn("02:00:00:00:00:02")
        `when`(device.alias).thenReturn("AirPods 5")
        `when`(socket.isConnected).thenReturn(true)
        `when`(socket.outputStream).thenReturn(ByteArrayOutputStream())
        setTrustedSender(systemUi = true, app = false)
        broadcasts = mockStatic(BroadcastOptions::class.java)
        broadcasts.`when`<BroadcastOptions> { BroadcastOptions.makeBasic() }
            .thenReturn(mock(BroadcastOptions::class.java, RETURNS_SELF))
        field("systemIntegrations").set(controller, SystemIntegrations(SystemProfile.forSystem(PhoneSystem.HYPER_OS)))
        field("mContext").set(controller, context)
        field("mDevice").set(controller, device)
        field("aacpManager").set(controller, AACPManager(socket))
        field("systemUiPanelActiveUntil").setLong(controller, 0L)
        field("lastSettingsState").set(controller, null)
        field("lastDiagnostics").set(controller, null)
        field("pendingRename").set(controller, null)
        controller.currentPodsInfo = AACPManager.Companion.AirPodsInformation(
            "AirPods", "A3439", "", "", "", "", "", "", "", "", "")
    }

    @After fun tearDown() {
        field("systemUiPanelActiveUntil").setLong(controller, 0L)
        field("mContext").set(controller, null)
        controller.disconnectedPod(context, device)
        field("systemIntegrations").set(controller, SystemIntegrations.current)
        broadcasts.close()
    }

    @Test fun systemUiInitEnablesLeaseAndPanelClosedStopsMirroring() {
        val sendDiagnostics = type.getDeclaredMethod("sendDiagnostics", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }

        // Before panel opens, diagnostics target only the app (1 broadcast).
        broadcastCount = 0
        sendDiagnostics.invoke(controller, true)
        assertEquals(1, broadcastCount)

        // SystemUI opens panel -> lease becomes active and broadcasts mirror to both app and SystemUI.
        val initIntent = mock(Intent::class.java)
        `when`(initIntent.action).thenReturn(HyperPodsAction.ACTION_PODS_UI_INIT)
        receiver().onReceive(context, initIntent)
        assertTrue(field("systemUiPanelActiveUntil").getLong(controller) > 0L)

        broadcastCount = 0
        sendDiagnostics.invoke(controller, true)
        assertEquals(2, broadcastCount)

        // SystemUI closes panel -> lease clears immediately and mirroring stops.
        val closeIntent = mock(Intent::class.java)
        `when`(closeIntent.action).thenReturn(HyperPodsAction.ACTION_PODS_PANEL_CLOSED)
        receiver().onReceive(context, closeIntent)
        assertEquals(0L, field("systemUiPanelActiveUntil").getLong(controller))

        broadcastCount = 0
        sendDiagnostics.invoke(controller, true)
        assertEquals(1, broadcastCount)
    }

    @Test fun systemUiCannotInvokeNonPanelCommandsAndUntrustedSendersAreIgnored() {
        val renameIntent = mock(Intent::class.java)
        `when`(renameIntent.action).thenReturn(HyperPodsAction.ACTION_PODS_RENAME)
        `when`(renameIntent.getStringExtra("name")).thenReturn("Spoofed")
        receiver().onReceive(context, renameIntent)
        assertNull(field("pendingRename").get(controller))

        // Untrusted third-party caller cannot open the SystemUI panel lease or query MAC.
        setTrustedSender(systemUi = false, app = false)
        broadcastCount = 0
        val initIntent = mock(Intent::class.java)
        `when`(initIntent.action).thenReturn(HyperPodsAction.ACTION_PODS_UI_INIT)
        receiver().onReceive(context, initIntent)
        val macIntent = mock(Intent::class.java)
        `when`(macIntent.action).thenReturn(HyperPodsAction.ACTION_GET_PODS_MAC)
        receiver().onReceive(context, macIntent)
        assertEquals(0L, field("systemUiPanelActiveUntil").getLong(controller))
        assertEquals(0, broadcastCount)
    }

    @Test fun macLookupRepliesAndDisconnectClearsActiveLease() {
        val macIntent = mock(Intent::class.java)
        `when`(macIntent.action).thenReturn(HyperPodsAction.ACTION_GET_PODS_MAC)
        `when`(macIntent.getStringExtra("request_id")).thenReturn("req-1")
        broadcastCount = 0
        receiver().onReceive(context, macIntent)
        assertEquals(1, broadcastCount)

        // Active lease gets notified on disconnect (app + SystemUI) and cleared.
        field("systemUiPanelActiveUntil").setLong(controller, 300_000L)
        broadcastCount = 0
        controller.disconnectedPod(context, device)
        assertEquals(0L, field("systemUiPanelActiveUntil").getLong(controller))
        assertTrue(broadcastCount >= 2)
    }
}
