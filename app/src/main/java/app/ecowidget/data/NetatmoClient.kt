package app.ecowidget.data

import org.json.JSONObject
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

/** Un module Netatmo (station intérieure, module extérieur…) et sa dernière mesure. */
data class NetatmoModule(
    val id: String,
    val name: String,
    val station: String,
    val type: String,
    val temp: Double?,
    val humidity: Double?,
    val timeSec: Long?,
    val reachable: Boolean,
) {
    val isOutdoor: Boolean get() = type == "NAModule1"

    /** « Extérieur · Jardin » : nom lisible pour les listes. */
    val label: String
        get() {
            val kind = when (type) {
                "NAMain" -> "Intérieur"
                "NAModule1" -> "Extérieur"
                "NAModule4" -> "Module intérieur"
                else -> "Module"
            }
            return if (name.isBlank()) kind else "$kind · $name"
        }
}

/** Dernière mesure du module choisi, prête à afficher dans le widget. */
data class NetatmoReading(val label: String, val temp: Double, val humidity: Double?, val timeSec: Long?)

/**
 * Client minimal de l'API Netatmo Connect (HTTPS uniquement), lecture seule (scope read_station).
 * Le jeton de rafraîchissement change à chaque renouvellement : il faut toujours enregistrer le nouveau.
 * Sécurité : ni l'identifiant, ni le secret, ni les jetons ne sont journalisés ni inclus dans les messages d'erreur.
 */
object NetatmoClient {

    class ApiException(message: String) : Exception(message)

    class Tokens(val access: String, val refresh: String, val expiresAtMs: Long)

    private const val HOST = "https://api.netatmo.com"

    /** Échange le jeton de rafraîchissement contre un jeton d'accès (valable ~3 h). */
    fun refresh(clientId: String, clientSecret: String, refreshToken: String): Tokens {
        fun enc(s: String) = URLEncoder.encode(s.trim(), "UTF-8")
        val form = "grant_type=refresh_token&refresh_token=${enc(refreshToken)}&client_id=${enc(clientId)}&client_secret=${enc(clientSecret)}"
        val conn = URL("$HOST/oauth2/token").openConnection() as HttpsURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 6_000
            conn.readTimeout = 8_000
            conn.instanceFollowRedirects = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            val http = conn.responseCode
            val body = (if (http in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(body) }.getOrNull()
            if (http != 200 || json == null) {
                val reason = json?.optString("error").orEmpty().ifBlank { "HTTP $http" }
                throw ApiException(
                    when (reason) {
                        "invalid_grant", "invalid_client" -> "Netatmo : identifiants ou jeton refusés ($reason)"
                        else -> "Netatmo : renouvellement du jeton impossible ($reason)"
                    },
                )
            }
            val access = json.optString("access_token")
            val refreshNew = json.optString("refresh_token").ifBlank { refreshToken.trim() }
            if (access.isBlank()) throw ApiException("Netatmo : réponse sans jeton d'accès")
            val expiresIn = json.optLong("expires_in", 10_800L)
            return Tokens(access, refreshNew, System.currentTimeMillis() + expiresIn * 1000L)
        } finally {
            conn.disconnect()
        }
    }

    /** Stations de l'utilisateur et leurs modules (corps de la réponse). */
    fun fetchStations(accessToken: String): JSONObject {
        val conn = URL("$HOST/api/getstationsdata?get_favorites=false").openConnection() as HttpsURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 6_000
            conn.readTimeout = 8_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Authorization", "Bearer $accessToken")
            conn.setRequestProperty("Accept", "application/json")
            val http = conn.responseCode
            if (http == 403 || http == 401) throw ApiException("Netatmo : accès refusé (autorisation read_station manquante ?)")
            if (http == 429) throw ApiException("Netatmo : trop de requêtes, nouvel essai plus tard")
            if (http != 200) throw ApiException("Netatmo indisponible (HTTP $http)")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            return json.optJSONObject("body") ?: throw ApiException("Netatmo : réponse inattendue")
        } finally {
            conn.disconnect()
        }
    }

    /** Aplatit la réponse : chaque station principale puis ses modules. */
    fun parse(body: JSONObject): List<NetatmoModule> {
        val out = ArrayList<NetatmoModule>()
        val devices = body.optJSONArray("devices") ?: return out
        for (i in 0 until devices.length()) {
            val d = devices.optJSONObject(i) ?: continue
            val station = d.optString("station_name").ifBlank { d.optString("home_name") }
            add(out, d, station)
            val mods = d.optJSONArray("modules") ?: continue
            for (k in 0 until mods.length()) mods.optJSONObject(k)?.let { add(out, it, station) }
        }
        return out
    }

    private fun add(out: MutableList<NetatmoModule>, o: JSONObject, station: String) {
        val dash = o.optJSONObject("dashboard_data")
        val t = dash?.takeIf { it.has("Temperature") }?.optDouble("Temperature")?.takeIf { !it.isNaN() }
        // Un module sans température (pluviomètre, anémomètre) n'est pas proposé.
        if (t == null && o.optString("type") != "NAMain" && o.optString("type") != "NAModule1" && o.optString("type") != "NAModule4") return
        out.add(
            NetatmoModule(
                id = o.optString("_id"),
                name = o.optString("module_name"),
                station = station,
                type = o.optString("type"),
                temp = t,
                humidity = dash?.takeIf { it.has("Humidity") }?.optDouble("Humidity")?.takeIf { !it.isNaN() },
                timeSec = dash?.takeIf { it.has("time_utc") }?.optLong("time_utc"),
                reachable = o.optBoolean("reachable", true),
            ),
        )
    }

    /** Module à afficher : celui choisi, sinon le premier module extérieur, sinon la station principale. */
    fun pick(mods: List<NetatmoModule>, chosenId: String?): NetatmoModule? =
        mods.firstOrNull { it.id == chosenId && it.temp != null }
            ?: mods.firstOrNull { it.isOutdoor && it.temp != null }
            ?: mods.firstOrNull { it.temp != null }

    const val OFFLINE_MSG = "Réseau indisponible"

    fun describe(e: Throwable): String = when (e) {
        is ApiException -> e.message ?: "Erreur Netatmo"
        is UnknownHostException, is ConnectException, is SocketTimeoutException -> OFFLINE_MSG
        is SSLException -> "Connexion sécurisée impossible"
        else -> "Erreur Netatmo (" + e.javaClass.simpleName + ")"
    }
}
