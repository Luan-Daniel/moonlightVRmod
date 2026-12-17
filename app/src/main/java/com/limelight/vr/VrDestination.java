package com.limelight.vr;

import com.limelight.LimeLog;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;

/**
 * One UDP destination that receives the pose: the sunshineVRbridge, or a SlimeVR-compatible
 * server. Each destination has its own socket, so the server sees a separate tracker per
 * destination, and its own packet numbering.
 *
 * <p>State machine: RESOLVING → HANDSHAKING → REGISTERING (sensor info until acked) →
 * STREAMING. If nothing is heard from the server for {@link #SERVER_TIMEOUT_MS}, it goes
 * back to HANDSHAKING.</p>
 *
 * <p>Thread model: {@link #sendPose} is called from the sensor thread; a private receive
 * thread handles replies, pings and retries. All sends go through {@link #send}, which is
 * synchronized so packet numbers always reach the socket in increasing order.</p>
 */
public final class VrDestination {
    public enum State { RESOLVING, HANDSHAKING, REGISTERING, STREAMING, STOPPED }

    static final int SERVER_TIMEOUT_MS = 3000;
    private static final int RETRY_INTERVAL_MS = 1000;
    private static final int HEARTBEAT_INTERVAL_MS = 1000;
    private static final int RECEIVE_TIMEOUT_MS = 250;

    private final String host;
    private final int port;
    private final boolean isBridge;
    private final String version;
    private final byte[] mac;
    private final VrStats stats;

    private final byte[] sendBuffer = new byte[VrProtocol.MAX_DATAGRAM];
    private DatagramSocket socket;
    private InetSocketAddress address;
    private Thread receiveThread;

    private volatile State state = State.RESOLVING;
    private volatile boolean running;
    private volatile long lastHeardMs;
    private long lastSentMs;
    private long lastRetryMs;
    private long packetNumber;
    private volatile VrProtocol.BridgeExtensionHandler extensionHandler;

    private static final int DISPLAY_INFO_INTERVAL_MS = 1000;
    private volatile VrProtocol.DisplayInfo displayInfo;
    private volatile boolean displayInfoDirty;
    private long lastDisplayInfoMs;

    /**
     * @param isBridge whether the destination understands the moonlightVRmod extensions
     *                 (timestamp and clock sync). Extensions only go to the bridge.
     */
    public VrDestination(String host, int port, boolean isBridge, String version, byte[] mac, VrStats stats) {
        this.host = host;
        this.port = port;
        this.isBridge = isBridge;
        this.version = version;
        this.mac = mac.clone();
        this.stats = stats;
    }

    public String describe() {
        return host + ":" + port + (isBridge ? " (bridge)" : "");
    }

    public State getState() {
        return state;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        state = State.RESOLVING;
        receiveThread = new Thread(this::receiveLoop, "VR-UDP " + describe());
        receiveThread.start();
    }

    public void stop() {
        Thread t;
        synchronized (this) {
            running = false;
            state = State.STOPPED;
            t = receiveThread;
            receiveThread = null;
            if (socket != null) {
                socket.close();
            }
        }
        if (t != null) {
            try {
                t.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Display data for the bridge (protocol v1). Sent once a second inside the pose bundles,
     * and right away when it changes. Ignored for non-bridge destinations.
     */
    public void setDisplayInfo(VrProtocol.DisplayInfo info) {
        displayInfo = info;
        displayInfoDirty = true;
    }

    /**
     * Sends one pose sample. Dropped silently until the destination is streaming.
     *
     * @return the packet number it went out with (the pose ID for the bridge), or 0 if
     *         it was dropped
     */
    public long sendPose(float[] q, float[] linearAccel, long sensorTimestampUs) {
        if (state != State.STREAMING) {
            return 0;
        }
        long poseId;
        synchronized (this) {
            VrProtocol.DisplayInfo di = null;
            if (isBridge && displayInfo != null) {
                long now = System.currentTimeMillis();
                if (displayInfoDirty || now - lastDisplayInfoMs >= DISPLAY_INFO_INTERVAL_MS) {
                    di = displayInfo;
                    displayInfoDirty = false;
                    lastDisplayInfoMs = now;
                }
            }
            poseId = nextPacketNumber();
            int len = VrProtocol.writePose(sendBuffer, poseId, q, linearAccel,
                    isBridge, sensorTimestampUs, VrClock.nowUs(), di);
            send(len);
        }
        if (isBridge) {
            stats.onPoseSent(sensorTimestampUs);
        }
        return poseId;
    }

    public boolean isBridge() {
        return isBridge;
    }

    /** Called on this destination's receive thread for each v2 extension from the bridge. */
    public void setExtensionHandler(VrProtocol.BridgeExtensionHandler handler) {
        extensionHandler = handler;
    }

    /** Asks the server to recenter (yaw or full reset). */
    public void sendUserAction(int action) {
        if (state != State.STREAMING) {
            return;
        }
        synchronized (this) {
            send(VrProtocol.writeUserAction(sendBuffer, nextPacketNumber(), action));
        }
    }

    private long nextPacketNumber() {
        // Packet number 0 is accepted by SlimeVR unconditionally; we start at 1 and
        // only ever increase, which is what "next packet" checks require.
        return ++packetNumber;
    }

    // Caller holds the lock.
    private void send(int length) {
        DatagramSocket s = socket;
        if (s == null || address == null) {
            return;
        }
        try {
            s.send(new DatagramPacket(sendBuffer, length, address));
            lastSentMs = System.currentTimeMillis();
        } catch (IOException e) {
            stats.onSendError();
        }
    }

    private void receiveLoop() {
        if (!resolveAndOpen()) {
            return;
        }

        byte[] rx = new byte[VrProtocol.MAX_DATAGRAM];
        DatagramPacket packet = new DatagramPacket(rx, rx.length);

        enterHandshake();
        while (running) {
            try {
                packet.setLength(rx.length);
                socket.receive(packet);
                if (packet.getAddress().equals(address.getAddress()) && packet.getPort() == address.getPort()) {
                    handlePacket(rx, packet.getLength());
                }
            } catch (SocketTimeoutException ignored) {
                // fall through to housekeeping
            } catch (IOException e) {
                if (running) {
                    LimeLog.warning("VR: receive failed on " + describe() + ": " + e);
                }
                break;
            }
            housekeeping(System.currentTimeMillis());
        }
    }

    private boolean resolveAndOpen() {
        while (running) {
            try {
                InetAddress addr = InetAddress.getByName(host);
                DatagramSocket s = new DatagramSocket();
                s.setSoTimeout(RECEIVE_TIMEOUT_MS);
                // Low-latency hint; ignored where not supported
                try {
                    s.setTrafficClass(0x10 /* IPTOS_LOWDELAY */);
                } catch (SocketException ignored) {}
                synchronized (this) {
                    if (!running) {
                        s.close();
                        return false;
                    }
                    socket = s;
                    address = new InetSocketAddress(addr, port);
                }
                return true;
            } catch (IOException e) {
                LimeLog.warning("VR: cannot resolve/open " + describe() + ": " + e);
                try {
                    Thread.sleep(RETRY_INTERVAL_MS);
                } catch (InterruptedException ie) {
                    return false;
                }
            }
        }
        return false;
    }

    private void enterHandshake() {
        synchronized (this) {
            state = State.HANDSHAKING;
            // A new handshake resets the server's "last packet number", but restarting
            // our numbering is not needed: any increasing sequence is accepted.
            lastRetryMs = 0;
        }
        housekeeping(System.currentTimeMillis());
    }

    private void handlePacket(byte[] data, int length) {
        VrProtocol.ServerPacket p = VrProtocol.parseServerPacket(data, length);
        if (p.kind == VrProtocol.ServerPacketKind.INVALID) {
            return;
        }
        lastHeardMs = System.currentTimeMillis();

        switch (p.kind) {
            case HANDSHAKE_REPLY:
                if (state == State.HANDSHAKING) {
                    LimeLog.info("VR: handshake accepted by " + describe());
                    synchronized (this) {
                        state = State.REGISTERING;
                        lastRetryMs = 0;
                    }
                }
                break;
            case SENSOR_INFO_ACK:
                if (state == State.REGISTERING && p.value == 0) {
                    LimeLog.info("VR: streaming pose to " + describe());
                    displayInfoDirty = true;
                    state = State.STREAMING;
                }
                break;
            case BUNDLE:
                // v2 extensions (RENDER_INFO, FRAME_POSE) only come from the bridge
                VrProtocol.BridgeExtensionHandler h = extensionHandler;
                if (isBridge && h != null) {
                    VrProtocol.parseBridgeBundle(data, length, h);
                }
                break;
            case PING:
                synchronized (this) {
                    send(VrProtocol.writePong(sendBuffer, nextPacketNumber(), p.value,
                            isBridge, VrClock.nowUs()));
                }
                break;
            default:
                break;
        }
    }

    private void housekeeping(long now) {
        State s = state;
        if (s == State.STREAMING || s == State.REGISTERING) {
            if (now - lastHeardMs > SERVER_TIMEOUT_MS) {
                LimeLog.warning("VR: " + describe() + " silent for " + SERVER_TIMEOUT_MS + " ms, reconnecting");
                stats.onReconnect();
                enterHandshake();
                return;
            }
        }

        synchronized (this) {
            switch (state) {
                case HANDSHAKING:
                    if (now - lastRetryMs >= RETRY_INTERVAL_MS) {
                        lastRetryMs = now;
                        send(VrProtocol.writeHandshake(sendBuffer, nextPacketNumber(), version, mac));
                    }
                    break;
                case REGISTERING:
                    if (now - lastRetryMs >= RETRY_INTERVAL_MS) {
                        lastRetryMs = now;
                        send(VrProtocol.writeSensorInfo(sendBuffer, nextPacketNumber()));
                    }
                    break;
                case STREAMING:
                    if (now - lastSentMs >= HEARTBEAT_INTERVAL_MS) {
                        send(VrProtocol.writeHeartbeat(sendBuffer, nextPacketNumber()));
                    }
                    break;
                default:
                    break;
            }
        }
    }

}
