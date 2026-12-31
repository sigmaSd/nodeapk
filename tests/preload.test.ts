// The shell's preload (shell/preload.mjs) as the app sees it: what it asks of the shell, on stdout, and the answer
// on stdin. The shell's side is Java, tried on a phone with the demo.

import { spawn } from "node:child_process";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";
import { expect, test } from "vite-plus/test";

const preload = new URL("../shell/preload.mjs", import.meta.url).href;

/** Runs `code` with the preload; `shell` gives the lines it answers each call with. Both the calls and the output. */
async function run(code: string, shell: (method: string, id: number) => object[]) {
  const node = spawn(process.execPath, ["--import", preload, "--input-type=module", "-e", code], {
    cwd: fileURLToPath(new URL("..", import.meta.url)),
    stdio: ["pipe", "pipe", "inherit"],
  });
  const calls: { method: string; args: unknown[] }[] = [];
  const output: string[] = [];
  for await (const line of createInterface({ input: node.stdout })) {
    if (!line.startsWith("nodeapk:call ")) {
      output.push(line);
      continue;
    }
    const { id, method, args } = JSON.parse(line.slice("nodeapk:call ".length)) as {
      id: number;
      method: string;
      args: unknown[];
    };
    calls.push({ method, args });
    for (const answer of shell(method, id)) node.stdin.write(`${JSON.stringify(answer)}\n`);
  }
  return { calls, output };
}

// a timer keeps Node alive: waiting for the shell doesn't
const alive = (code: string) => `const t = setTimeout(() => {}, 5000); ${code}; clearTimeout(t);`;

test("openWebView: told of each change, covers and closes the window, then clears the site", async () => {
  const site = "https://a.example";
  const changed = (path: string, cookies: object) => ({
    event: "webViewChanged",
    data: { url: site + path, cookies },
  });
  const { calls, output } = await run(
    alive(`
      const w = await nodeapk.openWebView({ url: "${site}/login", cookiesOf: "${site}", onChange: ({ url, cookies }, w) => {
        console.log(url, JSON.stringify(cookies));
        if (cookies.s) { w.cover("Wait"); w.close(); }
      } });
      await w.closed;
      await nodeapk.clearWebViews("${site}")`),
    (method, id) => {
      const ok = { id, result: null };
      if (method === "openWebView") return [ok, changed("/login", {}), changed("/home", { s: "x" })];
      return method === "closeWebView" ? [ok, { event: "webViewClosed", data: null }] : [ok];
    },
  );
  expect(output).toStrictEqual([`${site}/login {}`, `${site}/home {"s":"x"}`]);
  expect(calls).toStrictEqual([
    { method: "openWebView", args: [`${site}/login`, site] },
    { method: "coverWebView", args: ["Wait"] },
    { method: "closeWebView", args: [] },
    { method: "clearWebViews", args: [site] },
  ]);
});

test("openWebView: the shell's refusal is an error, and an event with no window is ignored", async () => {
  const { output } = await run(
    alive(`console.log(await nodeapk.openWebView({ url: "https://a.example/" }).catch((e) => e.message))`),
    (_method, id) => [
      { event: "webViewClosed", data: null },
      { id, error: "a WebView window is already open" },
    ],
  );
  expect(output).toStrictEqual(["a WebView window is already open"]);
});

test("all files: asked for only when missing, and each answer is the shell's", async () => {
  const { calls, output } = await run(
    alive(`if (!(await nodeapk.hasAllFiles())) console.log(await nodeapk.askAllFiles())`),
    (method, id) => [{ id, result: method === "askAllFiles" }],
  );
  expect(output).toStrictEqual(["true"]);
  expect(calls.map((c) => c.method)).toStrictEqual(["hasAllFiles", "askAllFiles"]);
});
