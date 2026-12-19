package app.dac

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import java.util.concurrent.Executors

/**
 * The app's one haptic vocabulary, named for what happened rather than for how it feels,
 * so the same moment always feels the same on every screen.
 *
 * Each effect is played the best way the phone can:
 *  1. Android 11+: a composition of the actuator's own primitives (crisp, short, tuned
 *     by the phone maker), when the phone supports every primitive in it;
 *  2. the same shape built from primitives it does support (THUD is missing on many phones);
 *  3. Android 10+: the predefined effect closest to it;
 *  4. otherwise the View's haptic constants, which every phone maps to something sensible.
 *
 * It never vibrates when the user turned touch feedback off for the phone, or turned
 * vibration off in this app ([isEnabled]). Calls return at once: the vibrator is driven
 * from a background thread, and a phone without one is simply skipped.
 */
class HapticManager(context: Context) {

    enum class Effect {
        /** A button or a tap on something: one crisp, light click. */
        Click,
        /** A message or note sent. Same family as [Click], a touch firmer. */
        Send,
        /** A swipe crossing the point where letting go acts. */
        SwipeThreshold,
        /** A value stepping under the finger: steppers, chips, pickers, scrubbing. */
        ScrubTick,
        /** Something landed: saved, synced, a peer connected. Rises low to high. */
        Confirmed,
        /** It didn't work: a rejected value, a failed sync, a conflict. Three firm taps. */
        Error,
        /** Something was deleted for good. One deep thud. */
        Destructive,
        /** A drop onto a target (a drag that snapped home). */
        Drop,
        /** Still working (a scan being read, a sync you started): a soft tick-tick-tick, repeated by the caller. */
        Working,
        /** A scan landed: a thud at the top of the screen, then ripples fading as the wave runs down it. */
        Burst,
        /** A key reaching the bottom of its travel, and coming back up: the same key, so the second is the lighter. */
        KeyDown,
        KeyUp,
    }

    @Volatile var isEnabled: Boolean = true

    private val appContext = context.applicationContext
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= 31) {
            (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()?.takeIf { it.hasVibrator() }

    // One quiet thread: a vibrate is a binder call, kept off the main thread. Daemon, so it
    // never holds the process open.
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "haptics").apply { isDaemon = true } }

    // What each effect resolves to never changes for a phone, so it's worked out once.
    private val resolved = HashMap<Effect, VibrationEffect?>()

    /**
     * Plays [effect]. [view] is only used on phones too old for the vibrator effects (and
     * on phones without a usable vibrator service), where the View's own haptics are the
     * best there is.
     */
    fun play(effect: Effect, view: View? = null) {
        if (!isEnabled) return
        val v = vibrator
        if (v == null || Build.VERSION.SDK_INT < 29) {
            view?.let { fallback(it, effect) }
            return
        }
        worker.execute {
            runCatching {
                if (!touchFeedbackOn()) return@runCatching
                val e = synchronized(resolved) { resolved.getOrPut(effect) { build(v, effect) } } ?: return@runCatching
                vibrate(v, e)
            }
        }
    }

    fun chatSend(view: View? = null) = play(Effect.Send, view)
    fun swipeThreshold(view: View? = null) = play(Effect.SwipeThreshold, view)
    fun scrubTick(view: View? = null) = play(Effect.ScrubTick, view)
    fun syncComplete(view: View? = null) = play(Effect.Confirmed, view)
    fun ledgerConfirmed(view: View? = null) = play(Effect.Confirmed, view)
    fun syncConflict(view: View? = null) = play(Effect.Error, view)
    fun error(view: View? = null) = play(Effect.Error, view)
    fun destructiveAction(view: View? = null) = play(Effect.Destructive, view)

    // ---------- building effects ----------

    private class Step(val primitive: Int, val scale: Float, val delayMs: Int = 0)

    /** The shape of each effect as primitives, and the same shape for phones lacking some of them. */
    @SuppressLint("InlinedApi")
    private fun shape(effect: Effect): Pair<List<Step>, List<Step>> {
        val c = VibrationEffect.Composition.PRIMITIVE_CLICK
        val t = VibrationEffect.Composition.PRIMITIVE_TICK
        val lt = VibrationEffect.Composition.PRIMITIVE_LOW_TICK
        val th = VibrationEffect.Composition.PRIMITIVE_THUD
        return when (effect) {
            Effect.Click -> listOf(Step(c, 0.5f)) to listOf(Step(c, 0.5f))
            Effect.Send -> listOf(Step(c, 0.6f)) to listOf(Step(c, 0.6f))
            Effect.SwipeThreshold -> listOf(Step(t, 0.7f)) to listOf(Step(c, 0.45f))
            Effect.ScrubTick -> listOf(Step(lt, 0.3f)) to listOf(Step(t, 0.4f))
            Effect.Confirmed -> listOf(Step(lt, 0.5f), Step(c, 0.9f, 80)) to listOf(Step(t, 0.6f), Step(c, 0.9f, 80))
            Effect.Error -> listOf(Step(th, 0.8f), Step(th, 0.8f, 60), Step(th, 0.8f, 60)) to
                listOf(Step(c, 1f), Step(c, 0.85f, 60), Step(c, 0.85f, 60))
            Effect.Destructive -> listOf(Step(th, 0.9f)) to listOf(Step(c, 1f), Step(lt, 1f, 20))
            Effect.Drop -> listOf(Step(c, 1f)) to listOf(Step(c, 1f))
            Effect.KeyDown -> listOf(Step(c, 0.8f)) to listOf(Step(c, 0.8f))
            Effect.KeyUp -> listOf(Step(t, 0.45f)) to listOf(Step(c, 0.25f))
            // a fast flutter: five ticks 28 ms apart, repeated by the caller
            Effect.Working -> List(5) { Step(lt, 0.4f, if (it == 0) 0 else 28) } to
                List(5) { Step(t, 0.3f, if (it == 0) 0 else 28) }
            // the thud, then a quick run of ticks fading as the wave runs down
            Effect.Burst -> (listOf(Step(th, 1f)) + List(8) { Step(lt, 0.6f - it * 0.06f, if (it == 0) 60 else 32) }) to
                (listOf(Step(c, 1f)) + List(8) { Step(t, 0.5f - it * 0.05f, if (it == 0) 60 else 32) })
        }
    }

    private fun build(v: Vibrator, effect: Effect): VibrationEffect? {
        if (Build.VERSION.SDK_INT >= 30) {
            val (best, alt) = shape(effect)
            for (steps in listOf(best, alt)) {
                val ids = steps.map { it.primitive }.distinct().toIntArray()
                if (v.areAllPrimitivesSupported(*ids)) {
                    val comp = VibrationEffect.startComposition()
                    steps.forEach { comp.addPrimitive(it.primitive, it.scale, it.delayMs) }
                    return comp.compose()
                }
            }
        }
        // Android 10, or an actuator without primitives: the phone's own tuned effects
        return VibrationEffect.createPredefined(
            when (effect) {
                Effect.Click, Effect.Send, Effect.Drop, Effect.KeyDown -> VibrationEffect.EFFECT_CLICK
                Effect.SwipeThreshold, Effect.ScrubTick, Effect.Working, Effect.KeyUp -> VibrationEffect.EFFECT_TICK
                Effect.Confirmed -> VibrationEffect.EFFECT_DOUBLE_CLICK
                Effect.Error, Effect.Destructive, Effect.Burst -> VibrationEffect.EFFECT_HEAVY_CLICK
            },
        )
    }

    @SuppressLint("MissingPermission")
    private fun vibrate(v: Vibrator, e: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= 33) {
            // touch usage: the phone applies its own touch-feedback setting and intensity
            v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(e, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
        }
    }

    /** The phone's "Touch feedback" switch. From Android 13 the touch usage above enforces it. */
    private fun touchFeedbackOn(): Boolean {
        if (Build.VERSION.SDK_INT >= 33) return true
        @Suppress("DEPRECATION")
        return runCatching { Settings.System.getInt(appContext.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0 }.getOrDefault(true)
    }

    /** Old phones: the View's haptics, which follow the system setting on their own. */
    private fun fallback(view: View, effect: Effect) {
        val k = when (effect) {
            Effect.Click, Effect.Send, Effect.KeyDown -> HapticFeedbackConstants.VIRTUAL_KEY
            Effect.SwipeThreshold, Effect.ScrubTick, Effect.Working, Effect.KeyUp -> HapticFeedbackConstants.CLOCK_TICK
            Effect.Confirmed -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
            Effect.Error -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
            Effect.Destructive, Effect.Drop, Effect.Burst -> HapticFeedbackConstants.LONG_PRESS
        }
        runCatching { view.performHapticFeedback(k) }
    }
}
