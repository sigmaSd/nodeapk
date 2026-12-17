// assets/nodeapk.json, written by `nodeapk build`: the entry Node runs and the app's options.
package dev.nodeapk.shell;

import android.content.Context;
import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

final class AppOptions {
  final String entry;
  final boolean multicastLock;
  final boolean allFiles;
  final boolean camera;
  final boolean microphone;
  final boolean background;

  private AppOptions(JSONObject json) throws JSONException {
    entry = json.getString("entry");
    multicastLock = json.optBoolean("multicastLock");
    allFiles = json.optBoolean("allFiles");
    camera = json.optBoolean("camera");
    microphone = json.optBoolean("microphone");
    background = json.optBoolean("background");
  }

  static AppOptions read(Context context) throws IOException, JSONException {
    return new AppOptions(new JSONObject(Io.read(context.getAssets().open("nodeapk.json"))));
  }
}
