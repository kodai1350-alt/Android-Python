package com.pythonrunner.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.pythonrunner.app.service.BotController
import com.pythonrunner.app.service.BotService

/** Android closed the app to put a new version over it: the bots that were running start again. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        BotController.ensureReady(context)
        if (BotController.registry(context).all().any { BotController.store(context, it.id).wasRunning }) {
            // Without an action the service brings back every bot that was running.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, BotService::class.java)) }
        }
    }
}
