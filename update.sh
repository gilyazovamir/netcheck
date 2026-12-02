#!/bin/bash
set -e

mkdir -p app/src/main/res/drawable-v31

# 1. Обновляем app/build.gradle.kts (подключаем Compose + Material 3)
cat << 'EOF' > app/build.gradle.kts
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.netcheck.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.netcheck.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"
    }

    buildFeatures {
        compose = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.10"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation(platform("androidx.compose:compose-bom:2024.02.02"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
}
EOF

# 2. Обновляем фон виджета для Android 12+ (Material You)
cat << 'EOF' > app/src/main/res/drawable-v31/widget_bg.xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android">
    <solid android:color="@android:color/system_neutral1_900" />
    <corners android:radius="24dp" />
</shape>
EOF

# 3. Обновляем NetChecker.kt (детальные ошибки + стриминг логов в реальном времени)
cat << 'EOF' > app/src/main/java/com/netcheck/app/NetChecker.kt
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
EOF

# 4. Обновляем MainActivity.kt (Material 3 Expressive + Живой лог)
cat << 'EOF' > app/src/main/java/com/netcheck/app/MainActivity.kt
package com.netcheck.app

import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        schedulePeriodicWork()

        setContent {
            NetCheckTheme {
                NetCheckScreen()
            }
        }
    }

    private fun schedulePeriodicWork() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = PeriodicWorkRequestBuilder<NetCheckWorker>(30, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "NetCheckPeriodic",
            ExistingPeriodicWorkPolicy.KEEP,
            req
        )
    }
}

@Composable
fun NetCheckTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

@Composable
fun NetCheckScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var result by remember { mutableStateOf(NetChecker.getLastResult(context)) }
    var isChecking by remember { mutableStateOf(false) }
    val logs = remember { mutableStateListOf<String>() }

    var showSettings by remember { mutableStateOf(false) }
    var blText by remember { mutableStateOf(NetChecker.getList(context, "bl", NetChecker.DEFAULT_BLOCKED)) }
    var glText by remember { mutableStateOf(NetChecker.getList(context, "gl", NetChecker.DEFAULT_GLOBAL)) }
    var wlText by remember { mutableStateOf(NetChecker.getList(context, "wl", NetChecker.DEFAULT_WHITELIST)) }

    fun triggerCheck() {
        if (isChecking) return
        isChecking = true
        logs.clear()
        scope.launch {
            val res = NetChecker.runCheck(context) { line ->
                scope.launch(Dispatchers.Main) {
                    logs.add(line)
                }
            }
            withContext(Dispatchers.Main) {
                result = res
                isChecking = false
                NetWidgetProvider.updateAllWidgets(context)
            }
        }
    }

    LaunchedEffect(Unit) {
        triggerCheck()
    }

    val targetHeroColor = when {
        isChecking -> MaterialTheme.colorScheme.secondaryContainer
        result.status == NetStatus.FULL -> Color(0xFF1B4332)
        result.status == NetStatus.STANDARD_RU -> Color(0xFF4A3B12)
        result.status == NetStatus.WHITELIST -> Color(0xFF5A2A10)
        result.status == NetStatus.OFFLINE -> Color(0xFF5A1A1A)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val heroBg by animateColorAsState(targetValue = targetHeroColor, animationSpec = tween(400), label = "heroBg")
    val heroFg = if (isChecking) MaterialTheme.colorScheme.onSecondaryContainer else Color(0xFFF5F5F5)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { triggerCheck() },
                shape = RoundedCornerShape(20.dp),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                icon = {
                    if (isChecking) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Проверить")
                    }
                },
                text = {
                    Text(
                        text = if (isChecking) "Проверяю..." else "Проверить",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "NetCheck",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            // Expressive Hero Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = heroBg,
                tonalElevation = 4.dp
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (isChecking) "⏳ Идёт проверка..." else result.statusTitle,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = heroFg
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(heroFg.copy(alpha = 0.16f))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (result.vpnActive) "VPN: ВКЛ" else "Без VPN",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = heroFg
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(heroFg.copy(alpha = 0.16f))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Обновлено: ${result.timestamp}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = heroFg
                            )
                        }
                    }
                }
            }

            // Live Log Console Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Лог проверки",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    val logScroll = rememberScrollState()
                    LaunchedEffect(logs.size) {
                        logScroll.animateScrollTo(logScroll.maxValue)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 140.dp, max = 260.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .verticalScroll(logScroll)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = if (logs.isEmpty()) "Ожидание запуска..." else logs.joinToString("\n"),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Expandable Lists Editor
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSettings = !showSettings },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Списки доменов",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Icon(
                            imageVector = if (showSettings) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = showSettings) {
                        Column(
                            modifier = Modifier.padding(top = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedTextField(
                                value = blText,
                                onValueChange = { blText = it },
                                label = { Text("Заблокированные (Полный доступ)") },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                textStyle = LocalTextStyle.current.copy(fontSize = 13.sp)
                            )
                            OutlinedTextField(
                                value = glText,
                                onValueChange = { glText = it },
                                label = { Text("Глобальный интернет (Обычный РФ)") },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                textStyle = LocalTextStyle.current.copy(fontSize = 13.sp)
                            )
                            OutlinedTextField(
                                value = wlText,
                                onValueChange = { wlText = it },
                                label = { Text("Белый список РФ") },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                textStyle = LocalTextStyle.current.copy(fontSize = 13.sp)
                            )
                            Button(
                                onClick = {
                                    NetChecker.saveLists(context, wlText, glText, blText)
                                    Toast.makeText(context, "Списки сохранены", Toast.LENGTH_SHORT).show()
                                    showSettings = false
                                    triggerCheck()
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = CircleShape
                            ) {
                                Icon(Icons.Rounded.Check, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Сохранить и проверить")
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(72.dp))
        }
    }
}
EOF

echo "✅ Обновлено до v1.1 (Material 3 Expressive + живой лог)!"

