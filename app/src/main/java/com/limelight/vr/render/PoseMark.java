package com.limelight.vr.render;

/**
 * Reads the pose mark the bridge's SteamVR driver stamps on every frame (bridge
 * docs/pose-mark.md, core/src/pose_mark.c): a 12 x 4 grid of black or white cells, read row
 * by row from the top left of the left eye.
 *
 * <ul>
 *   <li>cells 0-7: calibration {@code 1 0 1 0 0 1 0 1}, sets the threshold and rejects
 *       missing marks. A fully inverted mark is accepted (and reported as such): a driver
 *       may alternate the mark with its inverse so the encoder cannot skip it;</li>
 *   <li>cells 8-39: pose ID, 32 bits, most significant first;</li>
 *   <li>cells 40-47: CRC-8 (polynomial 0x07, init 0) of the pose ID as 4 big-endian bytes.</li>
 * </ul>
 *
 * <p>The renderer samples the middle of each cell on the GPU; this class turns the 48 cell
 * brightness values (0-255) into a pose ID, with the same rules as the bridge's C decoder.</p>
 */
public final class PoseMark {
    public static final int COLS = 12;
    public static final int ROWS = 4;
    public static final int CELLS = COLS * ROWS;
    public static final int CALIB_BITS = 8;
    /** Cell size the driver draws, in pixels of the PC display. */
    public static final int DEFAULT_CELL_PX = 16;
    /** White mean minus black mean of the calibration cells below which there is no mark. */
    public static final int MIN_CONTRAST = 48;

    private static final int[] CALIB = {1, 0, 1, 0, 0, 1, 0, 1};

    /** Outcome of one decode. */
    public enum Status { OK, NO_MARK, BAD_CRC }

    /** Mutable result, reused frame after frame to avoid garbage on the render thread. */
    public static final class Result {
        public Status status = Status.NO_MARK;
        /** Pose ID, unsigned 32 bits in a long. Valid when status is OK. */
        public long poseId;
        /** White minus black calibration mean. */
        public int contrast;
        /** Smallest distance of any cell from the threshold: how close the read was to failing. */
        public int minMargin;
        /** The whole mark was drawn inverted (black on white). */
        public boolean inverted;

        final int[] bits = new int[CELLS];
    }

    private PoseMark() {}

    /**
     * @param means brightness of each cell, 0-255, in reading order (at least {@link #CELLS})
     */
    public static void decode(int[] means, Result out) {
        out.status = Status.NO_MARK;
        out.poseId = 0;
        out.contrast = 0;
        out.minMargin = 0;
        out.inverted = false;

        int whiteSum = 0, blackSum = 0, whites = 0, blacks = 0;
        for (int i = 0; i < CALIB_BITS; i++) {
            if (CALIB[i] != 0) {
                whiteSum += means[i];
                whites++;
            } else {
                blackSum += means[i];
                blacks++;
            }
        }
        int white = whiteSum / whites;
        int black = blackSum / blacks;
        boolean inverted = white < black;
        out.contrast = Math.abs(white - black);
        if (out.contrast < MIN_CONTRAST) {
            return;
        }
        int threshold = (white + black) / 2;

        int minMargin = 255;
        int[] bits = out.bits;
        for (int i = 0; i < CELLS; i++) {
            bits[i] = (means[i] > threshold) != inverted ? 1 : 0;
            minMargin = Math.min(minMargin, Math.abs(means[i] - threshold));
        }
        out.minMargin = minMargin;
        for (int i = 0; i < CALIB_BITS; i++) {
            if (bits[i] != CALIB[i]) {
                return;
            }
        }

        long id = 0;
        for (int i = 0; i < 32; i++) {
            id = (id << 1) | bits[CALIB_BITS + i];
        }
        int crc = 0;
        for (int i = 0; i < 8; i++) {
            crc = (crc << 1) | bits[CALIB_BITS + 32 + i];
        }
        if (crc8(id) != crc) {
            out.status = Status.BAD_CRC;
            return;
        }
        out.poseId = id;
        out.inverted = inverted;
        out.status = Status.OK;
    }

    /** The 48 cells for {@code poseId} (0 or 1), as the driver draws them. For tests. */
    static int[] bits(long poseId) {
        int[] bits = new int[CELLS];
        System.arraycopy(CALIB, 0, bits, 0, CALIB_BITS);
        for (int i = 0; i < 32; i++) {
            bits[CALIB_BITS + i] = (int) ((poseId >>> (31 - i)) & 1);
        }
        int crc = crc8(poseId);
        for (int i = 0; i < 8; i++) {
            bits[CALIB_BITS + 32 + i] = (crc >>> (7 - i)) & 1;
        }
        return bits;
    }

    /** CRC-8, polynomial 0x07, init 0, over the low 32 bits of {@code id} as big-endian bytes. */
    static int crc8(long id) {
        int crc = 0;
        for (int shift = 24; shift >= 0; shift -= 8) {
            crc ^= (int) ((id >>> shift) & 0xFF);
            for (int b = 0; b < 8; b++) {
                crc = (crc & 0x80) != 0 ? ((crc << 1) ^ 0x07) & 0xFF : (crc << 1) & 0xFF;
            }
        }
        return crc;
    }
}
