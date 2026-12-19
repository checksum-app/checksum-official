package app.dac.ui

import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow

/**
 * What runs over the screen as a scan lands, in the manner of two phones touching: a white
 * flare gathers at the top edge (by the camera, where the bill was just "read") and blows,
 * and its shock runs down the page as a ripple in the page itself: the content is pushed,
 * bent and rings down behind it like the surface of water, the colours splitting a little
 * where it bends most. There is no band of colour to see, only the page moving. The page then
 * takes the blow (a squash) and settles with a spring. Ahead of the ripple the page is faintly
 * hazed; it clears as it passes.
 *
 * Android 13 and later draw it with a shader ([scanWave]); older phones get the squash and a
 * fade ([scanWaveLift]). With the phone's animations off it doesn't run at all; the receipt
 * scanner's "Reveal wave" setting turns it off too.
 */
class ScanWave internal constructor(private val calm: Boolean) {
    internal val t = Animatable(1f)
    internal var running by mutableStateOf(false)
        private set

    /**
     * Plays it. [onBurst] runs the moment the flare blows (the thud); [onLand] as the page
     * settles. With animations off both run straight away.
     */
    suspend fun play(onBurst: () -> Unit = {}, onLand: () -> Unit = {}) {
        if (calm) { onBurst(); onLand(); return }
        var burst = false
        var landed = false
        running = true
        try {
            t.snapTo(0f)
            t.animateTo(1f, tween(DurationMs, easing = LinearEasing)) {
                if (!burst && value >= Charge) { burst = true; onBurst() }
                if (!landed && value >= LandAt) { landed = true; onLand() }
            }
        } finally {
            running = false
        }
    }

    // the choreography, all from one clock t in 0..1: the flare gathers until [Charge] and
    // blows; the ripple leaves at full speed, easing as it spreads, and dies away in the lower
    // part of the screen; the page squashes and springs back

    /** The ripple's reach: nothing while the flare gathers, then an explosion: full speed at once, easing. */
    internal fun travel(t: Float): Float =
        if (t < Charge) 0f else 1f - (1f - ((t - Charge) / Run).coerceIn(0f, 1f)).pow(Ease)

    /** How strong the ripple is: born with the blast, gone before the bottom. */
    internal fun energy(t: Float): Float = smooth(Charge - 0.02f, Charge + 0.03f, t) * (1f - smooth(0.42f, 0.78f, t))

    /** The white flare at the top: gathering (slowly, then fast), blowing at [Charge], gone in a blink. */
    internal fun flash(t: Float): Float =
        if (t < Charge) (t / Charge).pow(2.2f) else exp(-(t - Charge) * 16f)

    /** The blast's light riding out on the front, for its first moments only. */
    internal fun shell(t: Float): Float = if (t < Charge) 0f else exp(-(t - Charge) * 11f)

    /**
     * The ripple's squash and stretch: tall and narrow while it's fastest (above 1), flattening
     * as it slows. Follows its speed.
     */
    internal fun squash(t: Float): Float {
        val v = ((travel(t + 0.005f) - travel(t)) / 0.005f) / TopSpeed
        return 0.8f + 0.4f * v.coerceIn(0f, 1f)
    }

    /** The haze over what the ripple hasn't reached: it clears as the ripple fades. */
    internal fun veil(t: Float): Float = smooth(0f, 0.10f, t) * (1f - smooth(0.36f, 0.70f, t))

    /**
     * The page taking the blow: a little stretched as the flare gathers (anticipation), then
     * squashed by the blast and springing back, a damped bounce. Above 0 squashed, below 0
     * stretched.
     */
    internal fun settle(t: Float): Float {
        if (t < Charge) return -0.006f * smooth(0f, Charge, t)
        val s = (t - Charge) * DurationMs / 1000f
        return 0.032f * smooth(Charge, Charge + 0.025f, t) * exp(-s * 6.5f) * cos(s * 2f * PI.toFloat() * 3.1f)
    }

    private var shader: Any? = null
    /** The GPU wouldn't take the shader: the page just squashes and fades in instead. */
    internal var broken = false

    @RequiresApi(33)
    internal fun effect(w: Float, h: Float, dark: Boolean): androidx.compose.ui.graphics.RenderEffect {
        val s = (shader as? RuntimeShader) ?: RuntimeShader(WaveShader).also { shader = it }
        val t = t.value
        s.setFloatUniform("size", w, h)
        // just above the top edge, so the blast enters the screen rather than starting on it
        s.setFloatUniform("origin", w / 2f, -h * 0.02f)
        s.setFloatUniform("travel", travel(t))
        s.setFloatUniform("energy", energy(t))
        s.setFloatUniform("flash", flash(t))
        s.setFloatUniform("shell", shell(t))
        s.setFloatUniform("veil", veil(t))
        s.setFloatUniform("squash", squash(t))
        s.setFloatUniform("time", t * DurationMs / 1000f)
        s.setFloatUniform("dark", if (dark) 1f else 0f)
        // a snapshot of the uniforms: the frame drawn keeps these even as the next are set
        return android.graphics.RenderEffect.createRuntimeShaderEffect(s, "content").asComposeRenderEffect()
    }

    companion object {
        const val DurationMs = 900
        /** When the flare blows. */
        private const val Charge = 0.2f
        /** How long, of the clock, the ripple takes to cover the screen (it's died away well before). */
        private const val Run = 0.6f
        private const val Ease = 1.8f
        private const val TopSpeed = Ease / Run
        private const val LandAt = 0.55f
        private fun smooth(a: Float, b: Float, x: Float): Float {
            val k = ((x - a) / (b - a)).coerceIn(0f, 1f)
            return k * k * (3f - 2f * k)
        }
    }
}

@Composable
fun rememberScanWave(): ScanWave {
    val ctx = LocalContext.current
    // "Remove animations" (or animator scale 0) in the phone's settings: no wave, just the haptics
    val calm = remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
    return remember { ScanWave(calm) }
}

/** Runs [wave]'s shader over this whole layer (the screen) while it plays. */
fun Modifier.scanWave(wave: ScanWave, dark: Boolean, @Suppress("UNUSED_PARAMETER") brand: Color = Color.Unspecified): Modifier = graphicsLayer {
    if (Build.VERSION.SDK_INT >= 33 && wave.running && !wave.broken) {
        renderEffect = runCatching { wave.effect(size.width, size.height, dark) }
            .onFailure { wave.broken = true; android.util.Log.w("ScanWave", "shader off", it) }.getOrNull()
    }
}

/** The filled-in content taking the blow: squashed down from the top, springing back and settling. */
fun Modifier.scanWaveLift(wave: ScanWave): Modifier = graphicsLayer {
    if (!wave.running) return@graphicsLayer
    val t = wave.t.value
    val a = wave.settle(t)
    scaleY = 1f - a
    scaleX = 1f + a * 0.35f
    transformOrigin = TransformOrigin(0.5f, 1f)
    // no shader to reveal it: a fade in its place
    if (Build.VERSION.SDK_INT < 33 || wave.broken) alpha = 0.3f + 0.7f * wave.travel(t).coerceIn(0f, 1f)
}

/**
 * The ripple, in AGSL. Distances are in pixels of the screen layer; x is the distance from the
 * ripple's front in ripple widths (negative behind it, positive ahead).
 *
 * Each pixel shows the page from a radius shifted by A·wav(x): a push at the front that rings
 * down behind it (a sine under an envelope cut off sharply ahead and decaying behind). Where
 * the shift grows outward the page is squished, where it shrinks it's stretched, alternating
 * and fading: the page moves like water, with no edge to see. Red and blue shift a few percent
 * more and less than green where the slope is steepest. A faint sheen follows the slopes facing
 * the top, as light on a moving surface. The flare: a white bloom at the top edge, and the
 * blast's light riding the front for a moment.
 */
private const val WaveShader = """
uniform shader content;
uniform float2 size;
uniform float2 origin;
uniform float travel;
uniform float energy;
uniform float flash;
uniform float shell;
uniform float veil;
uniform float squash;
uniform float time;
uniform float dark;

float hash(float2 p) { return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453); }

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), u.x),
               mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), u.x), u.y);
}

// the ripple's profile: a push at the front, ringing down behind it
float wav(float x) {
    float behind = exp(min(x, 0.0) * 0.75);
    float a = max(x, 0.0);
    float ahead = exp(-a * a * 2.5);
    return sin(x * 2.4 + 0.7) * behind * ahead;
}

half4 main(float2 p) {
    float2 rel = p - origin;
    float d = length(rel * float2(squash, 1.0));
    float reach = length(max(origin, size - origin)) * 1.05;
    float w = size.y * mix(0.045, 0.12, travel);
    float x = (d - travel * reach) / w;
    float2 dir = length(rel) > 0.5 ? normalize(rel) : float2(0.0, 1.0);

    float A = 0.26 * w * energy;
    float f = wav(x);
    float g = (wav(x + 0.03) - wav(x - 0.03)) / 0.06;      // slope, per ripple width
    float off = A * f;
    float2 uv = p - dir * off;

    // the haze ahead, with no edge: it thins gradually toward the front
    float ahead = smoothstep(-0.8, 3.5, x) * veil;
    float3 col;
    if (ahead > 0.05) {
        float rad = ahead * 5.0;
        float3 acc = content.eval(uv).rgb;
        for (int i = 0; i < 6; i++) {
            float a = float(i) * 1.0472 + 0.5;
            acc += content.eval(uv + float2(cos(a), sin(a)) * rad).rgb;
        }
        col = acc / 7.0;
    } else {
        col = content.eval(uv).rgb;
    }

    // colours splitting where the page bends most
    float bend = clamp(abs(g) * energy * 0.6, 0.0, 1.0);
    if (bend > 0.03) {
        float r = content.eval(p - dir * off * 1.09).r;
        float b = content.eval(p - dir * off * 0.91).b;
        col = float3(mix(col.r, r, bend), col.g, mix(col.b, b, bend));
    }

    float3 haze = dark > 0.5 ? float3(0.06, 0.08, 0.12) : float3(0.97, 0.98, 1.0);
    col = mix(col, haze, ahead * 0.28);

    // light on the moving surface: the slopes facing the top catch it, faintly iridescent
    float spec = max(0.0, -g) * energy;
    float3 irid = 0.5 + 0.5 * cos(6.2831 * (noise(p * 0.005 + time * 0.4) + float3(0.0, 0.33, 0.67)));
    col += mix(float3(1.0), irid, 0.35) * spec * 0.10;

    // the flare: a white bloom at the top edge, and the blast's light riding out on the front
    float fd = length(rel * float2(0.55, 1.0));
    float bloom = flash * (1.15 * exp(-fd / (size.y * 0.07)) + 0.5 * exp(-fd / (size.y * 0.24)));
    bloom += shell * exp(-x * x * 0.7) * 0.45 * (1.0 - smoothstep(0.0, 0.7, travel));
    bloom = clamp(bloom, 0.0, 1.0);
    col = 1.0 - (1.0 - col) * (1.0 - bloom * float3(1.0, 0.99, 0.97));

    return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
}
"""
