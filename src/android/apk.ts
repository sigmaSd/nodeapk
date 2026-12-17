// Packs an APK: the shell's manifest (filled per app) and resources linked by aapt2, then the dex, Node
// (lib/<abi>/libnode.so), the app's files (assets/app/) and the shell's runtime options
// (assets/nodeapk.json) and preload (assets/nodeapk/preload.mjs) added to the zip, aligned and debug-signed.
//
// The same inputs give the same APK, byte for byte, on any machine (before signing): files are added in a
// fixed order with a fixed time and mode, so a store that builds from source (F-Droid) can check its build
// against the published APK and ship it with the app's own signature.
//
// The manifest is generated and compiled, not binary-patched: aapt2 link on a handful of resources takes
// well under a second (denoapk's finding). Signing uses a debug key generated once in the cache — fine for
// sideloading and `adb install`, not for a store.

import { existsSync } from "node:fs";
import { chmod, cp, mkdir, mkdtemp, readdir, readFile, rm, utimes, writeFile } from "node:fs/promises";
import { dirname, join, relative } from "node:path";
import { cacheDir, run } from "../run.ts";
import { ensureShellDex } from "./shell.ts";
import type { Sdk } from "./sdk.ts";

export interface ApkOptions {
  sdk: Sdk;
  shellDir: string; // shell/: AndroidManifest.xml, res/, java/
  packageName: string; // e.g. dev.nodeapk.demo
  label: string; // the launcher name
  versionName: string;
  versionCode: number;
  /** Node per Android ABI, e.g. { "arm64-v8a": ".../libnode.so" }. */
  node: Record<string, string>;
  appDir: string; // copied to assets/app/
  /** What the shell reads at start (assets/nodeapk.json): the entry, relative to appDir, and the options. */
  runtime: { entry: string } & Record<string, unknown>;
  /** Extra manifest lines (<uses-permission …/>). */
  permissions: readonly string[];
  /** Extra lines inside <application> (the shell's components a permission needs). */
  components?: readonly string[];
  icon?: string; // a PNG, replaces the shell's launcher icon
  /** A release key, or "none" (aligned, unsigned); without one, the debug key in the cache (a different one on every machine). */
  signing?: Signing | "none";
  output: string;
}

/**
 * A release key: a keystore made once (`nodeapk keygen`) and kept, since Android only updates an app with
 * the key it was installed with. The passwords come from the environment (apksigner reads them there, so
 * they are never on a command line): NODEAPK_KEYSTORE_PASSWORD, and NODEAPK_KEY_PASSWORD when the key's
 * own differs (a PKCS12 keystore, keytool's default, has one password for both).
 */
export interface Signing {
  keystore: string;
  alias?: string; // needed only when the keystore holds several keys
}

/** apksigner's key arguments for a release key. */
export function releaseKeyArgs(signing: Signing, env: NodeJS.ProcessEnv = process.env): string[] {
  if (!existsSync(signing.keystore)) throw new Error(`keystore ${signing.keystore} not found`);
  if (!env.NODEAPK_KEYSTORE_PASSWORD) {
    throw new Error("set NODEAPK_KEYSTORE_PASSWORD to the keystore's password (--keystore)");
  }
  return [
    "--ks",
    signing.keystore,
    ...(signing.alias ? ["--ks-key-alias", signing.alias] : []),
    "--ks-pass",
    "env:NODEAPK_KEYSTORE_PASSWORD",
    "--key-pass",
    env.NODEAPK_KEY_PASSWORD ? "env:NODEAPK_KEY_PASSWORD" : "env:NODEAPK_KEYSTORE_PASSWORD",
  ];
}

/**
 * The shell's manifest template with its {{field}}s filled in: `fields` XML-escaped, `raw` (manifest lines
 * nodeapk wrote) as is. An unknown field throws.
 */
export function fillManifest(
  template: string,
  fields: Record<string, string>,
  raw: Record<string, string> = {},
): string {
  return template.replace(/\{\{(\w+)\}\}/g, (_, k: string) => {
    if (k in raw) return raw[k]!;
    if (!(k in fields)) throw new Error(`unknown manifest field {{${k}}}`);
    return xml(fields[k]!);
  });
}

const xml = (s: string) =>
  s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");

/** Build, align and sign the APK at `opts.output`. */
export async function buildApk(opts: ApkOptions): Promise<string> {
  const { sdk } = opts;
  if (!existsSync(join(opts.appDir, opts.runtime.entry))) {
    throw new Error(`entry ${opts.runtime.entry} not found in ${opts.appDir}`);
  }
  if (opts.icon && !(await readFile(opts.icon)).subarray(0, 8).equals(PNG)) {
    throw new Error(`icon ${opts.icon} is not a PNG`);
  }
  const dex = await ensureShellDex(sdk, opts.shellDir);
  await mkdir(cacheDir(), { recursive: true });
  const work = await mkdtemp(join(cacheDir(), "build-"));
  try {
    const fields: Record<string, string> = {
      package: opts.packageName,
      label: opts.label,
      versionName: opts.versionName,
      versionCode: String(opts.versionCode),
    };
    const template = await readFile(join(opts.shellDir, "AndroidManifest.xml"), "utf8");
    const permissions = opts.permissions.map((line) => `    ${line}`).join("\n");
    const components = (opts.components ?? []).map((line) => `        ${line}`).join("\n");
    await writeFile(
      join(work, "AndroidManifest.xml"),
      fillManifest(template, fields, { permissions, components }),
    );

    const res = join(work, "res");
    await cp(join(opts.shellDir, "res"), res, { recursive: true });
    if (opts.icon) await cp(opts.icon, join(res, "mipmap", "ic_launcher.png"));
    const base = join(work, "base.apk");
    await run(sdk.aapt2, ["compile", "--dir", res, "-o", join(work, "res.zip")]);
    await run(sdk.aapt2, [
      "link",
      "-o",
      base,
      "-I",
      sdk.androidJar,
      "--manifest",
      join(work, "AndroidManifest.xml"),
      join(work, "res.zip"),
    ]);

    const stage = join(work, "stage");
    await mkdir(stage);
    await cp(dex, join(stage, "classes.dex"));
    for (const [abi, file] of Object.entries(opts.node)) {
      await mkdir(join(stage, "lib", abi), { recursive: true });
      await cp(file, join(stage, "lib", abi, "libnode.so"));
    }
    await cp(opts.appDir, join(stage, "assets", "app"), { recursive: true });
    await writeFile(join(stage, "assets", "nodeapk.json"), JSON.stringify(opts.runtime));
    // the preload Node loads before the app (the shell writes it out at start: Platform.java)
    await mkdir(join(stage, "assets", "nodeapk"));
    await cp(join(opts.shellDir, "preload.mjs"), join(stage, "assets", "nodeapk", "preload.mjs"));
    await addToZip(base, stage);

    await mkdir(dirname(opts.output), { recursive: true });
    // align first (-p: page-align the .so), then sign: signing preserves alignment, the reverse breaks the signature
    await run(sdk.zipalign, ["-f", "-p", "4", base, opts.output]);
    if (opts.signing === "none") return opts.output;
    const keyArgs = opts.signing
      ? releaseKeyArgs(opts.signing)
      : [
          "--ks",
          await debugKeystore(),
          "--ks-key-alias",
          KEY_ALIAS,
          "--ks-pass",
          `pass:${KEY_PASS}`,
          "--key-pass",
          `pass:${KEY_PASS}`,
        ];
    await run(sdk.apksigner, [
      "sign",
      ...keyArgs,
      "--v2-signing-enabled",
      "true",
      "--v3-signing-enabled",
      "true",
      "--v4-signing-enabled",
      "false",
      // zipalign did it: aligned again, entries get padding the unsigned APK doesn't have, and F-Droid can't put
      // this signature on the APK it builds
      "--alignment-preserved",
      "true",
      opts.output,
    ]);
    return opts.output;
  } finally {
    await rm(work, { recursive: true, force: true });
  }
}

/** 1981-01-01, as aapt2 stamps its own entries: zip's dates start in 1980, and a fixed one keeps builds equal. */
const FIXED_TIME = new Date("1981-01-01T00:00:00Z");

/**
 * Add every file under `dir` to the zip `archive`, the same way on any machine: sorted by path (not in the
 * order the disk lists them), each with a fixed time and mode, no directory entries. -X: no extra fields
 * (they carry times and owners, and fight zipalign); TZ=UTC: zip stores local time.
 */
export async function addToZip(archive: string, dir: string): Promise<void> {
  const files = (await readdir(dir, { recursive: true, withFileTypes: true }))
    .filter((e) => e.isFile())
    .map((e) => relative(dir, join(e.parentPath, e.name)))
    .sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  for (const f of files) {
    await chmod(join(dir, f), 0o644);
    await utimes(join(dir, f), FIXED_TIME, FIXED_TIME);
  }
  await run("zip", ["-q", "-X", "-D", "-@", archive], {
    cwd: dir,
    env: { TZ: "UTC" },
    stdin: files.join("\n") + "\n",
  });
}

const PNG = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
const KEY_ALIAS = "nodeapkdebug";
const KEY_PASS = "android";

async function debugKeystore(): Promise<string> {
  const path = join(cacheDir(), "debug.keystore");
  if (existsSync(path)) return path;
  console.error(`generating a debug signing key in ${path}`);
  await run("keytool", [
    "-genkeypair",
    "-keystore",
    path,
    "-alias",
    KEY_ALIAS,
    "-storepass",
    KEY_PASS,
    "-keypass",
    KEY_PASS,
    "-keyalg",
    "RSA",
    "-keysize",
    "2048",
    "-validity",
    "10950",
    "-dname",
    "CN=nodeapk debug, O=nodeapk",
  ]);
  return path;
}
