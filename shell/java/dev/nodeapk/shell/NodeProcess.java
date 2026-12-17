// Starts the app's Node server as a child process and reports what it does.
//
// Node ships in the APK as lib/<abi>/libnode.so: Android 10+ refuses to execute files from an app's data
// folder (W^X, SELinux), but the native library folder is executable, and the package manager only
// extracts files named lib*.so there (with android:extractNativeLibs="true"). It is a normal PIE executable
// despite the name.
//
// The app contract: the server listens on 127.0.0.1 and prints one ready line on stdout,
// `nodeapk: http://127.0.0.1:PORT/`. Everything else on stdout/stderr goes to logcat (tag "nodeapk") and
// into a small ring buffer, shown if Node exits. MainActivity owns the lifecycle.
//
// Calls from Node to the shell (globalThis.nodeapk, defined by the preload in Platform.java) travel the same
// pipes: a `nodeapk:call {"id":1,"method":"pickFolder","args":[]}` line on stdout, answered with
// `{"id":1,"result":…}` (or "error") on Node's stdin.
package dev.nodeapk.shell;

import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A call from Node: its id (to answer), the method and its arguments. */
final class Call {
  final long id;
  final String method;
  final JSONArray args;

  Call(long id, String method, JSONArray args) {
    this.id = id;
    this.method = method;
    this.args = args;
  }
}

/** The ready line a nodeapk app prints once its server listens, and the calls it makes. */
final class ReadyLine {
  private ReadyLine() {}

  private static final Pattern PATTERN = Pattern.compile("^nodeapk: (http://127\\.0\\.0\\.1:\\d{1,5}/\\S*)\\s*$");
  private static final String CALL = "nodeapk:call ";

  /** The URL announced by `line`, or null when it is any other output. */
  static String parse(String line) {
    Matcher m = PATTERN.matcher(line);
    return m.matches() ? m.group(1) : null;
  }

  /** The call on `line`, or null when it is any other output. */
  static Call call(String line) {
    if (!line.startsWith(CALL)) return null;
    try {
      JSONObject json = new JSONObject(line.substring(CALL.length()));
      JSONArray args = json.optJSONArray("args");
      return new Call(json.getLong("id"), json.getString("method"), args != null ? args : new JSONArray());
    } catch (JSONException e) {
      return null;
    }
  }
}

final class NodeProcess {
  static final String TAG = "nodeapk";
  private static final int TAIL_LINES = 60;

  interface Listener {
    void onReady(String url);

    void onCall(Call call);

    void onExit(int code, String output);
  }

  private final File node;
  private final List<String> nodeArgs;
  private final File entry;
  private final File cwd;
  private final Map<String, String> env;
  private final Listener listener;
  private final ArrayDeque<String> tail = new ArrayDeque<>();
  private Process process;
  private volatile boolean stopping = false;

  NodeProcess(File node, List<String> nodeArgs, File entry, File cwd, Map<String, String> env, Listener listener) {
    this.node = node;
    this.nodeArgs = nodeArgs;
    this.entry = entry;
    this.cwd = cwd;
    this.env = env;
    this.listener = listener;
  }

  void start() throws IOException {
    List<String> command = new ArrayList<>();
    command.add(node.getPath());
    command.addAll(nodeArgs);
    command.add(entry.getPath());
    ProcessBuilder builder = new ProcessBuilder(command).directory(cwd);
    builder.environment().putAll(env);
    Process p = builder.start();
    process = p;
    Log.i(TAG, "started " + node.getPath() + " " + entry.getPath());
    reader("stdout", p.getInputStream(), line -> {
      String url = ReadyLine.parse(line);
      if (url != null) listener.onReady(url);
      Call call = ReadyLine.call(line);
      if (call != null) listener.onCall(call);
    });
    reader("stderr", p.getErrorStream(), line -> {});
    new Thread(() -> {
      int code;
      try {
        code = p.waitFor();
      } catch (InterruptedException e) {
        return;
      }
      Log.i(TAG, "node exited with " + code);
      // Give the readers a moment to drain the last lines (the error, usually)
      try {
        Thread.sleep(200);
      } catch (InterruptedException e) {
        // report what there is
      }
      String output;
      synchronized (tail) {
        output = String.join("\n", tail);
      }
      if (!stopping) listener.onExit(code, output);
    }, "node-wait").start();
  }

  /** Answer a call: `result` is any JSON value (null included); `error` makes the call reject. */
  void reply(long id, Object result, String error) {
    Process p = process;
    if (p == null) return;
    OutputStream out = p.getOutputStream();
    try {
      JSONObject json = new JSONObject().put("id", id);
      if (error != null) json.put("error", error);
      else json.put("result", result == null ? JSONObject.NULL : result);
      synchronized (out) {
        out.write((json + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
      }
    } catch (IOException | JSONException e) {
      Log.w(TAG, "could not answer call " + id + ": " + e); // Node is gone
    }
  }

  void reply(long id, Object result) {
    reply(id, result, null);
  }

  /** SIGTERM, then SIGKILL if Node has not exited within a second. */
  void stop() {
    stopping = true;
    Process p = process;
    if (p == null) return;
    Log.i(TAG, "stopping node");
    p.destroy();
    new Thread(() -> {
      try {
        if (!p.waitFor(1, TimeUnit.SECONDS)) p.destroyForcibly();
      } catch (InterruptedException e) {
        p.destroyForcibly();
      }
      Log.i(TAG, "node stopped");
    }, "node-stop").start();
  }

  private interface LineHandler {
    void onLine(String line);
  }

  private void reader(String name, java.io.InputStream stream, LineHandler onLine) {
    BufferedReader input = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
    new Thread(() -> {
      try {
        for (String line; (line = input.readLine()) != null; ) {
          if (name.equals("stderr")) Log.w(TAG, line);
          else Log.i(TAG, line);
          synchronized (tail) {
            tail.addLast(line);
            while (tail.size() > TAIL_LINES) tail.removeFirst();
          }
          onLine.onLine(line);
        }
      } catch (IOException e) {
        // The stream closes when Node is killed: nothing left to read
      }
    }, "node-" + name).start();
  }
}
