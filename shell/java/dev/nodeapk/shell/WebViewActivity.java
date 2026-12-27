// A site in a window of the app, for its Node server (nodeapk.openWebView in the preload): Node is told the window's
// address and the cookies of the site it named whenever either changes, and can cover the page, clear it or close it.
//
// - It runs in a process of its own (android:process in the manifest) with a WebView store of its own
//   (WebViewStore): the sites never share cookies or storage with the app's page, nor the app's page with them.
// - The address is always shown. Links stay in the window, https only. No permission, file or download is given to
//   the pages. The WebView presents itself as what it is: a site may refuse it.
// - The two processes talk through a ResultReceiver each: this one's events go to MainActivity's, Node's commands
//   come to this one's. The end is the activity's result, which comes even if this process dies.
//
// Cookies have no change event on Android (CookieManager): they are looked at on every page and a few times a
// second meanwhile.
package dev.nodeapk.shell;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.ResultReceiver;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

public class WebViewActivity extends Activity {
  static final String URL = "url", COOKIES_OF = "cookiesOf", EVENTS = "events", COMMANDS = "commands";
  static final String STATE = "state", TEXT = "text";
  static final int OPENED = 1, CHANGED = 2; // events
  static final int COVER = 1, CLOSE = 2; // commands
  static final int LOOK_MS = 100;

  final Handler main = new Handler(Looper.getMainLooper());
  final List<WebView> pages = new ArrayList<>(); // the site, then the windows its pages opened
  FrameLayout stack;
  TextView address;
  TextView cover;
  String cookiesOf; // the site whose cookies Node is told, or null
  boolean local; // the site is on the phone itself (an app's own tests)
  ResultReceiver events;
  String told = ""; // the last state sent

  final Runnable looking = new Runnable() {
    @Override
    public void run() {
      look();
      main.postDelayed(this, LOOK_MS);
    }
  };

  @Override
  @SuppressWarnings("deprecation") // the typed getParcelableExtra needs API 33
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    WebViewStore.use();
    String url = getIntent().getStringExtra(URL);
    cookiesOf = getIntent().getStringExtra(COOKIES_OF);
    events = getIntent().getParcelableExtra(EVENTS);
    local = MainActivity.isLocal(Uri.parse(url));
    buildViews();
    Bundle opened = new Bundle();
    opened.putParcelable(COMMANDS, new ResultReceiver(main) {
      @Override
      protected void onReceiveResult(int command, Bundle data) {
        onCommand(command, data);
      }
    });
    events.send(OPENED, opened);
    open(newPage()).loadUrl(url);
    main.post(looking);
  }

  void onCommand(int command, Bundle data) {
    if (isFinishing()) return;
    if (command == CLOSE) {
      finish();
      return;
    }
    String text = data.getString(TEXT);
    cover.setText(text);
    cover.setVisibility(text == null ? View.GONE : View.VISIBLE);
  }

  /** The pages stop at once: what Node clears next isn't written again. */
  @Override
  public void finish() {
    stop();
    super.finish();
  }

  @Override
  protected void onDestroy() {
    stop();
    super.onDestroy();
  }

  void stop() {
    main.removeCallbacksAndMessages(null);
    for (WebView page : pages) {
      stack.removeView(page);
      page.destroy();
    }
    pages.clear();
  }

  @Override
  @SuppressWarnings("deprecation") // still the simplest back handling without AndroidX
  public void onBackPressed() {
    WebView top = top();
    if (top != null && top.canGoBack()) top.goBack();
    else if (pages.size() > 1) close(top);
    else super.onBackPressed();
  }

  WebView top() {
    return pages.isEmpty() ? null : pages.get(pages.size() - 1);
  }

  /** Tell Node the address and the cookies, if either changed. The address is the site's, not a window's it opened. */
  void look() {
    if (isFinishing() || pages.isEmpty()) return;
    String shown = top().getUrl();
    String host = shown == null ? null : Uri.parse(shown).getHost();
    if (host != null) address.setText(host);
    String url = pages.get(0).getUrl();
    String state;
    try {
      JSONObject json = new JSONObject().put("url", url == null ? "" : url);
      if (cookiesOf != null) json.put("cookies", new JSONObject(WebViewStore.cookies(cookiesOf)));
      state = json.toString();
    } catch (JSONException e) {
      return;
    }
    if (state.equals(told)) return;
    told = state;
    Bundle data = new Bundle();
    data.putString(STATE, state);
    events.send(CHANGED, data);
  }

  boolean allowed(Uri uri) {
    return "https".equals(uri.getScheme()) || (local && MainActivity.isLocal(uri));
  }

  WebView newPage() {
    WebView page = new WebView(this);
    WebSettings settings = page.getSettings();
    settings.setJavaScriptEnabled(true);
    settings.setDomStorageEnabled(true);
    settings.setAllowFileAccess(false);
    settings.setAllowContentAccess(false);
    settings.setSupportMultipleWindows(true); // a page may open a window and be answered from it
    page.setWebViewClient(new WebViewClient() {
      // an app's link (intent:, market:, …) is refused: the site stays here
      @Override
      public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        return !allowed(request.getUrl());
      }

      // every new address, the ones a page's script goes to included
      @Override
      public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
        look();
      }
    });
    page.setWebChromeClient(new WebChromeClient() {
      @Override
      public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message result) {
        if (!isUserGesture) return false;
        ((WebView.WebViewTransport) result.obj).setWebView(open(newPage()));
        result.sendToTarget();
        return true;
      }

      @Override
      public void onCloseWindow(WebView window) {
        close(window);
      }
    });
    return page;
  }

  WebView open(WebView page) {
    pages.add(page);
    // under the cover, over the other pages
    stack.addView(page, pages.size() - 1, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    page.requestFocus();
    return page;
  }

  /** A window a page opened, closed; the site itself stays. */
  void close(WebView page) {
    if (pages.indexOf(page) < 1) return;
    pages.remove(page);
    stack.removeView(page);
    page.destroy();
    top().requestFocus();
    look();
  }

  int dp(int n) {
    return (int) (n * getResources().getDisplayMetrics().density);
  }

  @SuppressWarnings("deprecation") // the window insets: see MainActivity
  void buildViews() {
    address = new TextView(this);
    address.setTextSize(15f);
    address.setSingleLine(true);
    address.setGravity(Gravity.CENTER_VERTICAL);
    address.setPadding(dp(16), 0, dp(8), 0);
    TextView quit = new TextView(this);
    quit.setText("✕");
    quit.setTextSize(18f);
    quit.setGravity(Gravity.CENTER);
    quit.setContentDescription(getText(android.R.string.cancel));
    quit.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        finish();
      }
    });
    LinearLayout bar = new LinearLayout(this);
    bar.addView(address, new LinearLayout.LayoutParams(0, dp(48), 1f));
    bar.addView(quit, new LinearLayout.LayoutParams(dp(56), dp(48)));

    TypedValue background = new TypedValue();
    getTheme().resolveAttribute(android.R.attr.colorBackground, background, true);
    cover = new TextView(this);
    cover.setTextSize(16f);
    cover.setGravity(Gravity.CENTER);
    cover.setBackgroundColor(background.data);
    cover.setClickable(true); // nothing reaches the page under it
    cover.setVisibility(View.GONE);
    stack = new FrameLayout(this);
    stack.addView(cover, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
    root.addView(stack, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    // the system bars, and the keyboard (adjustResize in the manifest)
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
