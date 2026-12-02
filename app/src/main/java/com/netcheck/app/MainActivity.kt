package com.netcheck.app

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private lateinit var tvStatus: TextView
    private lateinit var tvDetails: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        schedulePeriodicWork()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121214"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
        }

        tvStatus = TextView(this).apply {
            textSize = 24f
            setTextColor(Color.WHITE)
        }
        tvDetails = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#CCCCCC"))
            setPadding(0, 24, 0, 32)
        }

        val btnCheck = Button(this).apply {
            text = "🔄 Проверить сейчас"
            setOnClickListener { runCheckNow() }
        }

        fun makeEditor(label: String, initial: String): EditText {
            val tv = TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(Color.parseColor("#8E8E93"))
                setPadding(0, 32, 0, 8)
            }
            val et = EditText(this).apply {
                setText(initial)
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#1C1C1E"))
                setPadding(24, 24, 24, 24)
                textSize = 13f
            }
            root.addView(tv)
            root.addView(et)
            return et
        }

        root.addView(tvStatus)
        root.addView(btnCheck)
        root.addView(tvDetails)

        val etBl = makeEditor("Заблокированные (Полный доступ):", NetChecker.getList(this, "bl", NetChecker.DEFAULT_BLOCKED))
        val etGl = makeEditor("Глобальный интернет (Обычный РФ):", NetChecker.getList(this, "gl", NetChecker.DEFAULT_GLOBAL))
        val etWl = makeEditor("Белый список РФ:", NetChecker.getList(this, "wl", NetChecker.DEFAULT_WHITELIST))

        val btnSave = Button(this).apply {
            text = "💾 Сохранить списки"
            setOnClickListener {
                NetChecker.saveLists(this@MainActivity, etWl.text.toString(), etGl.text.toString(), etBl.text.toString())
                Toast.makeText(this@MainActivity, "Списки сохранены", Toast.LENGTH_SHORT).show()
                runCheckNow()
            }
        }
        root.addView(btnSave)

        scroll.addView(root)
        setContentView(scroll)

        render(NetChecker.getLastResult(this))
        runCheckNow()
    }

    private fun render(res: CheckResult) {
        val vpn = if (res.vpnActive) "VPN: ВКЛ" else "Без VPN"
        tvStatus.text = "${res.statusTitle}\n$vpn • ${res.timestamp}"
        tvDetails.text = res.details
    }

    private fun runCheckNow() {
        tvStatus.text = "⏳ Проверка..."
        scope.launch {
            val res = NetChecker.runCheck(this@MainActivity)
            render(res)
            NetWidgetProvider.updateAllWidgets(this@MainActivity)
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
