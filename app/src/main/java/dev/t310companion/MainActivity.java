package dev.t310companion;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.StatusBarManager;
import android.appwidget.AppWidgetManager;
import android.bluetooth.BluetoothAdapter;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Main screen hosting the offline Realme T310 X UI and bridging calls to {@link T310App}.
 * No external URLs or network resources are ever loaded.
 */
public class MainActivity extends Activity implements T310App.Watcher {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String ALLOWED_EXTERNAL_URL = "https://github.com/ashishsnair";
    private static final int REQ_PERMISSIONS = 1;
    private static final Map<String, String> MIME = new HashMap<>();

    static {
        MIME.put("html", "text/html");
        MIME.put("css", "text/css");
        MIME.put("js", "text/javascript");
        MIME.put("svg", "image/svg+xml");
        MIME.put("png", "image/png");
        MIME.put("webp", "image/webp");
        MIME.put("jpg", "image/jpeg");
        MIME.put("jpeg", "image/jpeg");
    }

    private T310App app;
    private WebView web;
    private boolean ready;
    private int insetTop;
    private int insetBottom;

    @Override
    @SuppressLint("SetJavaScriptEnabled")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        app = T310App.of(this);

        web = new WebView(this);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setLongClickable(false);
        web.setHapticFeedbackEnabled(false);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setDomStorageEnabled(false);
        web.setWebViewClient(new LocalAssetsClient());
        web.addJavascriptInterface(new Bridge(), "T310Android");
        setContentView(web);

        setupEdgeToEdge();
        applyTheme();
        web.loadUrl("https://" + HOST + "/index.html");
    }

    @Override
    protected void onStart() {
        super.onStart();
        app.watch(this);
        app.setUiOpen(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        onChanged();
        app.pollNow();
    }

    @Override
    protected void onStop() {
        app.unwatch(this);
        app.setUiOpen(false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (ready && web != null) {
            web.evaluateJavascript("window.__back ? window.__back() : false",
                    new android.webkit.ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            if (!"true".equals(value)) {
                                moveTaskToBack(true);
                            }
                        }
                    });
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyTheme();
    }

    @SuppressWarnings("deprecation")
    private void setupEdgeToEdge() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getWindow().setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        web.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    int mask = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
                    insetTop = insets.getInsets(mask).top;
                    insetBottom = insets.getInsets(mask | WindowInsets.Type.ime()).bottom;
                } else {
                    insetTop = insets.getSystemWindowInsetTop();
                    insetBottom = insets.getSystemWindowInsetBottom();
                }
                pushInsets();
                return insets;
            }
        });
    }

    private void pushInsets() {
        float d = getResources().getDisplayMetrics().density;
        eval("window.__insets && window.__insets("
                + Math.round(insetTop / d) + "," + Math.round(insetBottom / d) + ")");
    }

    private boolean isLightTheme() {
        String choice = app.themeChoice();
        if ("light".equals(choice)) return true;
        if ("dark".equals(choice)) return false;
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode != Configuration.UI_MODE_NIGHT_YES;
    }

    @SuppressWarnings("deprecation")
    private void applyTheme() {
        boolean light = isLightTheme();
        web.setBackgroundColor(getColor(light ? R.color.bg_light : R.color.bg_dark));
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController ctrl = decor.getWindowInsetsController();
            if (ctrl != null) {
                int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(light ? flags : 0, flags);
            }
        } else {
            int vis = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (light) {
                vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(vis);
        }
        eval("window.__theme && window.__theme('" + (light ? "light" : "dark") + "')");
    }

    private void eval(String js) {
        if (ready && web != null) {
            web.evaluateJavascript(js, null);
        }
    }

    @Override
    public void onChanged() {
        if (!ready) return;
        JSONObject snap = app.snapshot();
        eval("window.__state && window.__state(" + snap.toString() + ")");
    }

    private final class LocalAssetsClient extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            Uri uri = req.getUrl();
            String path = uri.getPath();
            if (!HOST.equals(uri.getHost()) || path == null) {
                return new WebResourceResponse("text/plain", "utf-8", null);
            }
            String clean = path.startsWith("/") ? path.substring(1) : path;
            if (clean.isEmpty() || clean.contains("..") || clean.contains("\\")
                    || clean.indexOf('\0') >= 0 || clean.startsWith("/") || clean.contains("//")) {
                return new WebResourceResponse("text/plain", "utf-8", null);
            }
            int dot = clean.lastIndexOf('.');
            String ext = dot >= 0 ? clean.substring(dot + 1) : "";
            String mime = MIME.get(ext);
            if (mime == null) {
                return new WebResourceResponse("text/plain", "utf-8", null);
            }
            boolean isText = mime.startsWith("text/") || mime.contains("javascript") || mime.contains("xml");
            try {
                return new WebResourceResponse(
                        mime, isText ? "utf-8" : null, getAssets().open("web/" + clean));
            } catch (IOException e) {
                return new WebResourceResponse("text/plain", "utf-8", null);
            }
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            return true;
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            ready = false;
            recreate();
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            ready = true;
            applyTheme();
            pushInsets();
            onChanged();
        }
    }

    private final class Bridge {
        @JavascriptInterface
        public void call(final int id, final String method, final String argsJson) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    T310App.Done done = new T310App.Done() {
                        @Override
                        public void done(boolean ok, String msg) {
                            JSONObject res = new JSONObject();
                            try {
                                res.put("ok", ok);
                                res.put("message", msg == null ? "" : msg);
                            } catch (JSONException ignored) {}
                            eval("window.__reply && window.__reply(" + id + "," + res.toString() + ")");
                        }
                    };
                    try {
                        dispatch(method, new JSONArray(argsJson), done);
                    } catch (JSONException | IllegalArgumentException e) {
                        done.done(false, e.getMessage());
                    }
                }
            });
        }
    }

    private void dispatch(String method, JSONArray args, T310App.Done done) throws JSONException {
        switch (method) {
            case "connect":
                app.userConnect();
                done.done(true, "Connecting...");
                break;
            case "disconnect":
                app.userDisconnect();
                done.done(true, "Disconnecting...");
                break;
            case "select_device":
                app.selectPairedDevice(args.isNull(0) ? null : args.getString(0));
                done.done(true, "Device selection updated.");
                break;
            case "refresh_battery":
                app.refreshBattery(done);
                break;
            case "set_noise":
                app.setNoise(args.getString(0), done);
                break;
            case "set_anc_cycle":
                app.setNoiseCycle(args.getInt(0), done);
                break;
            case "select_eq":
                app.selectEq(args.getInt(0), done);
                break;
            case "save_custom_eq": {
                int action = args.getInt(0);
                int id = args.getInt(1);
                String name = args.getString(2);
                JSONArray gArr = args.getJSONArray(3);
                int[] gains = new int[gArr.length()];
                for (int i = 0; i < gArr.length(); i++) gains[i] = gArr.getInt(i);
                app.saveCustomEq(action, id, name, gains, done);
                break;
            }
            case "set_gesture":
                app.setGesture(args.getString(0), args.getString(1), args.getInt(2), done);
                break;
            case "set_all_gestures_disabled":
                app.setAllGesturesDisabled(args.getBoolean(0), done);
                break;
            case "set_feature":
                app.setFeatureSwitch(args.getString(0), args.getBoolean(1), done);
                break;
            case "device_action":
                app.deviceAction(args.getString(0), args.getInt(1), done);
                break;
            case "ring":
                app.ring(args.getBoolean(0), args.optString(1, "both"), done);
                break;
            case "set_finder_mode":
                app.setFinderMode(args.optString(0, FinderTone.MODE_CHIME));
                done.done(true, "");
                break;
            case "run_probe":
                app.runManualProbe(done);
                break;
            case "send_raw": {
                int cmd = Integer.parseInt(args.getString(0).replace("0x", "").replace("0X", "").trim(), 16);
                byte[] payload = parseHex(args.optString(1, ""));
                app.sendRawCommand(cmd, payload, done);
                break;
            }
            case "clear_trace":
                app.clearTrace();
                done.done(true, "Log cleared.");
                break;
            case "copy_trace": {
                JSONArray arr = app.snapshot().optJSONArray("trace");
                StringBuilder sb = new StringBuilder();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        sb.append(arr.optString(i)).append('\n');
                    }
                }
                app.copyText("Realme T310 X Protocol Log", sb.toString());
                done.done(true, "Copied protocol log.");
                break;
            }
            case "clear_stats":
                app.clearStats();
                done.done(true, "Local stats cleared.");
                break;
            case "set_option":
                app.setOption(args.getString(0), args.getBoolean(1));
                done.done(true, "Saved.");
                break;
            case "set_theme":
                app.setThemeChoice(args.getString(0));
                applyTheme();
                done.done(true, "Theme updated.");
                break;
            case "set_color_override":
                app.setColorOverride(args.getString(0));
                done.done(true, "Colorway updated.");
                break;
            case "fix":
                fixPrerequisite(args.getString(0));
                done.done(true, "Opened prompt.");
                break;
            case "add_tile":
                requestAddTile(done);
                break;
            case "add_widget":
                done.done(requestAddWidget(), "Widget request sent.");
                break;
            case "open_url": {
                String url = args.optString(0, "");
                if (ALLOWED_EXTERNAL_URL.equals(url)) {
                    safeStart(new Intent(Intent.ACTION_VIEW, Uri.parse(ALLOWED_EXTERNAL_URL)));
                    done.done(true, "");
                } else {
                    done.done(false, "Blocked external link.");
                }
                break;
            }
            case "copy_crash": {
                String report = app.snapshot().optString("crashReport", "");
                app.copyText("Realme T310 X Crash Report", report);
                app.clearCrashReport();
                done.done(true, "Crash report copied.");
                break;
            }
            case "clear_crash":
                app.clearCrashReport();
                done.done(true, "Dismissed.");
                break;
            case "proeq_enabled":
                app.setProEqEnabled(args.getBoolean(0), done);
                break;
            case "proeq_option":
                app.setProEqOption(args.getString(0), args.getBoolean(1), done);
                break;
            case "proeq_preset":
                app.applyProEqPreset(args.getString(0), done);
                break;
            case "proeq_band":
                app.setProEqBand(args.getInt(0), (float) args.getDouble(1));
                done.done(true, "");
                break;
            case "proeq_preamp":
                app.setProEqPreamp((float) args.getDouble(0));
                done.done(true, "");
                break;
            case "proeq_auto_preamp":
                app.autoProEqPreamp(done);
                break;
            default:
                done.done(false, "Unknown command: " + method);
        }
    }

    private static byte[] parseHex(String input) {
        String clean = input.replaceAll("[^0-9a-fA-F]", "");
        if (clean.isEmpty()) return new byte[0];
        if (clean.length() % 2 != 0) throw new IllegalArgumentException("Odd number of hex digits");
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @SuppressLint("MissingPermission")
    private void fixPrerequisite(String missing) {
        if ("permission".equals(missing)) {
            List<String> perms = new ArrayList<>();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                perms.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            if (!perms.isEmpty()) {
                requestPermissions(perms.toArray(new String[0]), REQ_PERMISSIONS);
            }
        } else if ("bluetooth".equals(missing)) {
            safeStart(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
        } else {
            safeStart(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        }
    }

    private void requestAddTile(final T310App.Done done) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            done.done(false, "Add 'Realme T310 X' from your Quick Settings editor.");
            return;
        }
        StatusBarManager sbm = getSystemService(StatusBarManager.class);
        if (sbm == null) {
            done.done(false, "Unavailable on this phone.");
            return;
        }
        sbm.requestAddTileService(
                new ComponentName(this, NoiseTile.class),
                getString(R.string.tile_label),
                Icon.createWithResource(this, R.drawable.ic_mark),
                getMainExecutor(),
                new java.util.function.Consumer<Integer>() {
                    @Override
                    public void accept(Integer result) {
                        done.done(result < 1000, result < 1000 ? "Tile added." : "Cancelled.");
                    }
                });
    }

    private boolean requestAddWidget() {
        AppWidgetManager awm = getSystemService(AppWidgetManager.class);
        return awm != null && awm.isRequestPinAppWidgetSupported()
                && awm.requestPinAppWidget(new ComponentName(this, BudsWidgetSmall.class), null, null);
    }

    private void safeStart(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException ignored) {}
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_PERMISSIONS) {
            for (int i = 0; i < permissions.length; i++) {
                if (Manifest.permission.BLUETOOTH_CONNECT.equals(permissions[i])
                        && grantResults[i] == PackageManager.PERMISSION_GRANTED) {
                    app.userConnect();
                }
            }
        }
        onChanged();
    }
}
