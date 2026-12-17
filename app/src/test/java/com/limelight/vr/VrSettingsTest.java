package com.limelight.vr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

import java.util.List;

public class VrSettingsTest {
    @Test
    public void parsesEndpoints() {
        List<VrSettings.Endpoint> e = VrSettings.parseEndpoints(
                " 192.168.0.10:6969, slime.local ; [fe80::1]:7000\n10.0.0.2:abc, [::1], :5, fe80::2");
        assertEquals(5, e.size());
        assertEquals("192.168.0.10", e.get(0).host);
        assertEquals(6969, e.get(0).port);
        assertEquals("slime.local", e.get(1).host);
        assertEquals(VrProtocol.DEFAULT_SLIMEVR_PORT, e.get(1).port);
        assertEquals("fe80::1", e.get(2).host);
        assertEquals(7000, e.get(2).port);
        assertEquals("::1", e.get(3).host);
        assertEquals("fe80::2", e.get(4).host);
    }

    @Test
    public void portValidation() {
        assertEquals(6970, VrSettings.parsePort("0", 6970));
        assertEquals(6970, VrSettings.parsePort("70000", 6970));
        assertEquals(1234, VrSettings.parsePort(" 1234 ", 6970));
        assertEquals(6970, VrSettings.parsePort(null, 6970));
        assertEquals(true, VrSettings.isValidPort("7000"));
        assertEquals(true, VrSettings.isValidPort("65535"));
        assertEquals(false, VrSettings.isValidPort("0"));
        assertEquals(false, VrSettings.isValidPort("65536"));
        assertEquals(false, VrSettings.isValidPort("abc"));
        assertEquals(false, VrSettings.isValidPort(""));
    }

    @Test
    public void macIsStableAndLocallyAdministered() {
        byte[] a = VrSettings.macFromId("abc");
        assertArrayEquals(a, VrSettings.macFromId("abc"));
        assertEquals(0x02, a[0] & 0x03);
    }

    @Test
    public void parsesFloatsWithCommaOrDot() {
        assertEquals(0.34f, VrSettings.parseFloat("0,34", 1f), 1e-6);
        assertEquals(0.55f, VrSettings.parseFloat(" 0.55 ", 1f), 1e-6);
        assertEquals(1f, VrSettings.parseFloat("abc", 1f), 0);
        assertEquals(1f, VrSettings.parseFloat("NaN", 1f), 0);
        assertEquals(1f, VrSettings.parseFloat(null, 1f), 0);
    }
}
