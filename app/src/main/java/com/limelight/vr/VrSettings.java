package com.limelight.vr;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** VR mode settings, stored in the app's default shared preferences. */
public final class VrSettings {
    public static final String KEY_ENABLED_PCS = "vr_enabled_pcs";
    public static final String KEY_BRIDGE_PORT = "vr_bridge_port";
    public static final String KEY_SENSOR_RATE = "vr_sensor_rate";
    public static final String KEY_FUSION_MODE = "vr_fusion_mode";
    public static final String KEY_SEND_ACCEL = "vr_send_accel";
    public static final String KEY_FORWARD_GAMEPADS = "vr_forward_gamepads";
    public static final String KEY_VOLUME_RECENTER = "vr_volume_recenter";
    public static final String KEY_EXTRA_DESTINATIONS = "vr_extra_destinations";
    private static final String KEY_DEVICE_ID = "vr_device_id";

    public enum FusionMode {
        SYSTEM_GAME("system_game"),
        SYSTEM_MAG("system_mag"),
        MADGWICK_IMU("madgwick_imu"),
        MADGWICK_MARG("madgwick_marg"),
        MAHONY_IMU("mahony_imu"),
        MAHONY_MARG("mahony_marg");

        public final String value;

        FusionMode(String value) {
            this.value = value;
        }

        static FusionMode fromValue(String v) {
            for (FusionMode m : values()) {
                if (m.value.equals(v)) {
                    return m;
                }
            }
            return SYSTEM_GAME;
        }
    }

    /** A host:port pair from the extra destinations list. */
    public static final class Endpoint {
        public final String host;
        public final int port;

        Endpoint(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    public final int bridgePort;
    public final int sensorRateHz;
    public final FusionMode fusionMode;
    public final boolean sendAccel;
    public final boolean forwardGamepads;
    public final boolean volumeRecenter;
    public final List<Endpoint> extraDestinations;

    private VrSettings(SharedPreferences p) {
        bridgePort = parsePort(p.getString(KEY_BRIDGE_PORT, null), VrProtocol.DEFAULT_BRIDGE_PORT);
        sensorRateHz = parseInt(p.getString(KEY_SENSOR_RATE, null), 200);
        fusionMode = FusionMode.fromValue(p.getString(KEY_FUSION_MODE, FusionMode.SYSTEM_GAME.value));
        sendAccel = p.getBoolean(KEY_SEND_ACCEL, true);
        forwardGamepads = p.getBoolean(KEY_FORWARD_GAMEPADS, false);
        volumeRecenter = p.getBoolean(KEY_VOLUME_RECENTER, true);
        extraDestinations = parseEndpoints(p.getString(KEY_EXTRA_DESTINATIONS, ""));
    }

    public static VrSettings read(Context context) {
        return new VrSettings(PreferenceManager.getDefaultSharedPreferences(context));
    }

    // Per-PC switch

    public static boolean isEnabledForPc(Context context, String pcUuid) {
        if (pcUuid == null) {
            return false;
        }
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getStringSet(KEY_ENABLED_PCS, Collections.<String>emptySet()).contains(pcUuid);
    }

    public static void setEnabledForPc(Context context, String pcUuid, boolean enabled) {
        if (pcUuid == null) {
            return;
        }
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
        // Never modify the set returned by getStringSet()
        Set<String> set = new HashSet<>(p.getStringSet(KEY_ENABLED_PCS, Collections.<String>emptySet()));
        if (enabled) {
            set.add(pcUuid);
        } else {
            set.remove(pcUuid);
        }
        p.edit().putStringSet(KEY_ENABLED_PCS, set).apply();
    }

    /**
     * Stable, locally administered unicast MAC for the handshake, so SlimeVR-compatible
     * servers recognize the phone across sessions. Derived from a random per-install ID,
     * not from any hardware identifier.
     */
    public static byte[] deviceMac(Context context) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
        String id = p.getString(KEY_DEVICE_ID, null);
        if (id == null) {
            id = UUID.randomUUID().toString();
            p.edit().putString(KEY_DEVICE_ID, id).apply();
        }
        return macFromId(id);
    }

    static byte[] macFromId(String id) {
        byte[] mac = new byte[6];
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            System.arraycopy(h, 0, mac, 0, 6);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        mac[0] = (byte) ((mac[0] & 0xFC) | 0x02); // locally administered, unicast
        return mac;
    }

    static int parseInt(String s, int def) {
        if (s == null) {
            return def;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    static int parsePort(String s, int def) {
        int port = parseInt(s, def);
        return port > 0 && port <= 65535 ? port : def;
    }

    /**
     * Parses "host:port, host:port" (also separated by spaces, semicolons or new lines).
     * IPv6 literals go in brackets: "[fe80::1]:6969". A missing port means SlimeVR's 6969.
     * Invalid entries are skipped.
     */
    static List<Endpoint> parseEndpoints(String s) {
        List<Endpoint> out = new ArrayList<>();
        if (s == null) {
            return out;
        }
        for (String raw : s.split("[,;\\s]+")) {
            String e = raw.trim();
            if (e.isEmpty()) {
                continue;
            }
            String host;
            int port = VrProtocol.DEFAULT_SLIMEVR_PORT;
            if (e.startsWith("[")) {
                int close = e.indexOf(']');
                if (close < 0) {
                    continue;
                }
                host = e.substring(1, close);
                String rest = e.substring(close + 1);
                if (rest.startsWith(":")) {
                    port = parsePort(rest.substring(1), -1);
                } else if (!rest.isEmpty()) {
                    continue;
                }
            } else {
                int colon = e.lastIndexOf(':');
                if (colon >= 0 && e.indexOf(':') == colon) {
                    host = e.substring(0, colon);
                    port = parsePort(e.substring(colon + 1), -1);
                } else {
                    host = e; // bare host, or bare IPv6 without port
                }
            }
            if (host.isEmpty() || port <= 0) {
                continue;
            }
            out.add(new Endpoint(host, port));
        }
        return out;
    }
}
