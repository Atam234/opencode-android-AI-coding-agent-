package ai.opencode.core.ui

import android.app.Activity
import android.os.Build
import android.window.OnBackInvokedCallback
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner

/**
 * Hears Back ahead of the screen's own handlers until the returned function runs. Before Android 13
 * there are no priorities: the latest registration wins.
 */
fun Activity.registerBackCallback(priority: Int, onBack: () -> Unit): () -> Unit {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val callback = OnBackInvokedCallback { onBack() }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(priority, callback)
        return { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
    }
    val dispatcher = (this as? OnBackPressedDispatcherOwner)?.onBackPressedDispatcher ?: return {}
    val callback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = onBack()
    }
    dispatcher.addCallback(callback)
    return { callback.remove() }
}
