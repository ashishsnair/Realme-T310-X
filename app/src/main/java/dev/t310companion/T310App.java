package dev.t310companion;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Shared state, T310 protocol orchestration, capability discovery,
 * and local statistics for the UI, notification service, Quick Settings tile, and widget.
 */
public class T310App extends Application implements Link.Listener {
    static final String CHANNEL_STATUS = "t310_status";
    static final String CHANNEL_ALERTS = "t310_alerts";
    private static final int ALERT_LOW_BATTERY = 20;
    private static final long POLL_LIVE_OPEN_MS = 2_500L;
    private static final long POLL_LIVE_CLOSED_MS = 15_000L;
    private static final long LISTEN_TICK_MS = 10_000L;
    private static final long RING_AUTO_STOP_MS = 30_000L;
    private static final long WANTED_NOISE_TTL_MS = 20_000L;

    interface Watcher {
        void onChanged();
    }

    interface Done {
        void done(boolean ok, String message);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Watcher> watchers = new ArrayList<>();
    private SharedPreferences prefs;
    private BluetoothAdapter adapter;
    private Link link;
    private ListeningLog log;
    private FinderTone finderTone;
    private ProEqEngine proEq;

    private volatile boolean uiOpen;
    private String linkState = "disconnected";
    private String linkDetail = "Not connected";
    private boolean connected;
    private boolean leftByDevice;

    // Live hardware state (never fabricated — null/empty until actually reported by T310)
    private String mode; // null, "OFF", "TRANSPARENCY", "ANC", etc.
    private Integer modeRaw;
    private Integer ancCycleMask;
    private Battery battery = new Battery();
    private String firmware;
    private Map<String, String> firmwareParts = new LinkedHashMap<>();
    private Integer currentEqId;
    private List<Protocol.EqProfile> customEqs = new ArrayList<>();
    private final Map<String, Integer> gestures = new LinkedHashMap<>();
    private final Map<String, Boolean> features = new LinkedHashMap<>();
    private Boolean volumeEnhancer;
    private Boolean worn;
    private Integer colorId;
    private String colorRaw;
    private List<Protocol.PairedPeer> peerDevices = Collections.emptyList();
    private String abilitiesRaw;
    private Boolean canRingAbility;
    private Boolean canEqAbility;
    private boolean ringing;
    private String ringingSide = "none";
    private boolean restoreSpatialAfterRing;

    // Capability probe tracking: "unknown" | "supported" | "unsupported" | "error"
    private final Map<String, String> capabilities = new LinkedHashMap<>();
    private final List<String> probeSummary = new ArrayList<>();
    private boolean probing;
    private boolean gesturesBusy;
    private volatile boolean pollInFlight;
    private int pollTick;

    // Deferred widget mode request
    private String wantedNoise;
    private long wantedNoiseAt;

    // Listening tracking
    private long lastListenTick;
    private int lastAlertLevel = 100;

    static T310App of(Context ctx) {
        return (T310App) ctx.getApplicationContext();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("t310_companion", MODE_PRIVATE);
        LastCrash.watch(prefs);

        BluetoothManager bm = getSystemService(BluetoothManager.class);
        adapter = bm == null ? null : bm.getAdapter();
        link = new Link(adapter, this);
        link.setPreferredAddress(prefs.getString("preferred_address", null));

        log = new ListeningLog(new ListeningLog.Store() {
            @Override
            public String load() {
                return prefs.getString("listening_json", "");
            }

            @Override
            public void save(String json) {
                prefs.edit().putString("listening_json", json).apply();
            }
        });

        finderTone = new FinderTone(this);
        proEq = new ProEqEngine(this, prefs, new ProEqEngine.Listener() {
            @Override
            public void onProEqChanged() {
                notifyChanged();
            }
        });

        if (prefs.contains("last_color_id")) {
            colorId = prefs.getInt("last_color_id", 1);
            colorRaw = prefs.getString("last_color_raw", null);
        }
        resetCapabilities();
        initNotificationChannels();

        IntentFilter filter = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(new BluetoothReceiver(), filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(new BluetoothReceiver(), filter);
        }

        main.postDelayed(livePoller, POLL_LIVE_OPEN_MS);
        // If a widget is already placed on the home screen when Android restarts our process, wake up.
        if (hasAnyWidget() && missingPrerequisite() == null) {
            link.wake();
        }
    }

    boolean hasAnyWidget() {
        return BudsWidgetSmall.hasAnyWidget(this)
                || BudsWidgetWide.hasAnyWidget(this)
                || BudsWidgetPill.hasAnyWidget(this);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        BudsWidgetSmall.draw(this);
        BudsWidgetWide.draw(this);
        BudsWidgetPill.draw(this);
    }

    private void resetCapabilities() {
        String[] keys = {
            "firmware", "battery", "noise", "eq", "customEq",
            "hello", "gestures", "features", "spatialAudio", "dualEnabled",
            "devices", "volumeEnhancer", "worn", "ring"
        };
        for (String k : keys) capabilities.put(k, "unknown");
    }

    private void initNotificationChannels() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel status = new NotificationChannel(
                CHANNEL_STATUS, getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW);
        status.setShowBadge(false);
        nm.createNotificationChannel(status);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ALERTS, getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_DEFAULT));
    }

    // --- Watchers & lifecycle ---

    void watch(Watcher w) {
        if (!watchers.contains(w)) watchers.add(w);
    }

    void unwatch(Watcher w) {
        watchers.remove(w);
    }

    private void notifyChanged() {
        for (Watcher w : new ArrayList<>(watchers)) w.onChanged();
        BudsWidgetSmall.refresh(this);
        BudsWidgetWide.refresh(this);
        BudsWidgetPill.refresh(this);
    }

    void setUiOpen(boolean open) {
        uiOpen = open;
        if (open) {
            if (optAutoConnect() && !connected && missingPrerequisite() == null) {
                link.wake();
            }
            main.removeCallbacks(livePoller);
            main.postDelayed(livePoller, POLL_LIVE_OPEN_MS);
            main.removeCallbacks(listenTicker);
            lastListenTick = SystemClock.elapsedRealtime();
            main.postDelayed(listenTicker, LISTEN_TICK_MS);
        } else {
            if (!optBackgroundService() && !hasAnyWidget()) {
                link.manualDisconnect(null);
            }
        }
        notifyChanged();
    }

    // --- Periodic pollers ---

    private final Runnable livePoller = new Runnable() {
        @Override
        public void run() {
            if (connected) {
                pollLiveState(false);
            }
            main.postDelayed(this, uiOpen ? POLL_LIVE_OPEN_MS : POLL_LIVE_CLOSED_MS);
        }
    };

    private final Runnable quickSyncTask = new Runnable() {
        @Override
        public void run() {
            if (connected) pollLiveState(true);
        }
    };

    void pollNow() {
        if (!connected) return;
        main.removeCallbacks(quickSyncTask);
        pollLiveState(true);
    }

    private void scheduleQuickSync() {
        main.removeCallbacks(quickSyncTask);
        main.postDelayed(quickSyncTask, 250L);
    }

    private void pollLiveState(final boolean includeCustomEq) {
        if (!connected || probing || pollInFlight) return;
        pollInFlight = true;
        final boolean fetchAllEq = includeCustomEq || (pollTick % 4 == 0);
        pollTick++;
        link.submit(new Link.Job() {
            @Override
            boolean run() {
                Protocol p = link.protocol;
                link.ask(p.battery(), Protocol.RSP_BATTERY, 900, false);
                link.ask(p.getNoise(), Protocol.RSP_NOISE, 900, false);
                link.ask(p.getEq(), Protocol.RSP_EQ, 900, false);
                if (fetchAllEq && "supported".equals(capabilities.get("customEq"))) {
                    link.ask(p.getAllEqs(), Protocol.RSP_EQ_PRESETS, 1000, false);
                }
                return true;
            }

            @Override
            void done(boolean ok) {
                pollInFlight = false;
            }
        });
    }

    private final Runnable listenTicker = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            long deltaMs = now - lastListenTick;
            lastListenTick = now;
            if (connected && deltaMs > 0 && deltaMs < 120_000L && isPlayingOverBluetooth()) {
                if (log.addListening(deltaMs / 1000f, mode, battery) && uiOpen) {
                    notifyChanged();
                }
            }
            if (connected || uiOpen) {
                main.postDelayed(this, LISTEN_TICK_MS);
            }
        }
    };

    private boolean isPlayingOverBluetooth() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null || !am.isMusicActive()) return false;
        for (AudioDeviceInfo dev : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (dev.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return true;
        }
        return false;
    }

    // --- Prerequisites & connection ---

    String missingPrerequisite() {
        if (adapter == null) return "unsupported";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                        != PackageManager.PERMISSION_GRANTED) {
            return "permission";
        }
        if (!adapter.isEnabled()) return "bluetooth";
        if (link.findTargetDevice() == null) return "pairing";
        return null;
    }

    void syncForWidget() {
        if (connected) {
            pollNow();
        } else if (missingPrerequisite() == null) {
            link.wake();
        }
    }

    @Override
    public boolean mayConnect() {
        return (uiOpen || optBackgroundService() || optAutoConnect() || hasAnyWidget())
                && missingPrerequisite() == null;
    }

    @Override
    public boolean isWaiting() {
        return uiOpen;
    }

    void connectIfAllowed() {
        if (!connected && missingPrerequisite() == null
                && (uiOpen || optBackgroundService() || hasAnyWidget())) {
            link.wake();
        }
    }

    void userConnect() {
        String missing = missingPrerequisite();
        if (missing != null) {
            linkState = "error";
            linkDetail = prerequisiteMessage(missing);
            notifyChanged();
            return;
        }
        leftByDevice = false;
        link.wake();
        notifyChanged();
    }

    void userDisconnect() {
        link.manualDisconnect(null);
        notifyChanged();
    }

    void selectPairedDevice(String address) {
        if (address == null || address.isEmpty()) {
            prefs.edit().remove("preferred_address").apply();
            link.setPreferredAddress(null);
        } else {
            prefs.edit().putString("preferred_address", address).apply();
            link.setPreferredAddress(address);
        }
        userDisconnect();
        notifyChanged();
    }

    private static String prerequisiteMessage(String missing) {
        switch (missing) {
            case "permission":
                return "Nearby devices (Bluetooth Connect) permission is required.";
            case "bluetooth":
                return "Bluetooth is turned off.";
            case "pairing":
                return "realme Buds T310 is not paired with this phone.";
            default:
                return "Bluetooth is not supported on this device.";
        }
    }

    void onBluetoothEvent(String action, BluetoothDevice device) {
        boolean isA2dp = "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED".equals(action);
        if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action) || isA2dp) {
            if (missingPrerequisite() != null) return;
            BluetoothDevice target = link.findTargetDevice();
            if (device == null || target == null || !device.getAddress().equals(target.getAddress())) return;
            leftByDevice = false;
            if (optBackgroundService() || hasAnyWidget()) {
                StatusService.start(this);
            }
            if (uiOpen || optAutoConnect() || optBackgroundService() || hasAnyWidget()) {
                if (connected) pollNow();
                else link.wake();
            }
        } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
            if (!link.isCurrent(device)) return;
            leftByDevice = true;
            if (!uiOpen) link.rest();
            link.drop("Bluetooth device disconnected");
        } else {
            if (uiOpen && adapter != null && adapter.isEnabled() && optAutoConnect()) {
                link.wake();
            }
            notifyChanged();
        }
    }

    @Override
    public void onStateChanged(String state, String detail) {
        linkState = state;
        linkDetail = detail;
        boolean nowConnected = "connected".equals(state);
        if (nowConnected && !connected) {
            connected = true;
            leftByDevice = false;
            log.onConnected(System.currentTimeMillis());
            lastListenTick = SystemClock.elapsedRealtime();
            main.removeCallbacks(listenTicker);
            main.postDelayed(listenTicker, LISTEN_TICK_MS);
            main.removeCallbacks(livePoller);
            main.postDelayed(livePoller, uiOpen ? POLL_LIVE_OPEN_MS : POLL_LIVE_CLOSED_MS);
            if (optBackgroundService() || hasAnyWidget() || proEq.isEnabled()) {
                StatusService.start(this);
            }
            proEq.setT310Connected(true);
            onJustConnected();
        } else if (!nowConnected && connected) {
            connected = false;
            proEq.setT310Connected(false);
            log.onDisconnected(System.currentTimeMillis());
            main.removeCallbacks(listenTicker);
            main.removeCallbacks(stopRingTask);
            finderTone.stop();
            ringing = false;
            ringingSide = "none";
            restoreSpatialAfterRing = false;
            battery = new Battery();
            mode = null;
            modeRaw = null;
            ancCycleMask = null;
            currentEqId = null;
            customEqs.clear();
            gestures.clear();
            features.clear();
            volumeEnhancer = null;
            worn = null;
            peerDevices = Collections.emptyList();
            lastAlertLevel = 100;
            if (!leftByDevice && (uiOpen || optBackgroundService() || hasAnyWidget())) {
                link.wakeSoon();
            }
        }
        notifyChanged();
    }

    private void onJustConnected() {
        // Apply pending widget noise switch if fresh
        if (wantedNoise != null && SystemClock.elapsedRealtime() - wantedNoiseAt < WANTED_NOISE_TTL_MS) {
            setNoise(wantedNoise, null);
            wantedNoise = null;
        }
        // Keep earbuds firmware EQ flat when Phone-Side Pro EQ is active so DSPs don't double-boost
        if (proEq.shouldFlattenBudsNow()) {
            selectEq(0, null);
        }
        // Run T310-confirmed core queries + non-destructive capability probe on the worker thread.
        runInitialSyncAndProbe();
    }

    private void runInitialSyncAndProbe() {
        probing = true;
        probeSummary.clear();
        notifyChanged();

        link.submit(new Link.Job() {
            @Override
            boolean run() {
                Protocol p = link.protocol;

                // 1. Confirmed T310 commands
                Protocol.Packet fwPkt = link.ask(p.firmware(), Protocol.RSP_FIRMWARE);
                recordProbe("firmware", "0x0105 Firmware", fwPkt);

                Protocol.Packet batPkt = link.ask(p.battery(), Protocol.RSP_BATTERY);
                recordProbe("battery", "0x0106 Battery", batPkt);

                Protocol.Packet noisePkt = link.ask(p.getNoise(), Protocol.RSP_NOISE);
                recordProbe("noise", "0x010C Noise Mode (01 01)", noisePkt);

                Protocol.Packet eqPkt = link.ask(p.getEq(), Protocol.RSP_EQ);
                recordProbe("eq", "0x010F Current EQ", eqPkt);

                Protocol.Packet eqListPkt = link.ask(p.getAllEqs(), Protocol.RSP_EQ_PRESETS);
                recordProbe("customEq", "0x0122 Custom EQs", eqListPkt);

                // 2. Non-destructive OPPOv1 capability probes (T310 support must be confirmed live)
                Protocol.Packet helloPkt = link.ask(p.hello(), Protocol.RSP_ABILITIES, 1200);
                recordProbe("hello", "0x0100 Hello/Abilities", helloPkt);

                Protocol.Packet gesturePkt = link.ask(p.getGestures(), Protocol.RSP_GESTURES, 1500);
                recordProbe("gestures", "0x0108 Gestures", gesturePkt);

                link.ask(p.getNoiseCycle(), Protocol.RSP_NOISE, 1000, false);

                Protocol.Packet featPkt = link.ask(p.getFeatures(), Protocol.RSP_FEATURES, 1500);
                recordProbe("features", "0x010D Feature Switches", featPkt);
                if (featPkt != null && featPkt.isOk()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Boolean> fm = (Map<String, Boolean>) featPkt.values.get("features");
                    capabilities.put("spatialAudio", fm != null && fm.containsKey("spatialAudio") ? "supported" : "unsupported");
                    capabilities.put("dualEnabled", fm != null && fm.containsKey("dualEnabled") ? "supported" : "unsupported");
                } else {
                    capabilities.put("spatialAudio", "unsupported");
                    capabilities.put("dualEnabled", "unsupported");
                }

                Protocol.Packet devPkt = link.ask(p.getDevices(), Protocol.RSP_DEVICES, 1200);
                recordProbe("devices", "0x0112 Dual-Device List", devPkt);

                Protocol.Packet volPkt = link.ask(p.getVolumeEnhancer(), Protocol.RSP_VOLUME_ENHANCER, 1000);
                recordProbe("volumeEnhancer", "0x0110 Volume Enhancer", volPkt);

                Protocol.Packet wornPkt = link.ask(p.getWorn(), Protocol.RSP_WORN, 1000);
                recordProbe("worn", "0x0109 In-Ear Worn Status", wornPkt);

                link.ask(p.getColor(), Protocol.RSP_COLOR, 1000, false);

                if (Boolean.TRUE.equals(canRingAbility)) {
                    capabilities.put("ring", "supported");
                } else if (Boolean.FALSE.equals(canRingAbility)) {
                    capabilities.put("ring", "unsupported");
                } else {
                    capabilities.put("ring", "unknown");
                }

                return true;
            }

            @Override
            void done(boolean ok) {
                probing = false;
                notifyChanged();
            }
        });
    }

    private void recordProbe(String capKey, String label, Protocol.Packet pkt) {
        if (pkt == null) {
            capabilities.put(capKey, "unsupported");
            probeSummary.add(label + ": NO RESPONSE (timeout)");
        } else if (pkt.isOk()) {
            capabilities.put(capKey, "supported");
            probeSummary.add(label + ": OK -> " + Protocol.toHex(pkt.data));
        } else {
            capabilities.put(capKey, "unsupported");
            probeSummary.add(label + ": REFUSED (status=" + pkt.status() + ") -> " + Protocol.toHex(pkt.data));
        }
    }

    void runManualProbe(final Done done) {
        if (!connected) {
            if (done != null) done.done(false, "Connect to T310 first.");
            return;
        }
        runInitialSyncAndProbe();
        if (done != null) done.done(true, "Protocol probe started.");
    }

    void sendRawCommand(final int cmd, final byte[] payload, final Done done) {
        if (!connected) {
            if (done != null) done.done(false, "Not connected.");
            return;
        }
        link.submit(new Link.Job() {
            private String resultMsg = "No response (timeout)";

            @Override
            boolean run() {
                byte[] frame = link.protocol.buildFrame(cmd, payload);
                Protocol.Packet pkt = link.ask(frame, cmd | Protocol.RESPONSE_BIT, 2000);
                if (pkt == null) return false;
                resultMsg = String.format(Locale.ROOT, "0x%04X status=%d data=%s",
                        pkt.cmd, pkt.status(), Protocol.toHex(pkt.data));
                return pkt.isOk();
            }

            @Override
            void done(boolean ok) {
                if (done != null) done.done(ok, resultMsg);
                notifyChanged();
            }
        });
    }

    // --- Incoming decoded messages ---

    @Override
    @SuppressWarnings("unchecked")
    public void onMessage(Protocol.Packet pkt) {
        Map<String, Object> v = pkt.values;
        boolean stateChanged = false;
        boolean isNews = pkt.cmd == Protocol.RSP_NEWS;

        if (v.containsKey("battery")) {
            Battery next = (Battery) v.get("battery");
            if (next != null) {
                Battery updated;
                if (pkt.cmd == Protocol.RSP_BATTERY) {
                    // Explicit 0x8106 response is authoritative: omitted bud means disconnected/unavailable!
                    updated = next.copy();
                } else {
                    // Partial push update (0x0204 NEWS): merge reported entries with current readings
                    updated = battery.copy();
                    if (next.left != null) {
                        updated.left = next.left;
                        updated.chargingLeft = next.chargingLeft;
                    }
                    if (next.right != null) {
                        updated.right = next.right;
                        updated.chargingRight = next.chargingRight;
                    }
                    if (next.box != null) {
                        updated.box = next.box;
                        updated.chargingBox = next.chargingBox;
                    }
                    updated.updatedAt = next.updatedAt;
                }
                if (batteryChanged(battery, updated)) stateChanged = true;
                battery = updated;
                log.recordBattery(battery);
                maybeAlertLowBattery();
            }
        }
        if (v.containsKey("firmware")) {
            String nextFw = (String) v.get("firmware");
            if (!eqObj(firmware, nextFw)) stateChanged = true;
            firmware = nextFw;
        }
        if (v.containsKey("firmwareParts")) {
            firmwareParts.putAll((Map<String, String>) v.get("firmwareParts"));
        }
        if (v.containsKey("ancMode")) {
            String nextMode = (String) v.get("ancMode");
            if (!eqObj(mode, nextMode)) stateChanged = true;
            mode = nextMode;
        }
        if (v.containsKey("ancModeRaw")) {
            modeRaw = (Integer) v.get("ancModeRaw");
        }
        if (v.containsKey("ancCycleMask")) {
            Integer nextMask = (Integer) v.get("ancCycleMask");
            if (!eqObj(ancCycleMask, nextMask)) stateChanged = true;
            ancCycleMask = nextMask;
        }
        if (v.containsKey("eqId")) {
            Integer nextEq = (Integer) v.get("eqId");
            if (!eqObj(currentEqId, nextEq)) stateChanged = true;
            currentEqId = nextEq;
        }
        if (v.containsKey("eqPresets")) {
            customEqs = (List<Protocol.EqProfile>) v.get("eqPresets");
            for (Protocol.EqProfile p : customEqs) {
                if (p.selected) currentEqId = p.id;
            }
            stateChanged = true;
        }
        if (v.containsKey("eqChanged")) {
            scheduleQuickSync();
        }
        if (v.containsKey("gestures")) {
            gestures.clear();
            gestures.putAll((Map<String, Integer>) v.get("gestures"));
            stateChanged = true;
        }
        if (v.containsKey("features")) {
            features.putAll((Map<String, Boolean>) v.get("features"));
            stateChanged = true;
        }
        if (v.containsKey("volumeEnhancer")) {
            volumeEnhancer = (Boolean) v.get("volumeEnhancer");
            stateChanged = true;
        }
        if (v.containsKey("worn")) {
            worn = (Boolean) v.get("worn");
            stateChanged = true;
        }
        if (v.containsKey("colorId")) {
            Integer nextColor = (Integer) v.get("colorId");
            if (!eqObj(colorId, nextColor)) {
                stateChanged = true;
                if (nextColor != null) prefs.edit().putInt("last_color_id", nextColor).apply();
            }
            colorId = nextColor;
        }
        if (v.containsKey("colorRaw")) {
            String nextRaw = (String) v.get("colorRaw");
            if (!eqObj(colorRaw, nextRaw)) {
                stateChanged = true;
                if (nextRaw != null) prefs.edit().putString("last_color_raw", nextRaw).apply();
            }
            colorRaw = nextRaw;
        }
        if (v.containsKey("devices")) {
            peerDevices = (List<Protocol.PairedPeer>) v.get("devices");
            stateChanged = true;
        }
        if (v.containsKey("abilitiesRaw")) {
            abilitiesRaw = (String) v.get("abilitiesRaw");
            stateChanged = true;
        }
        if (v.containsKey("canRing")) canRingAbility = (Boolean) v.get("canRing");
        if (v.containsKey("canEq")) canEqAbility = (Boolean) v.get("canEq");

        if (isNews) {
            // Confirm authoritative state (including single-bud disconnects & gesture mode switches)
            scheduleQuickSync();
            stateChanged = true;
        }

        if (stateChanged) {
            notifyChanged();
        }
    }

    private static boolean batteryChanged(Battery a, Battery b) {
        return !eqObj(a.left, b.left)
                || !eqObj(a.right, b.right)
                || !eqObj(a.box, b.box)
                || a.chargingLeft != b.chargingLeft
                || a.chargingRight != b.chargingRight
                || a.chargingBox != b.chargingBox
                || (a.updatedAt == 0 && b.updatedAt != 0);
    }

    private static boolean eqObj(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }

    private void maybeAlertLowBattery() {
        Integer lowest = battery.lowestBud();
        if (lowest == null) return;
        if (battery.chargingLeft || battery.chargingRight || lowest > Battery.LOW) {
            lastAlertLevel = 100;
            return;
        }
        if (!optLowBatteryAlert()) return;
        boolean trigger = lastAlertLevel == 100 || (lowest <= 10 && lastAlertLevel > 10);
        if (!trigger || lowest <= 0) return;
        lastAlertLevel = lowest;
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            Notification n = new Notification.Builder(this, CHANNEL_ALERTS)
                    .setSmallIcon(R.drawable.ic_mark)
                    .setColor(getColor(R.color.accent))
                    .setContentTitle(deviceDisplayName() + ": " + lowest + "% battery")
                    .setContentText("Place earbuds in the case to recharge.")
                    .setContentIntent(openAppIntent())
                    .setAutoCancel(true)
                    .build();
            nm.notify(ALERT_LOW_BATTERY, n);
        } catch (SecurityException ignored) {}
    }

    // --- Device controls ---

    void setNoise(final String targetMode, final Done done) {
        if (!connected) {
            if (done != null) done.done(false, "Not connected");
            return;
        }
        link.submit(new Link.Job() {
            private String msg = "Failed to switch mode";

            @Override
            boolean run() {
                Protocol.Packet ack = link.ask(link.protocol.setNoise(targetMode), Protocol.RSP_SET_NOISE);
                if (ack == null) {
                    msg = "No response from earbuds";
                    return false;
                }
                if (ack.isRefusal()) {
                    msg = "Mode rejected by firmware (status " + ack.status() + ")";
                    return false;
                }
                // Confirm actual state from earbuds
                link.ask(link.protocol.getNoise(), Protocol.RSP_NOISE);
                msg = "Mode set to " + targetMode;
                return true;
            }

            @Override
            void done(boolean ok) {
                if (done != null) done.done(ok, msg);
                notifyChanged();
            }
        });
    }

    void setNoiseSoon(String targetMode) {
        if (connected) {
            setNoise(targetMode, null);
            return;
        }
        wantedNoise = targetMode;
        wantedNoiseAt = SystemClock.elapsedRealtime();
        userConnect();
    }

    void cycleNoise() {
        String next;
        if (mode != null && mode.startsWith("ANC")) next = "TRANSPARENCY";
        else if ("TRANSPARENCY".equals(mode)) next = "OFF";
        else next = "ANC";
        setNoise(next, null);
    }

    void selectEq(final int id, final Done done) {
        link.submit(new Link.Job() {
            private String msg = "EQ change failed";

            @Override
            boolean run() {
                Protocol.Packet ack = link.ask(link.protocol.selectEq(id), Protocol.RSP_SELECT_EQ);
                if (ack == null || ack.isRefusal()) {
                    msg = ack == null ? "No response" : "Rejected (status " + ack.status() + ")";
                    return false;
                }
                link.ask(link.protocol.getEq(), Protocol.RSP_EQ);
                link.ask(link.protocol.getAllEqs(), Protocol.RSP_EQ_PRESETS);
                msg = "EQ selected";
                return true;
            }

            @Override
            void done(boolean ok) {
                if (done != null) done.done(ok, msg);
                notifyChanged();
            }
        });
    }

    void saveCustomEq(final int action, final int id, final String name, final int[] gains, final Done done) {
        link.submit(new Link.Job() {
            private String msg = "Custom EQ update failed";

            @Override
            boolean run() {
                int[] freqs = Protocol.T310_EQ_FREQS;
                byte[] frame = link.protocol.customEq(action, id, name, freqs, gains);
                Protocol.Packet ack = link.ask(frame, Protocol.RSP_SET_CUSTOM_EQ);
                if (ack == null || ack.isRefusal()) {
                    msg = ack == null ? "No response" : "Rejected (status " + ack.status() + ")";
                    return false;
                }
                if (action == Protocol.EQ_DELETE) {
                    link.ask(link.protocol.selectEq(0), Protocol.RSP_SELECT_EQ);
                } else if (action == Protocol.EQ_MODIFY) {
                    link.ask(link.protocol.selectEq(id), Protocol.RSP_SELECT_EQ);
                }
                link.ask(link.protocol.getAllEqs(), Protocol.RSP_EQ_PRESETS);
                link.ask(link.protocol.getEq(), Protocol.RSP_EQ);
                msg = action == Protocol.EQ_DELETE ? "Deleted custom EQ" : "Saved custom EQ";
                return true;
            }

            @Override
            void done(boolean ok) {
                if (done != null) done.done(ok, msg);
                notifyChanged();
            }
        });
    }

    void setNoiseCycle(final int mask, final Done done) {
        if (!connected) {
            if (done != null) done.done(false, "Not connected");
            return;
        }
        final int cleanMask = mask & 0x0B;
        link.submit(new Link.Job() {
            private String msg = "Could not update noise cycle";

            @Override
            boolean run() {
                Protocol.Packet ack = link.ask(
                        link.protocol.setNoiseCycle(cleanMask), Protocol.RSP_SET_NOISE);
                if (ack == null) {
                    msg = "No response from earbuds";
                    return false;
                }
                if (ack.isRefusal()) {
                    msg = "Rejected by T310 firmware (status " + ack.status() + ")";
                    return false;
                }
                Protocol.Packet check = link.ask(link.protocol.getNoiseCycle(), Protocol.RSP_NOISE);
                if (check != null && check.isOk() && check.values.containsKey("ancCycleMask")) {
                    int actual = (Integer) check.values.get("ancCycleMask");
                    if (actual != cleanMask) {
                        msg = "Firmware kept mask 0x" + Integer.toHexString(actual);
                        return false;
                    }
                }
                msg = "Noise control cycle updated";
                return true;
            }

            @Override
            void done(boolean ok) {
                if (ok) ancCycleMask = cleanMask;
                if (done != null) done.done(ok, msg);
                notifyChanged();
            }
        });
    }

    void setAllGesturesDisabled(final boolean disable, final Done done) {
        if (!connected) {
            if (done != null) done.done(false, "Not connected");
            return;
        }
        if (gesturesBusy) {
            if (done != null) done.done(false, "Please wait...");
            return;
        }
        final String[] keys = {
            "left:double", "left:triple", "left:hold",
            "right:double", "right:triple", "right:hold"
        };
        final Map<String, Integer> toWrite = new LinkedHashMap<>();

        if (disable) {
            // Save current non-zero gesture map before wiping so toggling back restores it verbatim
            boolean hasAnyActive = false;
            JSONObject backup = new JSONObject();
            for (String k : keys) {
                Integer val = gestures.get(k);
                if (val == null) continue;
                try {
                    backup.put(k, val);
                } catch (JSONException ignored) {}
                if (val != 0) {
                    hasAnyActive = true;
                    toWrite.put(k, 0);
                }
            }
            if (hasAnyActive) {
                prefs.edit().putString("saved_gestures_json", backup.toString()).apply();
            }
            if (toWrite.isEmpty()) {
                if (done != null) done.done(true, "All touch gestures are already disabled.");
                notifyChanged();
                return;
            }
        } else {
            String raw = prefs.getString("saved_gestures_json", null);
            if (raw != null && !raw.isEmpty()) {
                try {
                    JSONObject backup = new JSONObject(raw);
                    for (String k : keys) {
                        if (backup.has(k)) {
                            int val = backup.optInt(k, 0);
                            if (val != 0) toWrite.put(k, val);
                        }
                    }
                } catch (JSONException ignored) {}
            }
            if (toWrite.isEmpty()) {
                if (done != null) {
                    done.done(false, "No saved gestures found — pick your preferred actions below.");
                }
                notifyChanged();
                return;
            }
        }

        gesturesBusy = true;
        notifyChanged();

        link.submit(new Link.Job() {
            private int failed;
            private String msg;

            @Override
            boolean run() {
                for (Map.Entry<String, Integer> entry : toWrite.entrySet()) {
                    String[] parts = entry.getKey().split(":");
                    if (parts.length != 2) continue;
                    Protocol.Packet ack = link.ask(
                            link.protocol.setGesture(parts[0], parts[1], entry.getValue()),
                            Protocol.RSP_SET_GESTURE, 1500);
                    if (ack == null || ack.isRefusal()) {
                        failed++;
                    }
                }
                // Re-read authoritative gesture map from firmware
                link.ask(link.protocol.getGestures(), Protocol.RSP_GESTURES, 1500);
                if (failed == 0) {
                    msg = disable ? "All touch gestures disabled." : "Previous gestures restored.";
                    return true;
                }
                msg = (disable ? "Disabled with " : "Restored with ") + failed + " error(s).";
                return false;
            }

            @Override
            void done(boolean ok) {
                gesturesBusy = false;
                if (!disable && ok) {
                    prefs.edit().remove("saved_gestures_json").apply();
                }
                if (done != null) done.done(ok, msg);
                notifyChanged();
            }
        });
    }

    void setGesture(final String side, final String touch, final int action, final Done done) {
        final String key = side + ":" + touch;
        link.submit(new Link.Job() {
            private String msg = "Gesture rejected";

            @Override
            boolean run() {
                Protocol.Packet ack = link.ask(
                        link.protocol.setGesture(side, touch, action), Protocol.RSP_SET_GESTURE);
                if (ack == null) {
                    msg = "No response from earbuds";
                    return false;
                }
                if (ack.isRefusal()) {
                    msg = "Rejected by T310 firmware (status " + ack.status() + ")";
                    return false;
                }
                Protocol.Packet check = link.ask(link.protocol.getGestures(), Protocol.RSP_GESTURES);
                if (check != null && check.isOk()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Integer> map = (Map<String, Integer>) check.values.get("gestures");
                    if (map != null && map.containsKey(key)) {
                        int actual = map.get(key);
                        if (actual != action) {
                            msg = "Firmware did not persist that action (reported 0x"
                                    + Integer.toHexString(actual) + ")";
                            return false;
                        }
                    }
                }
                msg = "Gesture updated";
                return true;
            }

            @Override
            void done(boolean ok) {
                if (ok) gestures.put(key, action);
                if (done != null) done.done(ok, msg);
                notifyChanged();
            }
        });
    }

    void setFeatureSwitch(final String name, final boolean on, final Done done) {
        link.submit(new Link.Job() {
            private String msg = "Switch update failed";

            @Override
            boolean run() {
                int expected = ("volumeEnhancement".equals(name) || "volumeEnhancer".equals(name))
                        ? Protocol.RSP_SET_VOLUME_ENHANCER
                        : Protocol.RSP_SET_FEATURE;
                Protocol.Packet ack = link.ask(link.protocol.setFeature(name, on), expected);
                if (ack == null) {
                    msg = "No response from T310";
                    return false;
                }
                if (ack.isRefusal()) {
                    msg = "Not supported by T310 firmware (status " + ack.status() + ")";
                    return false;
                }
                if ("volumeEnhancement".equals(name) || "volumeEnhancer".equals(name)) {
                    link.ask(link.protocol.getVolumeEnhancer(), Protocol.RSP_VOLUME_ENHANCER);
                } else {
                    link.ask(link.protocol.getFeatures(), Protocol.RSP_FEATURES);
                }
                msg = "Updated " + name;
                return true;
            }

            @Override
            void done(boolean ok) {
                if (done != null) done.done(ok, msg);
                notifyChanged();
            }
        });
    }

    void deviceAction(final String codeHex, final int action, final Done done) {
        link.submit(new Link.Job() {
            private String msg = "Device action failed";

            @Override
            boolean run() {
                Protocol.Packet ack = link.ask(
                        link.protocol.deviceAction(codeHex, action), Protocol.RSP_DEVICE_ACTION);
                if (ack == null || ack.isRefusal()) {
                    msg = ack == null ? "No response" : "Rejected (status " + ack.status() + ")";
                    return false;
                }
                SystemClock.sleep(300);
                link.ask(link.protocol.getDevices(), Protocol.RSP_DEVICES);
                msg = "Action sent";
                return true;
            }

            @Override
            void done(boolean ok) {
                if (done != null) done.done(ok, msg);
                notifyChanged();
            }
        });
    }

    void ring(final boolean on, final String side, final Done done) {
        main.removeCallbacks(stopRingTask);
        if (!on) {
            finderTone.stop();
            ringing = false;
            ringingSide = "none";
            final boolean shouldRestoreSpatial = restoreSpatialAfterRing;
            restoreSpatialAfterRing = false;
            if (connected && shouldRestoreSpatial) {
                link.submit(new Link.Job() {
                    @Override
                    boolean run() {
                        link.ask(link.protocol.setFeature("spatialAudio", true), Protocol.RSP_SET_FEATURE, 1000, false);
                        link.ask(link.protocol.getFeatures(), Protocol.RSP_FEATURES, 1000, false);
                        return true;
                    }
                });
            }
            if (done != null) done.done(true, "Stopped ringing.");
            notifyChanged();
            return;
        }

        // Temporarily disable Spatial Audio when isolating L/R so earbud DSP doesn't cross-feed ears
        if (!"both".equals(side) && connected && Boolean.TRUE.equals(features.get("spatialAudio"))) {
            restoreSpatialAfterRing = true;
            link.submit(new Link.Job() {
                @Override
                boolean run() {
                    link.ask(link.protocol.setFeature("spatialAudio", false), Protocol.RSP_SET_FEATURE, 1000, false);
                    return true;
                }
            });
        }

        // Start stereo A2DP locator tone (chime or boosted looped high-pitch clip)
        String activeMode = finderMode();
        String err = finderTone.start(side, activeMode, new FinderTone.Callback() {
            @Override
            public void onStopped() {
                ringing = false;
                ringingSide = "none";
                if (restoreSpatialAfterRing && connected) {
                    restoreSpatialAfterRing = false;
                    link.submit(new Link.Job() {
                        @Override
                        boolean run() {
                            link.ask(link.protocol.setFeature("spatialAudio", true), Protocol.RSP_SET_FEATURE, 1000, false);
                            link.ask(link.protocol.getFeatures(), Protocol.RSP_FEATURES, 1000, false);
                            return true;
                        }
                    });
                }
                notifyChanged();
            }
        });
        if (err != null) {
            if (done != null) done.done(false, err);
            notifyChanged();
            return;
        }
        ringing = true;
        ringingSide = side;
        String label = "both".equals(side) ? "both earbuds" : side + " earbud";
        if (done != null) done.done(true, "Playing finder tone on " + label + " (max volume).");
        notifyChanged();
    }

    private final Runnable stopRingTask = new Runnable() {
        @Override
        public void run() {
            if (ringing) ring(false, "both", null);
        }
    };

    void refreshBattery(final Done done) {
        if (!connected) {
            if (done != null) done.done(false, "Not connected");
            return;
        }
        link.submit(new Link.Job() {
            @Override
            boolean run() {
                Protocol.Packet fw = link.ask(link.protocol.firmware(), Protocol.RSP_FIRMWARE, 1200);
                Protocol.Packet bat = link.ask(link.protocol.battery(), Protocol.RSP_BATTERY, 1200);
                link.ask(link.protocol.getNoise(), Protocol.RSP_NOISE, 1200);
                return (bat != null && bat.isOk()) || (fw != null && fw.isOk());
            }

            @Override
            void done(boolean ok) {
                if (done != null) done.done(ok, ok ? "Refreshed" : "No response");
                notifyChanged();
            }
        });
    }

    // --- Preferences ---

    boolean optAutoConnect() {
        return prefs.getBoolean("auto_connect", true);
    }

    boolean optBackgroundService() {
        return prefs.getBoolean("background_service", false);
    }

    boolean optLowBatteryAlert() {
        return prefs.getBoolean("low_battery_alert", true);
    }

    void setOption(String key, boolean value) {
        prefs.edit().putBoolean(key, value).apply();
        if ("background_service".equals(key)) {
            if (value && connected) StatusService.start(this);
            else if (!value) StatusService.stop();
        }
        notifyChanged();
    }

    String themeChoice() {
        return prefs.getString("theme", "dark");
    }

    void setThemeChoice(String choice) {
        if (Arrays.asList("auto", "dark", "light").contains(choice)) {
            prefs.edit().putString("theme", choice).apply();
        }
    }

    String colorOverride() {
        return prefs.getString("color_override", "auto");
    }

    void setColorOverride(String choice) {
        if (Arrays.asList("auto", "white", "purple", "black").contains(choice)) {
            prefs.edit().putString("color_override", choice).apply();
            notifyChanged();
        }
    }

    /** Returns the active earbud colorway used by both the UI and home-screen widgets. */
    String activeColor() {
        String override = colorOverride();
        if ("white".equals(override) || "purple".equals(override) || "black".equals(override)) {
            return override;
        }
        // Confirmed from real T310 0x010B responses: 1 = Agile White, 10 (0x0A) = Monet Purple;
        // any other reported code defaults to Vibrant Black (the only remaining T310 colorway).
        if (colorId != null) {
            if (colorId == 1) return "white";
            if (colorId == 10) return "purple";
            return "black";
        }
        return "white";
    }

    void clearStats() {
        log.clearAll();
        notifyChanged();
    }

    void clearTrace() {
        link.clearTrace();
        notifyChanged();
    }

    void copyText(String label, String text) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
    }

    String finderMode() {
        String m = prefs.getString("finder_mode", FinderTone.MODE_CHIME);
        return FinderTone.MODE_HIGH_PITCH.equals(m) ? FinderTone.MODE_HIGH_PITCH : FinderTone.MODE_CHIME;
    }

    void setFinderMode(String mode) {
        String clean = FinderTone.MODE_HIGH_PITCH.equals(mode)
                ? FinderTone.MODE_HIGH_PITCH
                : FinderTone.MODE_CHIME;
        prefs.edit().putString("finder_mode", clean).apply();
        notifyChanged();
    }

    void clearCrashReport() {
        LastCrash.clear(prefs);
        notifyChanged();
    }

    // --- Phone-side Pro EQ controls ---

    void setProEqEnabled(boolean on, Done done) {
        proEq.setEnabled(on);
        if (on && connected) {
            StatusService.start(this);
            if (proEq.shouldFlattenBudsNow()) {
                selectEq(0, null);
            }
        }
        if (done != null) {
            done.done(true, on ? "Pro EQ enabled." : "Pro EQ disabled.");
        }
    }

    void setProEqOption(String key, boolean val, Done done) {
        proEq.setOption(key, val);
        if ("auto_flatten".equals(key) && val && connected && proEq.shouldFlattenBudsNow()) {
            selectEq(0, null);
        }
        if (done != null) done.done(true, "");
    }

    void applyProEqPreset(String id, Done done) {
        boolean ok = proEq.applyPreset(id);
        if (ok && connected && proEq.shouldFlattenBudsNow()) {
            selectEq(0, null);
        }
        if (done != null) done.done(ok, ok ? ("Applied " + proEq.activePresetName()) : "Unknown preset.");
    }

    void setProEqBand(int index, float db) {
        proEq.setBandGain(index, db);
    }

    void setProEqPreamp(float db) {
        proEq.setPreamp(db);
    }

    void autoProEqPreamp(Done done) {
        proEq.autoPreamp();
        if (done != null) done.done(true, "Preamp adjusted to prevent clipping.");
    }

    boolean isProEqEnabled() {
        return proEq != null && proEq.isEnabled();
    }

    // --- Read-only accessors for service, widget, tile ---

    boolean isConnected() {
        return connected;
    }

    String mode() {
        return mode == null ? "OFF" : mode;
    }

    Battery battery() {
        return battery;
    }

    String deviceDisplayName() {
        return link.deviceName() != null ? link.deviceName() : "realme Buds T310";
    }

    PendingIntent openAppIntent() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    // --- Snapshot for WebView UI ---

    @android.annotation.SuppressLint("MissingPermission")
    JSONObject snapshot() {
        try {
            JSONObject s = new JSONObject();
            String missing = connected ? null : missingPrerequisite();
            s.put("connected", connected);
            s.put("linkState", linkState);
            s.put("linkDetail", linkDetail);
            s.put("missing", orNull(missing));
            s.put("deviceName", deviceDisplayName());
            s.put("deviceAddress", orNull(link.deviceAddress()));
            s.put("activeUuid", orNull(link.activeUuid()));
            s.put("preferredAddress", orNull(prefs.getString("preferred_address", null)));
            s.put("probing", probing);

            // Paired devices list for manual selection
            JSONArray pairedArr = new JSONArray();
            if (missing == null || "pairing".equals(missing)) {
                for (BluetoothDevice d : link.pairedCandidates()) {
                    String n = d.getName() == null ? "Unknown" : d.getName();
                    pairedArr.put(new JSONObject()
                            .put("name", n)
                            .put("address", d.getAddress())
                            .put("isT310", n.toLowerCase(Locale.ROOT).contains("t310")));
                }
            }
            s.put("pairedDevices", pairedArr);

            // Firmware
            s.put("firmware", orNull(firmware));
            s.put("firmwareParts", new JSONObject(firmwareParts));
            s.put("colorId", orNull(colorId));
            s.put("colorRaw", orNull(colorRaw));
            s.put("colorOverride", colorOverride());

            // Battery
            s.put("battery", new JSONObject()
                    .put("left", orNull(battery.left))
                    .put("right", orNull(battery.right))
                    .put("case", orNull(battery.box))
                    .put("chargingLeft", battery.chargingLeft)
                    .put("chargingRight", battery.chargingRight)
                    .put("chargingCase", battery.chargingBox)
                    .put("updatedAt", battery.updatedAt > 0 ? battery.updatedAt : JSONObject.NULL));

            // Noise control
            s.put("mode", orNull(mode));
            s.put("modeRaw", orNull(modeRaw));
            s.put("ancCycleMask", orNull(ancCycleMask));

            // EQ
            s.put("currentEqId", orNull(currentEqId));
            JSONArray presetsArr = new JSONArray();
            for (int i = 0; i < Protocol.T310_PRESETS.length; i++) {
                presetsArr.put(new JSONObject()
                        .put("id", i)
                        .put("name", Protocol.T310_PRESETS[i]));
            }
            s.put("eqPresets", presetsArr);
            JSONArray customsArr = new JSONArray();
            for (Protocol.EqProfile p : customEqs) {
                JSONArray freqs = new JSONArray();
                JSONArray gains = new JSONArray();
                for (int f : p.freqs) freqs.put(f);
                for (int g : p.gains) gains.put(g);
                customsArr.put(new JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("selected", p.selected)
                        .put("minDb", p.minDb)
                        .put("maxDb", p.maxDb)
                        .put("freqs", freqs)
                        .put("gains", gains));
            }
            s.put("customEqs", customsArr);
            JSONArray defFreqs = new JSONArray();
            for (int f : Protocol.T310_EQ_FREQS) defFreqs.put(f);
            s.put("defaultEqFreqs", defFreqs);

            // Gestures
            JSONObject gObj = new JSONObject();
            for (Map.Entry<String, Integer> e : gestures.entrySet()) gObj.put(e.getKey(), e.getValue());
            s.put("gestures", gObj);
            s.put("gesturesBusy", gesturesBusy);
            s.put("hasSavedGestures", prefs.contains("saved_gestures_json"));
            JSONObject glObj = new JSONObject();
            for (Map.Entry<Integer, String> e : Protocol.GESTURE_LABELS.entrySet()) {
                glObj.put(String.valueOf(e.getKey()), e.getValue());
            }
            s.put("gestureLabels", glObj);

            // Features / switches
            s.put("features", new JSONObject(features));
            s.put("volumeEnhancer", orNull(volumeEnhancer));
            s.put("worn", orNull(worn));
            s.put("abilitiesRaw", orNull(abilitiesRaw));
            s.put("canRing", orNull(canRingAbility));
            s.put("canEq", orNull(canEqAbility));
            s.put("ringing", ringing);
            s.put("ringingSide", ringingSide);
            s.put("finderMode", finderMode());

            // Dual devices
            JSONArray peersArr = new JSONArray();
            for (Protocol.PairedPeer p : peerDevices) {
                peersArr.put(new JSONObject()
                        .put("name", p.name)
                        .put("address", p.address)
                        .put("code", p.code)
                        .put("connected", p.connected)
                        .put("isThisDevice", p.isThisDevice)
                        .put("isPlaying", p.isPlaying));
            }
            s.put("peerDevices", peersArr);

            // Capabilities
            s.put("capabilities", new JSONObject(capabilities));
            JSONArray psArr = new JSONArray();
            for (String line : probeSummary) psArr.put(line);
            s.put("probeSummary", psArr);

            // Trace
            JSONArray traceArr = new JSONArray();
            for (String line : link.getTrace()) traceArr.put(line);
            s.put("trace", traceArr);

            // Local stats
            s.put("stats", log.toJson());

            // Phone-side Pro EQ (10-band DynamicsProcessing)
            s.put("proEq", proEq.snapshot());

            // Options
            s.put("autoConnect", optAutoConnect());
            s.put("backgroundService", optBackgroundService());
            s.put("lowBatteryAlert", optLowBatteryAlert());
            s.put("theme", themeChoice());
            s.put("crashReport", orNull(LastCrash.read(prefs)));
            return s;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object orNull(Object o) {
        return o == null ? JSONObject.NULL : o;
    }
}
