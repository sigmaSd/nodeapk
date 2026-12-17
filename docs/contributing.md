# Working on nodeapk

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
