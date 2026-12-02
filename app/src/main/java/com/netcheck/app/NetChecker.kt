package com.netcheck.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLException

enum class NetStatus(val title: String) {
    FULL("🟢 Полный доступ"),
    STANDARD_RU("🟡 Обычный РФ"),
    WHITELIST("🟠 Белый список"),
    OFFLINE("🔴 Офлайн"),
    UNKNOWN("⚪ Не проверялось")
}

data class UrlProbe(
    val host: String,
    val ok: Boolean,
    val ms: Long,
    val reason: String
)

data class CheckResult(
    val status: NetStatus,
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
        val statusName = p.getString("last_status_enum", NetStatus.UNKNOWN.name) ?: NetStatus.UNKNOWN.name
        val status = runCatching { NetStatus.valueOf(statusName) }.getOrDefault(NetStatus.UNKNOWN)
        return CheckResult(
            status = status,
            statusTitle = p.getString("last_status", status.title) ?: status.title,
            vpnActive = p.getBoolean("last_vpn", false),
            timestamp = p.getString("last_time", "--:--") ?: "--:--",
            details = p.getString("last_details", "") ?: ""
        )
    }

    private fun isVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun nowLogTime(): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

    private fun checkUrl(urlStr: String, onLog: (String) -> Unit): UrlProbe {
        val host = urlStr.trim().removePrefix("https://").removePrefix("http://").substringBefore("/")
        val start = System.currentTimeMillis()
        onLog("[${nowLogTime()}] → Запрос $host...")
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
            val ok = code in 200..499
            val reason = "HTTP $code"
            onLog("[${nowLogTime()}] ${if (ok) "✅" else "❌"} $host — $reason (${ms} мс)")
            UrlProbe(host, ok, ms, reason)
        } catch (e: SocketTimeoutException) {
            val ms = System.currentTimeMillis() - start
            onLog("[${nowLogTime()}] ❌ $host — Таймаут (${ms} мс)")
            UrlProbe(host, false, ms, "Таймаут")
        } catch (e: UnknownHostException) {
            val ms = System.currentTimeMillis() - start
            onLog("[${nowLogTime()}] ❌ $host — DNS ошибка (${ms} мс)")
            UrlProbe(host, false, ms, "DNS ошибка")
        } catch (e: SSLException) {
            val ms = System.currentTimeMillis() - start
            onLog("[${nowLogTime()}] ❌ $host — TLS/DPI сброс (${ms} мс)")
            UrlProbe(host, false, ms, "TLS/DPI сброс")
        } catch (e: Exception) {
            val ms = System.currentTimeMillis() - start
            val msg = e.javaClass.simpleName
            onLog("[${nowLogTime()}] ❌ $host — $msg (${ms} мс)")
            UrlProbe(host, false, ms, msg)
        }
    }

    private fun parseUrls(raw: String): List<String> =
        raw.lines().map { it.trim() }.filter { it.startsWith("http") }

    suspend fun runCheck(
        context: Context,
        onLog: (String) -> Unit = {}
    ): CheckResult = withContext(Dispatchers.IO) {
        val vpn = isVpnActive(context)
        onLog("[${nowLogTime()}] Старт проверки (VPN: ${if (vpn) "ВКЛ" else "ВЫКЛ"})")

        val wlUrls = parseUrls(getList(context, "wl", DEFAULT_WHITELIST))
        val glUrls = parseUrls(getList(context, "gl", DEFAULT_GLOBAL))
        val blUrls = parseUrls(getList(context, "bl", DEFAULT_BLOCKED))

        val blRes = blUrls.map { u -> async { checkUrl(u, onLog) } }.awaitAll()
        val glRes = glUrls.map { u -> async { checkUrl(u, onLog) } }.awaitAll()
        val wlRes = wlUrls.map { u -> async { checkUrl(u, onLog) } }.awaitAll()

        fun passes(res: List<UrlProbe>): Boolean {
            if (res.isEmpty()) return false
            return res.count { it.ok } >= (res.size + 1) / 2
        }

        val status = when {
            passes(blRes) -> NetStatus.FULL
            passes(glRes) -> NetStatus.STANDARD_RU
            passes(wlRes) -> NetStatus.WHITELIST
            else -> NetStatus.OFFLINE
        }

        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        onLog("[${nowLogTime()}] Итог: ${status.title}")

        val sb = StringBuilder()
        fun appendGroup(title: String, list: List<UrlProbe>) {
            sb.append("$title:\n")
            list.forEach { r ->
                val icon = if (r.ok) "✅" else "❌"
                sb.append("  $icon ${r.host} — ${r.reason} (${r.ms} мс)\n")
            }
        }
        appendGroup("Заблокированные", blRes)
        appendGroup("Глобальный интернет", glRes)
        appendGroup("Белый список РФ", wlRes)

        val result = CheckResult(status, status.title, vpn, time, sb.toString().trim())

        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("last_status_enum", result.status.name)
            .putString("last_status", result.statusTitle)
            .putBoolean("last_vpn", result.vpnActive)
            .putString("last_time", result.timestamp)
            .putString("last_details", result.details)
            .apply()

        result
    }
}
