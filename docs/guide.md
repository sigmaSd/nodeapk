# Using nodeapk

In the app's package.json:

```jsonc
"nodeapk": {
  "id": "dev.example.app",             // Android package name (required)
  "name": "Example",                   // launcher name (default: productName, then name)
  "icon": "app/icon.png",              // a PNG (default: nodeapk's)
  "entry": "dist/android.mjs",         // the file Node runs
  "files": ["app/ui/dist"],            // shipped too, at the same paths relative to the project
  "permissions": ["multicast", "all-files"],  // optional
  "versionCode": 10203                 // optional: Android's versionCode (default: from version, 1.2.3 → 10203)
}
```

```bash
npx @sigmasd/nodeapk build [dir] [--install] [--serial <device>] [--out <file.apk>] [--runtime <node-android archive>] [--unsigned]
```

The APK goes to `<dir>/dist/<id>.apk`. Needs Node 24.11+, a JDK (17+), `zip`, `unzip` and `tar`, and `adb`
for `--install`. The first build downloads the Android SDK's build tools and Node for Android (~250 MB, a few
minutes) into `~/.cache/nodeapk`; later builds take seconds. An `$ANDROID_HOME` with build-tools 35.0.0 and
platform android-35 is used instead when there is one.

**Signing.** Android installs an update only if it is signed with the same key as the installed app. By
default APKs get a debug key made in that cache: fine for your own phone, but another machine (or CI) has
another key, and Android refuses to update over it. To release an app, make a key once and keep it:

```bash
npx @sigmasd/nodeapk keygen myapp.keystore --name "My App"   # keytool asks for a password
NODEAPK_KEYSTORE_PASSWORD=… npx @sigmasd/nodeapk build --keystore myapp.keystore
```

Back up the keystore and its password: losing either means users must uninstall to get updates. In CI, keep
the keystore (base64) and the password as secrets. `--key-alias` picks a key when the keystore has several;
`NODEAPK_KEY_PASSWORD` is the key's own password when it differs from the keystore's.

**Development builds.** `--dev` builds another app beside the release one: `<id>.dev`, named "<name> Dev",
with the `devIcon` of the `nodeapk` block (nodeapk's own icon without one), so the two never look alike on the
phone. Signed with the debug key, for the phone in hand: `npx @sigmasd/nodeapk build --dev --install`.

**Reproducible.** The same sources, Node and build tools give the same APK byte for byte on any machine
(before signing): a store that builds from source, like F-Droid, can check its build against your published
APK and ship it with your signature. `--unsigned` leaves the APK unsigned for that. Build the shell from the
same nodeapk sources on both sides (a git checkout compiles it; the npm package ships it prebuilt), and give
both the same Node (`--runtime`). `nodeapk fetch` downloads beforehand what a build would (the SDK unless
`$ANDROID_HOME` has it, Node unless `--runtime` is given), so that the build needs no network.

The app follows the phone's dark mode (the WebView reports it as `prefers-color-scheme`), as it is when the
app starts.

**The app contract**: listen on 127.0.0.1 (any port), print one line `nodeapk: http://127.0.0.1:PORT/…` on
stdout once ready (a path and query may follow: Tandem passes its secret), keep data in `NODEAPK_DATA` and
caches in `NODEAPK_CACHE`, no native `.node` addons (the build refuses them). Everything shipped keeps its
project-relative path, so an entry that finds its files with `import.meta.dirname` finds them on the phone.

The shell also sets `HOME`, `TMPDIR`, `NODEAPK_VERSION` (the app's version), `NODEAPK_PACKAGE`, `LANG` (the
phone's language, which `Intl` follows) and `NODEAPK_DNS` (the network's DNS servers, applied with
`dns.setServers()` by a preload so that `dns.resolve*()` works) and `NODEAPK_DEVICE_NAME` (the phone's name
from its settings, else maker and model: `os.hostname()` is always `localhost` on Android). Permissions:

- `multicast`: the shell holds a Wi-Fi multicast lock while the app is open (broadcast and multicast
  discovery).
- `all-files`: the shell opens Android's "All files access" page on first start, so the app can use
  `/storage/emulated/0/…`. The user can refuse, or take it back later: Android then hides the files of other
  apps without an error, as if they were deleted. Check `nodeapk.hasAllFiles()` before believing a list.
- `camera`: the page may use the camera (`getUserMedia`); Android asks the user the first time. The WebView
  also has `BarcodeDetector` with `qr_code` (seen on Android 16), so reading QR codes needs no library:
  Tandem pairs this way.
- `microphone`: the page may record sound (`getUserMedia` with audio, `MediaRecorder`); Android asks the user
  the first time.
- `background`: the app keeps running when it leaves the screen, while Node says it's busy
  (`nodeapk.busy`, below): a quiet notification shows meanwhile. Otherwise Android, and Xiaomi's freezer
  within seconds, freeze the app, Node and its connections included.

**Asking the shell**: the preload also defines `globalThis.nodeapk` (a request line on stdout, the answer on
Node's stdin):

- `await nodeapk.pickFolder()`: Android's folder picker; the chosen folder as a path
  (`/storage/emulated/0/Documents/X`, an SD card's `/storage/1A2B-3C4D/…`), or `null` if cancelled or not a
  local folder. Reading it needs `all-files`.
- `await nodeapk.hasAllFiles()`: whether the app has "All files access" right now.
- `await nodeapk.askAllFiles()`: opens Android's page for it; once the user is back, whether the app has it.
- `await nodeapk.openWebView({ url })`: a site in a window of the app, over its page, with the address shown and a
  button to close it. For instance, to let the user sign in to a site the server uses in their name:

  ```js
  const window = await nodeapk.openWebView({
    url: "https://example.com/login",
    cookiesOf: "https://example.com", // optional: a site whose cookies onChange is told
    onChange: ({ url, cookies }, window) => {
      if (cookies.session) window.close(); // HttpOnly cookies are there too
    },
  });
  await window.cover("Finishing…"); // hide the page behind a text; null shows it again
  await window.closed; // by window.close() or by the user
  ```

  Links stay in the window (https only), and pages get no permission, file or download. Its cookies and storage are
  apart from the app's page, and kept while the app is open: `await nodeapk.clearWebViews()` removes them sooner,
  `clearWebViews("https://example.com")` one site's. The WebView doesn't hide what it is, so a site may refuse
  it. One window at a time.
- `await nodeapk.share("Some text")`: Android's share sheet, for the user to choose the app the text goes to.
- `const done = nodeapk.busy("Answering…")`: keeps the app running in the background, the notification
  saying that, until `done()` (needs `background`). Counted: the notification goes when the last one is done.

**The Back button** goes back in the page's history, then leaves the app. A page that changes screens without
changing its address handles it itself:

```js
window.addEventListener("nodeapkback", (event) => {
  if (closeTheOpenScreen()) event.preventDefault(); // otherwise: history, then out of the app
});
```
