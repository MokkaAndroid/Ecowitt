package app.ecowidget.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ecowidget.R
import app.ecowidget.data.AddressClient
import app.ecowidget.data.Credentials
import app.ecowidget.data.EcowittClient
import app.ecowidget.data.HistoryParser
import app.ecowidget.data.Location
import app.ecowidget.data.Metric
import app.ecowidget.data.MeteoFranceClient
import app.ecowidget.data.ModelCheck
import app.ecowidget.data.ModelLeadCheck
import app.ecowidget.data.NetatmoClient
import app.ecowidget.data.OpenMeteoClient
import app.ecowidget.data.Place
import app.ecowidget.data.SnapshotParser
import app.ecowidget.data.Storage
import app.ecowidget.data.WeatherRepository
import app.ecowidget.data.WidgetMode
import app.ecowidget.update.UpdateScheduler
import app.ecowidget.widget.WidgetRefresh
import app.ecowidget.widget.WeatherWidgetReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

class SettingsActivity : ComponentActivity() {

    // Incrémenté à chaque retour sur l'écran (ex. après avoir accordé la permission d'alarmes).
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { EcoTheme { SettingsScreen(resumeTick.intValue) } }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }
}

private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

private fun clock(ms: Long): String =
    CLOCK.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/** Lignes de diagnostic : permettent de voir quelle source fonctionne et pourquoi une autre échoue. */
private fun diagnostics(ctx: Context): List<Pair<String, Boolean>> {
    val out = ArrayList<Pair<String, Boolean>>()

    val liveAt = Storage.cachedAt(ctx)
    val liveErr = Storage.lastError(ctx)
    out += when {
        liveErr != null -> "Mesures en direct : échec · $liveErr" to false
        liveAt > 0 -> "Mesures en direct : OK à ${clock(liveAt)}" to true
        else -> "Mesures en direct : pas encore chargées" to false
    }

    // Pluie vue par la station : montre quand une détection du capteur est écartée faute de corroboration.
    WeatherRepository.cached(ctx).snapshot?.takeIf { it.rainDetected == true }?.let { s ->
        val rate = (s.rainRate ?: 0.0).let { (Math.round(it * 10) / 10.0).toString().replace('.', ',') }
        val hum = s.humidity?.toInt()?.toString() ?: "?"
        out += if (s.isRaining == true) {
            "Pluie station : confirmée · $rate mm/h · humidité $hum %" to true
        } else {
            "Pluie station : détection ignorée (débit $rate mm/h < 0,1, humidité $hum %), probablement un faux positif" to false
        }
    }

    // Pluie « maintenant » : toutes les sources côte à côte, pour comprendre un affichage inattendu.
    WeatherRepository.cached(ctx).snapshot?.let { s ->
        fun f2(v: Double?) = v?.let { String.format(java.util.Locale.FRANCE, "%.2f", it) } ?: "—"
        val step = WeatherRepository.forecast(ctx)?.rainSteps?.firstOrNull()?.mmPerHour
        val shown = s.isRaining == true || maxOf(step ?: 0.0, s.rainRate ?: 0.0) >= 0.1
        out += ("Pluie maintenant : station " + f2(s.rainRate) + " mm/h · détectée " + (s.rainDetected?.let { if (it) "oui" else "non" } ?: "—") +
            " · retenue " + (s.isRaining?.let { if (it) "oui" else "non" } ?: "—") + " · modèle " + f2(step) + " mm/h · affichée " + if (shown) "oui" else "non") to !shown
    }

    if (Storage.netatmoCreds(ctx).isComplete) {
        val ntAt = Storage.netatmoAt(ctx)
        val ntErr = Storage.netatmoError(ctx)
        val shown = Storage.netatmoReading(ctx)
        out += when {
            ntErr != null -> "Netatmo : échec · $ntErr" to false
            ntAt > 0 && shown != null -> "Netatmo : OK à ${clock(ntAt)} · ${shown.label} ${Metric.fmt(shown.temp, 1)}°" to true
            ntAt > 0 -> "Netatmo : OK à ${clock(ntAt)} · aucune mesure récente à afficher" to false
            else -> "Netatmo : pas encore chargé" to false
        }
    }

    val histAt = Storage.historyAt(ctx)
    val histErr = Storage.historyError(ctx)
    val points = runCatching {
        Storage.historyRaw(ctx)?.let { HistoryParser.series(JSONObject(it), "outdoor", "temperature").size }
    }.getOrNull() ?: 0
    out += when {
        histErr != null -> "Historique 24 h : échec · $histErr" to false
        histAt > 0 -> "Historique 24 h : $points points · ${clock(histAt)}" to true
        else -> "Historique 24 h : pas encore chargé" to false
    }

    val fcAt = Storage.forecastAt(ctx)
    val fcErr = Storage.forecastError(ctx)
    out += when {
        Storage.location(ctx) == null -> "Prévisions Open-Meteo : position non définie" to false
        fcErr != null -> "Prévisions Open-Meteo : échec · $fcErr" to false
        fcAt > 0 -> ("Prévisions Open-Meteo : OK à ${clock(fcAt)}" + (Storage.forecastNote(ctx)?.let { " · $it" } ?: "")) to true
        else -> "Prévisions Open-Meteo : pas encore chargées" to false
    }

    // Pluie à court terme (AROME France 2,5 km via Open-Meteo) : seulement si une position est définie.
    if (Storage.location(ctx) != null) {
        val ncAt = Storage.nowcastAt(ctx)
        val ncErr = Storage.nowcastError(ctx)
        out += when {
            ncErr != null && ncAt <= 0 -> "Pluie à court terme (AROME) : indisponible · $ncErr" to false
            ncErr != null -> "Pluie à court terme (AROME) : échec · $ncErr" to false
            ncAt > 0 -> "Pluie à court terme (AROME) : OK à ${clock(ncAt)}" to true
            else -> "Pluie à court terme (AROME) : pas encore chargée" to false
        }
        WeatherRepository.forecast(ctx)?.rainDebug?.takeIf { it.isNotEmpty() }?.let { out += it to true }

        // Air et pollens : uniquement quand au moins une info de cette catégorie est utilisée.
        val airUsed = WeatherRepository.currentNeeds(ctx).air.isNotEmpty()
        if (airUsed) {
            val airAt = Storage.airAt(ctx)
            val airErr = Storage.airError(ctx)
            out += when {
                airErr != null -> "Air et pollens : échec · $airErr" to false
                airAt > 0 -> "Air et pollens : OK à ${clock(airAt)}" to true
                else -> "Air et pollens : pas encore chargés" to false
            }
        }
    }
    return out
}

@Composable
internal fun SettingsScreen(tick: Int, embedded: Boolean = false) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val stored = remember { Storage.credentials(ctx) }
    var appKey by remember { mutableStateOf(stored.applicationKey) }
    var apiKey by remember { mutableStateOf(stored.apiKey) }
    var mac by remember { mutableStateOf(stored.mac) }
    var reveal by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }

    // Météo-France (pluie imminente) : identifiant d'application chiffré, jamais affiché en clair par défaut.
    var mfAppId by remember { mutableStateOf(Storage.meteoFranceAppId(ctx)) }
    var mfUrl by remember { mutableStateOf("") }
    var mfReveal by remember { mutableStateOf(false) }
    var mfBusy by remember { mutableStateOf(false) }
    var mfLines by remember { mutableStateOf<List<MeteoFranceClient.TestLine>>(emptyList()) }
    var interval by remember { mutableIntStateOf(Storage.intervalMinutes(ctx)) }

    // Netatmo (facultatif) : identifiants et jetons chiffrés, jamais affichés en clair par défaut.
    val ntStored = remember { Storage.netatmoCreds(ctx) }
    var ntId by remember { mutableStateOf(ntStored.clientId) }
    var ntSecret by remember { mutableStateOf(ntStored.clientSecret) }
    var ntRefresh by remember { mutableStateOf(ntStored.refreshToken) }
    var ntReveal by remember { mutableStateOf(false) }
    var ntBusy by remember { mutableStateOf(false) }
    var ntResult by remember { mutableStateOf<String?>(null) }
    var ntOk by remember { mutableStateOf(false) }
    var ntMods by remember { mutableStateOf(Storage.netatmoModules(ctx)) }
    var ntChosen by remember { mutableStateOf(Storage.netatmoModuleId(ctx)) }
    var widgetMode by remember { mutableStateOf(Storage.widgetMode(ctx)) }
    var widgetStyle by remember { mutableStateOf(Storage.widgetStyle(ctx)) }

    var location by remember { mutableStateOf(Storage.location(ctx)) }
    var query by remember { mutableStateOf("") }
    var places by remember { mutableStateOf<List<Place>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var addr by remember { mutableStateOf("") }
    var addrBusy by remember { mutableStateOf(false) }
    var coords by remember { mutableStateOf("") }
    var locBusy by remember { mutableStateOf(false) }
    var locMessage by remember { mutableStateOf<String?>(null) }
    var altText by remember { mutableStateOf(location?.elevation?.roundToInt()?.toString() ?: "") }

    var diagTick by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }

    val exactOk = remember(tick) { UpdateScheduler.canScheduleExact(ctx) }
    val batteryFree = remember(tick) {
        ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true
    }
    val cached = remember(tick, testResult, diagTick) { WeatherRepository.cached(ctx) }
    val diag = remember(tick, testResult, diagTick, location) { diagnostics(ctx) }
    val altInfo = remember(tick, diagTick, location) { WeatherRepository.forecast(ctx)?.altitude }
    val macValid = mac.isBlank() || Credentials.isValidMac(mac)
    val credsOk = appKey.isNotBlank() && apiKey.isNotBlank() && Credentials.isValidMac(mac)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = if (embedded) WindowInsets.statusBars else WindowInsets.systemBars,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Ecowidget", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Ta station Ecowitt et les prévisions Open-Meteo sur l'écran d'accueil.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Section("Connexion Ecowitt") {
                Text(
                    "Sur ecowitt.net : Profil → clés API. Crée une Application Key et une API Key. " +
                        "L'adresse MAC de la console est dans WS View Plus ou sur ecowitt.net.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = appKey,
                    onValueChange = { appKey = it.trim() },
                    label = { Text("Application Key") },
                    singleLine = true,
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it.trim() },
                    label = { Text("API Key") },
                    singleLine = true,
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = mac,
                    onValueChange = { mac = it.trim() },
                    label = { Text("Adresse MAC (AA:BB:CC:DD:EE:FF)") },
                    singleLine = true,
                    isError = !macValid,
                    supportingText = if (!macValid) ({ Text("Format attendu : 6 paires hexadécimales") }) else null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        capitalization = KeyboardCapitalization.Characters,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { reveal = !reveal }) {
                        Text(if (reveal) "Masquer les clés" else "Afficher les clés")
                    }
                }
                Button(
                    enabled = !testing && credsOk,
                    onClick = {
                        val creds = Credentials(appKey, apiKey, Credentials.normalizeMac(mac))
                        Storage.saveCredentials(ctx, creds)
                        mac = creds.mac
                        testing = true
                        testResult = null
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching { SnapshotParser.parse(EcowittClient.fetchData(creds)) }
                            }
                            val snap = outcome.getOrNull()
                            if (snap != null) {
                                val t = Metric.OUTDOOR_TEMP.read(snap)
                                testOk = true
                                testResult = "Connexion réussie · extérieur ${t.value}${t.unit}"
                                // Première connexion : on récupère aussi la position de la station pour Open-Meteo.
                                if (Storage.location(ctx) == null) {
                                    val loc = withContext(Dispatchers.IO) {
                                        runCatching { EcowittClient.fetchStationLocation(creds) }.getOrNull()
                                    }
                                    if (loc != null) {
                                        Storage.saveLocation(ctx, loc)
                                        location = Storage.location(ctx)
                                        altText = location?.elevation?.roundToInt()?.toString() ?: ""
                                        testResult += " · position de la station détectée"
                                    }
                                }
                                UpdateScheduler.kick(ctx)
                            } else {
                                testOk = false
                                testResult = "Échec : " + EcowittClient.describe(outcome.exceptionOrNull() ?: Exception())
                            }
                            testing = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (testing) "Test en cours…" else "Enregistrer et tester")
                }
                testResult?.let { ResultLine(it, testOk) }
            }

            Section("Position pour les prévisions") {
                Text(
                    location?.let {
                        val where = it.label.ifBlank { "%.2f, %.2f".format(it.latitude, it.longitude) }
                        val alt = it.elevation?.let { e -> " · ${e.roundToInt()} m" } ?: ""
                        "Actuelle : $where$alt"
                    } ?: "Aucune position définie : les prévisions sont désactivées.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Open-Meteo ne reçoit qu'une position arrondie à ~1 km, jamais tes clés Ecowitt. Ta position exacte reste chiffrée sur le téléphone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    enabled = !locBusy && credsOk,
                    onClick = {
                        val creds = Credentials(appKey, apiKey, Credentials.normalizeMac(mac))
                        locBusy = true
                        locMessage = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { runCatching { EcowittClient.fetchStationLocation(creds) } }
                            val loc = result.getOrNull()
                            if (loc != null) {
                                Storage.saveLocation(ctx, loc)
                                location = Storage.location(ctx)
                                altText = location?.elevation?.roundToInt()?.toString() ?: ""
                                locMessage = "Position de la station enregistrée."
                                UpdateScheduler.kick(ctx)
                            } else {
                                val err = result.exceptionOrNull()
                                locMessage = if (err != null) {
                                    "Échec : " + EcowittClient.describe(err)
                                } else {
                                    "Ecowitt ne fournit pas de position pour cette station : cherche ta ville ci-dessous."
                                }
                            }
                            locBusy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (locBusy) "Recherche…" else "Utiliser la position de ma station") }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Ou chercher une ville") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = !searching && query.trim().length >= 2,
                    onClick = {
                        searching = true
                        locMessage = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { runCatching { OpenMeteoClient.search(query) } }
                            places = result.getOrDefault(emptyList())
                            val err = result.exceptionOrNull()
                            if (err != null) {
                                locMessage = "Échec : " + OpenMeteoClient.describe(err)
                            } else if (places.isEmpty()) {
                                locMessage = "Aucun résultat."
                            }
                            searching = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (searching) "Recherche…" else "Rechercher") }

                OutlinedTextField(
                    value = addr,
                    onValueChange = { addr = it },
                    label = { Text("Ou une adresse précise (France)") },
                    supportingText = {
                        Text("Envoyée au service public de géocodage de l'IGN ; seules les coordonnées sont conservées, chiffrées.")
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = !addrBusy && addr.trim().length >= 5,
                    onClick = {
                        addrBusy = true
                        locMessage = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { runCatching { AddressClient.search(addr) } }
                            places = result.getOrDefault(emptyList())
                            val err = result.exceptionOrNull()
                            if (err != null) {
                                locMessage = "Échec : " + AddressClient.describe(err)
                            } else if (places.isEmpty()) {
                                locMessage = "Adresse introuvable : indique le numéro, la rue et la commune."
                            }
                            addrBusy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (addrBusy) "Recherche…" else "Chercher l'adresse") }

                OutlinedTextField(
                    value = coords,
                    onValueChange = { coords = it },
                    label = { Text("Ou des coordonnées (latitude, longitude)") },
                    supportingText = { Text("Ex. 45.5012, 6.3045. Tu peux aussi coller un lien Google Maps.") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    enabled = AddressClient.parseCoordinates(coords) != null,
                    onClick = {
                        AddressClient.parseCoordinates(coords)?.let { (lat, lon) ->
                            val label = String.format(Locale.ROOT, "%.4f, %.4f", lat, lon)
                            Storage.saveLocation(ctx, Location(lat, lon, label, location?.elevation, "manuel"))
                            location = Storage.location(ctx)
                            altText = location?.elevation?.roundToInt()?.toString() ?: ""
                            places = emptyList()
                            locMessage = "Position enregistrée : $label"
                            UpdateScheduler.kick(ctx)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Utiliser ces coordonnées") }

                places.forEach { place ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                Storage.saveLocation(
                                    ctx,
                                    Location(place.latitude, place.longitude, place.shortLabel ?: place.label, place.elevation, "manuel"),
                                )
                                location = Storage.location(ctx)
                                altText = location?.elevation?.roundToInt()?.toString() ?: ""
                                places = emptyList()
                                locMessage = "Position enregistrée : ${place.label}"
                                UpdateScheduler.kick(ctx)
                            }
                            .padding(vertical = 8.dp),
                    ) {
                        Text(place.label, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            place.elevation?.let { "${it.roundToInt()} m" } ?: "altitude inconnue",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (location != null) {
                    OutlinedTextField(
                        value = altText,
                        onValueChange = { altText = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("Altitude de la station (m)") },
                        supportingText = { Text("Ton altitude. La température prévue est corrigée de −0,65 °C par 100 m par rapport au point de prévision. Laisse vide pour ne pas corriger.") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    altInfo?.let {
                        Text(
                            "Point de prévision : ${it.modelM.roundToInt()} m · correction ${java.util.Locale.FRANCE.let { l -> String.format(l, "%+.1f", it.offsetC) }} °C. La flèche des prévisions, sur le widget, bascule entre corrigé et modèle.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    var altCorrected by remember { mutableStateOf(Storage.altitudeCorrected(ctx)) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Températures prévues corrigées", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (altCorrected) "Corrigées de l'altitude (comme la flèche du widget)" else "Valeurs brutes du modèle (point de prévision)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = altCorrected,
                            onCheckedChange = {
                                altCorrected = it
                                Storage.setAltitudeCorrected(ctx, it)
                                scope.launch {
                                    WidgetRefresh.all(ctx)
                                    diagTick++
                                }
                            },
                        )
                    }
                    val toggles = Storage.altitudeToggleCount(ctx)
                    Text(
                        if (toggles == 0) "Aucun appui reçu depuis la flèche du widget."
                        else "Appuis reçus depuis la flèche du widget : $toggles (dernier à ${
                            java.time.Instant.ofEpochMilli(Storage.altitudeToggleAt(ctx)).atZone(java.time.ZoneId.systemDefault())
                                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
                        }).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            location?.let { cur ->
                                Storage.saveLocation(ctx, cur.copy(elevation = altText.toDoubleOrNull()))
                                location = Storage.location(ctx)
                                locMessage = "Altitude enregistrée."
                                UpdateScheduler.kick(ctx)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Appliquer l'altitude") }
                }

                locMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
            }

            Section("Météo-France · pluie imminente (test)") {
                Text(
                    "Sur portail-api.meteofrance.fr → « Générer token » (type OAuth2) : touche l'icône de copie du bloc « Curl » puis colle-le ici, " +
                        "l'app en extrait l'Application ID (usage durable). Pour un test rapide, tu peux coller le jeton (valable 1 h). Garde-les secrets.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = mfAppId,
                    onValueChange = { mfAppId = it.trim() },
                    label = { Text("Application ID (ou jeton de 1 h)") },
                    singleLine = true,
                    isError = mfAppId.isNotBlank() &&
                        !MeteoFranceClient.isValidAppId(mfAppId) && !MeteoFranceClient.isJwt(mfAppId),
                    visualTransformation = if (mfReveal) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = mfUrl,
                    onValueChange = { mfUrl = it.trim() },
                    label = { Text("Adresse GetCapabilities à tester (optionnel)") },
                    supportingText = {
                        Text("Commence par https://public-api.meteofrance.fr/… ou https://api.meteofrance.fr/… (sans jeton). Utile si une adresse supposée est introuvable.")
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { mfReveal = !mfReveal }) {
                        Text(if (mfReveal) "Masquer l'identifiant" else "Afficher l'identifiant")
                    }
                    TextButton(
                        enabled = !mfBusy && (mfAppId.isNotBlank() || Storage.meteoFranceAppId(ctx).isNotBlank()),
                        onClick = {
                            Storage.clearMeteoFrance(ctx)
                            mfAppId = ""
                            mfLines = emptyList()
                        },
                    ) { Text("Effacer") }
                }
                Button(
                    enabled = !mfBusy && (MeteoFranceClient.isValidAppId(mfAppId) || MeteoFranceClient.isJwt(mfAppId)),
                    onClick = {
                        val id = MeteoFranceClient.normalizeAppId(mfAppId)
                        val pastedToken = MeteoFranceClient.isJwt(id)
                        if (pastedToken) {
                            // Jeton déjà généré (valable 1 h) : test rapide, sans identifiant d'application.
                            Storage.saveMeteoFranceToken(ctx, id, System.currentTimeMillis() + 55 * 60_000L)
                            mfAppId = Storage.meteoFranceAppId(ctx)
                        } else {
                            Storage.saveMeteoFranceAppId(ctx, id)
                            mfAppId = id
                        }
                        mfBusy = true
                        mfLines = emptyList()
                        val url = mfUrl
                        scope.launch {
                            mfLines = withContext(Dispatchers.IO) {
                                runCatching { MeteoFranceClient.test(ctx, url, useStoredToken = pastedToken) }.getOrElse {
                                    listOf(MeteoFranceClient.TestLine("Test impossible · " + MeteoFranceClient.describe(it), false))
                                }
                            }
                            mfBusy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (mfBusy) "Test en cours…" else "Enregistrer et tester Météo-France") }
                mfLines.forEach { line ->
                    Text(
                        line.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (line.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }

            Section("Netatmo (facultatif)") {
                Text(
                    "Affiche en petit, près de la température Ecowitt, la mesure d'un module Netatmo. " +
                        "Sur dev.netatmo.com : crée une application, puis « Token generator » avec l'autorisation read_station. " +
                        "Reporte ici Client ID, Client secret et Refresh token.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = ntId,
                    onValueChange = { ntId = it.trim() },
                    label = { Text("Client ID") },
                    singleLine = true,
                    visualTransformation = if (ntReveal) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = ntSecret,
                    onValueChange = { ntSecret = it.trim() },
                    label = { Text("Client secret") },
                    singleLine = true,
                    visualTransformation = if (ntReveal) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = ntRefresh,
                    onValueChange = { ntRefresh = it.trim() },
                    label = { Text("Refresh token") },
                    singleLine = true,
                    visualTransformation = if (ntReveal) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { ntReveal = !ntReveal }) {
                        Text(if (ntReveal) "Masquer les identifiants" else "Afficher les identifiants")
                    }
                    TextButton(
                        onClick = {
                            Storage.saveNetatmoCreds(ctx, Storage.NetatmoCreds("", "", ""))
                            Storage.saveNetatmo(ctx, "{}", 0L)
                            Storage.saveNetatmoError(ctx, null)
                            Storage.saveNetatmoModuleId(ctx, null)
                            ntId = ""
                            ntSecret = ""
                            ntRefresh = ""
                            ntMods = emptyList()
                            ntChosen = null
                            ntResult = null
                            scope.launch { WidgetRefresh.all(ctx) }
                        },
                    ) { Text("Effacer") }
                }
                Button(
                    enabled = !ntBusy && ntId.isNotBlank() && ntSecret.isNotBlank() && ntRefresh.isNotBlank(),
                    onClick = {
                        Storage.saveNetatmoCreds(ctx, Storage.NetatmoCreds(ntId, ntSecret, ntRefresh))
                        ntBusy = true
                        ntResult = null
                        scope.launch {
                            val err = withContext(Dispatchers.IO) { WeatherRepository.fetchNetatmo(ctx) }
                            ntMods = Storage.netatmoModules(ctx)
                            // Le jeton de rafraîchissement a été renouvelé : on garde le nouveau.
                            ntRefresh = Storage.netatmoCreds(ctx).refreshToken
                            if (err == null) {
                                val m = NetatmoClient.pick(ntMods, ntChosen)
                                val mt = m?.temp
                                ntOk = true
                                ntResult = if (m != null && mt != null) {
                                    "Connexion réussie · " + m.label + " " + Metric.fmt(mt, 1) + "°"
                                } else {
                                    "Connexion réussie, mais aucun module avec une température"
                                }
                                withContext(Dispatchers.IO) { WidgetRefresh.all(ctx) }
                            } else {
                                ntOk = false
                                ntResult = "Échec : $err"
                            }
                            ntBusy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (ntBusy) "Test en cours…" else "Enregistrer et tester Netatmo")
                }
                ntResult?.let { ResultLine(it, ntOk) }
                if (ntMods.any { it.temp != null }) {
                    Text("Module affiché dans le widget :", style = MaterialTheme.typography.bodyMedium)
                    val shownId = NetatmoClient.pick(ntMods, ntChosen)?.id
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ntMods.filter { it.temp != null }.forEach { m ->
                            FilterChip(
                                selected = m.id == shownId,
                                onClick = {
                                    ntChosen = m.id
                                    Storage.saveNetatmoModuleId(ctx, m.id)
                                    scope.launch { WidgetRefresh.all(ctx) }
                                },
                                label = { Text(m.label + " · " + Metric.fmt(m.temp ?: 0.0, 1) + "°") },
                            )
                        }
                    }
                }
            }

            Section("Mode du widget") {
                Text(
                    "Choisis la présentation de tes widgets :",
                    style = MaterialTheme.typography.bodyMedium,
                )
                WidgetMode.entries.forEach { m ->
                    FilterChip(
                        selected = widgetMode == m,
                        onClick = {
                            if (widgetMode != m) {
                                widgetMode = m
                                Storage.setWidgetMode(ctx, m)
                                scope.launch {
                                    // Les modes à tuiles demandent 8 jours de prévisions et un historique étendu.
                                    WeatherRepository.refresh(ctx, force = true)
                                    WidgetRefresh.all(ctx)
                                    diagTick++
                                }
                            }
                        },
                        label = { Text(m.label) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    widgetMode.hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (widgetMode != WidgetMode.CLASSIC) {
                    Text("Style des tuiles :", style = MaterialTheme.typography.bodyMedium)
                    listOf(
                        Storage.STYLE_ATMO to "Atmosphère : colonne unique avec heures, jours, air et pollens (dès 4×5 cases environ, tout se réduit pour tenir ; plus petit, le Bento s'affiche)",
                        Storage.STYLE_BENTO to "Bento : grille de tuiles",
                    ).forEach { (id, label) ->
                        FilterChip(
                            selected = widgetStyle == id,
                            onClick = {
                                if (widgetStyle != id) {
                                    widgetStyle = id
                                    Storage.setWidgetStyle(ctx, id)
                                    scope.launch { WidgetRefresh.all(ctx) }
                                }
                            },
                            label = { Text(label) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Text(
                        "Les tuiles tiennent à partir de 4×2 cases (5 tuiles) ; en 4×3 ou plus, les 7 tuiles s'affichent. " +
                            "Le détail dans le widget demande au moins 4×3 ; en dessous, un appui ouvre la fiche plein écran.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Section("Actualisation") {
                Text(
                    "Fréquence de mise à jour des widgets :",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Storage.INTERVAL_CHOICES.forEach { m ->
                        FilterChip(
                            selected = interval == m,
                            onClick = {
                                interval = m
                                Storage.setIntervalMinutes(ctx, m)
                                UpdateScheduler.scheduleNext(ctx)
                            },
                            label = { Text("$m min") },
                        )
                    }
                }
                if (exactOk) {
                    Text(
                        "Alarmes exactes autorisées : actualisation régulière.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "Pour tenir 2 minutes, Android demande d'autoriser « Alarmes et rappels ». " +
                            "Sans cela, l'actualisation reste approximative.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                ctx.startActivity(
                                    Intent(
                                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.parse("package:${ctx.packageName}"),
                                    ),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Autoriser les alarmes exactes") }
                }
                if (batteryFree) {
                    Text(
                        "Batterie : l'application n'est pas restreinte.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "Batterie : écran éteint, Android (surtout avec l'économiseur du constructeur) peut suspendre " +
                            "l'application et couper son accès au réseau : les widgets ne se mettent alors à jour qu'au réveil " +
                            "du téléphone. Autoriser l'application à ne pas être restreinte règle ce cas.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            ctx.startActivity(
                                Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:${ctx.packageName}"),
                                ),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Ne pas restreindre la batterie") }
                }
                Text(
                    "Les mesures en direct sont rechargées à chaque cycle ; l'historique 24 h toutes les 15 min " +
                        "et les prévisions toutes les 10 min. Android peut espacer les mises à jour quand le " +
                        "téléphone reste immobile écran éteint.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Section("Diagnostic") {
                diag.forEach { (line, ok) ->
                    Text(
                        line,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    )
                }
                OutlinedButton(
                    enabled = !refreshing,
                    onClick = {
                        refreshing = true
                        scope.launch {
                            WeatherRepository.refresh(ctx, force = true)
                            WidgetRefresh.all(ctx)
                            diagTick++
                            refreshing = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (refreshing) "Actualisation…" else "Tout actualiser maintenant") }
                var snowProbe by remember { mutableStateOf<List<String>?>(null) }
                var probing by remember { mutableStateOf(false) }
                OutlinedButton(
                    enabled = !probing && location != null,
                    onClick = {
                        location?.let { loc ->
                            probing = true
                            scope.launch {
                                snowProbe = withContext(Dispatchers.IO) {
                                    runCatching { OpenMeteoClient.probeSnowLimit(loc) }
                                        .getOrElse { listOf(OpenMeteoClient.describe(it)) }
                                }
                                probing = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (probing) "Test en cours…" else "Tester la limite pluie / neige (modèles)") }
                snowProbe?.forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                }
                var modelCheck by remember { mutableStateOf<List<String>?>(null) }
                var checking by remember { mutableStateOf(false) }
                var depth by remember { mutableStateOf(ModelCheck.DEPTHS.first()) }
                Text("Profondeur de la comparaison", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModelCheck.DEPTHS.forEach { d ->
                        FilterChip(selected = depth == d, onClick = { depth = d }, label = { Text("$d j") })
                    }
                }
                OutlinedButton(
                    enabled = !checking && location != null && credsOk,
                    onClick = {
                        location?.let { loc ->
                            checking = true
                            val creds = Credentials(appKey, apiKey, Credentials.normalizeMac(mac))
                            scope.launch {
                                modelCheck = withContext(Dispatchers.IO) {
                                    runCatching { ModelCheck.run(creds, loc, depth) }
                                        .getOrElse { listOf(OpenMeteoClient.describe(it)) }
                                }
                                checking = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (checking) "Comparaison en cours (jusqu'à 1 min)…" else "Comparer les modèles aux mesures (pluie, température)") }
                modelCheck?.forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                }
                var leadCheck by remember { mutableStateOf<ModelLeadCheck.LeadReport?>(null) }
                var leadBusy by remember { mutableStateOf(false) }
                var leadProgress by remember { mutableStateOf("") }
                OutlinedButton(
                    enabled = !leadBusy && location != null && credsOk,
                    onClick = {
                        location?.let { loc ->
                            leadBusy = true
                            leadProgress = "Démarrage…"
                            val creds = Credentials(appKey, apiKey, Credentials.normalizeMac(mac))
                            scope.launch {
                                leadCheck = withContext(Dispatchers.IO) {
                                    runCatching { ModelLeadCheck.run(creds, loc, depth, java.io.File(java.io.File(ctx.cacheDir, "export"), "ecowidget-comparaison.csv"), java.io.File(ctx.filesDir, ModelArenaActivity.DATA_FILE)) { leadProgress = it } }
                                        .getOrElse { ModelLeadCheck.LeadReport(listOf(OpenMeteoClient.describe(it)), emptyList()) }
                                }
                                leadBusy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (leadBusy) leadProgress else "Comparer par échéance (+1 h à J+5) · plusieurs minutes") }
                if (leadBusy) {
                    Text(
                        "Garde l'écran allumé et l'application ouverte pendant le test.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                var arenaReady by remember { mutableStateOf(java.io.File(ctx.filesDir, ModelArenaActivity.DATA_FILE).exists()) }
                if (!leadBusy && leadCheck != null) arenaReady = java.io.File(ctx.filesDir, ModelArenaActivity.DATA_FILE).exists()
                if (arenaReady) {
                    Button(
                        onClick = { ctx.startActivity(android.content.Intent(ctx, ModelArenaActivity::class.java)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Ouvrir la vue graphique des modèles") }
                }
                leadCheck?.csv?.let { f ->
                    Button(onClick = { shareCsv(ctx, f) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Partager les données brutes (CSV, " + (f.length() / 1024) + " Ko)")
                    }
                }
                leadCheck?.let { LeadTables(it) }
            }

            Section("Widget") {
                val awm = remember { AppWidgetManager.getInstance(ctx) }
                if (awm.isRequestPinAppWidgetSupported) {
                    Button(
                        onClick = {
                            awm.requestPinAppWidget(
                                ComponentName(ctx, WeatherWidgetReceiver::class.java),
                                null,
                                null,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Ajouter à l'écran d'accueil") }
                }
                Text(
                    "Ou : appui long sur l'écran d'accueil → Widgets → Ecowidget. " +
                        "Appui long sur un widget → Reconfigurer pour changer son contenu. " +
                        "Un simple appui sur le widget force l'actualisation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (cached.fetchedAtMs > 0) {
                    Text(
                        "Dernière actualisation réussie : ${clock(cached.fetchedAtMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Section("À propos") {
                Text(
                    "Prévisions : Weather data by Open-Meteo.com (licence CC BY 4.0, usage non commercial). " +
                        "Mesures : cloud Ecowitt avec tes propres clés, stockées chiffrées sur ce téléphone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val BEST_GREEN = Color(0xFF3FBF7F)

/** Cellule d'un tableau de résultats : texte et « meilleur de la colonne ». */
private class Cell(val text: String, val best: Boolean = false)

/** Tableau défilant horizontalement : première colonne = modèle, le meilleur de chaque colonne en vert. */
@Composable
private fun ResultTable(headers: List<String>, rows: List<List<Cell>>) {
    val scroll = rememberScrollState()
    Column(modifier = Modifier.horizontalScroll(scroll)) {
        Row {
            headers.forEachIndexed { k, h ->
                Text(
                    h,
                    modifier = Modifier.width(if (k == 0) 76.dp else 62.dp).padding(vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                )
            }
        }
        rows.forEach { r ->
            Row {
                r.forEachIndexed { k, c ->
                    Text(
                        c.text,
                        modifier = Modifier.width(if (k == 0) 76.dp else 62.dp).padding(vertical = 2.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 12.sp,
                        fontWeight = if (c.best) FontWeight.Bold else FontWeight.Normal,
                        color = if (c.best) BEST_GREEN else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

private fun pc(v: Double?): String = if (v == null) "—" else Metric.fmt(v * 100.0, 0) + " %"
private fun deg(v: Double?, sign: Boolean = false): String =
    if (v == null) "—" else (if (sign && v >= 0) "+" else "") + Metric.fmt(v, 1) + "°"

/** Indices des valeurs qui sont les meilleures : plus petit `key` (la clé est déjà orientée « petit = meilleur »). */
private fun bestIdx(keys: List<Double?>): Set<Int> {
    val m = keys.filterNotNull().minOrNull() ?: return emptySet()
    return keys.indices.filter { keys[it] != null && keys[it] == m }.toSet()
}

@Composable
private fun LeadTables(r: ModelLeadCheck.LeadReport) {
    r.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface) }
    r.blocks.forEach { b ->
        Text(
            b.label + " · " + b.wet + " h de pluie mesurées",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (b.rain.isNotEmpty()) {
            val pod = bestIdx(b.rain.map { it.pod?.let { v -> -v } })
            val fn = bestIdx(b.rain.map { it.fn })
            val fp = bestIdx(b.rain.map { it.fp })
            val score = bestIdx(b.rain.map { it.csiTol?.let { v -> -v } })
            val strict = bestIdx(b.rain.map { it.csi?.let { v -> -v } })
            val qty = bestIdx(b.rain.map { it.ratio?.let { v -> kotlin.math.abs(v - 1.0) } })
            ResultTable(
                listOf("Pluie", "Détectée", "Manquée", "Fausse alerte", "Score ±1 h", "Strict", "Quantité"),
                b.rain.mapIndexed { i, x ->
                    listOf(
                        Cell(x.model),
                        Cell(pc(x.pod), i in pod),
                        Cell(pc(x.fn), i in fn),
                        Cell(pc(x.fp), i in fp),
                        Cell(pc(x.csiTol), i in score),
                        Cell(pc(x.csi), i in strict),
                        Cell(x.ratio?.let { "×" + Metric.fmt(it, 1) } ?: "—", i in qty),
                    )
                },
            )
        }
        if (b.temp.isNotEmpty()) {
            val mae = bestIdx(b.temp.map { it.mae })
            val bias = bestIdx(b.temp.map { kotlin.math.abs(it.bias) })
            val day = bestIdx(b.temp.map { it.biasDay?.let { v -> kotlin.math.abs(v) } })
            val night = bestIdx(b.temp.map { it.biasNight?.let { v -> kotlin.math.abs(v) } })
            ResultTable(
                listOf("Température", "Écart moyen", "Biais", "Biais jour", "Biais nuit"),
                b.temp.mapIndexed { i, x ->
                    listOf(
                        Cell(x.model),
                        Cell(deg(x.mae), i in mae),
                        Cell(deg(x.bias, true), i in bias),
                        Cell(deg(x.biasDay, true), i in day),
                        Cell(deg(x.biasNight, true), i in night),
                    )
                },
            )
        }
    }
}

/** Ouvre le menu de partage Android pour envoyer le fichier CSV (mail, messagerie, Drive…). */
private fun shareCsv(ctx: android.content.Context, f: java.io.File) {
    val uri = try {
        androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    } catch (e: Exception) {
        android.widget.Toast.makeText(ctx, "Partage impossible : " + e.javaClass.simpleName, android.widget.Toast.LENGTH_LONG).show()
        return
    }
    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
        .setType("text/csv")
        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
        .putExtra(android.content.Intent.EXTRA_SUBJECT, "Ecowidget · comparaison des modèles")
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(android.content.Intent.createChooser(send, "Partager le CSV").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Résultat d'un test de connexion : coche verte animée si réussi, croix rouge sinon. */
@Composable
private fun ResultLine(text: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        key(text, ok) {
            WxLottie(if (ok) R.raw.lt_check else R.raw.lt_cross, Modifier.size(30.dp), once = true, contentScale = ContentScale.Fit)
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
    }
}
