package com.limelight.vr.render;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PoseMarkTest {
    /** Cells for these IDs from the bridge's svb_mark_bits (core/src/pose_mark.c). */
    private static final String[][] BRIDGE_VECTORS = {
            {"00000001", "101001010000000000000000000000000000000100000111"},
            {"00000002", "101001010000000000000000000000000000001000001110"},
            {"000000FF", "101001010000000000000000000000001111111111110011"},
            {"12345678", "101001010001001000110100010101100111100000011100"},
            {"FFFFFFFF", "101001011111111111111111111111111111111111011110"},
            {"80000000", "101001011000000000000000000000000000000000110001"},
            {"075BCD15", "101001010000011101011011110011010001010111000101"},
    };

    private static int[] means(String cells, int black, int white) {
        int[] m = new int[PoseMark.CELLS];
        for (int i = 0; i < PoseMark.CELLS; i++) {
            m[i] = cells.charAt(i) == '1' ? white : black;
        }
        return m;
    }

    @Test
    public void bitsMatchTheBridge() {
        for (String[] v : BRIDGE_VECTORS) {
            int[] bits = PoseMark.bits(Long.parseLong(v[0], 16));
            StringBuilder sb = new StringBuilder();
            for (int b : bits) {
                sb.append(b);
            }
            assertEquals(v[0], v[1], sb.toString());
        }
    }

    @Test
    public void decodesBridgeMarks() {
        PoseMark.Result r = new PoseMark.Result();
        for (String[] v : BRIDGE_VECTORS) {
            PoseMark.decode(means(v[1], 0, 255), r);
            assertEquals(PoseMark.Status.OK, r.status);
            assertEquals(Long.parseLong(v[0], 16), r.poseId);
            assertEquals(255, r.contrast);
        }
    }

    @Test
    public void decodesWithEncoderNoise() {
        // Washed out, as after a lossy encode with limited range: 30 black, 200 white, +-20
        String cells = BRIDGE_VECTORS[3][1];
        int[] m = means(cells, 30, 200);
        for (int i = 0; i < m.length; i++) {
            m[i] += (i % 5) * 10 - 20;
        }
        PoseMark.Result r = new PoseMark.Result();
        PoseMark.decode(m, r);
        assertEquals(PoseMark.Status.OK, r.status);
        assertEquals(0x12345678L, r.poseId);
    }

    @Test
    public void noMarkOnFlatOrInvertedImage() {
        PoseMark.Result r = new PoseMark.Result();
        int[] flat = new int[PoseMark.CELLS];
        java.util.Arrays.fill(flat, 128);
        PoseMark.decode(flat, r);
        assertEquals(PoseMark.Status.NO_MARK, r.status);

    }

    @Test
    public void decodesInvertedMarks() {
        PoseMark.Result r = new PoseMark.Result();
        for (String[] v : BRIDGE_VECTORS) {
            PoseMark.decode(means(v[1], 235, 20), r);
            assertEquals(PoseMark.Status.OK, r.status);
            assertEquals(Long.parseLong(v[0], 16), r.poseId);
            assertEquals(true, r.inverted);
        }
        PoseMark.decode(means(BRIDGE_VECTORS[0][1], 0, 255), r);
        assertEquals(false, r.inverted);
    }

    @Test
    public void flippedBitFailsTheCrc() {
        char[] c = BRIDGE_VECTORS[3][1].toCharArray();
        c[20] = c[20] == '1' ? '0' : '1';
        PoseMark.Result r = new PoseMark.Result();
        PoseMark.decode(means(new String(c), 0, 255), r);
        assertEquals(PoseMark.Status.BAD_CRC, r.status);
    }
}
