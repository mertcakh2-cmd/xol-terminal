// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Process
import dev.xol.terminal.R
import dev.xol.terminal.term.Sessions
import dev.xol.terminal.ui.MainActivity

/** Keeps the process (and so the shells) alive while the app is in the background. */
class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EXIT) {
            Sessions.closeAll()
            stopForeground(true)
            stopSelf()
            Process.killProcess(Process.myPid())
            return START_NOT_STICKY
        }
        startForeground(1, buildNotification())
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Xol sessions", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), 0)
        val exit = PendingIntent.getService(
            this, 1, Intent(this, KeepAliveService::class.java).setAction(ACTION_EXIT), 0,
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return b.setSmallIcon(R.drawable.ic_stat_xol)
            .setContentTitle("Xol Terminal")
            .setContentText("Shell sessions are running")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Exit", exit).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL = "xol_sessions"
        const val ACTION_EXIT = "dev.xol.terminal.EXIT"

        fun start(ctx: Context) {
            val i = Intent(ctx, KeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
