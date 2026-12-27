# How nodeapk works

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
   the [guide](guide.md) (`NODEAPK_DATA` is `files/data`, `NODEAPK_CACHE` is `cache/node`).
3. The app listens on 127.0.0.1 and prints `nodeapk: http://127.0.0.1:PORT/`. The shell loads that URL in a
   WebView; until the page has loaded it shows the app's icon, centred, as Android apps do. Cleartext HTTP is allowed to 127.0.0.1 only (`res/xml/network_security_config.xml`).
4. If Node exits, the WebView is replaced by the exit code and the last 60 lines Node printed (a slow start
   only gets a note: see [results](results.md)). All of Node's output also goes to logcat (`adb logcat -s nodeapk`).
5. Closing the activity stops Node (SIGTERM, then SIGKILL after 1 s).
6. `nodeapk.openWebView` opens `WebViewActivity` in a process of its own (`:webview`): Android gives one WebView
   store per process (`WebView.setDataDirectorySuffix`), so sites never share one with the app's page. The two
   processes talk through a `ResultReceiver` each. Cookies have no change event (`CookieManager`): they're looked at
   10 times a second, and Node is told only of changes. `WebViewStore`, a service in that process, clears the store.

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
