package com.limelight.vr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

public class VrProtocolTest {
    private static final byte[] MAC = {0x02, 0x11, 0x22, 0x33, 0x44, 0x55};

    @Test
    public void handshakeLayoutMatchesSlimeVr() {
        byte[] out = new byte[VrProtocol.MAX_DATAGRAM];
        int len = VrProtocol.writeHandshake(out, 7, "12.2", MAC);
        ByteBuffer b = ByteBuffer.wrap(out, 0, len);

        assertEquals(VrProtocol.PACKET_HANDSHAKE, b.getInt());
        assertEquals(7L, b.getLong());
        assertEquals(VrProtocol.BOARD_CUSTOM, b.getInt());
        assertEquals(VrProtocol.IMU_UNKNOWN, b.getInt());
        assertEquals(VrProtocol.MCU_OWOTRACK_ANDROID, b.getInt());
        assertEquals(0, b.getInt());
        assertEquals(0, b.getInt());
        assertEquals(0, b.getInt());
        assertEquals(VrProtocol.PROTOCOL_VERSION, b.getInt());
        int fwLen = b.get() & 0xFF;
        byte[] fw = new byte[fwLen];
        b.get(fw);
        assertEquals("moonlightVRmod/12.2", new String(fw, StandardCharsets.US_ASCII));
        byte[] mac = new byte[6];
        b.get(mac);
        assertArrayEquals(MAC, mac);
        assertEquals(0, b.remaining());
    }

    @Test
    public void poseBundleWithTimestamp() {
        byte[] out = new byte[VrProtocol.MAX_DATAGRAM];
        float[] q = {0.1f, 0.2f, 0.3f, 0.9f};
        float[] a = {1f, -2f, 3f};
        int len = VrProtocol.writePose(out, 42, q, a, true, 1_000_000L, 1_000_250L);
        ByteBuffer b = ByteBuffer.wrap(out, 0, len);

        assertEquals(VrProtocol.PACKET_BUNDLE, b.getInt());
        assertEquals(42L, b.getLong()); // pose ID

        assertEquals(23, b.getShort());
        assertEquals(VrProtocol.PACKET_ROTATION_DATA, b.getInt());
        assertEquals(0, b.get());
        assertEquals(VrProtocol.ROTATION_DATA_TYPE_NORMAL, b.get());
        assertEquals(0.1f, b.getFloat(), 0);
        assertEquals(0.2f, b.getFloat(), 0);
        assertEquals(0.3f, b.getFloat(), 0);
        assertEquals(0.9f, b.getFloat(), 0);
        assertEquals(0, b.get());

        assertEquals(17, b.getShort());
        assertEquals(VrProtocol.PACKET_ACCEL, b.getInt());
        assertEquals(1f, b.getFloat(), 0);
        assertEquals(-2f, b.getFloat(), 0);
        assertEquals(3f, b.getFloat(), 0);
        assertEquals(0, b.get());

        assertEquals(21, b.getShort());
        assertEquals(VrProtocol.PACKET_EXT_POSE_TIMESTAMP, b.getInt());
        assertEquals(0, b.get());
        assertEquals(1_000_000L, b.getLong());
        assertEquals(1_000_250L, b.getLong());
        assertEquals(0, b.remaining());
    }

    @Test
    public void poseBundleForSlimeVrHasNoExtensions() {
        byte[] out = new byte[VrProtocol.MAX_DATAGRAM];
        int len = VrProtocol.writePose(out, 1, new float[]{0, 0, 0, 1}, null, false, 0, 0);
        assertEquals(12 + 2 + 23, len);
    }

    @Test
    public void bundleEntryLengthsAreConsistent() {
        // Walk the bundle the way SlimeVR does and check every entry ends where declared.
        byte[] out = new byte[VrProtocol.MAX_DATAGRAM];
        int len = VrProtocol.writePose(out, 1, new float[]{0, 0, 0, 1}, new float[3], true, 5, 6);
        ByteBuffer b = ByteBuffer.wrap(out, 0, len);
        b.position(12);
        int entries = 0;
        while (b.hasRemaining()) {
            int entryLen = b.getShort();
            b.position(b.position() + entryLen);
            entries++;
        }
        assertEquals(3, entries);
        assertEquals(len, b.position());
    }

    @Test
    public void pongCarriesTimeSync() {
        byte[] out = new byte[VrProtocol.MAX_DATAGRAM];
        int len = VrProtocol.writePong(out, 9, 0xCAFEBABE, true, 123456789L);
        ByteBuffer b = ByteBuffer.wrap(out, 0, len);
        assertEquals(VrProtocol.PACKET_BUNDLE, b.getInt());
        assertEquals(9L, b.getLong());
        assertEquals(8, b.getShort());
        assertEquals(VrProtocol.PACKET_PING_PONG, b.getInt());
        assertEquals(0xCAFEBABE, b.getInt());
        assertEquals(16, b.getShort());
        assertEquals(VrProtocol.PACKET_EXT_TIME_SYNC, b.getInt());
        assertEquals(0xCAFEBABE, b.getInt());
        assertEquals(123456789L, b.getLong());
        assertEquals(0, b.remaining());
    }

    @Test
    public void userActionAndSensorInfo() {
        byte[] out = new byte[VrProtocol.MAX_DATAGRAM];
        int len = VrProtocol.writeUserAction(out, 3, VrProtocol.USER_ACTION_RESET_YAW);
        assertEquals(13, len);
        assertEquals(VrProtocol.USER_ACTION_RESET_YAW, out[12]);

        len = VrProtocol.writeSensorInfo(out, 4);
        ByteBuffer b = ByteBuffer.wrap(out, 0, len);
        assertEquals(VrProtocol.PACKET_SENSOR_INFO, b.getInt());
        assertEquals(4L, b.getLong());
        assertEquals(0, b.get());
        assertEquals(VrProtocol.SENSOR_STATUS_OK, b.get());
        assertEquals(VrProtocol.IMU_UNKNOWN, b.get());
    }

    @Test
    public void parsesServerPackets() {
        byte[] hs = new byte[64];
        hs[0] = 3;
        byte[] text = "Hey OVR =D 5".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(text, 0, hs, 1, text.length);
        assertEquals(VrProtocol.ServerPacketKind.HANDSHAKE_REPLY, VrProtocol.parseServerPacket(hs, 64).kind);

        byte[] hb = ByteBuffer.allocate(12).putInt(1).putLong(0).array();
        assertEquals(VrProtocol.ServerPacketKind.HEARTBEAT, VrProtocol.parseServerPacket(hb, 12).kind);

        byte[] ping = ByteBuffer.allocate(16).putInt(10).putLong(0).putInt(-5).array();
        VrProtocol.ServerPacket p = VrProtocol.parseServerPacket(ping, 16);
        assertEquals(VrProtocol.ServerPacketKind.PING, p.kind);
        assertEquals(-5, p.value);

        byte[] ack = ByteBuffer.allocate(6).putInt(15).put((byte) 0).put((byte) 1).array();
        p = VrProtocol.parseServerPacket(ack, 6);
        assertEquals(VrProtocol.ServerPacketKind.SENSOR_INFO_ACK, p.kind);
        assertEquals(0, p.value);
    }

    @Test
    public void rejectsTruncatedPackets() {
        assertEquals(VrProtocol.ServerPacketKind.INVALID, VrProtocol.parseServerPacket(new byte[0], 0).kind);
        assertEquals(VrProtocol.ServerPacketKind.INVALID, VrProtocol.parseServerPacket(new byte[3], 3).kind);
        byte[] shortPing = ByteBuffer.allocate(14).putInt(10).putLong(0).array();
        assertEquals(VrProtocol.ServerPacketKind.INVALID, VrProtocol.parseServerPacket(shortPing, 14).kind);
        byte[] shortAck = ByteBuffer.allocate(5).putInt(15).array();
        assertEquals(VrProtocol.ServerPacketKind.INVALID, VrProtocol.parseServerPacket(shortAck, 5).kind);
        assertEquals(VrProtocol.ServerPacketKind.INVALID, VrProtocol.parseServerPacket(new byte[4], 10).kind);
    }

    @Test
    public void displayInfoIsClampedToBridgeRanges() {
        VrProtocol.DisplayInfo d = new VrProtocol.DisplayInfo(10001, 10, 1000f, 0.2f, 0.01f, 50f, Float.NaN, 1f);
        assertEquals(8192, d.width);
        assertEquals(64, d.height);
        assertEquals(500f, d.refreshHz, 0);
        assertEquals(0.09f, d.ipdMeters, 0);
        assertEquals(0.1f, d.tanLeft, 0);
        assertEquals(10f, d.tanRight, 0);
        assertEquals(0.1f, d.tanUp, 0);
        assertEquals(2400, new VrProtocol.DisplayInfo(2401, 1080, 60, 0.06f, 1, 1, 1, 1).width);
    }

    @Test
    public void poseBundleCanCarryDisplayInfo() {
        byte[] out = new byte[VrProtocol.MAX_DATAGRAM];
        VrProtocol.DisplayInfo d = new VrProtocol.DisplayInfo(2400, 1080, 60f, 0.0625f, 1.25f, 1.0f, 1.5f, 1.5f);
        int plain = VrProtocol.writePose(out, 1, new float[]{0, 0, 0, 1}, null, true, 1, 2);
        int with = VrProtocol.writePose(out, 1, new float[]{0, 0, 0, 1}, null, true, 1, 2, d);
        assertEquals(plain + 2 + 32, with);
        ByteBuffer b = ByteBuffer.wrap(out, 0, with);
        assertEquals(32, b.getShort(plain));
        assertEquals(VrProtocol.PACKET_EXT_DISPLAY_INFO, b.getInt(plain + 2));
    }
}
