package com.limelight.vr;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import com.limelight.vr.render.ViewerProfile;
import com.limelight.vr.viewer.CardboardDeviceParams;
import com.limelight.vr.viewer.CardboardUri;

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
    public static final String KEY_RENDER = "vr_render";
    public static final String KEY_SEND_DISPLAY_INFO = "vr_send_display_info";
    public static final String KEY_REPROJECTION = "vr_reprojection";
    public static final String KEY_PREDICTION = "vr_prediction";
    public static final String KEY_PREDICTION_MAX_MS = "vr_prediction_max_ms";
    public static final String KEY_VIEWER = "vr_viewer";
    public static final String KEY_IMAGE_FOV = "vr_image_fov";
    public static final String KEY_SCREEN_WIDTH_MM = "vr_screen_width_mm";
    public static final String KEY_CUSTOM_IPD_MM = "vr_custom_ipd_mm";
    public static final String KEY_CUSTOM_SCREEN_LENS_MM = "vr_custom_screen_lens_mm";
    public static final String KEY_CUSTOM_TRAY_LENS_MM = "vr_custom_tray_lens_mm";
    public static final String KEY_CUSTOM_K1 = "vr_custom_k1";
    public static final String KEY_CUSTOM_K2 = "vr_custom_k2";
    public static final String KEY_CUSTOM_FOV = "vr_custom_fov";
    /** Imported Cardboard profile: unpadded base64url of the DeviceParams bytes. */
    public static final String KEY_QR_PARAMS = "vr_qr_params";
    /** Vendor and model of the imported profile, for display. */
    public static final String KEY_QR_NAME = "vr_qr_name";
    /** Preference that opens the QR import screen (no stored value). */
    public static final String KEY_VIEWER_IMPORT = "vr_viewer_import";
    public static final String VIEWER_QR = "qr";
    public static final String VIEWER_CARDBOARD_V1 = "cardboard_v1";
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
    /** Draw the video through the viewer's lenses (false: plain video, pose only). */
    public final boolean renderEnabled;
    public final ViewerProfile viewer;
    /** Tell the bridge the stream size and lens FOV (protocol v1) so the PC renders to match. */
    public final boolean sendDisplayInfo;
    /** Horizontal FOV of each eye image rendered on the PC, degrees. */
    public final float imageFovDegrees;
    /** Physical screen width override in millimeters, 0 = use the display's DPI. */
    public final float screenWidthMm;
    /** Rotation-only timewarp with the pose read from each frame (experimental). */
    public final boolean reprojection;
    /** Predict the head rotation from the gyroscope (sent pose and timewarp). */
    public final boolean prediction;
    /** Longest prediction sent to the PC, ms. */
    public final int predictionMaxMs;

    private VrSettings(SharedPreferences p) {
        bridgePort = parsePort(p.getString(KEY_BRIDGE_PORT, null), VrProtocol.DEFAULT_BRIDGE_PORT);
        sensorRateHz = parseInt(p.getString(KEY_SENSOR_RATE, null), 200);
        fusionMode = FusionMode.fromValue(p.getString(KEY_FUSION_MODE, FusionMode.SYSTEM_GAME.value));
        sendAccel = p.getBoolean(KEY_SEND_ACCEL, true);
        forwardGamepads = p.getBoolean(KEY_FORWARD_GAMEPADS, false);
        volumeRecenter = p.getBoolean(KEY_VOLUME_RECENTER, true);
        extraDestinations = parseEndpoints(p.getString(KEY_EXTRA_DESTINATIONS, ""));
        renderEnabled = p.getBoolean(KEY_RENDER, true);
        sendDisplayInfo = p.getBoolean(KEY_SEND_DISPLAY_INFO, true);
        imageFovDegrees = clamp(parseFloat(p.getString(KEY_IMAGE_FOV, null), 90f), 30f, 170f);
        screenWidthMm = clamp(parseFloat(p.getString(KEY_SCREEN_WIDTH_MM, null), 0f), 0f, 400f);
        viewer = viewerFromPrefs(p);
        reprojection = p.getBoolean(KEY_REPROJECTION, true);
        prediction = p.getBoolean(KEY_PREDICTION, true);
        predictionMaxMs = Math.max(0, Math.min(200, parseInt(p.getString(KEY_PREDICTION_MAX_MS, null), 80)));
    }

    private static ViewerProfile viewerFromPrefs(SharedPreferences p) {
        switch (p.getString(KEY_VIEWER, "cardboard_2015")) {
            case "cardboard_v1":
                return ViewerProfile.cardboardV1();
            case VIEWER_QR: {
                ViewerProfile imported = importedViewer(p);
                return imported != null ? imported : ViewerProfile.cardboard2015();
            }
            case "custom": {
                ViewerProfile d = ViewerProfile.cardboard2015();
                float fov = clamp(parseFloat(p.getString(KEY_CUSTOM_FOV, null), d.fovHalfDegrees[0]), 10f, 85f);
                return new ViewerProfile(
                        clamp(parseFloat(p.getString(KEY_CUSTOM_IPD_MM, null), d.interLensDistance * 1000), 40f, 90f) / 1000,
                        clamp(parseFloat(p.getString(KEY_CUSTOM_SCREEN_LENS_MM, null), d.screenToLensDistance * 1000), 10f, 100f) / 1000,
                        clamp(parseFloat(p.getString(KEY_CUSTOM_TRAY_LENS_MM, null), d.trayToLensDistance * 1000), 0f, 100f) / 1000,
                        ViewerProfile.VerticalAlignment.BOTTOM,
                        new float[]{fov, fov, fov, fov},
                        new float[]{
                                parseFloat(p.getString(KEY_CUSTOM_K1, null), d.distortionCoeffs[0]),
                                parseFloat(p.getString(KEY_CUSTOM_K2, null), d.distortionCoeffs[1])});
            }
            case "cardboard_2015":
            default:
                return ViewerProfile.cardboard2015();
        }
    }

    /** The profile imported from a viewer QR code, or null if none (or it no longer parses). */
    static ViewerProfile importedViewer(SharedPreferences p) {
        String encoded = p.getString(KEY_QR_PARAMS, null);
        if (encoded == null || encoded.isEmpty()) {
            return null;
        }
        try {
            return CardboardDeviceParams.parse(CardboardUri.decodeBase64Url(encoded)).profile;
        } catch (CardboardDeviceParams.FormatException | CardboardUri.InvalidException e) {
            return null;
        }
    }

    /**
     * Stores an imported viewer and selects it. {@code params} null means the original
     * Cardboard, which maps to the v1 preset.
     */
    public static void saveImportedViewer(Context context, byte[] params, String name) {
        SharedPreferences.Editor e = PreferenceManager.getDefaultSharedPreferences(context).edit();
        if (params == null) {
            e.putString(KEY_VIEWER, VIEWER_CARDBOARD_V1);
        } else {
            e.putString(KEY_QR_PARAMS, CardboardUri.encodeBase64Url(params));
            e.putString(KEY_QR_NAME, name);
            e.putString(KEY_VIEWER, VIEWER_QR);
        }
        e.apply();
    }

    /** Name of the imported viewer, or null when nothing was imported. */
    public static String importedViewerName(Context context) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
        if (p.getString(KEY_QR_PARAMS, null) == null) {
            return null;
        }
        return p.getString(KEY_QR_NAME, "");
    }

    static float parseFloat(String s, float def) {
        if (s == null) {
            return def;
        }
        try {
            float f = Float.parseFloat(s.trim().replace(',', '.'));
            return Float.isNaN(f) || Float.isInfinite(f) ? def : f;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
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

    /** For the settings screen: is this a usable UDP port (1-65535)? */
    public static boolean isValidPort(String s) {
        return parsePort(s, -1) > 0;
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
