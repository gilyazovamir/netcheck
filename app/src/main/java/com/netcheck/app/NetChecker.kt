package com.netcheck.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CheckResult(
    val statusTitle: String,
    val vpnActive: Boolean,
    val timestamp: String,
    val details: String
)

object NetChecker {
    private const val PREFS = "netcheck_prefs"
    const val DEFAULT_WHITELIST = "https://ya.ru\nhttps://vk.com\nhttps://gosuslugi.ru"
    const val DEFAULT_GLOBAL = "https://www.google.com/generate_204\nhttps://github.com\nhttps://cloudflare.com"
    const val DEFAULT_BLOCKED = "https://www.youtube.com\nhttps://www.instagram.com\nhttps://chatgpt.com"

    fun getList(context: Context, key: String, default: String): String {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key, default) ?: default
    }

    fun saveLists(context: Context, wl: String, gl: String, bl: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("wl", wl)
            .putString("gl", gl)
            .putString("bl", bl)
            .apply()
    }

    fun getLastResult(context: Context): CheckResult {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return CheckResult(
            statusTitle = p.getString("last_status", "⚪ Не проверялось") ?: "⚪ Не проверялось",
            vpnActive = p.getBoolean("last_vpn", false),
            timestamp = p.getString("last_time", "--:--") ?: "--:--",
            details = p.getString("last_details", "Нажмите «Проверить»") ?: ""
        )
    }

    private fun isVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun checkUrl(urlStr: String): Pair<Boolean, Long> {
        val start = System.currentTimeMillis()
        return try {
            val conn = URL(urlStr.trim()).openConnection() as HttpURLConnection
            conn.requestMethod = "HEAD"
            conn.connectTimeout = 2500
            conn.readTimeout = 2500
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            val code = conn.responseCode
            conn.disconnect()
            val ms = System.currentTimeMillis() - start
            Pair(code in 200..499, ms)
        } catch (e: Exception) {
            Pair(false, System.currentTimeMillis() - start)
        }
    }

    private fun parseUrls(raw: String): List<String> =
        raw.lines().map { it.trim() }.filter { it.startsWith("http") }

    suspend fun runCheck(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val wlUrls = parseUrls(getList(context, "wl", DEFAULT_WHITELIST))
        val glUrls = parseUrls(getList(context, "gl", DEFAULT_GLOBAL))
        val blUrls = parseUrls(getList(context, "bl", DEFAULT_BLOCKED))

        val wlRes = wlUrls.map { u -> async { u to checkUrl(u) } }.awaitAll()
        val glRes = glUrls.map { u -> async { u to checkUrl(u) } }.awaitAll()
        val blRes = blUrls.map { u -> async { u to checkUrl(u) } }.awaitAll()

        fun passes(res: List<Pair<String, Pair<Boolean, Long>>>): Boolean {
            if (res.isEmpty()) return false
            val ok = res.count { it.second.first }
            return ok >= (res.size + 1) / 2
        }

        val wlOk = passes(wlRes)
        val glOk = passes(glRes)
        val blOk = passes(blRes)

        val status = when {
            blOk -> "🟢 Полный доступ"
            glOk -> "🟡 Обычный РФ"
            wlOk -> "🟠 Белый список"
            else -> "🔴 Офлайн"
        }

        val vpn = isVpnActive(context)
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        val sb = StringBuilder()
        fun appendGroup(title: String, list: List<Pair<String, Pair<Boolean, Long>>>) {
            sb.append("[$title]\n")
            list.forEach { (u, r) ->
                val icon = if (r.first) "✅" else "❌"
                val host = u.removePrefix("https://").removePrefix("http://").substringBefore("/")
                sb.append("$icon $host (${r.second} мс)\n")
            }
            sb.append("\n")
        }
        appendGroup("Заблокированные", blRes)
        appendGroup("Глобальный интернет", glRes)
        appendGroup("Белый список РФ", wlRes)

        val result = CheckResult(status, vpn, time, sb.toString().trim())

        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("last_status", result.statusTitle)
            .putBoolean("last_vpn", result.vpnActive)
            .putString("last_time", result.timestamp)
            .putString("last_details", result.details)
            .apply()

        result
    }
}
