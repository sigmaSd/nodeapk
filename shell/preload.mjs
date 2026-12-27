// The nodeapk shell's preload (shell/preload.mjs, shipped in the APK as assets/nodeapk/preload.mjs), loaded
// with --import before the app:
// - Node's c-ares resolver (dns.resolve*) reads /etc/resolv.conf, which Android doesn't have, so it has no
//   servers; the shell passes the network's in NODEAPK_DNS.
// - globalThis.nodeapk: what the app can ask of the shell (shell/java/…/NodeProcess.java has the wire format).
import dns from "node:dns";
import { createInterface } from "node:readline";

const servers = (process.env.NODEAPK_DNS ?? "").split(",").filter(Boolean);
if (servers.length) {
  try {
    dns.setServers(servers);
  } catch {
    /* a server Node can't parse: resolve keeps its defaults */
  }
}

let next = 0;
let lines;
const waiting = new Map();
function call(method, ...args) {
  if (!lines) {
    // answers come on stdin; unref: waiting for one must not keep Node alive on its own
    lines = createInterface({ input: process.stdin });
    process.stdin.unref?.();
    lines.on("line", (line) => {
      let answer;
      try {
        answer = JSON.parse(line);
      } catch {
        return;
      }
      const w = waiting.get(answer.id);
      if (!w) return;
      waiting.delete(answer.id);
      if (answer.error) w.reject(new Error(answer.error));
      else w.resolve(answer.result);
    });
  }
  const id = ++next;
  return new Promise((resolve, reject) => {
    waiting.set(id, { resolve, reject });
    process.stdout.write("nodeapk:call " + JSON.stringify({ id, method, args }) + "\n");
  });
}

let busy = 0;
globalThis.nodeapk = {
  /** Android's folder picker: the chosen folder's path, or null (cancelled, or not a local folder). */
  pickFolder: () => call("pickFolder"),
  /** Hands `text` to another app, Android's own sheet asking which; settled once that sheet is shown. */
  share: async (text) => {
    await call("share", String(text));
  },
  /**
   * Busy: the app keeps running in the background, a notification saying `text`, until the function this
   * returns is called (the "background" permission). Counted: the notification goes with the last one.
   */
  busy: (text) => {
    if (++busy === 1) call("busy", String(text)).catch(() => {});
    let done = false;
    return () => {
      if (done) return;
      done = true;
      if (--busy === 0) call("busy", null).catch(() => {});
    };
  },
};
