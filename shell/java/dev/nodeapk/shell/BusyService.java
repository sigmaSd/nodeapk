// Keeps the app running in the background while Node says it's busy (nodeapk.busy in the preload, the
// "background" permission): a foreground service with a quiet notification saying what it's doing. Without
// it, Android, and sooner vendor freezers such as Xiaomi's GreezeManager (5 s after the app leaves the
// screen), freeze the app's processes, Node included, and its connections die mid-work. Started and
// stopped by MainActivity; a tap on the notification brings the app back.
package dev.nodeapk.shell;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

public class BusyService extends Service {
  private static final String CHANNEL = "busy";
  private static final int ID = 1;
  private static final String TEXT = "text";

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    String text = intent == null ? null : intent.getStringExtra(TEXT);
    if (text == null) text = "";
    NotificationManager manager = getSystemService(NotificationManager.class);
    // low importance: no sound, no pop-up, only the icon in the status bar
    manager.createNotificationChannel(new NotificationChannel(CHANNEL, text, NotificationManager.IMPORTANCE_LOW));
    PendingIntent open = PendingIntent.getActivity(
      this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE);
    Notification notification = new Notification.Builder(this, CHANNEL)
      .setSmallIcon(android.R.drawable.stat_notify_sync)
      .setContentTitle(getApplicationInfo().loadLabel(getPackageManager()))
      .setContentText(text)
      .setContentIntent(open)
      .setOngoing(true)
      .build();
    if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    else startForeground(ID, notification);
    return START_NOT_STICKY;
  }

  /** Shows `text` and keeps the app running, or (null) lets it go. */
  static void set(Context context, String text) {
    Intent intent = new Intent(context, BusyService.class);
    if (text == null) context.stopService(intent);
    else context.startForegroundService(intent.putExtra(TEXT, text));
  }
}
