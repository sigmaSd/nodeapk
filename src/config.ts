// An app's nodeapk settings: the `nodeapk` block of its package.json, checked and completed with defaults.
//
//   "nodeapk": {
//     "id": "dev.example.app",           Android package name (required)
//     "name": "Example",                 launcher name (default: productName, then name)
//     "icon": "app/icon.png",            launcher icon, a PNG (default: nodeapk's)
//     "entry": "dist/android.mjs",       the file Node runs, ideally one bundled file
//     "files": ["app/ui/dist"],          shipped too, at the same paths relative to the project
//     "permissions": ["multicast"],      optional: "multicast", "all-files", "camera", "microphone",
//                                        "background"
//     "versionCode": 10203               optional: Android's versionCode (default: from version, below)
//     "devIcon": "app/icon-dev.png"      optional: the launcher icon of `--dev` builds (default: nodeapk's)
//   }
//
// Everything is shipped at its path relative to the project, so an entry that finds its files with
// import.meta.dirname finds them on the phone too.

import { readFile } from "node:fs/promises";
import { isAbsolute, join, normalize } from "node:path";

/** What an app may ask for beyond the network: the manifest lines each adds (the shell does the rest). */
export const PERMISSIONS = {
  // receive broadcasts and multicast reliably: the shell holds a Wi-Fi multicast lock while the app is open
  multicast: ['<uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />'],
  // read and write the shared storage (/storage/emulated/0/…): the shell asks once for "All files access"
  // (Android 11+), or for the storage permission before that
  "all-files": [
    '<uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />',
    '<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="29" />',
  ],
  // the page may use the camera (getUserMedia): Android asks the user the first time the page wants it
  camera: [
    '<uses-permission android:name="android.permission.CAMERA" />',
    '<uses-feature android:name="android.hardware.camera.any" android:required="false" />',
  ],
  // the page may record sound (getUserMedia, MediaRecorder): Android asks the user the first time it wants to
  microphone: [
    '<uses-permission android:name="android.permission.RECORD_AUDIO" />',
    '<uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />',
    '<uses-feature android:name="android.hardware.microphone" android:required="false" />',
  ],
  // keep working while the app is in the background, as long as Node says it's busy (nodeapk.busy): the shell
  // shows a notification meanwhile (a foreground service), so that Android and vendor freezers (Xiaomi's
  // GreezeManager) leave the app running; Android 13+ asks once to show notifications
  background: [
    '<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />',
    '<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />',
    '<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />',
  ],
} as const;
/** What a permission adds inside <application> (the shell's components it needs). */
export const COMPONENTS: Partial<Record<keyof typeof PERMISSIONS, readonly string[]>> = {
  background: [
    '<service android:name="dev.nodeapk.shell.BusyService" android:exported="false" android:foregroundServiceType="dataSync" />',
  ],
};
export type Permission = keyof typeof PERMISSIONS;

export interface AppConfig {
  dir: string;
  id: string;
  name: string;
  version: string;
  versionCode: number;
  icon?: string; // absolute
  devIcon?: string; // absolute
  entry: string; // relative to dir
  files: string[]; // relative to dir
  permissions: Permission[];
}

const ID = /^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$/;

/** A project-relative path that stays inside the project. */
function inside(field: string, value: unknown): string {
  if (typeof value !== "string" || !value) throw new Error(`nodeapk.${field} must be a path`);
  const path = normalize(value).replace(/\/+$/, "");
  if (isAbsolute(path) || path === ".." || path.startsWith("../")) {
    throw new Error(`nodeapk.${field}: ${value} is outside the project`);
  }
  return path;
}

/** Android's versionCode from a semver version: 1.2.3 → 10203 (each part below 100). */
export function versionCode(version: string): number {
  const m = /^(\d+)\.(\d+)\.(\d+)/.exec(version);
  if (!m) throw new Error(`version ${version} is not x.y.z`);
  const [major, minor, patch] = [Number(m[1]), Number(m[2]), Number(m[3])];
  if (minor > 99 || patch > 99) throw new Error(`version ${version}: minor and patch must be below 100`);
  return Math.max(1, major * 10000 + minor * 100 + patch);
}

/** The settings from a parsed package.json in `dir`; throws with what to fix. */
export function parseConfig(dir: string, pkg: Record<string, unknown>): AppConfig {
  const block = pkg.nodeapk as Record<string, unknown> | undefined;
  if (!block || typeof block !== "object") throw new Error(`${dir}/package.json has no "nodeapk" block`);
  const id = block.id;
  if (typeof id !== "string" || !ID.test(id)) {
    throw new Error(
      `nodeapk.id must be an Android package name like "dev.example.app" (got ${JSON.stringify(id)})`,
    );
  }
  const name = block.name ?? pkg.productName ?? pkg.name;
  if (typeof name !== "string" || !name) throw new Error("nodeapk.name (or package.json name) is missing");
  const version = typeof pkg.version === "string" ? pkg.version : "0.0.0";
  const files = block.files ?? [];
  if (!Array.isArray(files)) throw new Error("nodeapk.files must be a list of paths");
  const permissions = block.permissions ?? [];
  if (!Array.isArray(permissions)) throw new Error("nodeapk.permissions must be a list");
  for (const p of permissions) {
    if (!(p in PERMISSIONS)) {
      throw new Error(`nodeapk.permissions: unknown "${p}" (known: ${Object.keys(PERMISSIONS).join(", ")})`);
    }
  }
  // written out for a store that reads it from the sources (F-Droid can't compute it from the version)
  const code = block.versionCode ?? versionCode(version);
  if (!Number.isSafeInteger(code) || (code as number) < 1) {
    throw new Error(`nodeapk.versionCode must be a whole number from 1 (got ${JSON.stringify(code)})`);
  }
  return {
    dir,
    id,
    name,
    version,
    versionCode: code as number,
    icon: block.icon === undefined ? undefined : join(dir, inside("icon", block.icon)),
    devIcon: block.devIcon === undefined ? undefined : join(dir, inside("devIcon", block.devIcon)),
    entry: inside("entry", block.entry),
    files: files.map((f, i) => inside(`files[${i}]`, f)),
    permissions: permissions as Permission[],
  };
}

/** Read `dir`/package.json's settings. */
export async function readConfig(dir: string): Promise<AppConfig> {
  const pkg = JSON.parse(await readFile(join(dir, "package.json"), "utf8")) as Record<string, unknown>;
  return parseConfig(dir, pkg);
}

/**
 * The app's development build (`--dev`): another app on the phone, beside the release one (`<id>.dev`, "<name>
 * Dev", a "-dev" version), with its own icon, so that the two are never mistaken for each other: the project's
 * `devIcon`, else nodeapk's own. A release key can't sign it: it is for the phone in hand.
 */
export function devBuild(app: AppConfig): AppConfig {
  return {
    ...app,
    id: `${app.id}.dev`,
    name: `${app.name} Dev`,
    version: `${app.version}-dev`,
    icon: app.devIcon,
  };
}
