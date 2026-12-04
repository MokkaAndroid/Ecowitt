package app.ecowidget.ui

import android.provider.Settings
import androidx.annotation.RawRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.ecowidget.R
import app.ecowidget.data.DetailInputs
import app.ecowidget.data.Tile
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition

/*
 * Petites animations Lottie de l'appli (dessinées dans tools/make_lottie.py).
 * Règles : elles se mettent en pause quand l'appli n'est plus au premier plan, et s'arrêtent
 * si l'utilisateur a désactivé les animations d'Android (image fixe à la place).
 */

/** Vrai si les animations sont désactivées dans les réglages Android (accessibilité / options pour développeurs). */
@Composable
private fun rememberMotionReduced(): Boolean {
    val ctx = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
}

/** Vrai tant que l'écran est au premier plan. */
@Composable
private fun rememberResumed(): Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return resumed
}

/**
 * Une animation Lottie.
 * [still] : position (0..1) de l'image fixe affichée si les animations sont désactivées.
 * [once] : joue une seule fois et reste sur la dernière image (coche, croix).
 */
@Composable
fun WxLottie(
    @RawRes res: Int,
    modifier: Modifier = Modifier,
    speed: Float = 1f,
    alpha: Float = 1f,
    once: Boolean = false,
    still: Float = if (once) 1f else 0.3f,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val reduced = rememberMotionReduced()
    val resumed = rememberResumed()
    val composition by rememberLottieComposition(LottieCompositionSpec.RawRes(res))
    val progress by animateLottieCompositionAsState(
        composition,
        iterations = if (once) 1 else LottieConstants.IterateForever,
        isPlaying = resumed && !reduced,
        speed = speed,
        restartOnPlay = false,
    )
    LottieAnimation(
        composition = composition,
        progress = { if (reduced) still else progress },
        modifier = modifier.alpha(alpha),
        contentScale = contentScale,
    )
}

/** Une couche d'ambiance : l'animation, son opacité et sa vitesse. */
class WxLayer(@RawRes val res: Int, val alpha: Float, val speed: Float = 1f)

/** Ambiance météo : plusieurs couches superposées, de l'arrière vers l'avant. */
class WxScene(val layers: List<WxLayer>) {

    companion object {
        /**
         * Choisit l'ambiance d'après le ciel du moment, la pluie mesurée par la station et les rafales.
         * Retourne null sans aucune donnée (rien n'est animé).
         */
        fun from(i: DetailInputs): WxScene? {
            val f = i.forecast
            val s = i.snap
            val code: Int = f?.code ?: -1
            val day = f?.isDay ?: true
            val raining = s?.isRaining == true
            val rate = s?.rainRate
            if (f?.code == null && !raining) return null

            val layers = ArrayList<WxLayer>()
            // intensité de la pluie : débit mesuré, sinon déduit du code météo
            fun rainLevel(): Int = when {
                raining && rate != null -> if (rate < 0.5) 0 else if (rate < 4.0) 1 else 2
                code in intArrayOf(51, 53, 55, 56, 57, 61, 66) -> 0
                code in intArrayOf(65, 67, 82, 99) -> 2
                else -> 1
            }

            when {
                code in intArrayOf(95, 96, 99) -> {
                    layers += WxLayer(R.raw.lt_clouds_dark, 0.7f)
                    layers += WxLayer(R.raw.lt_rain, 0.8f, 1.4f)
                    layers += WxLayer(R.raw.lt_storm, 1f)
                }
                raining || code in intArrayOf(51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82) -> {
                    val lv = rainLevel()
                    layers += WxLayer(R.raw.lt_clouds_dark, if (lv == 0) 0.45f else 0.65f)
                    layers += WxLayer(R.raw.lt_rain, floatArrayOf(0.45f, 0.7f, 0.9f)[lv], floatArrayOf(0.7f, 1f, 1.4f)[lv])
                }
                code in intArrayOf(71, 73, 75, 77, 85, 86) -> {
                    layers += WxLayer(R.raw.lt_clouds_dark, 0.5f)
                    layers += WxLayer(R.raw.lt_snow, 0.9f, if (code == 71) 0.8f else if (code == 75 || code == 86) 1.5f else 1f)
                }
                code == 45 || code == 48 -> layers += WxLayer(R.raw.lt_fog, 0.45f)
                code == 3 -> layers += WxLayer(R.raw.lt_clouds, 0.6f)
                code == 2 -> {
                    layers += WxLayer(if (day) R.raw.lt_sun else R.raw.lt_night, 0.7f)
                    layers += WxLayer(R.raw.lt_clouds, 0.5f)
                }
                else -> layers += WxLayer(if (day) R.raw.lt_sun else R.raw.lt_night, 0.85f)
            }
            // vent fort : traits qui défilent, plus vite quand les rafales augmentent
            val gust = s?.windGust
            if (gust != null && gust >= 40.0) {
                layers += WxLayer(R.raw.lt_wind, 0.5f, (gust / 40.0).coerceIn(0.8, 2.0).toFloat())
            }
            return WxScene(layers)
        }

        /**
         * Icône animée qui remplace l'icône fixe de l'en-tête d'une fiche, selon la situation (null = icône normale).
         * Pluie : parapluie si la pluie arrive, soleil si rien n'est prévu · Température : gel ou canicule ·
         * Soleil : UV élevé, sinon arc du soleil de jour · Neige, Pression, Air : toujours animées.
         */
        fun iconFor(tile: Tile, i: DetailInputs): Int? {
            val s = i.snap
            val f = i.forecast
            return when (tile) {
                Tile.RAIN -> when {
                    rainImminent(i) -> R.raw.lt_umbrella
                    s?.isRaining != true && f != null && f.nextRainMin == null && dryAhead(i) -> R.raw.lt_dry
                    else -> null
                }
                Tile.TEMP -> {
                    val t = s?.outdoorTemp
                    when {
                        t != null && t >= 30.0 -> R.raw.lt_heat
                        frostRisk(i) -> R.raw.lt_frost
                        else -> null
                    }
                }
                Tile.SNOW -> R.raw.lt_snowline
                Tile.PRESS -> R.raw.lt_gauge
                Tile.SUN -> if ((s?.uvi ?: 0.0) >= 6.0) R.raw.lt_uv else if (f?.isDay == true) R.raw.lt_sunarc else null
                Tile.AIR -> R.raw.lt_particles
                else -> null
            }
        }

        /** Aucune pluie probable dans les 12 prochaines heures. */
        private fun dryAhead(i: DetailInputs): Boolean {
            val f = i.forecast ?: return false
            val ahead = f.hours.filter { it.tSec in i.nowSec..(i.nowSec + 12 * 3600) }
            return ahead.isNotEmpty() && ahead.all { (it.popPct ?: 0.0) < 25.0 }
        }

        /** Gel : température actuelle ≤ 1,5 °C, ou ≤ 0,5 °C annoncé dans les 12 prochaines heures. */
        private fun frostRisk(i: DetailInputs): Boolean {
            val t = i.snap?.outdoorTemp
            if (t != null && t <= 1.5) return true
            val f = i.forecast ?: return false
            return f.hours.any { it.tSec in i.nowSec..(i.nowSec + 12 * 3600) && (it.temp ?: 99.0) <= 0.5 }
        }

        /** Pluie annoncée dans l'heure et pas encore là : le parapluie s'ouvre sur la fiche Pluie. */
        fun rainImminent(i: DetailInputs): Boolean {
            val m = i.forecast?.nextRainMin ?: return false
            return i.snap?.isRaining != true && m in 1..90
        }
    }
}

/** Ambiance dessinée derrière l'en-tête d'une fiche. */
@Composable
fun WxBackdrop(scene: WxScene, modifier: Modifier = Modifier) {
    Box(modifier) {
        scene.layers.forEach { l ->
            WxLottie(l.res, Modifier.fillMaxSize(), speed = l.speed, alpha = l.alpha)
        }
    }
}
