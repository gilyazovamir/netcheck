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
