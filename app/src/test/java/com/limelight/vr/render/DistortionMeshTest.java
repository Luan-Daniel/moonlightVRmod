package com.limelight.vr.render;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DistortionMeshTest {
    // A 6.1" 20:9 phone in landscape: about 141 x 65 mm
    private static final float W = 0.141f, H = 0.065f;

    @Test
    public void inverseDistortionRoundTrips() {
        ViewerProfile v = ViewerProfile.cardboard2015();
        for (float r = 0.05f; r < 1.5f; r += 0.05f) {
            assertEquals(r, v.distortRadius(v.distortRadiusInverse(r)), 1e-3);
        }
        assertEquals(0, v.distortRadiusInverse(0), 0);
    }

    @Test
    public void distortionPullsTheEdgesInward() {
        ViewerProfile v = ViewerProfile.cardboardV1();
        // A pincushion-correcting lens: things on screen look farther out than they are
        assertTrue(v.distortRadius(0.5f) > 0.5f);
    }

    @Test
    public void centerVertexSitsOnTheLensCenter() {
        ViewerProfile v = ViewerProfile.cardboard2015();
        // Symmetric FOV makes the middle grid column/row the optical axis only if limits are equal;
        // use a viewer with equal limits on a screen wide and tall enough not to clip them.
        ViewerProfile sym = new ViewerProfile(0.064f, 0.039f, 0.035f, ViewerProfile.VerticalAlignment.CENTER,
                new float[]{30, 30, 30, 30}, v.distortionCoeffs);
        int n = DistortionMesh.RESOLUTION;
        // odd grid needed for an exact center vertex; check the midpoint between the two central ones
        DistortionMesh m = new DistortionMesh(DistortionMesh.Eye.LEFT, sym, W, H, 1f, 1f);
        int a = ((n / 2 - 1) * n + (n / 2 - 1)) * 2;
        int b = ((n / 2) * n + (n / 2)) * 2;
        float cx = (m.positions[a] + m.positions[b]) / 2;
        float cy = (m.positions[a + 1] + m.positions[b + 1]) / 2;
        float expectedX = 2 * ((W - 0.064f) / 2) / W - 1;
        assertEquals(expectedX, cx, 1e-3);
        assertEquals(0, cy, 1e-3);
        assertEquals(0.5f, (m.texCoords[a] + m.texCoords[b]) / 2, 1e-4);
    }

    @Test
    public void eyesAreMirrorImages() {
        ViewerProfile v = ViewerProfile.cardboard2015();
        DistortionMesh l = new DistortionMesh(DistortionMesh.Eye.LEFT, v, W, H, 1f, 1f);
        DistortionMesh r = new DistortionMesh(DistortionMesh.Eye.RIGHT, v, W, H, 1f, 1f);
        assertEquals(l.fovTan[0], r.fovTan[1], 1e-6);
        assertEquals(l.fovTan[1], r.fovTan[0], 1e-6);
        int n = DistortionMesh.RESOLUTION;
        for (int row = 0; row < n; row += 7) {
            for (int col = 0; col < n; col += 7) {
                int li = (row * n + col) * 2;
                int ri = (row * n + (n - 1 - col)) * 2;
                assertEquals(-l.positions[li], r.positions[ri], 1e-4);
                assertEquals(l.positions[li + 1], r.positions[ri + 1], 1e-4);
            }
        }
    }

    @Test
    public void meshStaysInsideTheEyesHalfOfTheScreen() {
        ViewerProfile v = ViewerProfile.cardboard2015();
        DistortionMesh l = new DistortionMesh(DistortionMesh.Eye.LEFT, v, W, H, 1f, 1f);
        for (int i = 0; i < l.positions.length; i += 2) {
            assertTrue(l.positions[i] >= -1.0001f && l.positions[i] <= 0.0001f + 1e-3f);
            assertTrue(l.positions[i + 1] >= -1.0001f && l.positions[i + 1] <= 1.0001f);
        }
    }

    @Test
    public void texCoordsFollowTheImageFov() {
        ViewerProfile v = ViewerProfile.cardboard2015();
        float tanHalf = (float) Math.tan(Math.toRadians(45));
        DistortionMesh m = new DistortionMesh(DistortionMesh.Eye.LEFT, v, W, H, tanHalf, 0.9f);
        // Leftmost column: perceived tan = -fovTan[0]
        assertEquals(0.5f - m.fovTan[0] / (2 * tanHalf), m.texCoords[0], 1e-5);
        // Bottom row v uses the image's vertical half-FOV (tanHalf / aspect)
        assertEquals(0.5f - m.fovTan[2] / (2 * tanHalf / 0.9f), m.texCoords[1], 1e-5);
        assertEquals((DistortionMesh.RESOLUTION - 1) * (DistortionMesh.RESOLUTION - 1) * 6, m.indices.length);
    }

    @Test
    public void asymmetricImageMatchingTheLensFillsTheTexture() {
        ViewerProfile v = ViewerProfile.cardboard2015();
        float[] lens = DistortionMesh.lensFovTan(DistortionMesh.Eye.LEFT, v, W, H);
        DistortionMesh m = new DistortionMesh(DistortionMesh.Eye.LEFT, v, W, H, lens);
        float minU = 1, maxU = 0, minV = 1, maxV = 0;
        for (int i = 0; i < m.texCoords.length; i += 2) {
            minU = Math.min(minU, m.texCoords[i]);
            maxU = Math.max(maxU, m.texCoords[i]);
            minV = Math.min(minV, m.texCoords[i + 1]);
            maxV = Math.max(maxV, m.texCoords[i + 1]);
        }
        assertEquals(0, minU, 1e-5);
        assertEquals(1, maxU, 1e-5);
        assertEquals(0, minV, 1e-5);
        assertEquals(1, maxV, 1e-5);
    }

    @Test
    public void rightEyeLensFovMirrorsLeft() {
        ViewerProfile v = ViewerProfile.cardboardV1();
        float[] l = DistortionMesh.lensFovTan(DistortionMesh.Eye.LEFT, v, W, H);
        float[] r = DistortionMesh.lensFovTan(DistortionMesh.Eye.RIGHT, v, W, H);
        assertEquals(l[0], r[1], 0);
        assertEquals(l[1], r[0], 0);
        assertEquals(l[2], r[2], 0);
        assertEquals(l[3], r[3], 0);
    }

    @Test
    public void tanCoordsGiveTheTexCoordsWithoutReprojection() {
        // The vertex shader maps tan coordinates with uImageTan; with no head motion that
        // must land exactly where the precomputed texture coordinates are
        float[] imageTan = {1.1f, 0.9f, 1.0f, 1.2f};
        DistortionMesh m = new DistortionMesh(DistortionMesh.Eye.LEFT, ViewerProfile.cardboardV1(), W, H, imageTan);
        for (int i = 0; i < m.tanCoords.length; i += 2) {
            float u = (m.tanCoords[i] + imageTan[0]) / (imageTan[0] + imageTan[1]);
            float v = (m.tanCoords[i + 1] + imageTan[2]) / (imageTan[2] + imageTan[3]);
            assertEquals(m.texCoords[i], u, 1e-5);
            assertEquals(m.texCoords[i + 1], v, 1e-5);
        }
    }
}
