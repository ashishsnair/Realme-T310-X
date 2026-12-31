package dev.t310companion;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * realme "TL" / OPPOv1 protocol implementation for realme Buds T310.
 *
 * <p>Verified T310 base protocol from {@code madesh-ops/realme-buds-control} (tested on firmware
 * 1.1.0.45 over SPP {@code 00001101-0000-1000-8000-00805F9B34FB}). Extended probe commands are
 * derived from {@code samiifound/Earshot} (OPPOv1 / Buds Air 7) and MUST be runtime-verified
 * against the connected T310 firmware before trusting them.
 *
 * <p>Frame:  {@code AA <varint len> <ctrl> 00 <packet>}  where {@code len = packet.length + 2}.
 * Packet: {@code <cmd u16 LE> <seq u8> <payloadLen u16 LE> <payload>}.
 * Response commands set bit 15 ({@code cmd | 0x8000}); payload[0] is status (0 = success).
 */
final class Protocol {
    static final int SYNC = 0xAA;
    static final int RESPONSE_BIT = 0x8000;

    // --- Commands confirmed on realme Buds T310 (realme-buds-control) ---
    static final int CMD_FIRMWARE = 0x0105;
    static final int CMD_BATTERY = 0x0106;
    static final int CMD_GET_NOISE = 0x010C;
    static final int CMD_GET_EQ = 0x010F;
    static final int CMD_GET_ALL_EQ = 0x0122;
    static final int CMD_SET_NOISE = 0x0404;
    static final int CMD_SELECT_EQ = 0x0406;
    static final int CMD_SET_CUSTOM_EQ = 0x0418;

    // --- Commands from Earshot / OPPOv1 (MUST be runtime-probed on T310) ---
    static final int CMD_HELLO = 0x0100;
    static final int CMD_GET_GESTURES = 0x0108;
    static final int CMD_GET_WORN = 0x0109;
    static final int CMD_GET_COLOR = 0x010B;
    static final int CMD_GET_FEATURES = 0x010D;
    static final int CMD_GET_VOLUME_ENHANCER = 0x0110;
    static final int CMD_GET_DEVICES = 0x0112;
    static final int CMD_RING = 0x0400;
    static final int CMD_SET_GESTURE = 0x0401;
    static final int CMD_SET_FEATURE = 0x0403;
    static final int CMD_SET_VOLUME_ENHANCER = 0x0407;
    static final int CMD_DEVICE_ACTION = 0x040B;
    static final int CMD_AUTH = 0x8500;

    // --- Unsolicited notifications from earbuds ---
    static final int RSP_NEWS = 0x0204;
    static final int RSP_EQ_CHANGED = 0x0504;

    // --- Response command IDs ---
    static final int RSP_ABILITIES = CMD_HELLO | RESPONSE_BIT;
    static final int RSP_FIRMWARE = CMD_FIRMWARE | RESPONSE_BIT;
    static final int RSP_BATTERY = CMD_BATTERY | RESPONSE_BIT;
    static final int RSP_GESTURES = CMD_GET_GESTURES | RESPONSE_BIT;
    static final int RSP_WORN = CMD_GET_WORN | RESPONSE_BIT;
    static final int RSP_COLOR = CMD_GET_COLOR | RESPONSE_BIT;
    static final int RSP_NOISE = CMD_GET_NOISE | RESPONSE_BIT;
    static final int RSP_FEATURES = CMD_GET_FEATURES | RESPONSE_BIT;
    static final int RSP_EQ = CMD_GET_EQ | RESPONSE_BIT;
    static final int RSP_VOLUME_ENHANCER = CMD_GET_VOLUME_ENHANCER | RESPONSE_BIT;
    static final int RSP_DEVICES = CMD_GET_DEVICES | RESPONSE_BIT;
    static final int RSP_EQ_PRESETS = CMD_GET_ALL_EQ | RESPONSE_BIT;
    static final int RSP_RING = CMD_RING | RESPONSE_BIT;
    static final int RSP_SET_GESTURE = CMD_SET_GESTURE | RESPONSE_BIT;
    static final int RSP_SET_FEATURE = CMD_SET_FEATURE | RESPONSE_BIT;
    static final int RSP_SET_NOISE = CMD_SET_NOISE | RESPONSE_BIT;
    static final int RSP_SELECT_EQ = CMD_SELECT_EQ | RESPONSE_BIT;
    static final int RSP_SET_VOLUME_ENHANCER = CMD_SET_VOLUME_ENHANCER | RESPONSE_BIT;
    static final int RSP_DEVICE_ACTION = CMD_DEVICE_ACTION | RESPONSE_BIT;
    static final int RSP_SET_CUSTOM_EQ = CMD_SET_CUSTOM_EQ | RESPONSE_BIT;

    // --- Noise control wire values (T310 confirmed: 0x01, 0x02, 0x08) ---
    static final int MODE_NORMAL = 0x01;
    static final int MODE_TRANSPARENCY = 0x02;
    static final int MODE_ANC = 0x08;
    // Extended ANC values seen on other OPPOv1 models (NOT confirmed on T310)
    static final int MODE_ANC_MILD = 0x04;
    static final int MODE_ANC_MODERATE = 0x10;
    static final int MODE_ANC_SMART = 0x20;

    // --- Custom EQ constants (T310 verified) ---
    static final int EQ_ADD = 1;
    static final int EQ_MODIFY = 2;
    static final int EQ_DELETE = 3;
    static final int EQ_MIN_DB = -6;
    static final int EQ_MAX_DB = 6;
    static final int MAX_CUSTOM_EQS = 3;
    static final int[] T310_EQ_FREQS = {50, 250, 1000, 4000, 8000, 16000};
    static final String[] T310_PRESETS = {
        "Nature Balance",
        "Bass Boost",
        "Clear Vocals",
        "Clear Bass"
    };

    // Ability bit indices (from Earshot OPPOv1 spec)
    private static final int[] CAN_RING_BITS = {5};
    private static final int[] CAN_EQ_BITS = {10, 34};

    // Known touch area & actions (from Earshot OPPOv1 spec)
    static final int TOUCH_AREA = 0x01;
    static final List<String> SIDES = Arrays.asList("left", "right");
    // Note: single=1, double=2, triple=3, hold=4. We probe all 4 so T310 decides what it supports.
    static final List<String> TOUCHES = Arrays.asList("single", "double", "triple", "hold");

    static final Map<Integer, String> NOISE_MODES = new LinkedHashMap<>();
    static final Map<Integer, String> SWITCHES = new LinkedHashMap<>();
    static final Map<Integer, String> GESTURE_LABELS = new LinkedHashMap<>();

    static {
        NOISE_MODES.put(MODE_NORMAL, "OFF");
        NOISE_MODES.put(MODE_TRANSPARENCY, "TRANSPARENCY");
        NOISE_MODES.put(MODE_ANC, "ANC");
        NOISE_MODES.put(MODE_ANC_MILD, "ANC_MILD");
        NOISE_MODES.put(MODE_ANC_MODERATE, "ANC_MODERATE");
        NOISE_MODES.put(MODE_ANC_SMART, "ANC_SMART");

        SWITCHES.put(0x04, "inEar");
        SWITCHES.put(0x06, "gameMode");
        SWITCHES.put(0x08, "autoAnswer");
        SWITCHES.put(0x09, "voiceEnhancement");
        SWITCHES.put(0x11, "dualEnabled");
        SWITCHES.put(0x18, "hiRes");
        SWITCHES.put(0x1A, "windNoise");
        SWITCHES.put(0x1B, "spatialAudio");

        GESTURE_LABELS.put(0x00, "None");
        GESTURE_LABELS.put(0x01, "Play/Pause");
        GESTURE_LABELS.put(0x03, "Voice Assistant");
        GESTURE_LABELS.put(0x04, "Voice Assistant");
        GESTURE_LABELS.put(0x05, "Previous Track");
        GESTURE_LABELS.put(0x06, "Next Track");
        GESTURE_LABELS.put(0x08, "Noise Control");
        GESTURE_LABELS.put(0x0B, "Volume Up");
        GESTURE_LABELS.put(0x0C, "Volume Down");
        GESTURE_LABELS.put(0x0D, "Switch Device");
        GESTURE_LABELS.put(0x11, "Game Mode");
        GESTURE_LABELS.put(0x1A, "AI Translate");
        GESTURE_LABELS.put(0x1B, "AI Translate");
        GESTURE_LABELS.put(0x1F, "AI Assistant");
    }

    private static final byte[] AUTH_TOKEN = bytes(0x00, 0xB5, 0x50, 0xA0, 0x69);
    // All touch action codes known in OPPOv1 protocol to query during ASK_GESTURES
    private static final byte[] TOUCH_QUERY_ACTIONS =
            bytes(0x1F, 0x1B, 0x1A, 0x11, 0x0D, 0x0C, 0x0B, 0x08, 0x06, 0x05, 0x04, 0x03, 0x01, 0x00);

    static final class Packet {
        final int cmd;
        final int seq;
        final byte[] data;
        final byte[] raw;
        final Map<String, Object> values = new LinkedHashMap<>();

        Packet(int cmd, int seq, byte[] data, byte[] raw) {
            this.cmd = cmd;
            this.seq = seq;
            this.data = data;
            this.raw = raw;
        }

        int status() {
            return data.length > 0 ? (data[0] & 0xFF) : -1;
        }

        boolean isOk() {
            return data.length > 0 && data[0] == 0;
        }

        boolean isRefusal() {
            return data.length > 0 && data[0] != 0;
        }
    }

    static final class EqProfile {
        int id;
        String name;
        boolean selected;
        int minDb;
        int maxDb;
        int[] freqs;
        int[] gains;
    }

    static final class PairedPeer {
        String name;
        String address;
        String code;
        boolean connected;
        boolean isThisDevice;
        boolean isPlaying;
    }

    private int seq = 0;

    static byte[] bytes(int... vals) {
        byte[] out = new byte[vals.length];
        for (int i = 0; i < vals.length; i++) out[i] = (byte) vals[i];
        return out;
    }

    static String toHex(byte[] data) {
        if (data == null || data.length == 0) return "";
        StringBuilder sb = new StringBuilder(data.length * 3);
        for (int i = 0; i < data.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%02X", data[i] & 0xFF));
        }
        return sb.toString();
    }

    static String toHex(byte[] data, int count) {
        if (data == null || count <= 0) return "";
        int n = Math.min(data.length, count);
        StringBuilder sb = new StringBuilder(n * 3);
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%02X", data[i] & 0xFF));
        }
        return sb.toString();
    }

    private static void writeVarint(int n, ByteArrayOutputStream out) {
        int value = n;
        do {
            int b = value & 0x7F;
            value >>>= 7;
            if (value != 0) b |= 0x80;
            out.write(b);
        } while (value != 0);
    }

    synchronized int nextSeq() {
        int current = seq & 0xFF;
        seq = (seq + 1) & 0xFF;
        return current;
    }

    /** Builds a frame using the exact T310 varint OPPOv1 format. */
    synchronized byte[] buildFrame(int cmd, byte... payload) {
        return buildFrameWithSeq(cmd, nextSeq(), payload);
    }

    static byte[] buildFrameWithSeq(int cmd, int seqNum, byte... payload) {
        byte[] p = payload == null ? new byte[0] : payload;
        int packetLen = 5 + p.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream(4 + packetLen);
        out.write(SYNC);
        writeVarint(packetLen + 2, out);
        out.write(0x00);
        out.write(0x00);
        out.write(cmd & 0xFF);
        out.write((cmd >>> 8) & 0xFF);
        out.write(seqNum & 0xFF);
        out.write(p.length & 0xFF);
        out.write((p.length >>> 8) & 0xFF);
        out.write(p, 0, p.length);
        return out.toByteArray();
    }

    // --- Frame builders ---

    byte[] hello() {
        return buildFrame(CMD_HELLO);
    }

    byte[] auth() {
        return buildFrame(CMD_AUTH, AUTH_TOKEN);
    }

    byte[] firmware() {
        return buildFrame(CMD_FIRMWARE);
    }

    byte[] battery() {
        return buildFrame(CMD_BATTERY);
    }

    /** T310-verified payload: [0x01, 0x01]. */
    byte[] getNoise() {
        return buildFrame(CMD_GET_NOISE, bytes(0x01, 0x01));
    }

    byte[] getNoiseCycle() {
        return buildFrame(CMD_GET_NOISE, bytes(0x02, 0x01));
    }

    byte[] setNoise(String mode) {
        int wire = MODE_NORMAL;
        if ("ANC".equals(mode) || "ANC_MAX".equals(mode)) wire = MODE_ANC;
        else if ("TRANSPARENCY".equals(mode)) wire = MODE_TRANSPARENCY;
        else if ("ANC_MILD".equals(mode)) wire = MODE_ANC_MILD;
        else if ("ANC_MODERATE".equals(mode)) wire = MODE_ANC_MODERATE;
        else if ("ANC_SMART".equals(mode)) wire = MODE_ANC_SMART;
        return buildFrame(CMD_SET_NOISE, bytes(0x01, 0x01, wire));
    }

    byte[] setNoiseCycle(int mask) {
        return buildFrame(CMD_SET_NOISE, bytes(0x02, 0x01, mask & 0x0B));
    }

    byte[] getEq() {
        return buildFrame(CMD_GET_EQ);
    }

    byte[] getAllEqs() {
        return buildFrame(CMD_GET_ALL_EQ);
    }

    byte[] selectEq(int id) {
        return buildFrame(CMD_SELECT_EQ, bytes(id));
    }

    byte[] customEq(int action, int id, String name, int[] freqs, int[] gains) {
        byte[] nameBytes = (name == null ? "" : name).getBytes(StandardCharsets.UTF_8);
        int count = Math.min(freqs.length, gains.length);
        byte[] payload = new byte[6 + nameBytes.length + count * 3];
        payload[0] = (byte) action;
        payload[1] = (byte) EQ_MIN_DB; // 0xFA (-6)
        payload[2] = (byte) EQ_MAX_DB; // 0x06 (+6)
        payload[3] = (byte) id;
        payload[4] = (byte) nameBytes.length;
        System.arraycopy(nameBytes, 0, payload, 5, nameBytes.length);
        int at = 5 + nameBytes.length;
        payload[at++] = (byte) count;
        for (int i = 0; i < count; i++) {
            int f = freqs[i];
            int g = Math.max(EQ_MIN_DB, Math.min(EQ_MAX_DB, gains[i]));
            payload[at++] = (byte) (f & 0xFF);
            payload[at++] = (byte) ((f >>> 8) & 0xFF);
            payload[at++] = (byte) g;
        }
        return buildFrame(CMD_SET_CUSTOM_EQ, payload);
    }

    byte[] getGestures() {
        byte[] payload = new byte[TOUCH_QUERY_ACTIONS.length + 1];
        payload[0] = (byte) TOUCH_QUERY_ACTIONS.length;
        System.arraycopy(TOUCH_QUERY_ACTIONS, 0, payload, 1, TOUCH_QUERY_ACTIONS.length);
        return buildFrame(CMD_GET_GESTURES, payload);
    }

    byte[] setGesture(String side, String touch, int action) {
        int sideCode = SIDES.indexOf(side) + 1;   // left=1, right=2
        int touchCode = TOUCHES.indexOf(touch) + 1; // single=1, double=2, triple=3, hold=4
        if (sideCode <= 0 || touchCode <= 0) {
            throw new IllegalArgumentException("Invalid gesture: " + side + ":" + touch);
        }
        return buildFrame(CMD_SET_GESTURE, bytes(0x01, sideCode, TOUCH_AREA, touchCode, action));
    }

    byte[] getFeatures() {
        byte[] payload = new byte[SWITCHES.size() + 1];
        payload[0] = (byte) SWITCHES.size();
        int at = 1;
        for (int code : SWITCHES.keySet()) payload[at++] = (byte) code;
        return buildFrame(CMD_GET_FEATURES, payload);
    }

    byte[] setFeature(String name, boolean on) {
        if ("volumeEnhancement".equals(name) || "volumeEnhancer".equals(name)) {
            return buildFrame(CMD_SET_VOLUME_ENHANCER, bytes(on ? 1 : 0));
        }
        for (Map.Entry<Integer, String> entry : SWITCHES.entrySet()) {
            if (entry.getValue().equals(name)) {
                return buildFrame(CMD_SET_FEATURE, bytes(entry.getKey(), on ? 1 : 0));
            }
        }
        throw new IllegalArgumentException("Unknown feature: " + name);
    }

    byte[] getVolumeEnhancer() {
        return buildFrame(CMD_GET_VOLUME_ENHANCER);
    }

    byte[] getWorn() {
        return buildFrame(CMD_GET_WORN);
    }

    byte[] getColor() {
        return buildFrame(CMD_GET_COLOR);
    }

    byte[] getDevices() {
        return buildFrame(CMD_GET_DEVICES);
    }

    /** action: 0 disconnect, 1 connect, 2 forget. */
    byte[] deviceAction(String codeHex, int action) {
        byte[] payload = new byte[8];
        payload[0] = 0x01;
        for (int i = 0; i < 6; i++) {
            payload[i + 1] = (byte) Integer.parseInt(codeHex.substring(i * 2, i * 2 + 2), 16);
        }
        payload[7] = (byte) action;
        return buildFrame(CMD_DEVICE_ACTION, payload);
    }

    /** Standard Earshot ring command (both earbuds). */
    byte[] ring(boolean on) {
        return buildFrame(CMD_RING, bytes(on ? 1 : 0));
    }

    /** Optional per-side ring probe payload (state, side: 1=left, 2=right). */
    byte[] ringSide(boolean on, int side) {
        return buildFrame(CMD_RING, bytes(on ? 1 : 0, side));
    }

    // --- Streaming Frame Parser ---

    static final class FrameParser {
        private static final int MAX_FRAME_LEN = 65_536;
        private static final int MAX_BUFFER_LEN = 131_072;
        private byte[] buf = new byte[0];

        List<Packet> push(byte[] incoming, int count) {
            int combined = buf.length + count;
            byte[] data;
            if (combined > MAX_BUFFER_LEN) {
                int drop = combined - MAX_BUFFER_LEN;
                if (drop >= buf.length) {
                    data = Arrays.copyOf(incoming, count);
                } else {
                    data = Arrays.copyOfRange(buf, drop, buf.length + count);
                    System.arraycopy(incoming, 0, data, buf.length - drop, count);
                }
            } else {
                data = Arrays.copyOf(buf, combined);
                System.arraycopy(incoming, 0, data, buf.length, count);
            }
            List<Packet> out = new ArrayList<>();
            int start = 0;

            while (start < data.length) {
                if ((data[start] & 0xFF) != SYNC) {
                    start++;
                    continue;
                }
                int len = 0;
                int shift = 0;
                int at = start + 1;
                boolean complete = false;
                while (at < data.length && shift < 28) {
                    int b = data[at++] & 0xFF;
                    len |= (b & 0x7F) << shift;
                    shift += 7;
                    if ((b & 0x80) == 0) {
                        complete = true;
                        break;
                    }
                }
                if (!complete) {
                    if (shift < 28) break; // need more bytes
                    start++;
                    continue;
                }
                if (len < 0 || len > MAX_FRAME_LEN) {
                    start++;
                    continue;
                }
                if (at + len > data.length) break; // wait for full frame body

                byte[] body = Arrays.copyOfRange(data, at, at + len);
                byte[] rawFrame = Arrays.copyOfRange(data, start, at + len);
                if (body.length >= 2) {
                    int pktOffset = (body[0] & 0x03) != 0 ? Math.min(3, body.length) : 2;
                    if (body.length - pktOffset >= 5) {
                        int cmd = u16(body, pktOffset);
                        int seq = body[pktOffset + 2] & 0xFF;
                        int plen = u16(body, pktOffset + 3);
                        int dataStart = pktOffset + 5;
                        int dataEnd = Math.min(dataStart + plen, body.length);
                        byte[] payload = Arrays.copyOfRange(body, dataStart, dataEnd);
                        Packet pkt = new Packet(cmd, seq, payload, rawFrame);
                        decode(pkt);
                        out.add(pkt);
                    }
                }
                start = at + len;
            }
            buf = Arrays.copyOfRange(data, start, data.length);
            return out;
        }
    }

    private static int u16(byte[] data, int off) {
        return (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
    }

    private static byte[] slice(byte[] data, int start) {
        if (start >= data.length) return new byte[0];
        return Arrays.copyOfRange(data, start, data.length);
    }

    private static void decode(Packet pkt) {
        int cmd = pkt.cmd;
        byte[] d = pkt.data;
        Map<String, Object> v = pkt.values;

        if (cmd == RSP_NEWS) {
            decodeNews(d, v);
        } else if (cmd == RSP_BATTERY) {
            Battery b = parseBattery(d);
            if (b != null) v.put("battery", b);
        } else if (cmd == RSP_EQ_CHANGED) {
            v.put("eqChanged", true);
        } else if (cmd == RSP_WORN && d.length >= 2 && d[0] == 0) {
            boolean worn = false;
            boolean sawAny = false;
            for (int i = 2; i + 1 < d.length; i += 2) {
                int part = d[i] & 0xFF;
                int state = d[i + 1] & 0xFF;
                if (part == 1 || part == 2) {
                    sawAny = true;
                    worn |= (state == 3);
                }
            }
            if (sawAny) v.put("worn", worn);
        } else if (d.length < 1 || d[0] != 0) {
            return;
        } else if (cmd == RSP_ABILITIES && d.length >= 2) {
            v.put("abilitiesRaw", toHex(slice(d, 1)));
            v.put("canRing", hasBits(d, CAN_RING_BITS));
            v.put("canEq", hasBits(d, CAN_EQ_BITS));
        } else if (cmd == RSP_FIRMWARE && d.length >= 3) {
            String fw = parseFirmware(d);
            if (fw != null && !fw.isEmpty()) v.put("firmware", fw);
            Map<String, String> fwParts = parseFirmwareParts(d);
            if (!fwParts.isEmpty()) v.put("firmwareParts", fwParts);
        } else if (cmd == RSP_NOISE && d.length >= 4) {
            decodeNoise(d[1] & 0xFF, d[3] & 0xFF, v);
        } else if (cmd == RSP_EQ && d.length >= 2) {
            v.put("eqId", d[1] & 0xFF);
        } else if (cmd == RSP_EQ_PRESETS && d.length >= 2) {
            List<EqProfile> list = parseEqList(d);
            if (list != null) v.put("eqPresets", list);
        } else if (cmd == RSP_GESTURES && d.length >= 2) {
            decodeGestures(slice(d, 2), d[1] & 0xFF, v);
        } else if (cmd == RSP_FEATURES && d.length >= 2) {
            Map<String, Boolean> feats = new LinkedHashMap<>();
            int count = d[1] & 0xFF;
            for (int i = 0; i < count && 3 + i * 2 < d.length; i++) {
                int code = d[2 + i * 2] & 0xFF;
                String name = SWITCHES.get(code);
                if (name != null) feats.put(name, d[3 + i * 2] != 0);
            }
            if (!feats.isEmpty()) v.put("features", feats);
        } else if (cmd == RSP_VOLUME_ENHANCER && d.length >= 2) {
            v.put("volumeEnhancer", d[1] != 0);
        } else if (cmd == RSP_DEVICES && d.length >= 2) {
            v.put("devices", decodeDevices(slice(d, 1)));
        } else if (cmd == RSP_COLOR && d.length >= 2) {
            v.put("colorId", d[1] & 0xFF);
            v.put("colorRaw", toHex(d));
        }
    }

    private static boolean hasBits(byte[] payload, int[] bits) {
        for (int bit : bits) {
            int idx = 1 + bit / 8;
            if (idx >= payload.length || ((payload[idx] >>> (bit % 8)) & 1) == 0) return false;
        }
        return true;
    }

    private static void decodeNews(byte[] d, Map<String, Object> v) {
        if (d.length < 1) return;
        int kind = d[0] & 0xFF;
        if (kind == 0x01 && d.length >= 3) {
            Battery b = parseBatteryNews(slice(d, 1));
            if (b != null) v.put("battery", b);
        } else if (kind == 0x03 && d.length >= 4) {
            decodeNoise(d[1] & 0xFF, d[3] & 0xFF, v);
        } else if (kind == 0x03 && d.length == 3) {
            decodeNoise(d[1] & 0xFF, d[2] & 0xFF, v);
        } else if (kind == 0x06 && d.length >= 2) {
            v.put("devices", decodeDevices(slice(d, 1)));
        }
    }

    private static void decodeNoise(int kind, int val, Map<String, Object> v) {
        if (kind == 0x01) {
            String mode = NOISE_MODES.get(val);
            if (mode != null) v.put("ancMode", mode);
            v.put("ancModeRaw", val);
        } else if (kind == 0x02) {
            v.put("ancCycleMask", val & 0x0B);
        }
    }

    /**
     * Parses CMD_BATTERY response: {@code [status][count]([type][level | charging<<7])*}.
     * Types: 1 left, 2 right, 3 case, 4 both buds.
     * Note: If the earbuds report {@code 0} for the case, we keep it as {@code null} only if
     * it was absent; wait — on T310, realme-buds-control shows 0% raw when case isn't reporting
     * (lid closed / buds out). To avoid displaying a misleading "0%", treat case level 0 when
     * not charging as unavailable ({@code null}), matching Earshot's validated hardware logic.
     */
    static Battery parseBattery(byte[] data) {
        if (data.length < 2 || data[0] != 0) return null;
        int count = data[1] & 0xFF;
        Battery bat = new Battery();
        boolean any = false;
        for (int i = 0; i < count && 2 + i * 2 + 1 < data.length; i++) {
            int type = data[2 + i * 2] & 0xFF;
            int raw = data[3 + i * 2] & 0xFF;
            int pct = raw & 0x7F;
            boolean charging = (raw & 0x80) != 0;
            if (pct > 100) continue;
            any |= applyBatteryEntry(bat, type, pct, charging);
        }
        if (!any) return null;
        bat.updatedAt = System.currentTimeMillis();
        return bat;
    }

    private static Battery parseBatteryNews(byte[] data) {
        int start = 0;
        if (data.length >= 3 && data[0] == 0 && data[1] >= 1 && data[1] <= 4) start = 2;
        else if (data.length >= 1 && data[0] >= 1 && data[0] <= 4) start = 1;
        Battery bat = new Battery();
        boolean any = false;
        for (int i = start; i + 1 < data.length; i += 2) {
            int type = data[i] & 0xFF;
            int raw = data[i + 1] & 0xFF;
            int pct = raw & 0x7F;
            boolean charging = (raw & 0x80) != 0;
            if (pct > 100) continue;
            any |= applyBatteryEntry(bat, type, pct, charging);
        }
        if (!any) return null;
        bat.updatedAt = System.currentTimeMillis();
        return bat;
    }

    private static boolean applyBatteryEntry(Battery bat, int type, int pct, boolean charging) {
        switch (type) {
            case 1:
                bat.left = pct;
                bat.chargingLeft = charging;
                return true;
            case 2:
                bat.right = pct;
                bat.chargingRight = charging;
                return true;
            case 3:
                bat.box = (pct == 0 && !charging) ? null : pct;
                bat.chargingBox = charging;
                return true;
            case 4:
                bat.left = pct;
                bat.right = pct;
                return true;
            default:
                return false;
        }
    }

    /** Matches realme-buds-control: deduplicated dotted versions from ASCII CSV payload. */
    static String parseFirmware(byte[] data) {
        if (data.length < 3 || data[0] != 0) return null;
        String text = new String(data, 2, data.length - 2, StandardCharsets.US_ASCII)
                .replaceAll("\\x00+$", "");
        List<String> versions = new ArrayList<>();
        for (String token : text.split(",")) {
            String trimmed = token.trim();
            if (trimmed.contains(".") && !versions.contains(trimmed)) versions.add(trimmed);
        }
        if (versions.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < versions.size(); i++) {
            if (i > 0) sb.append(" / ");
            sb.append(versions.get(i));
        }
        return sb.toString();
    }

    static Map<String, String> parseFirmwareParts(byte[] data) {
        Map<String, String> map = new LinkedHashMap<>();
        if (data.length < 3 || data[0] != 0) return map;
        String text = new String(data, 2, data.length - 2, StandardCharsets.US_ASCII)
                .replaceAll("\\x00+$", "");
        String[] words = text.split(",");
        String[] names = {"", "left", "right", "case"};
        for (int i = 0; i + 2 < words.length; i += 3) {
            if (words[i].matches("[123]") && "2".equals(words[i + 1])) {
                map.put(names[Integer.parseInt(words[i])], words[i + 2].trim());
            }
        }
        return map;
    }

    static List<EqProfile> parseEqList(byte[] data) {
        if (data.length < 2 || data[0] != 0) return null;
        int count = data[1] & 0xFF;
        int p = 2;
        List<EqProfile> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (p + 5 > data.length) return null;
            EqProfile prof = new EqProfile();
            prof.selected = data[p] != 0;
            prof.minDb = data[p + 1];
            prof.maxDb = data[p + 2];
            prof.id = data[p + 3] & 0xFF;
            int nameLen = data[p + 4] & 0xFF;
            p += 5;
            if (p + nameLen >= data.length) return null;
            prof.name = new String(data, p, nameLen, StandardCharsets.UTF_8);
            p += nameLen;
            int bands = data[p++] & 0xFF;
            if (p + bands * 3 > data.length) return null;
            prof.freqs = new int[bands];
            prof.gains = new int[bands];
            for (int b = 0; b < bands; b++) {
                prof.freqs[b] = u16(data, p);
                prof.gains[b] = data[p + 2];
                p += 3;
            }
            out.add(prof);
        }
        return out;
    }

    private static void decodeGestures(byte[] data, int count, Map<String, Object> v) {
        Map<String, Integer> gestures = new LinkedHashMap<>();
        for (int i = 0; i < count && i * 4 + 3 < data.length; i++) {
            int side = (data[i * 4] & 0xFF) - 1;
            int area = data[i * 4 + 1] & 0xFF;
            int touch = (data[i * 4 + 2] & 0xFF) - 1; // 1=single, 2=double, 3=triple, 4=hold
            int action = data[i * 4 + 3] & 0xFF;
            if (side >= 0 && side < SIDES.size()
                    && touch >= 0 && touch < TOUCHES.size()
                    && area == TOUCH_AREA) {
                gestures.put(SIDES.get(side) + ":" + TOUCHES.get(touch), action);
            }
        }
        if (!gestures.isEmpty()) v.put("gestures", gestures);
    }

    private static List<PairedPeer> decodeDevices(byte[] data) {
        List<PairedPeer> out = new ArrayList<>();
        if (data.length < 1) return out;
        int count = data[0] & 0xFF;
        int at = 1;
        for (int i = 0; i < count && at + 7 <= data.length; i++) {
            int size = data[at + 6] & 0xFF;
            int entry = at + 7;
            if (size < 3 || entry + size > data.length) break;
            PairedPeer peer = new PairedPeer();
            StringBuilder addr = new StringBuilder();
            StringBuilder code = new StringBuilder();
            for (int b = 0; b < 6; b++) {
                if (b > 0) addr.append(':');
                addr.append(String.format(Locale.ROOT, "%02X", data[at + 5 - b] & 0xFF));
                code.append(String.format(Locale.ROOT, "%02x", data[at + b] & 0xFF));
            }
            peer.address = addr.toString();
            peer.code = code.toString();
            peer.connected = (data[entry] & 0xFF) == 0x02;
            peer.isThisDevice = (data[entry + 1] & 0x01) != 0;
            peer.isPlaying = (data[entry + 1] & 0x04) != 0;
            int nameLen = Math.min(data[entry + 2] & 0xFF, size - 3);
            String name = new String(data, entry + 3, nameLen, StandardCharsets.UTF_8)
                    .replaceAll("\\x00+$", "").trim();
            peer.name = name.isEmpty() ? "Unknown device" : name;
            out.add(peer);
            at = entry + size;
        }
        return out;
    }

    static String eqPresetName(int id, List<EqProfile> customs) {
        if (id >= 0 && id < T310_PRESETS.length) return T310_PRESETS[id];
        if (customs != null) {
            for (EqProfile p : customs) {
                if (p.id == id) return p.name;
            }
        }
        return "EQ " + id;
    }
}
