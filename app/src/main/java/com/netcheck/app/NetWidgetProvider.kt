package com.netcheck.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

class NetWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) {
            updateWidget(context, manager, id)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, NetWidgetProvider::class.java))
            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_net)
                views.setTextViewText(R.id.tv_status, "⏳ Проверка...")
                manager.updateAppWidget(id, views)
            }
            val req = OneTimeWorkRequestBuilder<NetCheckWorker>()
                .setInputData(Data.Builder().putBoolean("forced", true).build())
                .build()
            WorkManager.getInstance(context).enqueue(req)
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.netcheck.app.ACTION_REFRESH"

        fun updateAllWidgets(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, NetWidgetProvider::class.java))
            for (id in ids) {
                updateWidget(context, manager, id)
            }
        }

        private fun updateWidget(context: Context, manager: AppWidgetManager, id: Int) {
            val res = NetChecker.getLastResult(context)
            val views = RemoteViews(context.packageName, R.layout.widget_net)

            val vpnText = if (res.vpnActive) "VPN: ВКЛ" else "Без VPN"
            views.setTextViewText(R.id.tv_status, res.statusTitle)
            views.setTextViewText(R.id.tv_sub, "$vpnText • ${res.timestamp}")

            val openIntent = Intent(context, MainActivity::class.java)
            val openPi = PendingIntent.getActivity(
                context, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPi)

            val refIntent = Intent(context, NetWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            val refPi = PendingIntent.getBroadcast(
                context, 1, refIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.btn_refresh, refPi)

            manager.updateAppWidget(id, views)
        }
    }
}
