package app.ecowidget.data

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import app.ecowidget.widget.WeatherWidgetReceiver
import app.ecowidget.widget.WidgetTheme

/** Configuration d'un widget (une par instance posée sur l'écran d'accueil). */
data class WidgetConfig(
    val theme: WidgetTheme = WidgetTheme.NIGHT,
    /** Mesures de la station (bas du widget). La première est affichée en grand. */
    val metrics: List<Metric> = listOf(
        Metric.OUTDOOR_TEMP, Metric.HUMIDITY, Metric.WIND_SPEED, Metric.RAIN_DAILY, Metric.PRESSURE, Metric.UV, Metric.DEW_POINT,
    ),
    val showTime: Boolean = true,
    /** Bloc Open-Meteo (haut du widget). */
    val forecastEnabled: Boolean = true,
    /** Identifiants du catalogue Open-Meteo (voir [OmCatalog]). */
    val forecastMetrics: List<String> = listOf(
        "DAY_RANGE", "current.apparent_temperature", OmCatalog.NEXT_HOURS, OmCatalog.RAIN_MESSAGE, "NEXT_RAIN",
        OmCatalog.RAIN_TODAY, OmCatalog.SNOW_LIMIT,
        "current.wind_speed_10m", "current.precipitation", "air.european_aqi", OmCatalog.POLLEN_MAX, "FREEZING_LEVEL",
    ),
)

object Storage {
    private const val SECURE_FILE = "ecowidget_secure"
    private const val PLAIN_FILE = "ecowidget_prefs"

    const val DEFAULT_INTERVAL_MIN = 2
    val INTERVAL_CHOICES = listOf(2, 5, 10, 15)

    @Volatile private var secure: SharedPreferences? = null

    private fun plain(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PLAIN_FILE, Context.MODE_PRIVATE)

    // ---- Identifiants et position : chiffrés (AES-256, clé protégée par l'Android Keystore) ----

    private fun securePrefs(ctx: Context): SharedPreferences {
        secure?.let { return it }
        return synchronized(this) {
            secure ?: createSecure(ctx.applicationContext).also { secure = it }
        }
    }

    private fun createSecure(app: Context): SharedPreferences {
        fun build(): SharedPreferences {
            val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return EncryptedSharedPreferences.create(
                app,
                SECURE_FILE,
                key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
        return try {
            build()
        } catch (e: Exception) {
            // Fichier chiffré illisible (clé Keystore perdue…) : on repart de zéro.
            app.deleteSharedPreferences(SECURE_FILE)
            build()
        }
    }

    fun credentials(ctx: Context): Credentials = try {
        val p = securePrefs(ctx)
        Credentials(
            applicationKey = p.getString("application_key", "").orEmpty(),
            apiKey = p.getString("api_key", "").orEmpty(),
            mac = p.getString("mac", "").orEmpty(),
        )
    } catch (e: Exception) {
        Credentials.EMPTY
    }

    fun saveCredentials(ctx: Context, c: Credentials) {
        securePrefs(ctx).edit()
            .putString("application_key", c.applicationKey.trim())
            .putString("api_key", c.apiKey.trim())
            .putString("mac", Credentials.normalizeMac(c.mac))
            .apply()
    }

    fun location(ctx: Context): Location? = try {
        val p = securePrefs(ctx)
        val lat = p.getString("loc_lat", null)?.toDoubleOrNull()
        val lon = p.getString("loc_lon", null)?.toDoubleOrNull()
        if (lat == null || lon == null) {
            null
        } else {
            Location(
                latitude = lat,
                longitude = lon,
                label = p.getString("loc_label", "").orEmpty(),
                elevation = p.getString("loc_elev", null)?.toDoubleOrNull(),
                source = p.getString("loc_source", "manuel").orEmpty(),
            )
        }
    } catch (e: Exception) {
        null
    }

    // ---- Météo-France (portail-api.meteofrance.fr) : identifiant d'application et jeton, chiffrés ----

    fun meteoFranceAppId(ctx: Context): String = try {
        securePrefs(ctx).getString("mf_app_id", "").orEmpty()
    } catch (e: Exception) {
        ""
    }

    fun saveMeteoFranceAppId(ctx: Context, appId: String) {
        val id = appId.trim()
        val e = securePrefs(ctx).edit().putString("mf_app_id", id)
        // Nouvel identifiant : l'ancien jeton n'est plus valable.
        if (id != meteoFranceAppId(ctx)) e.remove("mf_token").remove("mf_token_exp")
        e.apply()
    }

    /** Jeton et heure d'expiration (ms), ou null. */
    fun meteoFranceToken(ctx: Context): Pair<String, Long>? = try {
        val p = securePrefs(ctx)
        val t = p.getString("mf_token", null)
        val exp = p.getLong("mf_token_exp", 0L)
        if (t.isNullOrBlank() || exp <= 0L) null else t to exp
    } catch (e: Exception) {
        null
    }

    fun saveMeteoFranceToken(ctx: Context, token: String, expiresAtMs: Long) {
        securePrefs(ctx).edit().putString("mf_token", token).putLong("mf_token_exp", expiresAtMs).apply()
    }

    fun clearMeteoFrance(ctx: Context) {
        securePrefs(ctx).edit().remove("mf_app_id").remove("mf_token").remove("mf_token_exp").apply()
    }

    fun saveLocation(ctx: Context, loc: Location) {
        // Position exacte, chiffrée sur le téléphone. Les services tiers n'en reçoivent qu'une version
        // arrondie à ~1 km (Open-Meteo) ou la maille de 0,01° (Météo-France).
        securePrefs(ctx).edit()
            .putString("loc_lat", loc.latitude.toString())
            .putString("loc_lon", loc.longitude.toString())
            .putString("loc_label", loc.label)
            .putString("loc_source", loc.source)
            .apply {
                if (loc.elevation == null) remove("loc_elev") else putString("loc_elev", loc.elevation.toString())
            }
            .apply()
        // Nouvelle position : les prévisions en cache ne sont plus valables.
        plain(ctx).edit()
            .remove("forecast_raw").remove("forecast_at").remove("forecast_sig")
            .remove("nowcast_raw").remove("nowcast_at")
            .remove("air_raw").remove("air_at").remove("air_sig")
            .apply()
    }

    // ---- Réglages généraux ----

    fun intervalMinutes(ctx: Context): Int =
        plain(ctx).getInt("interval_min", DEFAULT_INTERVAL_MIN).coerceAtLeast(2)

    fun setIntervalMinutes(ctx: Context, minutes: Int) {
        plain(ctx).edit().putInt("interval_min", minutes.coerceAtLeast(2)).apply()
    }

    /** Échéance (heure murale, ms) de la prochaine alarme d'actualisation : sert à détecter une chaîne d'alarmes rompue. */
    fun nextDueAt(ctx: Context): Long = plain(ctx).getLong("next_due_at", 0L)

    fun setNextDueAt(ctx: Context, atMs: Long) {
        plain(ctx).edit().putLong("next_due_at", atMs).apply()
    }

    // ---- Configuration par widget ----

    /**
     * Version de la configuration : la v2 (affichage en cartes) préremplit les infos de la maquette ;
     * la v3 ajoute « Pluie aujourd'hui » et « Limite neige » aux widgets déjà posés.
     */
    private const val CONFIG_VERSION = 3

    fun widgetConfig(ctx: Context, appWidgetId: Int): WidgetConfig {
        val p = plain(ctx)
        val stored = readWidgetConfig(p, appWidgetId)
        if (p.contains("w$appWidgetId.theme")) {
            val v = p.getInt("w$appWidgetId.cfg_v", 1)
            if (v < CONFIG_VERSION) {
                // Avant la v2 : on reprend les infos de la maquette (thème et heure conservés).
                // v2 -> v3 : les deux nouvelles infos sont ajoutées une seule fois, après « Prochaine pluie ».
                val migrated = if (v < 2) {
                    WidgetConfig(theme = stored.theme, showTime = stored.showTime)
                } else {
                    val add = listOf(OmCatalog.RAIN_TODAY, OmCatalog.SNOW_LIMIT).filter { it !in stored.forecastMetrics }
                    val at = stored.forecastMetrics.indexOf("NEXT_RAIN").let { if (it >= 0) it + 1 else stored.forecastMetrics.size }
                    stored.copy(forecastMetrics = stored.forecastMetrics.take(at) + add + stored.forecastMetrics.drop(at))
                }
                saveWidgetConfig(ctx, appWidgetId, migrated)
                return migrated
            }
        }
        return stored
    }

    private fun readWidgetConfig(p: SharedPreferences, appWidgetId: Int): WidgetConfig {
        val default = WidgetConfig()
        val theme = WidgetTheme.fromName(p.getString("w$appWidgetId.theme", null)) ?: default.theme
        val metrics = p.getString("w$appWidgetId.metrics", null)
            ?.split(',')
            ?.mapNotNull { Metric.fromName(it) }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
            ?: default.metrics
        val showTime = p.getBoolean("w$appWidgetId.show_time", default.showTime)
        val omEnabled = p.getBoolean("w$appWidgetId.om_enabled", default.forecastEnabled)
        val omMetrics = if (p.contains("w$appWidgetId.om_metrics")) {
            p.getString("w$appWidgetId.om_metrics", "").orEmpty()
                .split(',')
                .filter { OmCatalog.byId(it) != null }
                .distinct()
        } else {
            default.forecastMetrics
        }
        return WidgetConfig(theme, metrics, showTime, omEnabled, omMetrics)
    }

    fun saveWidgetConfig(ctx: Context, appWidgetId: Int, c: WidgetConfig) {
        plain(ctx).edit()
            .putString("w$appWidgetId.theme", c.theme.name)
            .putString("w$appWidgetId.metrics", c.metrics.joinToString(",") { it.name })
            .putBoolean("w$appWidgetId.show_time", c.showTime)
            .putBoolean("w$appWidgetId.om_enabled", c.forecastEnabled)
            .putString("w$appWidgetId.om_metrics", c.forecastMetrics.joinToString(","))
            .putInt("w$appWidgetId.cfg_v", CONFIG_VERSION)
            .apply()
    }

    fun deleteWidgetConfig(ctx: Context, appWidgetId: Int) {
        plain(ctx).edit()
            .remove("w$appWidgetId.theme")
            .remove("w$appWidgetId.metrics")
            .remove("w$appWidgetId.show_time")
            .remove("w$appWidgetId.om_enabled")
            .remove("w$appWidgetId.om_metrics")
            .remove("w$appWidgetId.cfg_v")
            .remove("w$appWidgetId.open_tile")
            .remove("w$appWidgetId.open_tab")
            .remove("w$appWidgetId.open_at")
            .apply()
    }

    // ---- Mode du widget (réglage global) et détail ouvert dans le widget (mode 3) ----

    fun widgetMode(ctx: Context): WidgetMode = WidgetMode.fromId(plain(ctx).getInt("widget_mode", WidgetMode.CLASSIC.id))

    const val STYLE_ATMO = 0
    const val STYLE_BENTO = 1

    /** Présentation des modes à tuiles : Atmosphère (0, par défaut) ou Bento (1). */
    fun widgetStyle(ctx: Context): Int = plain(ctx).getInt("widget_style", STYLE_ATMO)

    fun setWidgetStyle(ctx: Context, style: Int) {
        plain(ctx).edit().putInt("widget_style", style).apply()
    }

    fun setWidgetMode(ctx: Context, mode: WidgetMode) {
        plain(ctx).edit().putInt("widget_mode", mode.id).apply()
        // Changer de mode ferme tous les détails ouverts.
        val p = plain(ctx)
        val e = p.edit()
        p.all.keys.filter { it.endsWith(".open_tile") }.forEach { k ->
            val prefix = k.removeSuffix(".open_tile")
            e.remove("$prefix.open_tile").remove("$prefix.open_tab").remove("$prefix.open_at")
        }
        e.apply()
    }

    /** Tuile ouverte dans un widget (mode 3) : identifiant de tuile, onglet, heure de la dernière interaction. */
    data class OpenDetail(val tile: String, val tab: Int, val atMs: Long)

    fun openDetail(ctx: Context, appWidgetId: Int): OpenDetail? {
        val p = plain(ctx)
        val tile = p.getString("w$appWidgetId.open_tile", null)?.takeIf { it.isNotBlank() } ?: return null
        return OpenDetail(tile, p.getInt("w$appWidgetId.open_tab", 0), p.getLong("w$appWidgetId.open_at", 0L))
    }

    /** `tile == null` referme le détail. L'heure est remise à zéro à chaque appel (le retour auto repart de 30 s). */
    fun setOpenDetail(ctx: Context, appWidgetId: Int, tile: String?, tab: Int = 0) {
        val e = plain(ctx).edit()
        if (tile == null) {
            e.remove("w$appWidgetId.open_tile").remove("w$appWidgetId.open_tab").remove("w$appWidgetId.open_at")
        } else {
            e.putString("w$appWidgetId.open_tile", tile)
                .putInt("w$appWidgetId.open_tab", tab)
                .putLong("w$appWidgetId.open_at", System.currentTimeMillis())
        }
        e.apply()
    }

    /** Referme les détails inactifs depuis au moins `maxAgeMs`. Retourne (nombre fermés, délai avant la prochaine échéance ou null). */
    fun closeExpiredDetails(ctx: Context, maxAgeMs: Long): Pair<Int, Long?> {
        val p = plain(ctx)
        val now = System.currentTimeMillis()
        var closed = 0
        var nextIn: Long? = null
        val e = p.edit()
        p.all.keys.filter { it.endsWith(".open_tile") }.forEach { k ->
            val prefix = k.removeSuffix(".open_tile")
            val age = now - p.getLong("$prefix.open_at", 0L)
            if (age >= maxAgeMs) {
                e.remove("$prefix.open_tile").remove("$prefix.open_tab").remove("$prefix.open_at")
                closed++
            } else {
                val left = maxAgeMs - age
                nextIn = nextIn?.let { minOf(it, left) } ?: left
            }
        }
        e.apply()
        return closed to nextIn
    }

    /** Configurations de tous les widgets posés : sert à demander à Open-Meteo l'union des infos choisies. */
    fun allWidgetConfigs(ctx: Context): List<WidgetConfig> {
        val app = ctx.applicationContext
        val ids = runCatching {
            AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app, WeatherWidgetReceiver::class.java))
        }.getOrDefault(IntArray(0))
        return ids.map { widgetConfig(app, it) }
    }

    // ---- Caches des réponses (données météo : non sensibles) ----

    fun cachedRaw(ctx: Context): String? = plain(ctx).getString("cache_raw", null)
    fun cachedAt(ctx: Context): Long = plain(ctx).getLong("cache_at", 0L)
    fun lastError(ctx: Context): String? = plain(ctx).getString("last_error", null)

    fun saveCache(ctx: Context, raw: String, atMs: Long) {
        plain(ctx).edit().putString("cache_raw", raw).putLong("cache_at", atMs).apply()
    }

    fun saveError(ctx: Context, message: String?) = putOrRemove(ctx, "last_error", message)

    fun historyRaw(ctx: Context): String? = plain(ctx).getString("history_raw", null)
    fun historyAt(ctx: Context): Long = plain(ctx).getLong("history_at", 0L)
    fun historyError(ctx: Context): String? = plain(ctx).getString("history_error", null)

    /** true si la dernière requête d'historique a demandé aussi vent, pluie et humidité (modes à tuiles). */
    fun historyExtended(ctx: Context): Boolean = plain(ctx).getBoolean("history_ext", false)

    fun saveHistory(ctx: Context, raw: String, atMs: Long, extended: Boolean = false) {
        plain(ctx).edit().putString("history_raw", raw).putLong("history_at", atMs).putBoolean("history_ext", extended).apply()
    }

    fun saveHistoryError(ctx: Context, message: String?) = putOrRemove(ctx, "history_error", message)

    /** Flèche du widget : true = températures corrigées de l'altitude (défaut), false = valeurs du modèle. */
    fun altitudeCorrected(ctx: Context): Boolean = plain(ctx).getBoolean("alt_corrected", true)

    fun setAltitudeCorrected(ctx: Context, corrected: Boolean) {
        plain(ctx).edit().putBoolean("alt_corrected", corrected).apply()
    }

    /** Trace des appuis sur la flèche du widget (diagnostic : montre que l'appui est bien arrivé jusqu'à l'app). */
    fun noteAltitudeToggle(ctx: Context) {
        val p = plain(ctx)
        p.edit()
            .putInt("alt_toggle_count", p.getInt("alt_toggle_count", 0) + 1)
            .putLong("alt_toggle_at", System.currentTimeMillis())
            .apply()
    }

    fun altitudeToggleCount(ctx: Context): Int = plain(ctx).getInt("alt_toggle_count", 0)
    fun altitudeToggleAt(ctx: Context): Long = plain(ctx).getLong("alt_toggle_at", 0L)

    fun forecastRaw(ctx: Context): String? = plain(ctx).getString("forecast_raw", null)
    fun forecastAt(ctx: Context): Long = plain(ctx).getLong("forecast_at", 0L)
    fun forecastError(ctx: Context): String? = plain(ctx).getString("forecast_error", null)

    /** Empreinte des variables demandées lors de la dernière requête de prévisions (pour redemander si la liste change). */
    fun forecastSig(ctx: Context): String? = plain(ctx).getString("forecast_sig", null)

    fun saveForecast(ctx: Context, raw: String, atMs: Long, sig: String) {
        plain(ctx).edit().putString("forecast_raw", raw).putLong("forecast_at", atMs).putString("forecast_sig", sig).apply()
    }

    fun saveForecastError(ctx: Context, message: String?) = putOrRemove(ctx, "forecast_error", message)

    /** Information (pas une erreur) sur la dernière récupération des prévisions, par exemple « demandées en plusieurs fois ». */
    fun forecastNote(ctx: Context): String? = plain(ctx).getString("forecast_note", null)

    fun saveForecastNote(ctx: Context, message: String?) = putOrRemove(ctx, "forecast_note", message)

    fun nowcastRaw(ctx: Context): String? = plain(ctx).getString("nowcast_raw", null)
    fun nowcastAt(ctx: Context): Long = plain(ctx).getLong("nowcast_at", 0L)
    fun nowcastError(ctx: Context): String? = plain(ctx).getString("nowcast_error", null)

    fun saveNowcast(ctx: Context, raw: String, atMs: Long) {
        plain(ctx).edit().putString("nowcast_raw", raw).putLong("nowcast_at", atMs).apply()
    }

    fun saveNowcastError(ctx: Context, message: String?) = putOrRemove(ctx, "nowcast_error", message)

    fun airRaw(ctx: Context): String? = plain(ctx).getString("air_raw", null)
    fun airAt(ctx: Context): Long = plain(ctx).getLong("air_at", 0L)
    fun airSig(ctx: Context): String? = plain(ctx).getString("air_sig", null)
    fun airError(ctx: Context): String? = plain(ctx).getString("air_error", null)

    fun saveAir(ctx: Context, raw: String, atMs: Long, sig: String) {
        plain(ctx).edit().putString("air_raw", raw).putLong("air_at", atMs).putString("air_sig", sig).apply()
    }

    fun saveAirError(ctx: Context, message: String?) = putOrRemove(ctx, "air_error", message)

    /** La carte « Connecte ta station » du premier lancement a été écartée. */
    fun onboardDismissed(ctx: Context): Boolean = plain(ctx).getBoolean("onboard_dismissed", false)

    fun saveOnboardDismissed(ctx: Context, v: Boolean) {
        plain(ctx).edit().putBoolean("onboard_dismissed", v).apply()
    }

    // ---- Netatmo (optionnel) : identifiants et jetons chiffrés, dernière réponse en clair ----

    class NetatmoCreds(val clientId: String, val clientSecret: String, val refreshToken: String) {
        val isComplete: Boolean get() = clientId.isNotBlank() && clientSecret.isNotBlank() && refreshToken.isNotBlank()
    }

    fun netatmoCreds(ctx: Context): NetatmoCreds = try {
        val p = securePrefs(ctx)
        NetatmoCreds(
            p.getString("nt_client_id", "").orEmpty(),
            p.getString("nt_client_secret", "").orEmpty(),
            p.getString("nt_refresh", "").orEmpty(),
        )
    } catch (e: Exception) {
        NetatmoCreds("", "", "")
    }

    fun saveNetatmoCreds(ctx: Context, c: NetatmoCreds) {
        val e = securePrefs(ctx).edit()
            .putString("nt_client_id", c.clientId.trim())
            .putString("nt_client_secret", c.clientSecret.trim())
            .putString("nt_refresh", c.refreshToken.trim())
        // Nouveaux identifiants : l'ancien jeton d'accès n'est plus valable.
        e.remove("nt_access").remove("nt_access_exp").apply()
    }

    fun netatmoAccess(ctx: Context): Pair<String, Long>? = try {
        val p = securePrefs(ctx)
        val t = p.getString("nt_access", null)
        val exp = p.getLong("nt_access_exp", 0L)
        if (t.isNullOrBlank() || exp <= 0L) null else t to exp
    } catch (e: Exception) {
        null
    }

    fun saveNetatmoTokens(ctx: Context, t: NetatmoClient.Tokens) {
        securePrefs(ctx).edit()
            .putString("nt_refresh", t.refresh)
            .putString("nt_access", t.access)
            .putLong("nt_access_exp", t.expiresAtMs)
            .apply()
    }

    fun netatmoRaw(ctx: Context): String? = plain(ctx).getString("nt_raw", null)
    fun netatmoAt(ctx: Context): Long = plain(ctx).getLong("nt_at", 0L)
    fun netatmoError(ctx: Context): String? = plain(ctx).getString("nt_error", null)
    fun netatmoModuleId(ctx: Context): String? = plain(ctx).getString("nt_module", null)

    fun saveNetatmo(ctx: Context, raw: String, atMs: Long) {
        plain(ctx).edit().putString("nt_raw", raw).putLong("nt_at", atMs).apply()
    }

    fun saveNetatmoError(ctx: Context, message: String?) = putOrRemove(ctx, "nt_error", message)

    fun saveNetatmoModuleId(ctx: Context, id: String?) = putOrRemove(ctx, "nt_module", id)

    /** Modules connus d'après la dernière réponse en cache. */
    fun netatmoModules(ctx: Context): List<NetatmoModule> {
        val raw = netatmoRaw(ctx) ?: return emptyList()
        return runCatching { NetatmoClient.parse(org.json.JSONObject(raw)) }.getOrDefault(emptyList())
    }

    /** Mesure à afficher dans le widget : module choisi, mesure de moins de 90 min, sinon null. */
    fun netatmoReading(ctx: Context): NetatmoReading? {
        if (!netatmoCreds(ctx).isComplete) return null
        val m = NetatmoClient.pick(netatmoModules(ctx), netatmoModuleId(ctx)) ?: return null
        val t = m.temp ?: return null
        val ts = m.timeSec
        if (ts != null && System.currentTimeMillis() / 1000 - ts > 90 * 60) return null
        return NetatmoReading(m.label, t, m.humidity, ts)
    }

    private fun putOrRemove(ctx: Context, key: String, value: String?) {
        plain(ctx).edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }
}
