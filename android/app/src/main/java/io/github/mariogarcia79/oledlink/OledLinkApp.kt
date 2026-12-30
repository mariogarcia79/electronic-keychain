package io.github.mariogarcia79.oledlink

import android.app.Application
import io.github.mariogarcia79.oledlink.di.AppContainer

class OledLinkApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // If the app crashes, the error is saved to show it next time
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val trace = java.io.StringWriter().also { error.printStackTrace(java.io.PrintWriter(it)) }.toString()
                val info = packageManager.getPackageInfo(packageName, 0)
                java.io.File(filesDir, CRASH_FILE).writeText(
                    "Ojos ${info.versionName} · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · " +
                        "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n\n" + trace.take(16_000),
                )
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
        container = AppContainer(this)
    }

    /** Error of the last unexpected crash (and deletes it), or null. */
    fun takeLastCrash(): String? {
        val f = java.io.File(filesDir, CRASH_FILE)
        if (!f.isFile) return null
        return f.readText().also { f.delete() }
    }

    companion object {
        private const val CRASH_FILE = "last-crash.txt"
    }
}
