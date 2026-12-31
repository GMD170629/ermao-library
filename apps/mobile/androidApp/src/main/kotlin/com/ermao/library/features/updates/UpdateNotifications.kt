package com.ermao.library.features.updates

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.ermao.library.MainActivity
import com.ermao.library.R

internal const val ACTION_SHOW_UPDATE = "com.ermao.library.action.SHOW_UPDATE"
private const val CHANNEL = "app-updates"
private const val READY = 7201

internal fun cancelUpdateNotification(context: Context) {
    context.getSystemService(NotificationManager::class.java).cancel(READY)
}

internal fun postUpdateNotification(context: Context, version: String) {
    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
        != PackageManager.PERMISSION_GRANTED) return
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL, context.getString(R.string.packages_base), NotificationManager.IMPORTANCE_DEFAULT),
    )
    val intent = Intent(context, MainActivity::class.java).setAction(ACTION_SHOW_UPDATE)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val open = PendingIntent.getActivity(context, READY, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val notification = Notification.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download_done)
        .setContentTitle(context.getString(R.string.update_ready, version))
        .setContentText(context.getString(R.string.update_ready_message))
        .setContentIntent(open)
        .setAutoCancel(true)
        .build()
    manager.notify(READY, notification)
}
