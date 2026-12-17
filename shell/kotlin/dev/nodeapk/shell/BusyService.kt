// Keeps the app running in the background while Node says it's busy (nodeapk.busy in the preload, the
// "background" permission): a foreground service with a quiet notification saying what it's doing. Without
// it, Android, and sooner vendor freezers such as Xiaomi's GreezeManager (5 s after the app leaves the
// screen), freeze the app's processes, Node included, and its connections die mid-work. Started and
// stopped by MainActivity; a tap on the notification brings the app back.
package dev.nodeapk.shell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

class BusyService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val text = intent?.getStringExtra(TEXT) ?: ""
    val manager = getSystemService(NotificationManager::class.java)
    // low importance: no sound, no pop-up, only the icon in the status bar
    manager.createNotificationChannel(NotificationChannel(CHANNEL, text, NotificationManager.IMPORTANCE_LOW))
    val open = PendingIntent.getActivity(
      this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE,
    )
    val notification = Notification.Builder(this, CHANNEL)
      .setSmallIcon(android.R.drawable.stat_notify_sync)
      .setContentTitle(applicationInfo.loadLabel(packageManager))
      .setContentText(text)
      .setContentIntent(open)
      .setOngoing(true)
      .build()
    if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    else startForeground(ID, notification)
    return START_NOT_STICKY
  }

  companion object {
    private const val CHANNEL = "busy"
    private const val ID = 1
    private const val TEXT = "text"

    /** Shows `text` and keeps the app running, or (null) lets it go. */
    fun set(context: Context, text: String?) {
      val intent = Intent(context, BusyService::class.java)
      if (text == null) context.stopService(intent)
      else context.startForegroundService(intent.putExtra(TEXT, text))
    }
  }
}
