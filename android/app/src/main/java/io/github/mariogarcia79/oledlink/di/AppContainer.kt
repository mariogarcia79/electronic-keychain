package io.github.mariogarcia79.oledlink.di

import android.content.Context
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.UiDispatcher
import io.github.mariogarcia79.oledlink.adapter.outbound.ble.BleFirmwareUpdater
import io.github.mariogarcia79.oledlink.adapter.outbound.ble.BleLinks
import io.github.mariogarcia79.oledlink.adapter.outbound.media.AndroidMediaDecoder
import io.github.mariogarcia79.oledlink.adapter.outbound.media.AndroidTextRasterizer
import io.github.mariogarcia79.oledlink.adapter.outbound.prefs.AndroidPreferences
import io.github.mariogarcia79.oledlink.adapter.outbound.usb.UsbDeviceConnector
import io.github.mariogarcia79.oledlink.application.ContentPreparationService
import io.github.mariogarcia79.oledlink.application.KeychainService
import io.github.mariogarcia79.oledlink.adapter.outbound.cloud.AndroidCloudPrefs
import io.github.mariogarcia79.oledlink.adapter.outbound.cloud.AndroidNotifier
import io.github.mariogarcia79.oledlink.adapter.outbound.cloud.ApkInstaller
import io.github.mariogarcia79.oledlink.adapter.outbound.cloud.FileCache
import io.github.mariogarcia79.oledlink.adapter.outbound.cloud.HttpCloudApi
import io.github.mariogarcia79.oledlink.adapter.outbound.cloud.KeystoreCoupleKeys
import io.github.mariogarcia79.oledlink.adapter.outbound.cloud.KeystoreIdentity
import io.github.mariogarcia79.oledlink.application.CloudService
import io.github.mariogarcia79.oledlink.application.CloudSync
import io.github.mariogarcia79.oledlink.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Composition of the hexagonal architecture: the concrete adapters are chosen here. */
class AppContainer(context: Context) {
    private val app = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + UiDispatcher)
    val prefs = AndroidPreferences(app)
    private val usb = UsbDeviceConnector(app)
    private val ble = BleLinks(app, scope)
    val keychain = KeychainService(scope, usb, ble, BleFirmwareUpdater(app), prefs,
        io.github.mariogarcia79.oledlink.adapter.outbound.prefs.FileFirmwareRescue(app.noBackupFilesDir))
    val memes = ContentPreparationService(AndroidMediaDecoder(app.contentResolver), AndroidTextRasterizer())
    fun refreshUsb() = usb.refresh()

    // --- Optional cloud (cdn.stealthdebug.org). If it does not exist, everything above works the same.
    val installer = ApkInstaller(app)
    val cloud = CloudService(
        scope,
        HttpCloudApi("https://$CLOUD_HOST", "Ojos/" + app.packageManager.getPackageInfo(app.packageName, 0).versionName),
        KeystoreIdentity(app), KeystoreCoupleKeys(app), AndroidCloudPrefs(app), FileCache(app), AndroidNotifier(app),
        releaseKey = app.getString(R.string.release_public_key).trim(),
        host = CLOUD_HOST,
        appVersionCode = { installer.versionCode },
    )
    val cloudSync = CloudSync(scope, keychain, keychain, cloud, Dispatchers.IO).also { it.start() }

    companion object {
        const val CLOUD_HOST = "cdn.stealthdebug.org"
    }
}
