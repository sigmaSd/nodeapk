// Compiles the Java shell (shell/java/) to classes.dex: javac against android.jar (java.* from it too, as on
// the device), then d8 from build-tools. Nothing else: no Kotlin, no library, nothing downloaded, so F-Droid
// builds it with its image's JDK. The dex is cached under a hash of the sources:
// editing the shell rebuilds it, nothing else does.
//
// The same dex from any JDK, so that a store's build matches the developer's: javac's own names change between
// versions (lambdas' numbers, the accessors an inner class needs to reach a private member), so the shell
// has no lambdas, and what its inner classes use isn't private. Checked: JDK 21 (F-Droid's image) and 25.

import { createHash } from "node:crypto";
import { existsSync } from "node:fs";
import { mkdir, readdir, readFile, rm } from "node:fs/promises";
import { delimiter, dirname, join } from "node:path";
import { cacheDir, run } from "../run.ts";
import type { Sdk } from "./sdk.ts";

/** The lowest Android the shell runs on (Node is built for API 28, node-android's build.sh). */
export const MIN_SDK = 28;
/**
 * The language level: Java 8 is the newest javac compiles against android.jar's java.* (-bootclasspath), as
 * on the device, instead of the JDK's own.
 */
const JAVA = "8";

async function sources(dir: string): Promise<string[]> {
  const entries = await readdir(dir, { recursive: true, withFileTypes: true });
  return entries
    .filter((e) => e.isFile() && e.name.endsWith(".java"))
    .map((e) => join(e.parentPath, e.name))
    .sort();
}

/** What the shell's dex is built from: a hash of its sources and the compilers' settings (16 hex digits). */
export async function shellKey(shellDir: string): Promise<{ key: string; files: string[] }> {
  const files = await sources(join(shellDir, "java"));
  if (!files.length) throw new Error(`no Java sources in ${shellDir}/java`);
  const hash = createHash("sha256").update(`java ${JAVA} min ${MIN_SDK}\n`);
  for (const f of files) hash.update(f.slice(shellDir.length)).update(await readFile(f));
  return { key: hash.digest("hex").slice(0, 16), files };
}

/**
 * The shell's classes.dex: the one shipped in the npm package (shell/classes.dex, built by
 * tools/prebuild-dex.ts) when it matches the sources, else compiled once into the cache.
 */
export async function ensureShellDex(sdk: Sdk, shellDir: string): Promise<string> {
  const { key, files } = await shellKey(shellDir);
  const shipped = join(shellDir, "classes.dex");
  const shippedKey = await readFile(`${shipped}.key`, "utf8").catch(() => "");
  if (shippedKey.trim() === key && existsSync(shipped)) return shipped;
  const out = join(cacheDir(), "dex", key);
  const dex = join(out, "classes.dex");
  if (existsSync(dex)) return dex;

  console.error(`compiling the shell (${files.length} Java files)`);
  const classes = join(out, "classes");
  await rm(classes, { recursive: true, force: true });
  await mkdir(classes, { recursive: true });
  // -bootclasspath: java.* comes from android.jar, as on the device, not from the JDK compiling it; and
  // build-tools' core-lambda-stubs.jar, which has what lambdas compile to (d8 then desugars them)
  const stubs = join(dirname(sdk.d8), "core-lambda-stubs.jar");
  await run("javac", [
    "-bootclasspath",
    [sdk.androidJar, stubs].join(delimiter),
    "-source",
    JAVA,
    "-target",
    JAVA,
    "-encoding",
    "UTF-8",
    "-nowarn",
    "-Xlint:-options",
    "-d",
    classes,
    ...files,
  ]);
  const compiled = (await readdir(classes, { recursive: true, withFileTypes: true }))
    .filter((e) => e.isFile() && e.name.endsWith(".class"))
    .map((e) => join(e.parentPath, e.name))
    .sort(); // the same order everywhere: the same dex
  await run(sdk.d8, [
    "--release",
    "--min-api",
    String(MIN_SDK),
    "--lib",
    sdk.androidJar,
    "--output",
    out,
    ...compiled,
  ]);
  await rm(classes, { recursive: true });
  if (!existsSync(dex)) throw new Error(`d8 produced no ${dex}`);
  return dex;
}
