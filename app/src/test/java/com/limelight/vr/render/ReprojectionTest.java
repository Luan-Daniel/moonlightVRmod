package com.limelight.vr.render;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ReprojectionTest {
    private static float[] axisAngle(float x, float y, float z, double deg) {
        double h = Math.toRadians(deg) / 2;
        float s = (float) Math.sin(h);
        return new float[]{x * s, y * s, z * s, (float) Math.cos(h)};
    }

    private static void assertVec(float[] want, float[] got) {
        for (int i = 0; i < 3; i++) {
            assertEquals(want[i], got[i], 1e-4);
        }
    }

    @Test
    public void noMotionIsIdentity() {
        float[] q = axisAngle(0.3f, 0.5f, 0.81f, 40);
        float[] m = new float[9];
        float angle = Reprojection.delta(q, q, Reprojection.Mount.LANDSCAPE_LEFT, m);
        assertEquals(0f, angle, 1e-3);
        float[] id = new float[9];
        Reprojection.identity(id);
        for (int i = 0; i < 9; i++) {
            assertEquals(id[i], m[i], 1e-5);
        }
    }

    @Test
    public void headTurnedLeftSamplesLeftOfTheFrame() {
        // Landscape left: head up is device +X. Turning the head left is +10 degrees about it,
        // in the device's own frame: q_now = q_rendered * r.
        float[] rendered = axisAngle(0f, 0f, 1f, 25);
        float[] now = Reprojection.mul(rendered, axisAngle(1f, 0f, 0f, 10));
        float[] m = new float[9];
        float angle = Reprojection.delta(rendered, now, Reprojection.Mount.LANDSCAPE_LEFT, m);
        assertEquals(Math.toRadians(10), angle, 1e-4);

        // What is straight ahead now was 10 degrees to the left when the frame was rendered
        float[] d = Reprojection.apply(m, new float[]{0f, 0f, -1f});
        double s = Math.sin(Math.toRadians(10)), c = Math.cos(Math.toRadians(10));
        assertVec(new float[]{(float) -s, 0f, (float) -c}, d);
    }

    @Test
    public void headTiltedUpSamplesAboveInTheFrame() {
        // Landscape left: head right is device -Y. Looking up = +angle about head +X = device -Y.
        float[] rendered = axisAngle(0f, 1f, 0f, -70);
        float[] now = Reprojection.mul(rendered, axisAngle(0f, -1f, 0f, 5));
        float[] m = new float[9];
        Reprojection.delta(rendered, now, Reprojection.Mount.LANDSCAPE_LEFT, m);
        float[] d = Reprojection.apply(m, new float[]{0f, 0f, -1f});
        assertTrue("y should be up, got " + d[1], d[1] > 0.08f);
        assertEquals(0f, d[0], 1e-4);
    }

    @Test
    public void worldSideChangesCancel() {
        // A recenter or world axis change on the bridge (left multiplication) changes nothing
        float[] rendered = axisAngle(0.2f, 0.9f, 0.39f, 33);
        float[] now = Reprojection.mul(rendered, axisAngle(1f, 0f, 0f, 7));
        float[] world = axisAngle(0f, 0f, 1f, 120);
        float[] a = new float[9], b = new float[9];
        Reprojection.delta(rendered, now, Reprojection.Mount.LANDSCAPE_RIGHT, a);
        Reprojection.delta(Reprojection.mul(world, rendered), Reprojection.mul(world, now),
                Reprojection.Mount.LANDSCAPE_RIGHT, b);
        for (int i = 0; i < 9; i++) {
            assertEquals(a[i], b[i], 1e-5);
        }
    }

    @Test
    public void landscapeRightMirrorsYaw() {
        // Landscape right: head up is device -X, so +10 degrees about device -X is a left turn
        float[] rendered = axisAngle(0f, 0f, 1f, 0);
        float[] now = axisAngle(-1f, 0f, 0f, 10);
        float[] m = new float[9];
        Reprojection.delta(rendered, now, Reprojection.Mount.LANDSCAPE_RIGHT, m);
        float[] d = Reprojection.apply(m, new float[]{0f, 0f, -1f});
        assertTrue(d[0] < -0.17f);
    }

    @Test
    public void mountFromDisplayRotation() {
        assertEquals(Reprojection.Mount.LANDSCAPE_LEFT, Reprojection.Mount.fromDisplayRotation(1));
        assertEquals(Reprojection.Mount.LANDSCAPE_RIGHT, Reprojection.Mount.fromDisplayRotation(3));
        assertEquals(Reprojection.Mount.PORTRAIT, Reprojection.Mount.fromDisplayRotation(0));
    }

    @Test
    public void framePoseDeltaIsTakenOut() {
        // SteamVR rendered 4 degrees further left than the sample (prediction). If the head
        // really got there, nothing is left to warp.
        float[] rendered = axisAngle(0f, 0f, 1f, 15);
        float[] predictedHead = axisAngle(0f, 1f, 0f, 4); // head axes: +Y is up
        float[] now = Reprojection.mul(rendered, axisAngle(1f, 0f, 0f, 4)); // device +X = head up
        float[] m = new float[9];
        float angle = Reprojection.delta(rendered, predictedHead, now, Reprojection.Mount.LANDSCAPE_LEFT, m);
        assertEquals(0f, angle, 1e-3);

        // Without the delta the same motion would be warped by 4 degrees
        angle = Reprojection.delta(rendered, null, now, Reprojection.Mount.LANDSCAPE_LEFT, m);
        assertEquals(Math.toRadians(4), angle, 1e-4);
    }

    @Test
    public void markIdOrderWrapsAround() {
        assertTrue(VrVideoRenderer.isNewer(11, 10));
        assertTrue(!VrVideoRenderer.isNewer(10, 10));
        assertTrue(!VrVideoRenderer.isNewer(9, 10));
        assertTrue(VrVideoRenderer.isNewer(2, 0xFFFFFFF0L));
    }
}
