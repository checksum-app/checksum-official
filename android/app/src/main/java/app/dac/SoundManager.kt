package app.dac

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The app's few sounds. Sound reaches the people around you, so it's kept for outcomes
 * worth hearing (an expense saved, a payment recorded, a sync you asked for, something
 * that failed, something deleted, and the launch) and never for ordinary taps, which
 * haptics already confirm privately.
 *
 * It stays quiet without being asked when the phone is on silent or vibrate, in Do Not
 * Disturb, or on a call, and when sounds are off in Settings ([isEnabled]). It plays as a
 * UI sound under the phone's own volume, not as media, so it never interrupts music.
 * Every call returns at once and is safe from any thread; a sound not yet loaded is
 * skipped rather than played late.
 */
class SoundManager(context: Context) {

    /** Each sound and how loud it plays relative to the phone's volume (0..1). */
    enum class Sfx(val res: Int, val volume: Float) {
        Launch(R.raw.sfx_launch, 0.55f),
        Saved(R.raw.sfx_saved, 0.5f),
        Settled(R.raw.sfx_settled, 0.55f),
        Synced(R.raw.sfx_synced, 0.45f),
        Error(R.raw.sfx_error, 0.5f),
        Deleted(R.raw.sfx_deleted, 0.5f),
    }

    @Volatile var isEnabled: Boolean = true

    private val app = context.applicationContext
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private val pool: SoundPool = SoundPool.Builder()
        .setMaxStreams(2)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .build()

    private val ids = ConcurrentHashMap<Sfx, Int>()
    private val ready = ConcurrentHashMap.newKeySet<Int>()
    private val lastPlayed = ConcurrentHashMap<Sfx, Long>()
    @Volatile private var lastAny = 0L
    @Volatile private var launchPlayed = false

    init {
        pool.setOnLoadCompleteListener { _, id, status -> if (status == 0) ready += id }
        // decoding takes a moment: done off the main thread so it never slows the cold start.
        // The launch sound is loaded first, since it's needed first.
        Executors.newSingleThreadExecutor { r -> Thread(r, "sounds").apply { isDaemon = true } }.execute {
            Sfx.entries.forEach { s -> runCatching { ids[s] = pool.load(app, s.res, 1) } }
        }
    }

    /** Whether a sound may play now: on in the app, ringer on, no Do Not Disturb, not on a call. */
    fun allowed(): Boolean {
        if (!isEnabled) return false
        val a = audio ?: return false
        if (a.ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        if (a.mode == AudioManager.MODE_IN_CALL || a.mode == AudioManager.MODE_IN_COMMUNICATION) return false
        val filter = notifications?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        if (filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN) return false
        return true
    }

    /**
     * Plays [s]. The same sound twice within 400ms, or any two within 120ms, plays once:
     * a burst of identical outcomes (several deletes, a retry storm) is heard as one.
     * Returns the stream, or 0 if nothing played.
     */
    fun play(s: Sfx): Int {
        if (!allowed()) return 0
        val id = ids[s]?.takeIf { it in ready } ?: return 0
        val now = SystemClock.elapsedRealtime()
        if (now - (lastPlayed[s] ?: 0L) < 400 || now - lastAny < 120) return 0
        lastPlayed[s] = now
        lastAny = now
        return runCatching { pool.play(id, s.volume, s.volume, 1, 0, 1f) }.getOrDefault(0)
    }

    /**
     * The launch score, once per process (a rotation that replays the animation stays
     * quiet). Waits briefly for the sound to finish loading so it starts in step with the
     * animation, which the caller starts right after; past [waitMs] it gives up rather than
     * play out of sync. Returns the stream to [fadeOut] if the launch is skipped.
     */
    suspend fun playLaunch(waitMs: Long = 350): Int {
        if (launchPlayed) return 0
        launchPlayed = true
        if (!allowed()) return 0
        val loaded = withTimeoutOrNull(waitMs) {
            while (ids[Sfx.Launch]?.let { it in ready } != true) delay(15)
            true
        }
        if (loaded != true) return 0
        return play(Sfx.Launch)
    }

    /**
     * Fades a playing stream out over [ms] and stops it: no click when a launch is skipped.
     * Runs on the main looper, not the caller's scope, so the screen that asked can go away
     * mid-fade without leaving the sound stuck half-faded.
     */
    fun fadeOut(stream: Int, from: Float = Sfx.Launch.volume, ms: Long = 260) {
        if (stream == 0) return
        val steps = 12
        for (k in 1..steps) {
            main.postDelayed({
                val v = from * (steps - k) / steps
                runCatching { if (k == steps) pool.stop(stream) else pool.setVolume(stream, v, v) }
            }, ms * k / steps)
        }
    }

    private val main = Handler(Looper.getMainLooper())
}
