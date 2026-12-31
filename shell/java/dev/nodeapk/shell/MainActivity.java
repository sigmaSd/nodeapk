// The nodeapk shell: one activity that starts the app's Node server and shows it in a WebView.
//
// Flow: copy the app's files from the APK's assets/app/ to files/app/ (Node can't read inside the APK;
// copied again only when the APK changes), start Node on the entry named in assets/nodeapk.json
// (NodeProcess; environment and options from Platform), wait for its
// ready line, load the announced http://127.0.0.1:PORT/ URL. If Node exits, the WebView is replaced by
// the error and the last lines Node printed. Node is stopped with the activity.
//
// A slow start only gets a note, never a final error: when the app is in the background, Android (and
// vendor freezers such as Xiaomi's GreezeManager) freeze the app's whole cgroup, Node included, and the
// timer can run out while nothing was allowed to run. The ready line still loads the page when it comes.
//
// Java against android.jar alone, compiled by javac and d8 (no Gradle, no AndroidX, no Kotlin: F-Droid
// builds it with what its image has): see src/android/shell.ts and shell/AndroidManifest.xml.
// No lambdas, no inner class that captures a local variable, and nothing an inner class uses is private: any
// JDK then gives the same dex (src/android/shell.ts).
// Cleartext HTTP is allowed to 127.0.0.1 only (res/xml/network_security_config.xml).
package dev.nodeapk.shell;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.ResultReceiver;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.ConsoleMessage;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

public class MainActivity extends Activity implements Handler.Callback {
  static final int READY_TIMEOUT_S = 30;
  static final int PICK_FOLDER = 2;
  static final int MEDIA = 3;
  static final int NOTIFICATIONS = 4;
  static final int WEB_VIEW = 5;
  static final int ALL_FILES = 6;
  static final String WEB_VIEWS = "webViews"; // a preference: the WebView windows' store may not be empty

  WebView webView;
  TextView status;
  ScrollView statusScroll;
  ImageView splash; // the app's icon while Node starts, as Android apps do
  NodeProcess node;
  WifiManager.MulticastLock multicast;
  Long pendingPick; // the pickFolder call waiting for the picker
  Long pendingAllFiles; // the askAllFiles call waiting for the user's answer
  Long pendingWebView; // the openWebView call waiting for its window
  boolean webViewOpen = false;
  ResultReceiver webViewCommands; // the open window's
  boolean camera = false; // the app declared the camera permission
  boolean microphone = false; // the app declared the microphone permission
  boolean background = false; // the app declared the background permission
  boolean askedNotifications = false;
  PermissionRequest pendingMedia; // the page's getUserMedia waiting for Android's answer
  String[] pendingResources = new String[0]; // what it gets once Android has said yes
  // What Node's threads report reaches the main thread as messages (handleMessage), not as closures: see
  // the note at the top
  final Handler main = new Handler(Looper.getMainLooper(), this);
  static final int READY = 1, CALL = 2, EXITED = 3, FAILED = 4;
  AppOptions options;
  boolean loaded = false; // the page is shown
  boolean exited = false; // Node is gone: its error stays on screen
  long startedAt = 0L;
  /** What the WebView window's process says (WebViewActivity). */
  final ResultReceiver webViewEvents = new ResultReceiver(main) {
    @Override
    protected void onReceiveResult(int event, Bundle data) {
      onWebView(event, data);
    }
  };

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    buildViews();
    startedAt = System.nanoTime();
    try {
      options = AppOptions.read(this);
    } catch (Exception e) {
      exited = true;
      showError("Could not read assets/nodeapk.json: " + e, "");
      return;
    }
    clearWebViews(null); // the app was closed before it could
    camera = options.camera;
    microphone = options.microphone;
    background = options.background;
    if (options.multicastLock) multicast = Platform.multicastLock(this);
    if (options.allFiles) Platform.askAllFiles(this);
    new Thread(new Runnable() {
      @Override
      public void run() {
        startNode();
      }
    }, "node-start").start();
    main.postDelayed(new Runnable() {
      @Override
      public void run() {
        if (!loaded && !exited && !isFinishing()) {
          splash.setVisibility(View.GONE);
          statusScroll.setVisibility(View.VISIBLE);
          status.setText("Still waiting for Node's ready line after " + READY_TIMEOUT_S + " s…");
        }
      }
    }, READY_TIMEOUT_S * 1000L);
  }

  @Override
  protected void onDestroy() {
    if (background) BusyService.set(this, null);
    clearWebViews(null);
    if (node != null) node.stop();
    if (multicast != null) multicast.release();
    webView.destroy();
    super.onDestroy();
  }

  /**
   * The page is asked first, with a "nodeapkback" event on its window: a page whose screens aren't addresses
   * goes back by itself and calls preventDefault(). Otherwise the WebView's history, then out of the app.
   */
  @Override
  public void onBackPressed() {
    if (webView.getVisibility() != View.VISIBLE) {
      leave();
      return;
    }
    webView.evaluateJavascript("window.dispatchEvent(new Event('nodeapkback', { cancelable: true }))",
      new ValueCallback<String>() {
        @Override
        public void onReceiveValue(String notHandled) {
          if ("false".equals(notHandled) || isFinishing() || isDestroyed()) return;
          if (webView.canGoBack()) webView.goBack();
          else leave();
        }
      });
  }

  @SuppressWarnings("deprecation") // still the simplest back handling without AndroidX
  void leave() {
    super.onBackPressed();
  }

  /** The font size changed (the manifest's configChanges): a WebView only reads it when it is made. */
  @Override
  public void onConfigurationChanged(Configuration config) {
    super.onConfigurationChanged(config);
    if (webView != null) webView.getSettings().setTextZoom(Math.round(config.fontScale * 100));
  }

  void startNode() {
    try {
      File app = extractApp();
      File entry = new File(app, options.entry);
      File data = new File(getFilesDir(), "data");
      data.mkdirs();
      File cache = new File(getCacheDir(), "node");
      cache.mkdirs();
      File tmp = new File(getCacheDir(), "tmp");
      tmp.mkdirs();
      String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
      Map<String, String> env = new HashMap<>();
      env.put("HOME", getFilesDir().getPath());
      env.put("TMPDIR", tmp.getPath());
      env.put("NODEAPK_DATA", data.getPath());
      env.put("NODEAPK_CACHE", cache.getPath());
      env.put("NODEAPK_PACKAGE", getPackageName());
      env.put("NODEAPK_VERSION", version != null ? version : "");
      env.put("NODEAPK_DNS", Platform.dnsServers(this));
      env.put("LANG", Platform.lang());
      env.put("NODEAPK_DEVICE_NAME", Platform.deviceName(this));
      File preload = Platform.preload(this);
      File nodeBin = new File(getApplicationInfo().nativeLibraryDir, "libnode.so");
      NodeProcess process = new NodeProcess(
        nodeBin, Arrays.asList("--import", preload.toURI().toString()), entry, app, env,
        new NodeProcess.Listener() {
          @Override
          public void onReady(String url) {
            main.obtainMessage(READY, url).sendToTarget();
          }

          @Override
          public void onCall(Call call) {
            main.obtainMessage(CALL, call).sendToTarget();
          }

          @Override
          public void onExit(int code, String output) {
            main.obtainMessage(EXITED, code, 0, output).sendToTarget();
          }
        });
      node = process;
      process.start();
    } catch (Exception e) {
      Log.e(NodeProcess.TAG, "could not start node", e);
      main.obtainMessage(FAILED, "Could not start Node: " + e).sendToTarget();
    }
  }

  /** On the main thread: what Node's threads reported (startNode). */
  @Override
  public boolean handleMessage(Message message) {
    switch (message.what) {
      case READY:
        onReady((String) message.obj);
        return true;
      case CALL:
        onCall((Call) message.obj);
        return true;
      case EXITED:
        exited = true;
        showError("Node exited with code " + message.arg1 + ".", (String) message.obj);
        return true;
      case FAILED:
        exited = true;
        showError((String) message.obj, "");
        return true;
      default:
        return false;
    }
  }

  /** What Node asks of the shell (globalThis.nodeapk in the preload). */
  void onCall(Call call) {
    NodeProcess node = this.node;
    if (node == null) return;
    switch (call.method) {
      case "pickFolder":
        if (pendingPick != null) {
          node.reply(call.id, null, "a folder picker is already open");
          return;
        }
        try {
          startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER);
          pendingPick = call.id;
        } catch (Exception e) {
          node.reply(call.id, null, "no folder picker on this phone: " + e);
        }
        return;
      case "hasAllFiles":
        node.reply(call.id, Platform.hasAllFiles(this));
        return;
      case "askAllFiles":
        if (Platform.hasAllFiles(this)) {
          node.reply(call.id, true);
          return;
        }
        if (pendingAllFiles != null) {
          node.reply(call.id, null, "already asking for all files");
          return;
        }
        try {
          pendingAllFiles = call.id; // before asking: the answer may come at once
          Platform.requestAllFiles(this, ALL_FILES);
        } catch (Exception e) {
          pendingAllFiles = null;
          node.reply(call.id, null, "could not ask for all files: " + e);
        }
        return;
      case "openWebView":
        if (webViewOpen) {
          node.reply(call.id, null, "a WebView window is already open");
          return;
        }
        try {
          startActivityForResult(new Intent(this, WebViewActivity.class)
            .putExtra(WebViewActivity.URL, call.args.getString(0))
            .putExtra(WebViewActivity.COOKIES_OF, call.args.isNull(1) ? null : call.args.getString(1))
            .putExtra(WebViewActivity.EVENTS, webViewEvents), WEB_VIEW);
          getPreferences(MODE_PRIVATE).edit().putBoolean(WEB_VIEWS, true).apply();
          webViewOpen = true;
          pendingWebView = call.id; // answered once it's there (onWebView)
        } catch (Exception e) {
          node.reply(call.id, null, "could not open a WebView window: " + e);
        }
        return;
      case "coverWebView":
      case "closeWebView":
        if (webViewCommands != null) {
          Bundle data = new Bundle();
          if (!call.args.isNull(0)) data.putString(WebViewActivity.TEXT, call.args.optString(0));
          webViewCommands.send(
            call.method.equals("closeWebView") ? WebViewActivity.CLOSE : WebViewActivity.COVER, data);
        }
        node.reply(call.id, null);
        return;
      case "clearWebViews":
        clearWebViews(call.args.isNull(0) ? null : call.args.optString(0));
        node.reply(call.id, null);
        return;
      case "share":
        try {
          Intent send = new Intent(Intent.ACTION_SEND);
          send.setType("text/plain");
          send.putExtra(Intent.EXTRA_TEXT, call.args.optString(0));
          startActivity(Intent.createChooser(send, null));
          node.reply(call.id, null);
        } catch (Exception e) {
          node.reply(call.id, null, "could not share: " + e);
        }
        return;
      case "busy":
        if (!background) {
          node.reply(call.id, null, "the app didn't ask for the background permission");
          return;
        }
        String text = call.args.isNull(0) ? null : call.args.optString(0);
        // Android 13+: showing the notification needs the user's yes, asked once; the app keeps running
        // either way (the notification is then only in the task manager)
        if (text != null && Build.VERSION.SDK_INT >= 33 && !askedNotifications
          && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
          askedNotifications = true;
          requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
        }
        try {
          BusyService.set(this, text);
          node.reply(call.id, null);
        } catch (Exception e) {
          node.reply(call.id, null, "could not keep the app running: " + e);
        }
        return;
      default:
        node.reply(call.id, null, "unknown nodeapk call " + call.method);
    }
  }

  @Override
  public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
    if (requestCode == ALL_FILES) {
      // Android 10 and before. Refused for good, Android doesn't ask any more: only the app's settings can change it
      if (pendingAllFiles != null && permissions.length > 0 && !Platform.hasAllFiles(this)
        && !shouldShowRequestPermissionRationale(permissions[0])) {
        try {
          startActivityForResult(Platform.appSettings(this), ALL_FILES);
          return; // answered on the way back (onActivityResult)
        } catch (Exception e) {
          Log.w(NodeProcess.TAG, "could not open the app's settings: " + e);
        }
      }
      answerAllFiles();
      return;
    }
    if (requestCode != MEDIA) return;
    PermissionRequest request = pendingMedia;
    if (request == null) return;
    pendingMedia = null;
    boolean granted = grantResults.length > 0;
    for (int result : grantResults) if (result != PackageManager.PERMISSION_GRANTED) granted = false;
    if (granted) request.grant(pendingResources);
    else request.deny();
  }

  @Override
  @SuppressWarnings("deprecation") // still the simplest way without AndroidX
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    if (requestCode == WEB_VIEW) {
      webViewOpen = false;
      webViewCommands = null;
      if (node == null) return;
      if (pendingWebView != null) node.reply(pendingWebView, null, "the WebView window closed at once");
      else node.event("webViewClosed", null);
      pendingWebView = null;
      return;
    }
    if (requestCode == ALL_FILES) {
      answerAllFiles();
      return;
    }
    if (requestCode != PICK_FOLDER) {
      super.onActivityResult(requestCode, resultCode, data);
      return;
    }
    Long id = pendingPick;
    if (id == null) return;
    pendingPick = null;
    Uri uri = data != null ? data.getData() : null;
    String path = resultCode == RESULT_OK && uri != null ? Platform.treePath(uri) : null;
    if (uri != null && path == null) Log.w(NodeProcess.TAG, "picked " + uri + ", which isn't a local folder");
    if (node != null) node.reply(id, path);
  }

  /** Back from asking for all files: whether the app has them now, whatever the user did there. */
  void answerAllFiles() {
    Long id = pendingAllFiles;
    pendingAllFiles = null;
    if (id != null && node != null) node.reply(id, Platform.hasAllFiles(this));
  }

  void onWebView(int event, Bundle data) {
    if (node == null || !webViewOpen) return;
    data.setClassLoader(getClassLoader());
    if (event == WebViewActivity.OPENED) {
      webViewCommands = webViewCommandsIn(data);
      if (pendingWebView != null) node.reply(pendingWebView, null);
      pendingWebView = null;
      return;
    }
    try {
      node.event("webViewChanged", new JSONObject(data.getString(WebViewActivity.STATE)));
    } catch (JSONException e) {
      Log.w(NodeProcess.TAG, "unreadable WebView state: " + e);
    }
  }

  @SuppressWarnings("deprecation") // the typed getParcelable needs API 33
  static ResultReceiver webViewCommandsIn(Bundle data) {
    return data.getParcelable(WebViewActivity.COMMANDS);
  }

  /** Clear the WebView windows' store (WebViewStore), if it was used: one site's part of it, or (null) all. */
  void clearWebViews(String site) {
    if (!getPreferences(MODE_PRIVATE).getBoolean(WEB_VIEWS, false)) return;
    try {
      startService(new Intent(this, WebViewStore.class).putExtra(WebViewStore.SITE, site));
      if (site == null) getPreferences(MODE_PRIVATE).edit().remove(WEB_VIEWS).apply();
    } catch (IllegalStateException e) {
      // the app is in the background: at its next start
    }
  }

  /** Copy assets/app/ to files/app/ unless this APK's copy is already there. */
  File extractApp() throws Exception {
    File dir = new File(getFilesDir(), "app");
    File stamp = new File(dir, ".nodeapk-installed");
    String version = Long.toString(getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime);
    if (stamp.isFile() && Io.read(stamp).equals(version)) return dir;
    Io.deleteRecursively(dir);
    copyAssets("app", dir);
    Io.write(stamp, version);
    return dir;
  }

  void copyAssets(String path, File to) throws IOException {
    String[] children = getAssets().list(path);
    if (children == null || children.length == 0) {
      to.getParentFile().mkdirs();
      Io.copy(getAssets().open(path), to);
      return;
    }
    to.mkdirs();
    for (String child : children) copyAssets(path + "/" + child, new File(to, child));
  }

  void onReady(String url) {
    if (isFinishing() || loaded || exited) return;
    loaded = true;
    Log.i(NodeProcess.TAG, "ready after " + (System.nanoTime() - startedAt) / 1_000_000 + " ms: " + url);
    statusScroll.setVisibility(View.GONE);
    // the icon stays over the WebView until the page has loaded (onPageFinished): no blank flash between
    webView.setVisibility(View.VISIBLE);
    webView.loadUrl(url);
  }

  void showError(String message, String output) {
    if (isFinishing()) return;
    webView.setVisibility(View.GONE);
    statusScroll.setVisibility(View.VISIBLE);
    splash.setVisibility(View.GONE);
    status.setTextColor(Color.rgb(0xb0, 0x20, 0x20));
    status.setText(output.isEmpty() ? message : message + "\n\n" + output);
    // The cause (an exception's stack trace) is printed last
    statusScroll.post(new Runnable() {
      @Override
      public void run() {
        statusScroll.fullScroll(View.FOCUS_DOWN);
      }
    });
  }

  static boolean isLocal(Uri uri) {
    return "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost());
  }

  @SuppressWarnings("deprecation") // the window insets: the replacements need API 30, the shell runs from 28
  void buildViews() {
    webView = new WebView(this);
    webView.setVisibility(View.GONE);
    WebSettings settings = webView.getSettings();
    settings.setJavaScriptEnabled(true);
    settings.setDomStorageEnabled(true);
    settings.setAllowFileAccess(false);
    settings.setAllowContentAccess(false);
    // the app's own page: its media (a camera preview started after getUserMedia, say) may play on its own
    settings.setMediaPlaybackRequiresUserGesture(false);
    webView.setWebViewClient(new WebViewClient() {
      @Override
      public void onPageFinished(WebView view, String url) {
        splash.setVisibility(View.GONE);
      }

      // The app's own pages stay here; any other link opens in the browser
      @Override
      public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        if (isLocal(request.getUrl())) return false;
        try {
          startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl()));
        } catch (Exception e) {
          // No app handles that link: nothing to open
        }
        return true;
      }
    });
    // WebView doesn't forward the page's console anywhere by default
    webView.setWebChromeClient(new WebChromeClient() {
      // the page's getUserMedia: the camera and the microphone, each for an app that declared it, once
      // Android has granted it; anything else asked for, refused
      @Override
      public void onPermissionRequest(PermissionRequest request) {
        List<String> missing = new ArrayList<>();
        for (String resource : request.getResources()) {
          String permission;
          if (resource.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE) && camera) permission = Manifest.permission.CAMERA;
          else if (resource.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE) && microphone) permission = Manifest.permission.RECORD_AUDIO;
          else {
            request.deny();
            return;
          }
          if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
        }
        if (missing.isEmpty()) {
          request.grant(request.getResources());
          return;
        }
        if (pendingMedia != null) pendingMedia.deny();
        pendingMedia = request;
        pendingResources = request.getResources();
        requestPermissions(missing.toArray(new String[0]), MEDIA);
      }

      @Override
      public boolean onConsoleMessage(ConsoleMessage m) {
        Log.i(NodeProcess.TAG, "[console] " + m.sourceId() + ":" + m.lineNumber() + " " + m.message());
        return true;
      }
    });
    status = new TextView(this);
    status.setTypeface(Typeface.MONOSPACE);
    status.setTextSize(13f);
    status.setTextIsSelectable(true);
    status.setPadding(32, 32, 32, 32);
    statusScroll = new ScrollView(this);
    statusScroll.addView(status);
    statusScroll.setVisibility(View.GONE);
    // the launcher icon, centred: Android 12+ shows the same at launch, so the start looks like one screen
    splash = new ImageView(this);
    splash.setImageResource(getApplicationInfo().icon);
    int iconSize = (int) (96 * getResources().getDisplayMetrics().density);

    // Edge-to-edge is forced from targetSdk 35: pad a container by the system bars (WebView ignores its
    // own padding)
    FrameLayout root = new FrameLayout(this);
    FrameLayout.LayoutParams match =
      new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    root.addView(webView, match);
    root.addView(statusScroll, new FrameLayout.LayoutParams(match));
    root.addView(splash, new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER));
    root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
      @Override
      public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
        v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
          insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
        return insets.consumeSystemWindowInsets();
      }
    });
    setContentView(root);
  }
}
