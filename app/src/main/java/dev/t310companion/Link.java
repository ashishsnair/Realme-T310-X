package dev.t310companion;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Single-connection RFCOMM/SPP link to the realme Buds T310.
 *
 * <p>Uses the T310-verified Serial Port Profile UUID first, with fallback to the OPPOv1 UUID seen
 * on Buds Air 7. All blocking socket operations run sequentially on one worker thread.
 */
@SuppressLint("MissingPermission") // Caller checks Bluetooth permission before connecting.
final class Link {
    private static final String TAG = "T310Link";
    static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    static final UUID OPPO_UUID = UUID.fromString("0000079A-D102-11E1-9B23-00025B00A5A5");

    private static final int[] RETRY_SECONDS = {3, 6, 12, 24, 45, 60};
    private static final long RESPONSE_TIMEOUT_MS = 2000;
    private static final int MAX_LOG_ENTRIES = 120;

    interface Listener {
        void onStateChanged(String state, String detail);

        void onMessage(Protocol.Packet packet);

        boolean mayConnect();

        boolean isWaiting();
    }

    abstract static class Job {
        abstract boolean run();

        void done(boolean ok) {}
    }

    final Protocol protocol = new Protocol();
    private final BluetoothAdapter adapter;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final ArrayBlockingQueue<Protocol.Packet> answers = new ArrayBlockingQueue<>(32);
    private final Deque<String> trace = new ArrayDeque<>(MAX_LOG_ENTRIES);

    private volatile int awaitedCmd = -1;
    private volatile int awaitedSeq = -1;
    private volatile boolean suppressRxTrace;
    private volatile BluetoothSocket socket;
    private volatile boolean connected;
    private volatile boolean connecting;
    private volatile String deviceAddress;
    private volatile String deviceName;
    private volatile String activeUuid;
    private volatile String lastError;
    private volatile String preferredAddress;
    private volatile boolean manualDisconnect;

    private int attempts;
    private Future<?> scheduledRetry;

    Link(BluetoothAdapter adapter, Listener listener) {
        this.adapter = adapter;
        this.listener = listener;
    }

    boolean isConnected() {
        return connected;
    }

    boolean isConnecting() {
        return connecting;
    }

    String deviceName() {
        return deviceName;
    }

    String deviceAddress() {
        return deviceAddress;
    }

    String activeUuid() {
        return activeUuid;
    }

    String lastError() {
        return lastError;
    }

    void setPreferredAddress(String address) {
        this.preferredAddress = address;
    }

    boolean isCurrent(BluetoothDevice device) {
        return device != null && device.getAddress().equals(deviceAddress);
    }

    private void addTrace(String dir, String text) {
        String entry = String.format(Locale.ROOT, "%tT.%tL %s %s",
                System.currentTimeMillis(), System.currentTimeMillis(), dir, text);
        synchronized (trace) {
            if (trace.size() >= MAX_LOG_ENTRIES) trace.removeFirst();
            trace.addLast(entry);
        }
    }

    List<String> getTrace() {
        synchronized (trace) {
            return new ArrayList<>(trace);
        }
    }

    void clearTrace() {
        synchronized (trace) {
            trace.clear();
        }
    }

    void submit(final Job job) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    ok = job.run();
                } catch (RuntimeException e) {
                    Log.w(TAG, "Worker job failed", e);
                    addTrace("ERR", String.valueOf(e.getMessage()));
                }
                final boolean res = ok;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        job.done(res);
                    }
                });
            }
        });
    }

    // --- Connection lifecycle ---

    synchronized void wake() {
        manualDisconnect = false;
        attempts = 0;
        schedule(0);
    }

    synchronized void wakeSoon() {
        if (manualDisconnect) return;
        attempts = 0;
        schedule(RETRY_SECONDS[0]);
    }

    synchronized void rest() {
        if (scheduledRetry != null) {
            scheduledRetry.cancel(false);
            scheduledRetry = null;
        }
    }

    synchronized void manualDisconnect(final Runnable beforeClose) {
        manualDisconnect = true;
        rest();
        if (!connected && !connecting) {
            publishState("disconnected", "Disconnected");
            return;
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                if (beforeClose != null && connected) {
                    try {
                        beforeClose.run();
                    } catch (RuntimeException e) {
                        Log.w(TAG, "Pre-disconnect hook failed", e);
                    }
                }
                dropInternal("Disconnected by user", false);
            }
        });
    }

    private synchronized void schedule(int seconds) {
        if (scheduledRetry != null) scheduledRetry.cancel(false);
        scheduledRetry = worker.schedule(new Runnable() {
            @Override
            public void run() {
                attempt();
            }
        }, seconds, TimeUnit.SECONDS);
    }

    private void attempt() {
        if (manualDisconnect || connected || connecting || !listener.mayConnect()) return;
        if (connectNow()) return;
        synchronized (this) {
            if (manualDisconnect) return;
            if (attempts >= RETRY_SECONDS.length && !listener.isWaiting()) return;
            int wait = RETRY_SECONDS[Math.min(attempts, RETRY_SECONDS.length - 1)];
            attempts++;
            schedule(wait);
        }
    }

    BluetoothDevice findTargetDevice() {
        if (adapter == null) return null;
        BluetoothDevice best = null;
        int bestScore = 0;
        try {
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                int s = scoreDevice(d, preferredAddress);
                if (s > bestScore) {
                    bestScore = s;
                    best = d;
                }
            }
        } catch (SecurityException e) {
            return null;
        }
        return best;
    }

    static int scoreDevice(BluetoothDevice device, String preferredAddr) {
        if (preferredAddr != null && preferredAddr.equals(device.getAddress())) return 100;
        String name = device.getName() == null ? "" : device.getName().toLowerCase(Locale.ROOT);
        int score = 0;
        if (name.contains("t310")) score = 20;
        else if (name.contains("realme") && name.contains("buds")) score = 5;
        ParcelUuid[] uuids = device.getUuids();
        if (uuids != null) {
            for (ParcelUuid u : uuids) {
                if (SPP_UUID.equals(u.getUuid())) score += 2;
                else if (OPPO_UUID.equals(u.getUuid())) score += 1;
            }
        }
        return score;
    }

    List<BluetoothDevice> pairedCandidates() {
        List<BluetoothDevice> list = new ArrayList<>();
        if (adapter == null) return list;
        try {
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                list.add(d);
            }
        } catch (SecurityException ignored) {}
        return list;
    }

    private boolean connectNow() {
        BluetoothDevice target = findTargetDevice();
        if (target == null) {
            lastError = "realme Buds T310 is not paired with this phone.";
            publishState("disconnected", lastError);
            return false;
        }
        connecting = true;
        deviceName = target.getName() == null ? "realme Buds T310" : target.getName();
        deviceAddress = target.getAddress();
        publishState("connecting", "Connecting to " + deviceName + "...");

        // Ensure no stale socket remains open.
        closeSocket(socket);
        socket = null;

        // Try SPP first (confirmed on T310), then fallback to OPPOv1 UUID if advertised/needed.
        UUID[] uuids = hasUuid(target, OPPO_UUID)
                ? new UUID[] {SPP_UUID, OPPO_UUID}
                : new UUID[] {SPP_UUID, OPPO_UUID};

        BluetoothSocket opened = null;
        String usedUuid = null;
        String lastIoErr = null;
        for (UUID uuid : uuids) {
            for (boolean secure : new boolean[] {true, false}) {
                try {
                    addTrace("SYS", "Trying " + uuid + (secure ? " (secure)" : " (insecure)"));
                    BluetoothSocket candidate = secure
                            ? target.createRfcommSocketToServiceRecord(uuid)
                            : target.createInsecureRfcommSocketToServiceRecord(uuid);
                    candidate.connect();
                    opened = candidate;
                    usedUuid = uuid.toString();
                    break;
                } catch (IOException | SecurityException e) {
                    lastIoErr = e.getMessage();
                    addTrace("ERR", "Connect failed (" + (secure ? "sec" : "insec") + "): " + lastIoErr);
                }
            }
            if (opened != null) break;
        }

        connecting = false;
        if (opened == null) {
            String msg = friendlyConnectError(lastIoErr);
            lastError = msg;
            publishState("error", msg);
            return false;
        }

        socket = opened;
        activeUuid = usedUuid;
        lastError = null;
        connected = true;
        addTrace("SYS", "Connected via " + usedUuid);
        startReader(opened);
        publishState("connected", "Connected to " + deviceName);
        return true;
    }

    private static boolean hasUuid(BluetoothDevice device, UUID uuid) {
        try {
            ParcelUuid[] list = device.getUuids();
            if (list == null) return false;
            for (ParcelUuid u : list) {
                if (uuid.equals(u.getUuid())) return true;
            }
        } catch (SecurityException ignored) {}
        return false;
    }

    private static String friendlyConnectError(String raw) {
        String base = "Could not open control channel.";
        if (raw == null || raw.isEmpty()) {
            return base + " Close realme Link if it is running — T310 accepts only one control connection at a time.";
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("read failed") || lower.contains("closed") || lower.contains("refused")
                || lower.contains("busy") || lower.contains("in use")) {
            return "Control channel busy or rejected. Close realme Link (or another companion app) and make sure the earbuds are out of the case or lid is open.";
        }
        return base + " (" + raw + ") Close realme Link if running and try again.";
    }

    void drop(String reason) {
        dropInternal(reason, true);
    }

    private void dropInternal(String reason, boolean allowAutoRetry) {
        BluetoothSocket old;
        synchronized (this) {
            old = socket;
            socket = null;
            connecting = false;
            if (!connected && old == null) {
                if (reason != null) publishState("disconnected", reason);
                return;
            }
            connected = false;
            activeUuid = null;
        }
        closeSocket(old);
        addTrace("SYS", "Disconnected: " + reason);
        publishState("disconnected", reason == null ? "Disconnected" : reason);
        if (allowAutoRetry && !manualDisconnect) {
            wakeSoon();
        }
    }

    private static void closeSocket(BluetoothSocket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {}
    }

    private void publishState(final String state, final String detail) {
        main.post(new Runnable() {
            @Override
            public void run() {
                listener.onStateChanged(state, detail);
            }
        });
    }

    // --- IO ---

    private void startReader(final BluetoothSocket src) {
        new Thread("t310-rfcomm-reader") {
            @Override
            public void run() {
                Protocol.FrameParser parser = new Protocol.FrameParser();
                byte[] buf = new byte[1024];
                try {
                    InputStream in = src.getInputStream();
                    int n;
                    while (src == socket && (n = in.read(buf)) >= 0) {
                        if (n == 0) continue;
                        List<Protocol.Packet> packets = parser.push(buf, n);
                        for (Protocol.Packet pkt : packets) {
                            if (!suppressRxTrace || pkt.cmd == Protocol.RSP_NEWS || pkt.isRefusal()) {
                                addTrace("RX ", String.format(Locale.ROOT, "0x%04X seq=%d %s",
                                        pkt.cmd, pkt.seq, Protocol.toHex(pkt.data)));
                            }
                            dispatch(pkt);
                        }
                    }
                    if (src == socket) dropInternal("Earbuds closed the control connection", true);
                } catch (IOException e) {
                    if (src == socket) {
                        dropInternal("Connection lost: " + e.getMessage(), true);
                    }
                }
            }
        }.start();
    }

    private void dispatch(final Protocol.Packet pkt) {
        int cmd = awaitedCmd;
        if (cmd >= 0 && pkt.cmd == cmd) {
            if (awaitedSeq < 0 || pkt.seq == awaitedSeq || answers.isEmpty()) {
                answers.offer(pkt);
            }
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                listener.onMessage(pkt);
            }
        });
    }

    boolean send(byte[] frame) {
        return send(frame, true);
    }

    boolean send(byte[] frame, boolean logTrace) {
        BluetoothSocket current = socket;
        if (current == null || !connected) return false;
        try {
            if (logTrace && frame.length >= 6) {
                int cmd = (frame[4] & 0xFF) | ((frame[5] & 0xFF) << 8);
                int seq = frame.length >= 7 ? (frame[6] & 0xFF) : -1;
                addTrace("TX ", String.format(Locale.ROOT, "0x%04X seq=%d %s",
                        cmd, seq, Protocol.toHex(frame)));
            }
            synchronized (this) {
                current.getOutputStream().write(frame);
                current.getOutputStream().flush();
            }
            return true;
        } catch (IOException e) {
            addTrace("ERR", "Write failed: " + e.getMessage());
            dropInternal("Write failed: " + e.getMessage(), true);
            return false;
        }
    }

    /** Sends a frame and waits for {@code expectedCmd} on the worker thread. */
    Protocol.Packet ask(byte[] frame, int expectedCmd) {
        return ask(frame, expectedCmd, RESPONSE_TIMEOUT_MS, true);
    }

    Protocol.Packet ask(byte[] frame, int expectedCmd, long timeoutMs) {
        return ask(frame, expectedCmd, timeoutMs, true);
    }

    Protocol.Packet ask(byte[] frame, int expectedCmd, long timeoutMs, boolean logTrace) {
        answers.clear();
        awaitedCmd = expectedCmd;
        awaitedSeq = -1;
        suppressRxTrace = !logTrace;
        try {
            if (!send(frame, logTrace)) return null;
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline && connected) {
                long left = Math.max(50, deadline - System.currentTimeMillis());
                Protocol.Packet pkt = answers.poll(left, TimeUnit.MILLISECONDS);
                if (pkt == null) return null;
                if (pkt.cmd == expectedCmd) return pkt;
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            awaitedCmd = -1;
            awaitedSeq = -1;
            suppressRxTrace = false;
        }
    }
}
