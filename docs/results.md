# Results on a phone

Checked on 2026-11-23.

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

**WebView windows** (`nodeapk.openWebView`, 2026-12-27, same phone): the demo's sign-in to a fake site opens in 0.2 s
in its own process, hands over an HttpOnly cookie, is covered before the site's next page shows (0 of 138 frames of
a recording), and a second sign-in starts with no cookie, on http and on a real https site (chatgpt.com's login
page, nine cookies, partitioned ones included). Not tried: a `__Host-` cookie.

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
