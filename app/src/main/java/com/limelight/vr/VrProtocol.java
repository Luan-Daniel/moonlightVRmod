package com.limelight.vr;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Pose protocol v0: the SlimeVR tracker UDP protocol plus two extension packets.
 *
 * <p>Every datagram the client sends starts with an int32 packet type and an int64 packet
 * number that strictly increases per connection. All values are big-endian, as in SlimeVR.
 * Each pose sample travels in one BUNDLE datagram, and the bundle's packet number is the
 * pose ID that the bridge and the driver use to match a video frame to the pose it was
 * rendered with.</p>
 *
 * <p>This class only builds and parses byte buffers. It has no Android dependency so it can
 * be unit tested on the JVM against the bridge's test vectors.</p>
 */
public final class VrProtocol {
    private VrProtocol() {}

    // SlimeVR packet types
    public static final int PACKET_HEARTBEAT = 0;
    public static final int PACKET_SERVER_HEARTBEAT = 1;
    public static final int PACKET_HANDSHAKE = 3;
    public static final int PACKET_ACCEL = 4;
    public static final int PACKET_PING_PONG = 10;
    public static final int PACKET_SENSOR_INFO = 15;
    public static final int PACKET_ROTATION_DATA = 17;
    public static final int PACKET_USER_ACTION = 21;
    public static final int PACKET_BUNDLE = 100;

    // moonlightVRmod extensions ("VM" + index). SlimeVR ignores unknown types.
    public static final int PACKET_EXT_POSE_TIMESTAMP = 0x564D0001;
    public static final int PACKET_EXT_TIME_SYNC = 0x564D0002;
    /** Reserved for protocol v1. */
    public static final int PACKET_EXT_DISPLAY_INFO = 0x564D0003;
    /** Reserved for protocol v2. */
    public static final int PACKET_EXT_POSITION_FEEDBACK = 0x564D0004;

    // Handshake identity
    public static final int BOARD_CUSTOM = 4;
    public static final int IMU_UNKNOWN = 0;
    public static final int MCU_OWOTRACK_ANDROID = 3;
    public static final int PROTOCOL_VERSION = 22;
    public static final String FIRMWARE_PREFIX = "moonlightVRmod/";

    public static final int ROTATION_DATA_TYPE_NORMAL = 1;
    public static final int SENSOR_STATUS_OK = 1;

    public static final int USER_ACTION_RESET_FULL = 2;
    public static final int USER_ACTION_RESET_YAW = 3;

    public static final int DEFAULT_BRIDGE_PORT = 6970;
    public static final int DEFAULT_SLIMEVR_PORT = 6969;

    /** Handshake reply: a raw datagram whose first byte is 3, followed by this text. */
    public static final String HANDSHAKE_REPLY_TEXT = "Hey OVR =D";

    public static final int MAX_DATAGRAM = 512;

    private static final int HEADER_SIZE = 12;

    /** What a datagram received from the bridge (or SlimeVR) means to the client. */
    public enum ServerPacketKind {
        HANDSHAKE_REPLY,
        HEARTBEAT,
        PING,
        SENSOR_INFO_ACK,
        OTHER,
        INVALID
    }

    /** Result of {@link #parseServerPacket}. */
    public static final class ServerPacket {
        public final ServerPacketKind kind;
        /** Ping ID for {@link ServerPacketKind#PING}, sensor ID for SENSOR_INFO_ACK. */
        public final int value;

        ServerPacket(ServerPacketKind kind, int value) {
            this.kind = kind;
            this.value = value;
        }
    }

    private static ByteBuffer newBuffer(byte[] out) {
        return ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN);
    }

    private static void putHeader(ByteBuffer b, int type, long packetNumber) {
        b.putInt(type);
        b.putLong(packetNumber);
    }

    /**
     * Writes the handshake packet.
     *
     * @return number of bytes written
     */
    public static int writeHandshake(byte[] out, long packetNumber, String version, byte[] mac) {
        if (mac == null || mac.length != 6) {
            throw new IllegalArgumentException("mac must be 6 bytes");
        }
        byte[] fw = (FIRMWARE_PREFIX + version).getBytes(StandardCharsets.US_ASCII);
        if (fw.length > 255) {
            throw new IllegalArgumentException("firmware string too long");
        }
        ByteBuffer b = newBuffer(out);
        putHeader(b, PACKET_HANDSHAKE, packetNumber);
        b.putInt(BOARD_CUSTOM);
        b.putInt(IMU_UNKNOWN);
        b.putInt(MCU_OWOTRACK_ANDROID);
        b.putInt(0).putInt(0).putInt(0); // IMU info
        b.putInt(PROTOCOL_VERSION);
        b.put((byte) fw.length);
        b.put(fw);
        b.put(mac);
        return b.position();
    }

    /** Sensor info for sensor 0: status OK, IMU type unknown. */
    public static int writeSensorInfo(byte[] out, long packetNumber) {
        ByteBuffer b = newBuffer(out);
        putHeader(b, PACKET_SENSOR_INFO, packetNumber);
        b.put((byte) 0);
        b.put((byte) SENSOR_STATUS_OK);
        b.put((byte) IMU_UNKNOWN);
        return b.position();
    }

    public static int writeHeartbeat(byte[] out, long packetNumber) {
        ByteBuffer b = newBuffer(out);
        putHeader(b, PACKET_HEARTBEAT, packetNumber);
        return b.position();
    }

    public static int writeUserAction(byte[] out, long packetNumber, int action) {
        ByteBuffer b = newBuffer(out);
        putHeader(b, PACKET_USER_ACTION, packetNumber);
        b.put((byte) action);
        return b.position();
    }

    /**
     * Pong bundle: the SlimeVR pong plus, when {@code withTimeSync}, the TIME_SYNC extension
     * carrying the client clock at the moment of the reply.
     */
    public static int writePong(byte[] out, long packetNumber, int pingId,
                                boolean withTimeSync, long clientTimeUs) {
        ByteBuffer b = newBuffer(out);
        putHeader(b, PACKET_BUNDLE, packetNumber);

        b.putShort((short) 8);
        b.putInt(PACKET_PING_PONG);
        b.putInt(pingId);

        if (withTimeSync) {
            b.putShort((short) 16);
            b.putInt(PACKET_EXT_TIME_SYNC);
            b.putInt(pingId);
            b.putLong(clientTimeUs);
        }
        return b.position();
    }

    /**
     * Pose bundle. The packet number is the pose ID.
     *
     * @param q            rotation as Android rotation vector order {x, y, z, w}
     * @param linearAccel  linear acceleration in m/s^2 without gravity, or null
     * @param withTimestamp whether to add the POSE_TIMESTAMP extension (bridge only)
     */
    public static int writePose(byte[] out, long packetNumber, float[] q, float[] linearAccel,
                                boolean withTimestamp, long sensorTimestampUs, long sendTimestampUs) {
        ByteBuffer b = newBuffer(out);
        putHeader(b, PACKET_BUNDLE, packetNumber);

        // Rotation data: sensorId, dataType, x, y, z, w, calibration info
        b.putShort((short) (4 + 1 + 1 + 16 + 1));
        b.putInt(PACKET_ROTATION_DATA);
        b.put((byte) 0);
        b.put((byte) ROTATION_DATA_TYPE_NORMAL);
        b.putFloat(q[0]).putFloat(q[1]).putFloat(q[2]).putFloat(q[3]);
        b.put((byte) 0);

        if (linearAccel != null) {
            b.putShort((short) (4 + 12 + 1));
            b.putInt(PACKET_ACCEL);
            b.putFloat(linearAccel[0]).putFloat(linearAccel[1]).putFloat(linearAccel[2]);
            b.put((byte) 0);
        }

        if (withTimestamp) {
            b.putShort((short) (4 + 1 + 8 + 8));
            b.putInt(PACKET_EXT_POSE_TIMESTAMP);
            b.put((byte) 0);
            b.putLong(sensorTimestampUs);
            b.putLong(sendTimestampUs);
        }
        return b.position();
    }

    /** Classifies a datagram received from the server side. Never throws on bad input. */
    public static ServerPacket parseServerPacket(byte[] data, int length) {
        if (data == null || length <= 0 || length > data.length) {
            return new ServerPacket(ServerPacketKind.INVALID, 0);
        }

        // The handshake reply is raw: byte 3 then ASCII text, no packet number.
        if (data[0] == PACKET_HANDSHAKE && length >= 1 + HANDSHAKE_REPLY_TEXT.length()) {
            String text = new String(data, 1, HANDSHAKE_REPLY_TEXT.length(), StandardCharsets.US_ASCII);
            if (text.equals(HANDSHAKE_REPLY_TEXT)) {
                return new ServerPacket(ServerPacketKind.HANDSHAKE_REPLY, 0);
            }
        }

        if (length < 4) {
            return new ServerPacket(ServerPacketKind.INVALID, 0);
        }
        ByteBuffer b = ByteBuffer.wrap(data, 0, length).order(ByteOrder.BIG_ENDIAN);
        int type = b.getInt();

        // Sensor info ack has no packet number: int32 15, uint8 sensorId, uint8 status.
        if (type == PACKET_SENSOR_INFO) {
            if (length < 6) {
                return new ServerPacket(ServerPacketKind.INVALID, 0);
            }
            return new ServerPacket(ServerPacketKind.SENSOR_INFO_ACK, b.get() & 0xFF);
        }

        if (length < HEADER_SIZE) {
            return new ServerPacket(ServerPacketKind.INVALID, 0);
        }
        b.getLong(); // packet number, always 0 from the server

        switch (type) {
            case PACKET_HEARTBEAT:
            case PACKET_SERVER_HEARTBEAT:
                return new ServerPacket(ServerPacketKind.HEARTBEAT, 0);
            case PACKET_PING_PONG:
                if (b.remaining() < 4) {
                    return new ServerPacket(ServerPacketKind.INVALID, 0);
                }
                return new ServerPacket(ServerPacketKind.PING, b.getInt());
            default:
                return new ServerPacket(ServerPacketKind.OTHER, type);
        }
    }
}
