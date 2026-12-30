package io.github.mariogarcia79.oledlink.adapter

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Permissions Android requires for what the app does. If one is missing, Android throws an exception at run
 * time (the app closes when opened), and JVM tests cannot see that any other way.
 */
class ManifestTest {
    private val manifest: String by lazy {
        listOf("app/src/main/AndroidManifest.xml", "src/main/AndroidManifest.xml", "android/app/src/main/AndroidManifest.xml")
            .map(::File).firstOrNull { it.isFile }?.readText() ?: error("AndroidManifest.xml not found")
    }

    private fun source(path: String): String =
        listOf("app/src/main/java/", "src/main/java/", "android/app/src/main/java/")
            .map { File(it + path) }.firstOrNull { it.isFile }?.readText() ?: error("$path not found")

    private fun declares(permission: String) = manifest.contains("android:name=\"android.permission.$permission\"")

    @Test
    fun `a job with network needs ACCESS_NETWORK_STATE (Android 14+ throws SecurityException)`() {
        val job = source("io/github/mariogarcia79/oledlink/adapter/inbound/background/CloudJobService.kt")
        if (job.contains("setRequiredNetworkType")) assertTrue("Falta ACCESS_NETWORK_STATE", declares("ACCESS_NETWORK_STATE"))
        if (job.contains("setPersisted(true)")) assertTrue("Falta RECEIVE_BOOT_COMPLETED", declares("RECEIVE_BOOT_COMPLETED"))
    }

    @Test
    fun `cloud, notification and installer permissions`() {
        for (p in listOf("INTERNET", "POST_NOTIFICATIONS", "REQUEST_INSTALL_PACKAGES", "UPDATE_PACKAGES_WITHOUT_USER_ACTION")) {
            assertTrue("Falta $p", declares(p))
        }
    }

    @Test
    fun `the job service can only be started by the system`() {
        assertTrue(Regex("CloudJobService\"[^>]*android:permission=\"android.permission.BIND_JOB_SERVICE\"", RegexOption.DOT_MATCHES_ALL).containsMatchIn(manifest))
    }
}
