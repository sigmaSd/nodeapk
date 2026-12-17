# nodeapk

Package a Node app that serves its own UI as an Android APK: Node runs on the phone, and a WebView shows its
local server ("Electron for Android", minus Electron).

## Get it

```bash
npx @sigmasd/nodeapk build ~/my-app --install
```

Or `npm install -g @sigmasd/nodeapk`, then `nodeapk build`. Needs Node 24.11+, a JDK (17+), `zip`, `unzip`,
`tar`, and `adb` for `--install`. The first build downloads Android's build tools and Node for Android
(~250 MB) into `~/.cache/nodeapk`; later builds take seconds.

In the app's package.json:

```jsonc
"nodeapk": {
  "id": "dev.example.app",       // Android package name
  "entry": "dist/android.mjs",   // the file Node runs
  "files": ["app/ui/dist"]       // shipped too
}
```

The app listens on 127.0.0.1 and prints `nodeapk: http://127.0.0.1:PORT/` once ready. The [guide](https://github.com/sigmaSd/nodeapk/blob/master/docs/guide.md)
has every option, the app contract, permissions and signing.

## Features

- Node 24 on the phone, from [node-android](https://github.com/sigmaSd/node-android), with no Android Studio
- Release builds signed with your own key (`nodeapk keygen`), and `--dev` builds beside them
- Reproducible: a store like F-Droid can check its build against your APK
- Optional permissions: multicast, all files, camera, microphone, running in the background
- Asks Android for a folder (`nodeapk.pickFolder()`), follows the phone's dark mode and language

## Build

```bash
node src/cli.ts build demo --install
```

See [working on nodeapk](https://github.com/sigmaSd/nodeapk/blob/master/docs/contributing.md), [how it works](https://github.com/sigmaSd/nodeapk/blob/master/docs/internals.md) and the
[results on a phone](https://github.com/sigmaSd/nodeapk/blob/master/docs/results.md).

## License

MIT
