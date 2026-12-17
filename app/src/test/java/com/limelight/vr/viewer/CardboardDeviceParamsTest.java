package com.limelight.vr.viewer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import com.limelight.vr.render.ViewerProfile;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public class CardboardDeviceParamsTest {
    /** Example link from the Cardboard SDK's cardboard.h: Google Cardboard I/O 2015. */
    static final String IO_2015 =
            "CgZHb29nbGUSEkNhcmRib2FyZCBJL08gMjAxNR0rGBU9JQHegj0qEAAASEIAAEhCAABIQgAASEJYADUpXA89OggeZnc-Ej6aPlAAYAM";

    @Test
    public void parsesCardboardIo2015() throws Exception {
        CardboardDeviceParams p = CardboardDeviceParams.parse(CardboardUri.decodeBase64Url(IO_2015));
        assertEquals("Google", p.vendor);
        assertEquals("Cardboard I/O 2015", p.model);
        assertEquals("Google Cardboard I/O 2015", p.displayName());
        ViewerProfile v = p.profile;
        assertEquals(0.0364f, v.screenToLensDistance, 1e-6f);
        assertEquals(0.0639f, v.interLensDistance, 1e-6f);
        assertEquals(0.035f, v.trayToLensDistance, 1e-6f);
        assertArrayEquals(new float[]{50, 50, 50, 50}, v.fovHalfDegrees, 0f);
        assertArrayEquals(new float[]{0.2416f, 0.3013f}, v.distortionCoeffs, 1e-4f);
        assertEquals(ViewerProfile.VerticalAlignment.BOTTOM, v.verticalAlignment);
    }

    @Test
    public void builtInCardboard2015PresetMatchesItsQrCode() throws Exception {
        ViewerProfile qr = CardboardDeviceParams.parse(CardboardUri.decodeBase64Url(IO_2015)).profile;
        ViewerProfile preset = ViewerProfile.cardboard2015();
        assertEquals(qr.interLensDistance, preset.interLensDistance, 1e-4f);
        assertEquals(qr.screenToLensDistance, preset.screenToLensDistance, 1e-4f);
        assertArrayEquals(qr.fovHalfDegrees, preset.fovHalfDegrees, 1e-4f);
        assertArrayEquals(qr.distortionCoeffs, preset.distortionCoeffs, 1e-4f);
    }

    /** Builds a DeviceParams message by hand, the way protoc would. */
    static final class Builder {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Builder varint(long v) {
            while ((v & ~0x7fL) != 0) {
                out.write((int) ((v & 0x7f) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
            return this;
        }

        Builder key(int field, int wire) {
            return varint((long) field << 3 | wire);
        }

        Builder string(int field, String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            key(field, 2).varint(b.length);
            out.write(b, 0, b.length);
            return this;
        }

        Builder f32(int field, float f) {
            key(field, 5);
            byte[] b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(f).array();
            out.write(b, 0, 4);
            return this;
        }

        Builder packed(int field, float... fs) {
            key(field, 2).varint(fs.length * 4L);
            ByteBuffer bb = ByteBuffer.allocate(fs.length * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (float f : fs) {
                bb.putFloat(f);
            }
            out.write(bb.array(), 0, fs.length * 4);
            return this;
        }

        Builder raw(byte... b) {
            out.write(b, 0, b.length);
            return this;
        }

        byte[] build() {
            return out.toByteArray();
        }
    }

    static Builder minimal() {
        return new Builder().f32(3, 0.04f).f32(4, 0.062f).packed(5, 45, 40, 42, 44).packed(7, 0.3f, 0.1f);
    }

    @Test
    public void unpackedRepeatedFloatsAndTopAlignment() throws Exception {
        byte[] b = new Builder()
                .string(2, "Box")
                .f32(3, 0.04f).f32(4, 0.062f).f32(6, 0.03f)
                .f32(5, 45).f32(5, 40).f32(5, 42).f32(5, 44)
                .f32(7, 0.3f).f32(7, 0.1f).f32(7, 0.02f)
                .key(11, 0).varint(2)
                .build();
        CardboardDeviceParams p = CardboardDeviceParams.parse(b);
        assertEquals("", p.vendor);
        assertEquals("Box", p.displayName());
        assertArrayEquals(new float[]{45, 40, 42, 44}, p.profile.fovHalfDegrees, 0f);
        assertArrayEquals(new float[]{0.3f, 0.1f, 0.02f}, p.profile.distortionCoeffs, 0f);
        assertEquals(ViewerProfile.VerticalAlignment.TOP, p.profile.verticalAlignment);
        assertEquals(0.03f, p.profile.trayToLensDistance, 0f);
    }

    @Test
    public void defaultsAndUnknownFieldsSkipped() throws Exception {
        byte[] b = minimal()
                .key(10, 0).varint(1)            // primary_button (varint)
                .key(12, 0).varint(3)            // has_magnet... any varint
                .key(99, 1).raw(new byte[8])     // unknown fixed64
                .string(98, "future field")      // unknown length-delimited
                .f32(97, 1.5f)                   // unknown fixed32
                .key(11, 0).varint(7)            // unknown enum value -> BOTTOM
                .build();
        CardboardDeviceParams p = CardboardDeviceParams.parse(b);
        assertEquals("", p.displayName());
        assertEquals(0.035f, p.profile.trayToLensDistance, 0f);
        assertEquals(ViewerProfile.VerticalAlignment.BOTTOM, p.profile.verticalAlignment);
    }

    @Test
    public void rejectsBadInput() {
        expectFailure(new byte[0]);
        expectFailure(new Builder().f32(4, 0.062f).packed(5, 45, 40, 42, 44).packed(7, 0.3f).build());
        expectFailure(new Builder().f32(3, 0.04f).packed(5, 45, 40, 42, 44).packed(7, 0.3f).build());
        expectFailure(new Builder().f32(3, 0.04f).f32(4, 0.062f).packed(5, 45, 40, 42, 44).build());
        expectFailure(new Builder().f32(3, 0.04f).f32(4, 0.062f).packed(5, 45, 40).packed(7, 0.3f).build());
        expectFailure(new Builder().f32(3, 0.04f).f32(4, 0.062f).packed(5, 45, 40, 42, 95).packed(7, 0.3f).build());
        expectFailure(new Builder().f32(3, Float.NaN).f32(4, 0.062f).packed(5, 45, 40, 42, 44).packed(7, 0.3f).build());
        // Truncated: claims a 10-byte string but stops.
        expectFailure(new Builder().key(1, 2).varint(10).raw((byte) 'a').build());
        // Wrong wire type for a float field.
        expectFailure(new Builder().key(3, 0).varint(1).build());
        // Truncated I/O 2015 profile.
        try {
            byte[] full = CardboardUri.decodeBase64Url(IO_2015);
            byte[] cut = new byte[full.length - 3];
            System.arraycopy(full, 0, cut, 0, cut.length);
            expectFailure(cut);
        } catch (CardboardUri.InvalidException e) {
            fail(e.toString());
        }
    }

    private static void expectFailure(byte[] b) {
        try {
            CardboardDeviceParams.parse(b);
            fail("expected FormatException");
        } catch (CardboardDeviceParams.FormatException expected) {
            // ok
        }
    }
}
