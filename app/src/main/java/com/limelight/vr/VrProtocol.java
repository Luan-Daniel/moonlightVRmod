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
    /** Protocol v1: what the phone shows, so the SteamVR driver can match it. */
    public static final int PACKET_EXT_DISPLAY_INFO = 0x564D0003;
    /** Reserved for protocol v2. */
    public static final int PACKET_EXT_POSITION_FEEDBACK = 0x564D0004;
    /** v2, bridge to client: what the SteamVR driver actually renders. */
    public static final int PACKET_EXT_RENDER_INFO = 0x564D0005;
    /** v2, bridge to client: the rotation a frame was rendered with, relative to its pose. */
    public static final int PACKET_EXT_FRAME_POSE = 0x564D0006;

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

    private static final int DISPLAY_INFO_BODY_SIZE = 28;
    private static final int RENDER_INFO_BODY_SIZE = 28;
    private static final int FRAME_POSE_BODY_SIZE = 36;

    /** RENDER_INFO flags bit 0: a FRAME_POSE follows for every frame. */
    public static final int RENDER_FLAG_FRAME_POSE = 1;
    /** RENDER_INFO flags bit 1: the pose mark carries the driver frame index, not the pose ID. */
    public static final int RENDER_FLAG_MARK_FRAME_INDEX = 2;

    /**
     * RENDER_INFO body (v2): the eye images in the stream and the field of view the driver
     * renders them with. Tangents are positive, left eye; the right eye mirrors outer/inner.
     */
    public static final class RenderInfo {
        public final int eyeWidth;
        public final int eyeHeight;
        /** Rows above the eye images (a strip for the pose mark), 0 = none. */
        public final int imageTop;
        /** Pose mark cell size in stream pixels, 0 = no mark. */
        public final int markCellPx;
        public final int flags;
        public final float tanOuter;
        public final float tanInner;
        public final float tanUp;
        public final float tanDown;

        public RenderInfo(int eyeWidth, int eyeHeight, int imageTop, int markCellPx, int flags,
                          float tanOuter, float tanInner, float tanUp, float tanDown) {
            this.eyeWidth = eyeWidth;
            this.eyeHeight = eyeHeight;
            this.imageTop = imageTop;
            this.markCellPx = markCellPx;
            this.flags = flags;
            this.tanOuter = tanOuter;
            this.tanInner = tanInner;
            this.tanUp = tanUp;
            this.tanDown = tanDown;
        }

        /** Sizes 16-8192, tangents 0.05-20 and finite: anything else is a corrupt packet. */
        boolean isPlausible() {
            return eyeWidth >= 16 && eyeWidth <= 8192 && eyeHeight >= 16 && eyeHeight <= 8192
                    && imageTop <= 8192 && markCellPx <= 256
                    && tanOk(tanOuter) && tanOk(tanInner) && tanOk(tanUp) && tanOk(tanDown);
        }

        private static boolean tanOk(float t) {
            return t >= 0.05f && t <= 20f;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof RenderInfo)) {
                return false;
            }
            RenderInfo r = (RenderInfo) o;
            return eyeWidth == r.eyeWidth && eyeHeight == r.eyeHeight && imageTop == r.imageTop
                    && markCellPx == r.markCellPx && flags == r.flags
                    && tanOuter == r.tanOuter && tanInner == r.tanInner
                    && tanUp == r.tanUp && tanDown == r.tanDown;
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(eyeWidth, eyeHeight, imageTop, markCellPx, flags,
                    tanOuter, tanInner, tanUp, tanDown);
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT,
                    "eye %dx%d top=%d cell=%d flags=%d tan O%.3f I%.3f U%.3f D%.3f",
                    eyeWidth, eyeHeight, imageTop, markCellPx, flags, tanOuter, tanInner, tanUp, tanDown);
        }
    }

    /** FRAME_POSE body (v2). rendered head rotation = head(poseId) * delta, head frame. */
    public static final class FramePose {
        public final long poseId;
        public final long frameIndex;
        /** x, y, z, w */
        public final float[] delta;
        public final float predictionSeconds;

        public FramePose(long poseId, long frameIndex, float[] delta, float predictionSeconds) {
            this.poseId = poseId;
            this.frameIndex = frameIndex;
            this.delta = delta;
            this.predictionSeconds = predictionSeconds;
        }
    }

    /** Receives the v2 extensions found in a bundle from the bridge. */
    public interface BridgeExtensionHandler {
        void onRenderInfo(RenderInfo info);

        void onFramePose(FramePose pose);
    }

    /**
     * DISPLAY_INFO body. Tangents are positive half-angle tangents of the left eye's field of
     * view; the right eye mirrors left and right.
     */
    public static final class DisplayInfo {
        public final int width;
        public final int height;
        public final float refreshHz;
        public final float ipdMeters;
        public final float tanLeft;
        public final float tanRight;
        public final float tanUp;
        public final float tanDown;

        /** Values are clamped to the ranges the bridge accepts. */
        public DisplayInfo(int width, int height, float refreshHz, float ipdMeters,
                           float tanLeft, float tanRight, float tanUp, float tanDown) {
            this.width = clamp(width & ~1, 64, 8192);
            this.height = clamp(height, 64, 8192);
            this.refreshHz = clamp(refreshHz, 20f, 500f);
            this.ipdMeters = clamp(ipdMeters, 0.04f, 0.09f);
            this.tanLeft = clamp(tanLeft, 0.1f, 10f);
            this.tanRight = clamp(tanRight, 0.1f, 10f);
            this.tanUp = clamp(tanUp, 0.1f, 10f);
            this.tanDown = clamp(tanDown, 0.1f, 10f);
        }

        private static int clamp(int v, int lo, int hi) {
            return Math.max(lo, Math.min(hi, v));
        }

        private static float clamp(float v, float lo, float hi) {
            return Float.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v));
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT, "%dx%d@%.0fHz ipd=%.1fmm tan L%.2f R%.2f U%.2f D%.2f",
                    width, height, refreshHz, ipdMeters * 1000, tanLeft, tanRight, tanUp, tanDown);
        }
    }

    private static void putDisplayInfoEntry(ByteBuffer b, DisplayInfo d) {
        b.putShort((short) (4 + DISPLAY_INFO_BODY_SIZE));
        b.putInt(PACKET_EXT_DISPLAY_INFO);
        b.putShort((short) d.width);
        b.putShort((short) d.height);
        b.putFloat(d.refreshHz);
        b.putFloat(d.ipdMeters);
        b.putFloat(d.tanLeft);
        b.putFloat(d.tanRight);
        b.putFloat(d.tanUp);
        b.putFloat(d.tanDown);
    }

    /** A bundle holding only DISPLAY_INFO. */
    public static int writeDisplayInfo(byte[] out, long packetNumber, DisplayInfo d) {
        ByteBuffer b = newBuffer(out);
        putHeader(b, PACKET_BUNDLE, packetNumber);
        putDisplayInfoEntry(b, d);
        return b.position();
    }

    /** What a datagram received from the bridge (or SlimeVR) means to the client. */
    public enum ServerPacketKind {
        HANDSHAKE_REPLY,
        HEARTBEAT,
        PING,
        SENSOR_INFO_ACK,
        /** A bundle: read its entries with {@link #parseBridgeBundle}. */
        BUNDLE,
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
        return writePose(out, packetNumber, q, linearAccel, withTimestamp, sensorTimestampUs, sendTimestampUs, null);
    }

    /** Pose bundle with DISPLAY_INFO appended when {@code displayInfo} is not null. */
    public static int writePose(byte[] out, long packetNumber, float[] q, float[] linearAccel,
                                boolean withTimestamp, long sensorTimestampUs, long sendTimestampUs,
                                DisplayInfo displayInfo) {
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

        if (displayInfo != null) {
            putDisplayInfoEntry(b, displayInfo);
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
            case PACKET_BUNDLE:
                return new ServerPacket(ServerPacketKind.BUNDLE, 0);
            default:
                return new ServerPacket(ServerPacketKind.OTHER, type);
        }
    }

    /**
     * Reads the RENDER_INFO and FRAME_POSE entries of a bundle from the bridge. Each entry is
     * u16 length, then that many bytes starting with an int32 type. Other entries, bad
     * lengths and implausible values are skipped. Never throws on bad input.
     */
    public static void parseBridgeBundle(byte[] data, int length, BridgeExtensionHandler handler) {
        if (data == null || length < HEADER_SIZE || length > data.length) {
            return;
        }
        ByteBuffer b = ByteBuffer.wrap(data, 0, length).order(ByteOrder.BIG_ENDIAN);
        if (b.getInt() != PACKET_BUNDLE) {
            return;
        }
        b.getLong();
        while (b.remaining() >= 2) {
            int entryLen = b.getShort() & 0xFFFF;
            if (entryLen < 4 || entryLen > b.remaining()) {
                return;
            }
            int start = b.position();
            int type = b.getInt();
            int bodyLen = entryLen - 4;
            if (type == PACKET_EXT_RENDER_INFO && bodyLen >= RENDER_INFO_BODY_SIZE) {
                RenderInfo info = new RenderInfo(b.getShort() & 0xFFFF, b.getShort() & 0xFFFF,
                        b.getShort() & 0xFFFF, b.getShort() & 0xFFFF, b.getInt(),
                        b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
                if (info.isPlausible()) {
                    handler.onRenderInfo(info);
                }
            } else if (type == PACKET_EXT_FRAME_POSE && bodyLen >= FRAME_POSE_BODY_SIZE) {
                long poseId = b.getLong();
                long frame = b.getLong();
                float[] q = {b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat()};
                float prediction = b.getFloat();
                float n = q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3];
                if (n > 0.9f && n < 1.1f) {
                    handler.onFramePose(new FramePose(poseId, frame, q, prediction));
                }
            }
            b.position(start + entryLen);
        }
    }
}
