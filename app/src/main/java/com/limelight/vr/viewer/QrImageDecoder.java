package com.limelight.vr.viewer;

import android.graphics.Bitmap;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Finds a QR code in a picture (photo or screenshot of the viewer's code) with ZXing. */
public final class QrImageDecoder {
    /** Pictures are scaled down to this many pixels on the long side before decoding. */
    static final int MAX_SIDE = 1600;

    private QrImageDecoder() {
    }

    /** Returns the QR code's text, or null when no QR code was found. */
    public static String decode(Bitmap bitmap) {
        Bitmap scaled = scaleDown(bitmap);
        int w = scaled.getWidth();
        int h = scaled.getHeight();
        int[] pixels = new int[w * h];
        scaled.getPixels(pixels, 0, w, 0, 0, w, h);
        if (scaled != bitmap) {
            scaled.recycle();
        }

        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));

        LuminanceSource source = new RGBLuminanceSource(w, h, pixels);
        String text = tryDecode(source, hints);
        if (text == null) {
            // Light code on a dark background, as printed on some viewers.
            text = tryDecode(source.invert(), hints);
        }
        return text;
    }

    private static String tryDecode(LuminanceSource source, Map<DecodeHintType, Object> hints) {
        try {
            Result r = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)), hints);
            return r.getText();
        } catch (ReaderException e) {
            return null;
        }
    }

    private static Bitmap scaleDown(Bitmap b) {
        int longSide = Math.max(b.getWidth(), b.getHeight());
        if (longSide <= MAX_SIDE) {
            return b;
        }
        float s = (float) MAX_SIDE / longSide;
        return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * s)),
                Math.max(1, Math.round(b.getHeight() * s)), true);
    }
}
