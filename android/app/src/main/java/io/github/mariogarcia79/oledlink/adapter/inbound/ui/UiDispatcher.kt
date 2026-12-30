package io.github.mariogarcia79.oledlink.adapter.inbound.ui

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext

/**
 * Main-thread dispatcher. Equivalent to Dispatchers.Main, but without depending on
 * kotlinx-coroutines-android: that way the app only needs the Android SDK and coroutines-core.
 */
object UiDispatcher : CoroutineDispatcher() {
    private val handler = Handler(Looper.getMainLooper())

    override fun isDispatchNeeded(context: CoroutineContext): Boolean = Looper.myLooper() != Looper.getMainLooper()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        handler.post(block)
    }
}
