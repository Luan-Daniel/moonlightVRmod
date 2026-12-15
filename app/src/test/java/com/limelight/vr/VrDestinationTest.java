package com.limelight.vr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Runs a destination against a fake bridge on the loopback interface. */
public class VrDestinationTest {
    private DatagramSocket server;
    private VrDestination dest;

    @Before
    public void setUp() throws Exception {
        VrClock.setSourceForTesting(System::nanoTime);
        server = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        server.setSoTimeout(3000);
    }

    @After
    public void tearDown() {
        if (dest != null) {
            dest.stop();
        }
        server.close();
        VrClock.setSourceForTesting(null);
    }

    private ByteBuffer receive(DatagramPacket p) throws Exception {
        p.setLength(p.getData().length);
        server.receive(p);
        return ByteBuffer.wrap(p.getData(), 0, p.getLength());
    }

    private void send(byte[] data, SocketAddress to) throws Exception {
        server.send(new DatagramPacket(data, data.length, to));
    }

    @Test
    public void handshakeRegisterStreamAndPong() throws Exception {
        VrStats stats = new VrStats();
        dest = new VrDestination("127.0.0.1", server.getLocalPort(), true, "test",
                new byte[]{2, 0, 0, 0, 0, 1}, stats);
        dest.start();

        DatagramPacket p = new DatagramPacket(new byte[512], 512);

        // 1. Handshake
        ByteBuffer b = receive(p);
        assertEquals(VrProtocol.PACKET_HANDSHAKE, b.getInt());
        long lastNumber = b.getLong();
        SocketAddress client = p.getSocketAddress();

        byte[] reply = new byte[64];
        reply[0] = 3;
        byte[] text = "Hey OVR =D 5".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(text, 0, reply, 1, text.length);
        send(reply, client);

        // 2. Sensor info, possibly after retried handshakes
        int type;
        do {
            b = receive(p);
            type = b.getInt();
            long n = b.getLong();
            assertTrue(n > lastNumber);
            lastNumber = n;
        } while (type == VrProtocol.PACKET_HANDSHAKE);
        assertEquals(VrProtocol.PACKET_SENSOR_INFO, type);
        send(ByteBuffer.allocate(6).putInt(15).put((byte) 0).put((byte) 1).array(), client);

        // 3. Streaming: wait for the state change, then send a pose
        long deadline = System.currentTimeMillis() + 2000;
        while (dest.getState() != VrDestination.State.STREAMING && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(VrDestination.State.STREAMING, dest.getState());

        dest.sendPose(new float[]{0, 0, 0, 1}, null, 555L);
        do {
            b = receive(p);
            type = b.getInt();
            long n = b.getLong();
            assertTrue(n > lastNumber);
            lastNumber = n;
        } while (type != VrProtocol.PACKET_BUNDLE);
        assertEquals(23, b.getShort());
        assertEquals(VrProtocol.PACKET_ROTATION_DATA, b.getInt());
        b.position(b.position() + 23 - 4);
        assertEquals(21, b.getShort());
        assertEquals(VrProtocol.PACKET_EXT_POSE_TIMESTAMP, b.getInt());
        b.get();
        assertEquals(555L, b.getLong());
        assertEquals(1, stats.getPosesSent());

        // 4. Ping -> pong with time sync
        send(ByteBuffer.allocate(16).putInt(10).putLong(0).putInt(77).array(), client);
        do {
            b = receive(p);
        } while (!(b.getInt(0) == VrProtocol.PACKET_BUNDLE && b.getInt(14) == VrProtocol.PACKET_PING_PONG));
        b.position(12);
        assertEquals(8, b.getShort());
        assertEquals(VrProtocol.PACKET_PING_PONG, b.getInt());
        assertEquals(77, b.getInt());
        assertEquals(16, b.getShort());
        assertEquals(VrProtocol.PACKET_EXT_TIME_SYNC, b.getInt());
        assertEquals(77, b.getInt());
        assertTrue(b.getLong() > 0);
    }

    @Test
    public void slimeVrDestinationGetsNoExtensions() throws Exception {
        VrStats stats = new VrStats();
        dest = new VrDestination("127.0.0.1", server.getLocalPort(), false, "test",
                new byte[]{2, 0, 0, 0, 0, 2}, stats);
        dest.start();
        DatagramPacket p = new DatagramPacket(new byte[512], 512);

        receive(p);
        SocketAddress client = p.getSocketAddress();
        byte[] reply = new byte[64];
        reply[0] = 3;
        System.arraycopy("Hey OVR =D 5".getBytes(StandardCharsets.US_ASCII), 0, reply, 1, 12);
        send(reply, client);
        ByteBuffer b;
        do {
            b = receive(p);
        } while (b.getInt() != VrProtocol.PACKET_SENSOR_INFO);
        send(ByteBuffer.allocate(6).putInt(15).put((byte) 0).put((byte) 1).array(), client);
        while (dest.getState() != VrDestination.State.STREAMING) {
            Thread.sleep(5);
        }
        dest.sendPose(new float[]{0, 0, 0, 1}, null, 1L);
        do {
            b = receive(p);
        } while (b.getInt() != VrProtocol.PACKET_BUNDLE);
        assertEquals(12 + 2 + 23, b.limit());
        assertEquals(0, stats.getPosesSent()); // stats only count the bridge
    }

    @Test
    public void firstPoseBundleCarriesDisplayInfo() throws Exception {
        VrStats stats = new VrStats();
        dest = new VrDestination("127.0.0.1", server.getLocalPort(), true, "test",
                new byte[]{2, 0, 0, 0, 0, 3}, stats);
        dest.setDisplayInfo(new VrProtocol.DisplayInfo(2400, 1080, 60f, 0.064f, 1, 1, 1, 1));
        dest.start();
        DatagramPacket p = new DatagramPacket(new byte[512], 512);

        receive(p);
        SocketAddress client = p.getSocketAddress();
        byte[] reply = new byte[64];
        reply[0] = 3;
        System.arraycopy("Hey OVR =D 5".getBytes(StandardCharsets.US_ASCII), 0, reply, 1, 12);
        send(reply, client);
        ByteBuffer b;
        do {
            b = receive(p);
        } while (b.getInt() != VrProtocol.PACKET_SENSOR_INFO);
        send(ByteBuffer.allocate(6).putInt(15).put((byte) 0).put((byte) 1).array(), client);
        while (dest.getState() != VrDestination.State.STREAMING) {
            Thread.sleep(5);
        }

        dest.sendPose(new float[]{0, 0, 0, 1}, null, 1L);
        do {
            b = receive(p);
        } while (b.getInt() != VrProtocol.PACKET_BUNDLE);
        int last = b.limit() - 34;
        assertEquals(32, b.getShort(last));
        assertEquals(VrProtocol.PACKET_EXT_DISPLAY_INFO, b.getInt(last + 2));

        // The next one, within a second, goes without it
        dest.sendPose(new float[]{0, 0, 0, 1}, null, 2L);
        do {
            b = receive(p);
        } while (b.getInt() != VrProtocol.PACKET_BUNDLE);
        assertEquals(12 + 2 + 23 + 2 + 21, b.limit());
    }
}
