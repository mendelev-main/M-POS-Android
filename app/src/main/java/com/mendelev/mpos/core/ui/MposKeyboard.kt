package com.mendelev.mpos.core.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

/** Observe blank taps after child controls have had their chance to handle the gesture. */
@Composable
internal fun Modifier.dismissKeyboardOnBackgroundTap(): Modifier {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    return pointerInput(focus, keyboard) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            if (down.isConsumed) return@awaitEachGesture

            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val touch = event.changes.singleOrNull() ?: break
                if (touch.id != down.id || touch.isConsumed ||
                    (touch.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                    touch.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                if (touch.changedToUp()) {
                    focus.clearFocus()
                    keyboard?.hide()
                    break
                }
            }
        }
    }
}
