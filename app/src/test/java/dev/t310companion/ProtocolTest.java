package dev.t310companion;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Standalone verification runner for {@link Protocol} against real T310 test vectors from
 * madesh-ops/realme-buds-control and OPPOv1 specs from samiifound/Earshot.
 */
public class ProtocolTest {
    private static int passed = 0;

    private static void eq(Object expected, Object actual, String name) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(name + ": expected <" + expected + "> got <" + actual + ">");
        }
        passed++;
    }

    private static void bytesEq(byte[] expected, byte[] actual, String name) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError(name + ": expected [" + Protocol.toHex(expected)
                    + "] got [" + Protocol.toHex(actual) + "]");
        }
        passed++;
    }

    public static void main(String[] args) {
        // 1. T310 set ANC frame vector from realme-buds-control:
        //    AA 0A 00 00 | 04 04 05 03 00 | 01 01 08
        byte[] ancFrame = Protocol.buildFrameWithSeq(
                Protocol.CMD_SET_NOISE, 5, Protocol.bytes(1, 1, Protocol.MODE_ANC));
        bytesEq(Protocol.bytes(0xAA, 0x0A, 0, 0, 0x04, 0x04, 5, 3, 0, 1, 1, 8),
                ancFrame, "T310 set ANC frame");

        // 2. Get noise frame uses T310-verified [0x01, 0x01] payload
        Protocol proto = new Protocol();
        byte[] getNoise = proto.getNoise();
        bytesEq(Protocol.bytes(0xAA, 0x09, 0, 0, 0x0C, 0x01, 0, 2, 0, 1, 1),
                getNoise, "T310 get noise frame");

        // 3. Split-chunk FrameParser + Battery parsing (right=100%, left=98% charging, case=0 -> null)
        byte[] batFrame = Protocol.buildFrameWithSeq(
                Protocol.RSP_BATTERY, 9, Protocol.bytes(0, 3, 2, 0x64, 1, 0xE2, 3, 0));
        Protocol.FrameParser parser = new Protocol.FrameParser();
        eq(0, parser.push(batFrame, 4).size(), "partial frame yields 0 packets");
        byte[] tail = Arrays.copyOfRange(batFrame, 4, batFrame.length);
        List<Protocol.Packet> pkts = parser.push(tail, tail.length);
        eq(1, pkts.size(), "remaining bytes yield 1 packet");
        eq(Protocol.RSP_BATTERY, pkts.get(0).cmd, "battery cmd");
        eq(9, pkts.get(0).seq, "battery seq");
        Battery bat = (Battery) pkts.get(0).values.get("battery");
        eq(100, bat.right, "right percent");
        eq(false, bat.chargingRight, "right charging");
        eq(98, bat.left, "left percent");
        eq(true, bat.chargingLeft, "left charging");
        eq(null, bat.box, "case 0 not charging -> null (unavailable)");

        // 4. Case with valid non-zero charging level
        Battery caseBat = Protocol.parseBattery(Protocol.bytes(0, 1, 3, 0xC8)); // 72% | charging
        eq(72, caseBat.box, "case percent");
        eq(true, caseBat.chargingBox, "case charging");

        // 5. Firmware version parsing (real T310 response)
        byte[] fwPayload = new byte[2 + "1,2,1.1.0.45,2,2,1.1.0.45".length()];
        fwPayload[0] = 0;
        fwPayload[1] = 2;
        System.arraycopy("1,2,1.1.0.45,2,2,1.1.0.45".getBytes(), 0, fwPayload, 2, fwPayload.length - 2);
        eq("1.1.0.45", Protocol.parseFirmware(fwPayload), "firmware string");
        Map<String, String> parts = Protocol.parseFirmwareParts(fwPayload);
        eq("1.1.0.45", parts.get("left"), "firmware left");
        eq("1.1.0.45", parts.get("right"), "firmware right");

        // 6. Real T310 custom EQ list capture from realme-buds-control
        String hex = "00 01 01 fa 06 04 0a 43 6c 61 75 64 65 54 65 73 74 06 32 00 02 fa 00 01 e8 03 00 a0 0f 00 40 1f 01 80 3e 02";
        String[] tok = hex.split(" ");
        byte[] eqData = new byte[tok.length];
        for (int i = 0; i < tok.length; i++) eqData[i] = (byte) Integer.parseInt(tok[i], 16);
        List<Protocol.EqProfile> eqs = Protocol.parseEqList(eqData);
        eq(1, eqs.size(), "eq list count");
        eq(4, eqs.get(0).id, "eq id");
        eq("ClaudeTest", eqs.get(0).name, "eq name");
        eq(-6, eqs.get(0).minDb, "eq minDb");
        eq(6, eqs.get(0).maxDb, "eq maxDb");
        eq(50, eqs.get(0).freqs[0], "T310 first band 50 Hz");
        eq(2, eqs.get(0).gains[0], "T310 first band gain +2");
        eq(16000, eqs.get(0).freqs[5], "T310 last band 16 kHz");
        eq(2, eqs.get(0).gains[5], "T310 last band gain +2");

        // 7. Varint encoding for long payloads (> 120 bytes)
        byte[] bigPayload = new byte[140];
        byte[] bigFrame = Protocol.buildFrameWithSeq(Protocol.CMD_SET_CUSTOM_EQ, 2, bigPayload);
        // packetLen = 5 + 140 = 145; len = 145 + 2 = 147 = 0x93 -> varint [0x93, 0x01]
        eq(0xAA, bigFrame[0] & 0xFF, "varint sync");
        eq(0x93, bigFrame[1] & 0xFF, "varint low byte");
        eq(0x01, bigFrame[2] & 0xFF, "varint high byte");

        // 8. Custom EQ build matches T310 header [action=2, min=-6(0xFA), max=6, id=4, nameLen=10]
        byte[] customFrame = proto.customEq(
                Protocol.EQ_MODIFY, 4, "ClaudeTest", Protocol.T310_EQ_FREQS, new int[] {2, 1, 0, 0, 1, 2});
        byte[] customPayload = Arrays.copyOfRange(customFrame, 9, customFrame.length);
        bytesEq(Protocol.bytes(2, 0xFA, 6, 4, 10),
                Arrays.copyOfRange(customPayload, 0, 5), "custom EQ payload header");

        // 9. Gesture encoding (left hold -> None)
        byte[] gestureFrame = proto.setGesture("left", "hold", 0);
        byte[] gPayload = Arrays.copyOfRange(gestureFrame, 9, gestureFrame.length);
        bytesEq(Protocol.bytes(0x01, 0x01, 0x01, 0x04, 0x00), gPayload, "setGesture left hold none");

        // 10. Oversized frame length (> 64 KB) is skipped cleanly so following valid frame still decodes
        byte[] junk = Protocol.bytes(0xAA, 0x80, 0x80, 0x80, 0x01); // varint 2,097,152 (> 65536)
        byte[] valid = Protocol.buildFrameWithSeq(Protocol.CMD_BATTERY, 7, new byte[0]);
        byte[] combined = new byte[junk.length + valid.length];
        System.arraycopy(junk, 0, combined, 0, junk.length);
        System.arraycopy(valid, 0, combined, junk.length, valid.length);
        List<Protocol.Packet> recovered = new Protocol.FrameParser().push(combined, combined.length);
        eq(1, recovered.size(), "recovers valid frame after oversized varint");
        eq(Protocol.CMD_BATTERY, recovered.get(0).cmd, "recovered command matches");

        System.out.println("ALL " + passed + " T310 PROTOCOL ASSERTIONS PASSED");
    }
}
