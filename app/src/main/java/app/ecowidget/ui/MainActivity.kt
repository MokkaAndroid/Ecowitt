package app.ecowidget.ui

import android.graphics.Color as AColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.text.font.FontWeight
import app.ecowidget.data.Storage
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import app.ecowidget.data.WeatherRepository
import app.ecowidget.widget.WidgetRefresh
import kotlinx.coroutines.launch
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ecowidget.R
import app.ecowidget.data.Tile

/**
 * Écran d'accueil de l'application : une barre d'onglets en bas.
 * « Météo » : les fiches (température, pluie et neige, vent…) ; « Réglages » : connexions, position, widget, diagnostic.
 */
class MainActivity : ComponentActivity() {

    // Incrémenté à chaque retour sur l'écran (ex. après avoir accordé la permission d'alarmes).
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
        )
        setContent { EcoTheme { MainScreen(resumeTick.intValue) } }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }
}

private val BarBg = Color(0xFF0B1118)
private val Accent = Color(0xFF38BDF8)
private val Muted = Color(0xFF8CA0B3)

/** Tirer vers le bas = actualiser les données (station, prévisions, Netatmo) ; l'animation s'affiche pendant le chargement. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RefreshBox(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val state = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            refreshing = true
            scope.launch {
                try {
                    WeatherRepository.refresh(ctx, force = true)
                    WidgetRefresh.all(ctx)
                } finally {
                    refreshing = false
                }
            }
        },
        state = state,
        indicator = {},
    ) {
        content()
        val pull = state.distanceFraction.coerceIn(0f, 1f)
        if (refreshing || pull > 0.05f) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 10.dp)
                    .graphicsLayer { alpha = if (refreshing) 1f else pull }
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF16222E)),
                contentAlignment = Alignment.Center,
            ) {
                WxLottie(R.raw.lt_refresh, Modifier.size(34.dp), contentScale = ContentScale.Fit, still = 0.2f)
            }
        }
    }
}

/**
 * Bandeau flottant en bas de la fiche Météo :
 * – premier lancement (aucune station connectée) : carte d'accueil avec accès direct aux Réglages ;
 * – station connectée mais sans mesure depuis 30 min ou plus : « Station déconnectée ».
 */
@Composable
private fun StatusOverlay(tick: Int, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val version by WidgetRefresh.version.collectAsState()
    var dismissed by remember { mutableStateOf(Storage.onboardDismissed(ctx)) }
    val configured = remember(version, tick) { Storage.credentials(ctx).isComplete }
    val ageMin = remember(version, tick) {
        WeatherRepository.cached(ctx).snapshot?.observedAtSec?.let { ((System.currentTimeMillis() / 1000 - it) / 60).toInt() }
    }
    when {
        !configured && !dismissed -> Row(
            modifier
                .padding(12.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF16222E))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WxLottie(R.raw.lt_welcome, Modifier.size(72.dp), contentScale = ContentScale.Fit)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Connecte ta station", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Ajoute tes identifiants Ecowitt pour voir tes mesures. Sans station, l'appli affiche les prévisions.",
                    color = Muted, fontSize = 13.sp,
                )
                Row {
                    TextButton(onClick = onOpenSettings) { Text("Connecter", color = Accent) }
                    TextButton(onClick = {
                        Storage.saveOnboardDismissed(ctx, true)
                        dismissed = true
                    }) { Text("Plus tard", color = Muted) }
                }
            }
        }
        configured && ageMin != null && ageMin >= 30 -> Row(
            modifier
                .padding(12.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF2B2114))
                .padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WxLottie(R.raw.lt_offline, Modifier.size(36.dp), contentScale = ContentScale.Fit)
            Spacer(Modifier.width(6.dp))
            val ago = if (ageMin >= 60) "${ageMin / 60} h" else "$ageMin min"
            Text("Station déconnectée · dernière mesure il y a $ago", color = Color(0xFFFBBF24), fontSize = 13.sp)
        }
    }
}

@Composable
private fun MainScreen(tick: Int) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var tileId by rememberSaveable { mutableStateOf(Tile.TEMP.id) }
    val tile = Tile.fromId(tileId) ?: Tile.TEMP
    Column(Modifier.fillMaxSize().background(BarBg)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tab == 0) {
                RefreshBox { SheetHost(tile = tile, onTile = { tileId = it.id }, onClose = null) }
                StatusOverlay(tick, onOpenSettings = { tab = 1 }, modifier = Modifier.align(Alignment.BottomCenter))
            } else {
                SettingsScreen(tick, embedded = true)
            }
        }
        NavigationBar(containerColor = BarBg) {
            listOf(0 to ("Météo" to R.drawable.mk_suncloud), 1 to ("Réglages" to R.drawable.mk_gear)).forEach { (i, item) ->
                val on = tab == i
                NavigationBarItem(
                    selected = on,
                    onClick = { tab = i },
                    icon = {
                        Image(
                            painterResource(item.second), item.first, Modifier.size(24.dp).alpha(if (on) 1f else 0.7f),
                            colorFilter = ColorFilter.tint(if (on) Accent else Muted),
                        )
                    },
                    label = { Text(item.first, fontSize = 12.sp) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedTextColor = Accent,
                        unselectedTextColor = Muted,
                        indicatorColor = Color(0xFF16222E),
                    ),
                )
            }
        }
    }
}
