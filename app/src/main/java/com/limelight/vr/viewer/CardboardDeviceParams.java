package com.limelight.vr.viewer;

import com.limelight.vr.render.ViewerProfile;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Reader for the Cardboard viewer profile carried by viewer QR codes: the protobuf message
 * {@code cardboard.DeviceParams} from the Cardboard SDK's proto/cardboard_device.proto.
 *
 * <p>Only the fields used for rendering are kept. Unknown fields are skipped, so newer
 * profiles still load. No protobuf library is needed for this one message.
 */
public final class CardboardDeviceParams {
    // Field numbers from cardboard_device.proto
    private static final int FIELD_VENDOR = 1;
    private static final int FIELD_MODEL = 2;
    private static final int FIELD_SCREEN_TO_LENS = 3;
    private static final int FIELD_INTER_LENS = 4;
    private static final int FIELD_FOV_ANGLES = 5;
    private static final int FIELD_TRAY_TO_LENS = 6;
    private static final int FIELD_DISTORTION = 7;
    private static final int FIELD_VERTICAL_ALIGNMENT = 11;

    private static final int WIRE_VARINT = 0;
    private static final int WIRE_FIXED64 = 1;
    private static final int WIRE_LENGTH = 2;
    private static final int WIRE_FIXED32 = 5;

    /** Largest profile accepted; real ones are well under 100 bytes. */
    public static final int MAX_SIZE = 4096;

    public final String vendor;
    public final String model;
    public final ViewerProfile profile;

    private CardboardDeviceParams(String vendor, String model, ViewerProfile profile) {
        this.vendor = vendor;
        this.model = model;
        this.profile = profile;
    }

    /** "Vendor Model", or whichever of the two is present, or "" when neither is. */
    public String displayName() {
        if (vendor.isEmpty()) {
            return model;
        }
        if (model.isEmpty()) {
            return vendor;
        }
        return vendor + " " + model;
    }

    /** Thrown when the bytes are not a usable DeviceParams message. */
    public static final class FormatException extends Exception {
        private static final long serialVersionUID = 1L;

        FormatException(String message) {
            super(message);
        }
    }

    /**
     * Parses a serialized DeviceParams message. Missing optional fields get the Cardboard
     * SDK's own defaults where it has them; a profile without the lens distances or the
     * distortion coefficients is rejected, since nothing sensible can be drawn from it.
     */
    public static CardboardDeviceParams parse(byte[] data) throws FormatException {
        if (data == null || data.length == 0) {
            throw new FormatException("empty profile");
        }
        if (data.length > MAX_SIZE) {
            throw new FormatException("profile too large");
        }
        Reader r = new Reader(data);
        String vendor = "";
        String model = "";
        float screenToLens = Float.NaN;
        float interLens = Float.NaN;
        float trayToLens = Float.NaN;
        float[] fov = new float[0];
        float[] coeffs = new float[0];
        ViewerProfile.VerticalAlignment alignment = ViewerProfile.VerticalAlignment.BOTTOM;

        while (!r.atEnd()) {
            long key = r.varint();
            int field = (int) (key >>> 3);
            int wire = (int) (key & 7);
            if (field == 0) {
                throw new FormatException("field number 0");
            }
            switch (field) {
                case FIELD_VENDOR:
                    vendor = r.string(wire);
                    break;
                case FIELD_MODEL:
                    model = r.string(wire);
                    break;
                case FIELD_SCREEN_TO_LENS:
                    screenToLens = r.float32(wire);
                    break;
                case FIELD_INTER_LENS:
                    interLens = r.float32(wire);
                    break;
                case FIELD_TRAY_TO_LENS:
                    trayToLens = r.float32(wire);
                    break;
                case FIELD_FOV_ANGLES:
                    fov = r.repeatedFloat(wire, fov);
                    break;
                case FIELD_DISTORTION:
                    coeffs = r.repeatedFloat(wire, coeffs);
                    break;
                case FIELD_VERTICAL_ALIGNMENT:
                    alignment = alignmentFromProto(r.enumValue(wire));
                    break;
                default:
                    r.skip(wire);
                    break;
            }
        }

        if (!inRange(screenToLens, 0.005f, 0.2f)) {
            throw new FormatException("missing or invalid screen_to_lens_distance");
        }
        if (!inRange(interLens, 0.02f, 0.2f)) {
            throw new FormatException("missing or invalid inter_lens_distance");
        }
        if (coeffs.length == 0) {
            throw new FormatException("missing distortion_coefficients");
        }
        for (float k : coeffs) {
            if (!inRange(k, -10f, 10f)) {
                throw new FormatException("invalid distortion coefficient");
            }
        }
        if (Float.isNaN(trayToLens)) {
            // Only BOTTOM/TOP use it; 35 mm is what the SDK's own viewers use.
            trayToLens = 0.035f;
        } else if (!inRange(trayToLens, 0f, 0.2f)) {
            throw new FormatException("invalid tray_to_lens_distance");
        }
        if (fov.length < 4) {
            throw new FormatException("left_eye_field_of_view_angles needs 4 values");
        }
        // Proto order: left, right, bottom, top of the left eye = outer, inner, bottom, top.
        float[] fovHalf = Arrays.copyOf(fov, 4);
        for (float a : fovHalf) {
            if (!inRange(a, 1f, 89f)) {
                throw new FormatException("invalid field of view angle");
            }
        }

        ViewerProfile profile = new ViewerProfile(interLens, screenToLens, trayToLens, alignment,
                fovHalf, coeffs);
        return new CardboardDeviceParams(vendor.trim(), model.trim(), profile);
    }

    private static ViewerProfile.VerticalAlignment alignmentFromProto(long v) {
        switch ((int) v) {
            case 1:
                return ViewerProfile.VerticalAlignment.CENTER;
            case 2:
                return ViewerProfile.VerticalAlignment.TOP;
            case 0:
            default:
                // Unknown enum values fall back to the proto default, like protobuf does.
                return ViewerProfile.VerticalAlignment.BOTTOM;
        }
    }

    private static boolean inRange(float v, float lo, float hi) {
        return !Float.isNaN(v) && v >= lo && v <= hi;
    }

    /** Minimal protobuf wire format reader. */
    private static final class Reader {
        private final byte[] b;
        private int pos;

        Reader(byte[] b) {
            this.b = b;
        }

        boolean atEnd() {
            return pos >= b.length;
        }

        private void need(int n) throws FormatException {
            if (n < 0 || b.length - pos < n) {
                throw new FormatException("truncated profile");
            }
        }

        long varint() throws FormatException {
            long result = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                need(1);
                int c = b[pos++] & 0xff;
                result |= (long) (c & 0x7f) << shift;
                if ((c & 0x80) == 0) {
                    return result;
                }
            }
            throw new FormatException("varint too long");
        }

        private int fixed32() throws FormatException {
            need(4);
            int v = (b[pos] & 0xff) | (b[pos + 1] & 0xff) << 8 | (b[pos + 2] & 0xff) << 16
                    | (b[pos + 3] & 0xff) << 24;
            pos += 4;
            return v;
        }

        private int length() throws FormatException {
            long len = varint();
            if (len < 0 || len > b.length - pos) {
                throw new FormatException("truncated profile");
            }
            return (int) len;
        }

        String string(int wire) throws FormatException {
            expect(wire, WIRE_LENGTH);
            int len = length();
            String s = new String(b, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return s;
        }

        float float32(int wire) throws FormatException {
            expect(wire, WIRE_FIXED32);
            return Float.intBitsToFloat(fixed32());
        }

        long enumValue(int wire) throws FormatException {
            expect(wire, WIRE_VARINT);
            return varint();
        }

        /** A repeated float, packed or not; values are appended to {@code prev}. */
        float[] repeatedFloat(int wire, float[] prev) throws FormatException {
            if (wire == WIRE_FIXED32) {
                float[] out = Arrays.copyOf(prev, prev.length + 1);
                out[prev.length] = Float.intBitsToFloat(fixed32());
                return out;
            }
            expect(wire, WIRE_LENGTH);
            int len = length();
            if (len % 4 != 0) {
                throw new FormatException("packed floats with odd length");
            }
            float[] out = Arrays.copyOf(prev, prev.length + len / 4);
            for (int i = prev.length; i < out.length; i++) {
                out[i] = Float.intBitsToFloat(fixed32());
            }
            return out;
        }

        void skip(int wire) throws FormatException {
            switch (wire) {
                case WIRE_VARINT:
                    varint();
                    break;
                case WIRE_FIXED64:
                    need(8);
                    pos += 8;
                    break;
                case WIRE_LENGTH: {
                    int len = length();
                    pos += len;
                    break;
                }
                case WIRE_FIXED32:
                    need(4);
                    pos += 4;
                    break;
                default:
                    throw new FormatException("unsupported wire type " + wire);
            }
        }

        private static void expect(int wire, int expected) throws FormatException {
            if (wire != expected) {
                throw new FormatException("unexpected wire type " + wire);
            }
        }
    }
}
