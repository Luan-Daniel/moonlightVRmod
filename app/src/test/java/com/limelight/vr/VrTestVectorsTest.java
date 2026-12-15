package com.limelight.vr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Checks the client against the bridge's protocol v0 test vectors
 * (sunshineVRbridge protocol/test-vectors.txt, copied into test resources).
 */
public class VrTestVectorsTest {
    private static final Map<String, byte[]> VECTORS = new HashMap<>();

    @BeforeClass
    public static void load() throws Exception {
        InputStream in = VrTestVectorsTest.class.getResourceAsStream("/vr/test-vectors.txt");
        assertNotNull("test-vectors.txt missing", in);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split("\\s+");
                VECTORS.put(parts[0], hex(parts[1]));
            }
        }
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    private static String hexOf(byte[] b, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) {
            sb.append(String.format("%02x", b[i]));
        }
        return sb.toString();
    }

    private static void assertEncodes(String name, byte[] out, int len) {
        byte[] expected = VECTORS.get(name);
        assertNotNull(name, expected);
        assertEquals(name, hexOf(expected, expected.length), hexOf(out, len));
    }

    @Test
    public void encoderMatchesVectors() {
        byte[] out = new byte[VrProtocol.MAX_DATAGRAM];

        assertEncodes("handshake_client",
                out, VrProtocol.writeHandshake(out, 1, "0.1", new byte[]{0x02, 0x53, 0x56, 0x42, 0x00, 0x01}));
        assertEncodes("pose_bundle", out, VrProtocol.writePose(out, 42,
                new float[]{0.5f, 0.5f, 0.5f, 0.5f}, new float[]{1.0f, -2.0f, 0.5f},
                true, 1234567890123L, 1234567892000L));
        assertEncodes("pong_time_sync", out, VrProtocol.writePong(out, 43, 0x12345678, true, 1234567900000L));
        assertEncodes("heartbeat_client", out, VrProtocol.writeHeartbeat(out, 44));
        assertEncodes("sensor_info_client", out, VrProtocol.writeSensorInfo(out, 2));
        assertEncodes("display_info", out, VrProtocol.writeDisplayInfo(out, 44,
                new VrProtocol.DisplayInfo(2400, 1080, 60f, 0.0625f, 1.25f, 1.0f, 1.5f, 1.5f)));
        assertEncodes("user_action_reset_yaw", out,
                VrProtocol.writeUserAction(out, 10, VrProtocol.USER_ACTION_RESET_YAW));
    }

    @Test
    public void parserUnderstandsBridgePackets() {
        byte[] v = VECTORS.get("handshake_reply");
        assertEquals(VrProtocol.ServerPacketKind.HANDSHAKE_REPLY, VrProtocol.parseServerPacket(v, v.length).kind);

        v = VECTORS.get("heartbeat_bridge");
        assertEquals(VrProtocol.ServerPacketKind.HEARTBEAT, VrProtocol.parseServerPacket(v, v.length).kind);

        v = VECTORS.get("ping_bridge");
        VrProtocol.ServerPacket p = VrProtocol.parseServerPacket(v, v.length);
        assertEquals(VrProtocol.ServerPacketKind.PING, p.kind);
        assertEquals(0x12345678, p.value);

        v = VECTORS.get("sensor_info_ack");
        p = VrProtocol.parseServerPacket(v, v.length);
        assertEquals(VrProtocol.ServerPacketKind.SENSOR_INFO_ACK, p.kind);
        assertEquals(0, p.value);
    }
}
