package com.gscwd.wmscanner.vision;

import android.graphics.Bitmap;

public final class WaterMeterReading {
    private final String rawDigits;
    private final String blackDigits;
    private final String redDigits;
    private final Integer dialValue;
    private final float dialConfidence;
    private final String ocrText;
    private final Bitmap registerCropBitmap;
    private final Bitmap previewBitmap;

    public WaterMeterReading(
            String rawDigits,
            String blackDigits,
            String redDigits,
            Integer dialValue,
            float dialConfidence,
            String ocrText,
            Bitmap registerCropBitmap,
            Bitmap previewBitmap
    ) {
        this.rawDigits = rawDigits;
        this.blackDigits = blackDigits;
        this.redDigits = redDigits;
        this.dialValue = dialValue;
        this.dialConfidence = dialConfidence;
        this.ocrText = ocrText;
        this.registerCropBitmap = registerCropBitmap;
        this.previewBitmap = previewBitmap;
    }

    public String getRawDigits() {
        return rawDigits;
    }

    public String getBlackDigits() {
        return blackDigits;
    }

    public String getRedDigits() {
        return redDigits;
    }

    public Integer getDialValue() {
        return dialValue;
    }

    public float getDialConfidence() {
        return dialConfidence;
    }

    public String getOcrText() {
        return ocrText;
    }

    public Bitmap getRegisterCropBitmap() {
        return registerCropBitmap;
    }

    public Bitmap getPreviewBitmap() {
        return previewBitmap;
    }

    public String getFormattedRegister() {
        if (blackDigits.trim().isEmpty() && redDigits.trim().isEmpty()) {
            return "--------";
        }
        return blackDigits + "." + redDigits;
    }
}
