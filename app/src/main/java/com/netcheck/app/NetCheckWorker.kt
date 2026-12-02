package com.netcheck.app

import android.content.Context
import android.os.PowerManager
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class NetCheckWorker(
    private val ctx: Context,
    params: WorkerParameters
) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val forced = inputData.getBoolean("forced", false)
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!forced && !pm.isInteractive) {
            return Result.success()
        }
        NetChecker.runCheck(ctx)
        NetWidgetProvider.updateAllWidgets(ctx)
        return Result.success()
    }
}
