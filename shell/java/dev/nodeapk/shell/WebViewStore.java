// The cookies and storage of the app's WebView windows (WebViewActivity): a store apart from the app's page, which
// Android allows one of per process, hence their own process. As a service, in that process too, it clears a site
// or the whole store (nodeapk.clearWebViews): the store lives as long as the app is open, so MainActivity also asks
// when the app closes, or at the next start if it couldn't.
package dev.nodeapk.shell;

import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.IBinder;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebStorage;
import android.webkit.WebView;
import java.util.LinkedHashMap;
import java.util.Map;

public class WebViewStore extends Service {
  static final String SITE = "site"; // the site to clear; without it, everything
  static boolean used = false;

  /** This process's WebViews keep their data apart: before the first of them. */
  static void use() {
    if (used) return;
    used = true;
    WebView.setDataDirectorySuffix("webview");
  }

  /** The cookies `site` would be sent, the ones its scripts can't read included. */
  static Map<String, String> cookies(String site) {
    Map<String, String> found = new LinkedHashMap<>();
    String header = CookieManager.getInstance().getCookie(site);
    if (header == null) return found;
    for (String pair : header.split(";")) {
      int eq = pair.indexOf('=');
      if (eq > 0) found.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
    }
    return found;
  }

  /** The cookies `site` would be sent, whether set for its host alone or its domain, and its storage. */
  static void clear(String site) {
    CookieManager manager = CookieManager.getInstance();
    String host = Uri.parse(site).getHost();
    // Secure: names in __Secure- and __Host- are refused without it, and any cookie of a plain http site with it
    boolean https = site.startsWith("https:");
    for (String name : cookies(site).keySet()) {
      String gone = name + "=; Max-Age=0; Path=/" + (https ? "; Secure" : "");
      String domain = "; Domain=" + host;
      // a partitioned cookie (Cloudflare's, say) is another cookie than the one of the same name that isn't
      String partitioned = "; SameSite=None; Partitioned";
      manager.setCookie(site, gone);
      if (https) manager.setCookie(site, gone + partitioned);
      if (name.startsWith("__Host-")) continue; // never set for a domain
      manager.setCookie(site, gone + domain);
      if (https) manager.setCookie(site, gone + domain + partitioned);
    }
    manager.flush();
    WebStorage.getInstance().deleteOrigin(site);
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    use();
    String site = intent == null ? null : intent.getStringExtra(SITE);
    if (site != null) {
      clear(site);
      stopSelf(startId);
      return START_NOT_STICKY;
    }
    WebStorage.getInstance().deleteAllData();
    CookieManager.getInstance().removeAllCookies(new ValueCallback<Boolean>() {
      @Override
      public void onReceiveValue(Boolean removed) {
        CookieManager.getInstance().flush();
        stopSelf();
      }
    });
    return START_NOT_STICKY;
  }
}
