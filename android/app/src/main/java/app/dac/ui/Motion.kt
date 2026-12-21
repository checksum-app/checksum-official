package app.dac.ui

import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.MotionDurationScale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Runs an animation to its end, or until another takes its place, and then goes on. On its own,
 * one that's replaced ends the routine it was started from as well, and whatever was to be done
 * after it never is: a tap on the launch, which skips to its end, left the app on its logo for good.
 */
suspend fun untilReplaced(animation: suspend () -> Unit) = coroutineScope {
    launch(start = CoroutineStart.UNDISPATCHED) { animation() }.join()
}

/** The phone's animations are off ("Remove animations"): what would go on moving for ever stays still. */
suspend fun animationsOff() = currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f

/** Between one step and the next: 30 steps a second. */
private const val StepMs = 33L

/**
 * 0 to 1 and round again every [periodMs], for slow decoration that never stops: a card's foil
 * drifting, the colours under it, the props bobbing. It moves 30 times a second ([every] = 2: 15),
 * not with every frame: at these speeds nobody can tell, and a screen with nothing new to show
 * was drawing itself again up to 120 times a second for as long as it was open. They all step at
 * the same moments, so several on one screen take one frame between them. Still while the app is
 * off the screen, and with the phone's animations off.
 */
@Composable
fun rememberDrift(periodMs: Int, every: Int = 1): State<Float> {
    val at = remember { mutableFloatStateOf(0f) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, periodMs, every) {
        if (animationsOff()) return@LaunchedEffect
        val step = StepMs * every
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = SystemClock.uptimeMillis()
                at.floatValue = now % periodMs / periodMs.toFloat()
                delay(step - now % step)
            }
        }
    }
    return at
}

/**
 * For something dragged sideways that reaches the screen's edges: there, a swipe inwards means
 * "back" to the phone, and closed the sheet it was in. From this to the edges, it's this one's.
 * (Android grants 200 dp of each edge in all.)
 */
fun Modifier.notBack(): Modifier = systemGestureExclusion { Rect(-it.size.width.toFloat(), 0f, it.size.width * 2f, it.size.height.toFloat()) }
