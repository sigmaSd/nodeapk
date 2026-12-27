// The demo app: a node:http server following the nodeapk contract (listen on 127.0.0.1, print one ready
// line), serving a page that runs demo/probes.ts and shows what works on the phone.
// Run on the desktop with `node demo/server.ts`; tools/build-demo.ts packs it into an APK.

import http from "node:http";
import type { AddressInfo } from "node:net";
import { runProbes } from "./probes.ts";

const page = `<!doctype html>
<html lang="en">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>nodeapk demo</title>
<style>
  :root { color-scheme: light dark; font-family: system-ui, sans-serif; }
  body { margin: 0; padding: 16px; }
  h1 { font-size: 1.3rem; margin: 0 0 4px; }
  p { margin: 0 0 12px; opacity: .75; }
  li { margin: 0 0 10px; list-style: none; }
  ul { padding: 0; }
  b.ok { color: #2e8b3d; } b.fail { color: #c62828; }
  code { font-size: .8rem; word-break: break-word; }
  button { font-size: 1rem; padding: 8px 16px; }
</style>
<h1>Hello from Node ${process.version} on ${process.platform}/${process.arch}</h1>
<p id="summary">Running probes…</p>
<ul id="list"></ul>
<button id="again">Run again</button>
<button id="signin">Sign in to a site (WebView window)</button>
<p id="signed"></p>
<script type="module">
  const list = document.getElementById("list"), summary = document.getElementById("summary");
  async function run() {
    summary.textContent = "Running probes…"; list.textContent = "";
    const results = await (await fetch("/api/probes")).json();
    for (const r of results) {
      const li = document.createElement("li");
      li.innerHTML = '<b class="' + (r.ok ? "ok" : "fail") + '">' + (r.ok ? "✓" : "✗") + "</b> ";
      li.append(r.name + " (" + r.ms + " ms)", document.createElement("br"));
      const code = document.createElement("code"); code.textContent = r.detail; li.append(code);
      list.append(li);
    }
    const failed = results.filter((r) => !r.ok).length;
    summary.textContent = (results.length - failed) + " of " + results.length + " probes passed";
    console.log("probes: " + JSON.stringify(results));
    // what the WebView offers the page (logged to logcat by the shell)
    const formats = "BarcodeDetector" in window ? await BarcodeDetector.getSupportedFormats() : "none";
    console.log("webview: BarcodeDetector " + JSON.stringify(formats) + ", mediaDevices " + !!navigator.mediaDevices + ", secure " + isSecureContext);
  }
  document.getElementById("again").onclick = run;
  document.getElementById("signin").onclick = async () => {
    document.getElementById("signed").textContent = await (await fetch("/api/signin")).text();
  };
  run();
</script>
`;

/** A site to sign in to, played by this server: a cookie its scripts can't read, then its own app. */
const site = (body: string) => `<!doctype html><meta name="viewport" content="width=device-width">
<body style="font-family:system-ui;text-align:center;padding-top:30vh">${body}`;

/** The shell's side of nodeapk (shell/preload.mjs): absent on the desktop. */
interface WebWindow {
  cover(text: string | null): Promise<void>;
  close(): Promise<void>;
  closed: Promise<void>;
}
interface Shell {
  openWebView(options: {
    url: string;
    cookiesOf?: string;
    onChange?: (state: { url: string; cookies: Record<string, string> }, window: WebWindow) => void;
  }): Promise<WebWindow>;
  clearWebViews(site?: string): Promise<void>;
}
const shell = (globalThis as { nodeapk?: Shell }).nodeapk;

const server = http.createServer(async (req, res) => {
  const html = { "content-type": "text/html; charset=utf-8" };
  if (req.url === "/api/signin") {
    const origin = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    let result: unknown = null;
    try {
      const window = await shell?.openWebView({
        url: `${origin}/site/login`,
        cookiesOf: origin,
        onChange: ({ url, cookies }, window) => {
          console.log(`webview ${new URL(url).pathname} ${Object.keys(cookies).join()}`);
          if (!cookies.session || result) return;
          void window.cover("Signed in, finishing…");
          if (!/\/ws_\w+$/.test(url)) return;
          result = { url, session: cookies.session };
          void window.close();
        },
      });
      await window?.closed;
      await shell?.clearWebViews(origin);
    } catch (e) {
      result = (e as Error).message;
    }
    console.log(`signin ${JSON.stringify(result)}`);
    res.end(JSON.stringify(result));
    return;
  }
  if (req.url === "/site/login") {
    const seen = `${req.headers.cookie ?? "no cookie"}`;
    console.log(`site cookies: ${seen}`);
    res.writeHead(200, html);
    res.end(site(`<p>${seen}</p><a href="/site/in" style="font-size:1.5rem">Sign in</a>`));
    return;
  }
  if (req.url === "/site/in") {
    res.writeHead(303, { location: "/site/app", "set-cookie": "session=s3cret; Path=/; HttpOnly" }).end();
    return;
  }
  if (req.url?.startsWith("/site/app")) {
    res.writeHead(200, html);
    // the workspace comes a moment later, from the page's own script
    res.end(
      site(`<h1 style="background:#f0f">The site's app: not to be seen</h1>
<script>setTimeout(() => history.pushState(null, "", "/site/app/ws_demo1"), 1500)</script>`),
    );
    return;
  }
  if (req.url === "/api/probes") {
    const results = await runProbes();
    for (const r of results) console.log(`probe ${r.ok ? "ok" : "FAIL"} ${r.name}: ${r.detail}`);
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(results));
    return;
  }
  // Checks the shell's error screen: an uncaught exception kills Node, the shell shows its last output
  if (req.url === "/api/crash") {
    res.end("crashing\n");
    setTimeout(() => {
      throw new Error("crash requested through /api/crash");
    }, 100);
    return;
  }
  res.writeHead(200, { "content-type": "text/html; charset=utf-8" }).end(page);
});

server.listen(0, "127.0.0.1", () => {
  const { port } = server.address() as { port: number };
  console.log(`nodeapk: http://127.0.0.1:${port}/`);
});
