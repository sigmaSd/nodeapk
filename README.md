# nodeapk

Package a Node app that serves its own UI as an Android APK: Node runs on the phone as a separate process,
and a WebView shows its local server ("Electron for Android", minus Electron).

```bash
npx @sigmasd/nodeapk build ~/my-app --install
```

Or install it once (`npm install -g @sigmasd/nodeapk`) and run `nodeapk build`. (npm refused the plain name
`nodeapk` as too close to an existing `node-apk`.)

Node for Android itself comes from [node-android](https://github.com/sigmaSd/node-android), which builds every
Node 24 release. Milestone 1 (proving the model on a real phone) is done: the results are below. Tandem is
the first real app.

## Use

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
  `/storage/emulated/0/…`.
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
- `const done = nodeapk.busy("Answering…")`: keeps the app running in the background, the notification
  saying that, until `done()` (needs `background`). Counted: the notification goes when the last one is done.

## Results (2026-11-23)

**The model works.** On a Xiaomi 2409BRN2CA (Android 16, arm64), the demo APK starts Node 24.22.3 from the
native library folder, Node prints its ready line, the WebView shows the page, and all 17 probes pass
(`dns.resolve4` since the shell passes the DNS servers).

**Tandem runs too**: `nodeapk build ~/dev/tandem` (an Android entry in its `shell/android/main.ts`), window
up in 1.6 s, All files access granted from the page the shell opens. "Browse…" opens Android's folder picker
(`nodeapk.pickFolder()`), and the phone paired with the desktop by scanning the QR code it shows. Not yet
tried: an actual sync.

| Probe | Result |
| --- | --- |
| `node:sqlite` | ✓ SQLite 3.54.1, database in `NODEAPK_DATA`, persists across launches |
| `crypto` X25519 (`diffieHellman`) | ✓ (OpenSSL 3.5.9) |
| WebCrypto X25519 `deriveBits`, Ed25519 sign/verify | ✓ |
| `crypto.scrypt` N=2^15 r=8 | ✓ ~200 ms (desktop: 73 ms; OpenSSL is built without assembly) |
| `os.networkInterfaces()` | ✓ `wlan0` IPv4/IPv6, `lo`; MAC addresses are all zeros (Android hides them) |
| `node:dgram` broadcast | ✓ sent to 255.255.255.255 and the subnet broadcast, received back (no multicast lock needed for this) |
| `fs.watch` | ✓ events within the app's folders |
| `dns.lookup` | ✓ (the system resolver) |
| `dns.resolve4` (c-ares) | ✓ once the shell passes the network's DNS servers; without them `ECONNREFUSED` (no `/etc/resolv.conf`, so c-ares tries 127.0.0.1) |
| `fetch` over HTTPS | ✓ (Node's bundled CA certificates) |
| `child_process` | ✓ `/system/bin/sh` runs, as the app's uid |
| `worker_threads` | ✓ |
| `Intl` (full ICU) | ✓ ICU 78.3, all locales, the phone's time zone |
| `zlib` gzip/brotli | ✓ |
| `os` | ✓ memory, `homedir`, `tmpdir`, `loadavg`, uid; `os.cpus()` returns `[]` (`/proc/stat` is closed to apps) |
| TypeScript entry | ✓ the demo runs `server.ts` as is (type stripping) |

Lifecycle, checked on the phone:

- **Start**: 0.77 s from launch to page when the app's files are already copied, 1.0–1.4 s on the first
  launch after an install. Bare `node -e 0` takes 0.25 s; type-stripping a `.ts` file adds ~0.2 s; the rest
  is loading built-in modules, compiled at startup (a cross-build has no startup snapshot or code cache).
- **Back**: the activity sends SIGTERM; Node exits (143) within ~60 ms and is gone from `ps`.
- **Force-stop**: the app process and Node both disappear.
- **Node crashes**: the app shows "Node exited with code 1." and Node's last output, scrolled to the
  stack trace (`/api/crash` in the demo, called through `adb forward`).
- **Memory**: Node's RSS is ~90 MiB with the demo loaded.
- **APK**: 34 MB (Node is 93 MB uncompressed; the Java shell's dex is 31 KB).

What this means for the design:

- **In the background, Node is frozen with the app.** Node lives in the app's cgroup, so Android's
  cached-app freezer, and on this phone Xiaomi's GreezeManager (seen freezing the app's uid 1.4 s after it
  went to the background), suspend it too. An app that must keep serving or syncing in the background needs
  the optional foreground service. A server that only serves its own window is fine: it resumes with it.
- **Timeouts can't count wall time.** The shell first treated "no ready line within 30 s" as fatal; the timer
  ran out during a freeze and the page never loaded. It now only shows a note, and a late ready line still
  loads the page.
- **`dns.resolve*()` needs servers**: c-ares has none on Android. The shell now passes the network's
  (`LinkProperties.getDnsServers()`) and a preload applies them; they're read once, at start.
- **Startup**: a bundled `.js` entry avoids the type-stripping cost; a startup snapshot (generated on a
  device or under emulation) would cut the rest, a node-android improvement.
- Not tested yet: x64 (the emulator segfaults on this machine), `node:dgram` multicast, a non-English
  phone (`LANG` → `Intl`).

## How it works

```
APK
├── classes.dex               the Java shell (shell/java/), ~31 KB
├── lib/arm64-v8a/libnode.so  Node 24, a normal PIE executable named like a library
├── assets/app/               the app's entry and files, at their project paths
├── assets/nodeapk.json       the entry and the shell's options (multicast lock, all files)
├── assets/nodeapk/preload.mjs  loaded before the app (shell/preload.mjs): DNS, globalThis.nodeapk
└── res/, AndroidManifest.xml
```

1. Android 10+ won't execute files from an app's data folder, but the native library folder is executable.
   The package manager only extracts `lib*.so` files there, and only with `android:extractNativeLibs="true"`.
   So Node ships as `lib/<abi>/libnode.so` and runs from `applicationInfo.nativeLibraryDir`.
2. On start, the shell copies `assets/app/` to `files/app/` (once per APK install or update) and starts
   `libnode.so --import <preload> files/app/<entry>` in `files/app/`, with the environment described in
   Use (`NODEAPK_DATA` is `files/data`, `NODEAPK_CACHE` is `cache/node`).
3. The app listens on 127.0.0.1 and prints `nodeapk: http://127.0.0.1:PORT/`. The shell loads that URL in a
   WebView; until the page has loaded it shows the app's icon, centred, as Android apps do. Cleartext HTTP is allowed to 127.0.0.1 only (`res/xml/network_security_config.xml`).
4. If Node exits, the WebView is replaced by the exit code and the last 60 lines Node printed (a slow start
   only gets a note: see Results). All of Node's output also goes to logcat (`adb logcat -s nodeapk`).
5. Closing the activity stops Node (SIGTERM, then SIGKILL after 1 s).

## Layout

```
shell/                      the Java shell: AndroidManifest.xml (template), java/, res/, preload.mjs
src/cli.ts, build.ts         `nodeapk build`; config.ts reads the package.json block
src/android/                SDK bootstrap, javac + d8 → dex (cached), Node from node-android (cached),
                            aapt2 + zip + zipalign + apksigner
demo/                       the demo app (its own package.json): server.ts and probes.ts
```

## Node for Android

Node itself is built in its own repository, [sigmaSd/node-android](https://github.com/sigmaSd/node-android):
a GitHub workflow builds every new Node 24 release for arm64 and x64 and publishes it there. nodeapk
downloads the pinned release (`src/android/runtime.ts`) and checks its SHA-256.

## Working on nodeapk

The demo APK (downloads the SDK build tools and Node into `~/.cache/nodeapk` on first use; compiling the
shell needs a JDK, 17 or newer):

```bash
node src/cli.ts build demo            # → demo/dist/dev.nodeapk.demo.apk
node src/cli.ts build demo --install  # and adb install + start it
node src/cli.ts build demo --runtime ../node-android/out/node-v24.22.3-android-arm64.tar.xz   # a local Node build
```

`npm pack` (and publishing) runs `prepack`: `vp pack` bundles the CLI into `dist/cli.mjs` (Node won't strip
types inside `node_modules`), and `tools/prebuild-dex.ts` compiles the shell into `shell/classes.dex`, shipped
with the key of its sources, so users never need a JDK. From the checkout, `node src/cli.ts` compiles the
shell itself when its sources change (javac and build-tools' d8: no Kotlin, no library, nothing downloaded,
so a store like F-Droid builds it with what its image has).

## Releasing

GitHub publishes to npm (`.github/workflows/publish.yml`, npm's trusted publishing: no token, no 2FA prompt,
with provenance): bump `version` in package.json, commit, then

```bash
git tag v0.1.1 && git push origin master v0.1.1
```

The workflow checks the tag matches package.json, runs `vp check` and `vp test`, and publishes.

npm's side of it is a trusted-publisher entry for the package (`npm trust list @sigmasd/nodeapk`). Its
repository must match GitHub's spelling exactly, `sigmaSd/nodeapk`: an entry made as `sigmasd/nodeapk`
fails with "OIDC token exchange error - package not found". To make it:
`npm trust github @sigmasd/nodeapk --file publish.yml --repo sigmaSd/nodeapk --allow-publish`.
