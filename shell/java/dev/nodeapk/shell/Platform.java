// What the shell gives Node from the Android side: the app's options (assets/nodeapk.json, written by
// `nodeapk build`), the environment (language, DNS servers, version), the preload that applies the DNS
// servers, and the optional multicast lock and "All files access".
package dev.nodeapk.shell;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class Platform {
  private Platform() {}

  /**
   * The preload (shell/preload.mjs, in the APK's assets), written where Node can read it: Node loads it with
   * --import before the app.
   */
  static File preload(Context context) throws IOException {
    String preload = Io.read(context.getAssets().open("nodeapk/preload.mjs"));
    File file = new File(context.getFilesDir(), "nodeapk/preload.mjs");
    if (!file.isFile() || !Io.read(file).equals(preload)) {
      file.getParentFile().mkdirs();
      Io.write(file, preload);
    }
    return file;
  }

  /**
   * A folder chosen in Android's picker (a document tree URI) as a filesystem path, when it is on local
   * storage: "primary:Documents/X" is /storage/emulated/0/Documents/X, "1A2B-3C4D:Music" an SD card's
   * /storage/1A2B-3C4D/Music. Reading it needs "All files access" (the all-files permission). Null for
   * anything else (a cloud provider, Downloads' virtual tree).
   */
  static String treePath(Uri uri) {
    if (!"com.android.externalstorage.documents".equals(uri.getAuthority())) return null;
    String id;
    try {
      id = DocumentsContract.getTreeDocumentId(uri);
    } catch (Exception e) {
      return null;
    }
    int colon = id.indexOf(':');
    String volume = colon < 0 ? id : id.substring(0, colon);
    String rel = colon < 0 ? "" : id.substring(colon + 1);
    String root = volume.equals("primary") ? Environment.getExternalStorageDirectory().getPath() : "/storage/" + volume;
    return rel.isEmpty() ? root : root + "/" + rel;
  }

  /** The active network's DNS servers ("1.1.1.1,2606:…"), without link-local ones (they need a scope). */
  static String dnsServers(Context context) {
    ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
    if (cm == null) return "";
    LinkProperties props = cm.getLinkProperties(cm.getActiveNetwork());
    if (props == null) return "";
    List<String> servers = new ArrayList<>();
    for (InetAddress server : props.getDnsServers()) {
      if (!server.isLinkLocalAddress() && server.getHostAddress() != null) servers.add(server.getHostAddress());
    }
    return String.join(",", servers);
  }

  /**
   * The phone's name, as its owner knows it: Android's "Device name" setting (Settings → About phone), else
   * maker and model. Node's os.hostname() is always "localhost" on Android, useless to tell phones apart.
   */
  static String deviceName(Context context) {
    String set;
    try {
      set = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
    } catch (Exception e) {
      set = null; // not readable on this phone: fall back to the model
    }
    if (set != null && !set.trim().isEmpty()) return set.trim(); // not isBlank: API 33
    String maker = Build.MANUFACTURER.isEmpty()
      ? Build.MANUFACTURER
      : Build.MANUFACTURER.substring(0, 1).toUpperCase(Locale.ROOT) + Build.MANUFACTURER.substring(1);
    return Build.MODEL.regionMatches(true, 0, maker, 0, maker.length()) ? Build.MODEL : maker + " " + Build.MODEL;
  }

  /** The phone's language as POSIX LANG (fr_FR.UTF-8): ICU, and so Intl, takes its default from it. */
  static String lang() {
    Locale l = Locale.getDefault();
    return (l.getCountry().isEmpty() ? l.getLanguage() : l.getLanguage() + "_" + l.getCountry()) + ".UTF-8";
  }

  /** Wi-Fi drops broadcasts and multicast for apps that don't hold this lock (when the screen is off, at least). */
  static WifiManager.MulticastLock multicastLock(Context context) {
    try {
      WifiManager wifi = context.getApplicationContext().getSystemService(WifiManager.class);
      if (wifi == null) return null;
      WifiManager.MulticastLock lock = wifi.createMulticastLock("nodeapk");
      lock.setReferenceCounted(false);
      lock.acquire();
      return lock;
    } catch (Exception e) {
      Log.w(NodeProcess.TAG, "no multicast lock: " + e);
      return null;
    }
  }

  /**
   * Whether the app sees the shared storage whole. Without it, Android 11+ gives no error: the files of other
   * apps are missing from every list, as if deleted.
   */
  static boolean hasAllFiles(Context context) {
    if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
    return context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
      == PackageManager.PERMISSION_GRANTED;
  }

  /**
   * On first start, ask for access to the shared storage if the app wants it and doesn't have it. Once per
   * install: after that, the app asks when it needs it (nodeapk.askAllFiles).
   */
  static void askAllFiles(Activity activity) {
    File asked = new File(activity.getFilesDir(), "nodeapk/asked-all-files");
    if (asked.exists() || hasAllFiles(activity)) return;
    asked.getParentFile().mkdirs();
    try {
      asked.createNewFile();
    } catch (IOException e) {
      // asked again next time: not worth failing for
    }
    requestAllFiles(activity, 1);
  }

  /**
   * Android 11+ has a settings page for it ("All files access"); before, it's the storage permission. The
   * activity is told under `requestCode` once the user is back or has answered.
   */
  @SuppressWarnings("deprecation") // still the simplest way without AndroidX
  static void requestAllFiles(Activity activity, int requestCode) {
    if (Build.VERSION.SDK_INT < 30) {
      activity.requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, requestCode);
      return;
    }
    try {
      Uri uri = Uri.parse("package:" + activity.getPackageName());
      activity.startActivityForResult(
        new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri), requestCode);
    } catch (Exception e) {
      activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), requestCode);
    }
  }

  /** The app's page in Android's settings. */
  static Intent appSettings(Context context) {
    return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.getPackageName()));
  }
}
