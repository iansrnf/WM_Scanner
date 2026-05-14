package com.gscwd.wmscanner.vision;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import com.google.android.gms.tasks.Tasks;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WaterMeterReader {
    private static final int REGISTER_DIGITS = 8;
    private static final double METER_DIAL_ZERO_DEGREES = 171.0;

    private final TextRecognizer recognizer =
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
    private final ExecutorService visionExecutor = Executors.newSingleThreadExecutor();
    private RectF calibratedRegisterCrop;
    private RectF[] calibratedDigitCrops;

    public interface Callback {
        void onSuccess(WaterMeterReading reading);

        void onError(Exception exception);
    }

    public interface ValueCallback {
        void onSuccess(String value);

        void onError(Exception exception);
    }

    public void setCalibratedRegisterCrop(RectF crop) {
        calibratedRegisterCrop = crop == null ? null : new RectF(crop);
    }

    public void setCalibratedDigitCrops(RectF[] crops) {
        calibratedDigitCrops = copyCrops(crops);
    }

    public void readRegisterValue(Bitmap bitmap, RectF normalizedCrop, ValueCallback callback) {
        visionExecutor.execute(() -> {
            try {
                Bitmap normalized = scaleDown(bitmap, 1600);
                Bitmap cropBitmap = crop(normalized, normalizedCrop);
                Bitmap ocrBitmap = enhanceForOcr(cropBitmap);
                Text text = Tasks.await(recognizer.process(InputImage.fromBitmap(ocrBitmap, 0)));
                String digits = extractRegisterDigits(text, ocrBitmap.getWidth(), ocrBitmap.getHeight());
                callback.onSuccess(digits);
            } catch (Exception exception) {
                callback.onError(exception);
            }
        });
    }

    public void readRegisterValue(Bitmap bitmap, RectF[] normalizedCrops, ValueCallback callback) {
        visionExecutor.execute(() -> {
            try {
                Bitmap normalized = scaleDown(bitmap, 1600);
                callback.onSuccess(readDigitsFromCrops(normalized, normalizedCrops, false));
            } catch (Exception exception) {
                callback.onError(exception);
            }
        });
    }

    public void read(Bitmap bitmap, Callback callback) {
        visionExecutor.execute(() -> {
            try {
                Bitmap normalized = scaleDown(bitmap, 1600);
                ScanRead scanRead = readRegister(normalized);
                DialRead dial = readDial(normalized);
                Integer dialValue = dial == null ? null : dial.value;
                float dialConfidence = dial == null ? 0f : dial.confidence;

                callback.onSuccess(new WaterMeterReading(
                        scanRead.digits,
                        scanRead.digits.substring(0, Math.min(5, scanRead.digits.length())),
                        scanRead.digits.length() > 5
                                ? scanRead.digits.substring(5, Math.min(8, scanRead.digits.length()))
                                : "",
                        dialValue,
                        dialConfidence,
                        scanRead.ocrText,
                        scanRead.cropBitmap,
                        normalized
                ));
            } catch (Exception exception) {
                callback.onError(exception);
            }
        });
    }

    public void shutdown() {
        recognizer.close();
        visionExecutor.shutdown();
    }

    private ScanRead readRegister(Bitmap normalized) throws Exception {
        if (hasDigitCrops(calibratedDigitCrops)) {
            String digits = readDigitsFromCrops(normalized, calibratedDigitCrops, true);
            return new ScanRead(digits, digits, crop(normalized, boundingCrop(calibratedDigitCrops)), 500);
        }

        List<CropCandidate> candidates = registerCropCandidates(normalized);
        ScanRead best = null;

        for (CropCandidate candidate : candidates) {
            Bitmap ocrBitmap = candidate.enhance ? enhanceForOcr(candidate.bitmap) : candidate.bitmap;
            Text text = Tasks.await(recognizer.process(InputImage.fromBitmap(ocrBitmap, 0)));
            String digits = extractRegisterDigits(text, ocrBitmap.getWidth(), ocrBitmap.getHeight());
            int score = scoreScanCandidate(digits, text.getText(), candidate.priority);
            ScanRead scanRead = new ScanRead(digits, text.getText(), candidate.bitmap, score);
            if (best == null || scanRead.score > best.score) {
                best = scanRead;
            }
        }

        return best == null ? new ScanRead("", "", normalized, 0) : best;
    }

    private String readDigitsFromCrops(
            Bitmap bitmap,
            RectF[] normalizedCrops,
            boolean requireAllDigits
    ) throws Exception {
        if (normalizedCrops == null || normalizedCrops.length == 0
                || requireAllDigits && !hasDigitCrops(normalizedCrops)) {
            return "";
        }

        StringBuilder value = new StringBuilder();
        for (RectF cropRect : normalizedCrops) {
            Bitmap cropBitmap = crop(bitmap, cropRect);
            Bitmap ocrBitmap = enhanceForOcr(cropBitmap);
            Text text = Tasks.await(recognizer.process(InputImage.fromBitmap(ocrBitmap, 0)));
            String digit = extractSingleDigit(text.getText());
            value.append(digit.trim().isEmpty() ? "0" : digit);
        }
        return value.toString();
    }

    private String extractSingleDigit(String text) {
        String digits = registerDigitsOnly(text == null ? "" : text);
        return digits.isEmpty() ? "" : digits.substring(0, 1);
    }

    private List<CropCandidate> registerCropCandidates(Bitmap bitmap) {
        List<CropCandidate> candidates = new ArrayList<>();
        if (calibratedRegisterCrop != null) {
            candidates.add(new CropCandidate(crop(bitmap, calibratedRegisterCrop), 260, true));
        }
        candidates.add(new CropCandidate(bitmap, 0, false));
        candidates.add(new CropCandidate(crop(bitmap, 0.20f, 0.61f, 0.86f, 0.78f), 145, true));
        candidates.add(new CropCandidate(crop(bitmap, 0.24f, 0.64f, 0.81f, 0.75f), 175, true));
        candidates.add(new CropCandidate(crop(bitmap, 0.18f, 0.58f, 0.88f, 0.81f), 130, true));
        candidates.add(new CropCandidate(crop(bitmap, 0.16f, 0.55f, 0.90f, 0.84f), 105, true));
        candidates.add(new CropCandidate(crop(bitmap, 0.10f, 0.44f, 0.92f, 0.84f), 70, true));
        candidates.add(new CropCandidate(crop(bitmap, 0.14f, 0.50f, 0.88f, 0.80f), 90, true));
        candidates.add(new CropCandidate(crop(bitmap, 0.18f, 0.54f, 0.84f, 0.76f), 85, true));
        candidates.add(new CropCandidate(crop(bitmap, 0.08f, 0.34f, 0.94f, 0.66f), 45, true));
        return candidates;
    }

    private Bitmap crop(Bitmap bitmap, RectF normalizedRect) {
        return crop(bitmap, normalizedRect.left, normalizedRect.top, normalizedRect.right, normalizedRect.bottom);
    }

    private RectF boundingCrop(RectF[] crops) {
        RectF bounds = new RectF(crops[0]);
        for (int i = 1; i < crops.length; i++) {
            bounds.union(crops[i]);
        }
        return bounds;
    }

    private boolean hasDigitCrops(RectF[] crops) {
        return crops != null && crops.length == REGISTER_DIGITS;
    }

    private RectF[] copyCrops(RectF[] crops) {
        if (!hasDigitCrops(crops)) {
            return null;
        }
        RectF[] copy = new RectF[crops.length];
        for (int i = 0; i < crops.length; i++) {
            copy[i] = new RectF(crops[i]);
        }
        return copy;
    }

    private Bitmap crop(Bitmap bitmap, float left, float top, float right, float bottom) {
        int x = clampInt((int) (bitmap.getWidth() * left), 0, bitmap.getWidth() - 1);
        int y = clampInt((int) (bitmap.getHeight() * top), 0, bitmap.getHeight() - 1);
        int width = clampInt((int) (bitmap.getWidth() * (right - left)), 1, bitmap.getWidth() - x);
        int height = clampInt((int) (bitmap.getHeight() * (bottom - top)), 1, bitmap.getHeight() - y);
        return Bitmap.createBitmap(bitmap, x, y, width, height);
    }

    private Bitmap enhanceForOcr(Bitmap bitmap) {
        int targetWidth = Math.min(1800, Math.max(bitmap.getWidth(), 900));
        Bitmap working = bitmap;
        if (bitmap.getWidth() < targetWidth) {
            float scale = (float) targetWidth / bitmap.getWidth();
            working = Bitmap.createScaledBitmap(
                    bitmap,
                    targetWidth,
                    Math.max(1, (int) (bitmap.getHeight() * scale)),
                    true
            );
        }

        Bitmap enhanced = Bitmap.createBitmap(
                working.getWidth(),
                working.getHeight(),
                Bitmap.Config.ARGB_8888
        );
        for (int y = 0; y < working.getHeight(); y++) {
            for (int x = 0; x < working.getWidth(); x++) {
                int color = working.getPixel(x, y);
                int gray = (int) (Color.red(color) * 0.299f
                        + Color.green(color) * 0.587f
                        + Color.blue(color) * 0.114f);
                int contrasted = clampInt((int) ((gray - 128) * 1.45f + 128), 0, 255);
                enhanced.setPixel(x, y, Color.rgb(contrasted, contrasted, contrasted));
            }
        }
        return enhanced;
    }

    private int scoreScanCandidate(String digits, String ocrText, int priority) {
        if (digits == null || digits.isEmpty()) {
            return priority - 300;
        }
        int score = priority + digits.length() * 30;
        if (digits.length() == REGISTER_DIGITS) {
            score += 180;
        }
        if (digits.length() > REGISTER_DIGITS) {
            score -= (digits.length() - REGISTER_DIGITS) * 35;
        }
        if (ocrText != null && ocrText.length() <= 16) {
            score += 20;
        }
        return score - scoreRegisterCandidate(digits);
    }

    private String extractRegisterDigits(Text text, int imageWidth, int imageHeight) {
        String focusedDigits = extractRegisterDigitsFromTotalDisplay(text, imageWidth, imageHeight);
        if (!focusedDigits.trim().isEmpty()) {
            return focusedDigits;
        }
        return extractRegisterDigits(text.getText());
    }

    private String extractRegisterDigitsFromTotalDisplay(Text text, int imageWidth, int imageHeight) {
        String best = "";
        int bestScore = Integer.MIN_VALUE;

        for (Text.TextBlock block : text.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                Rect box = line.getBoundingBox();
                if (box == null) {
                    continue;
                }

                float centerX = (box.left + box.right) / 2f;
                float centerY = (box.top + box.bottom) / 2f;
                boolean inUsualTotalDisplayBand = centerX >= imageWidth * 0.18f
                        && centerX <= imageWidth * 0.84f
                        && centerY >= imageHeight * 0.52f
                        && centerY <= imageHeight * 0.82f;

                String digits = registerDigitsOnly(line.getText());
                if (digits.length() < 2) {
                    continue;
                }

                int widthScore = Math.min(60, box.width() / Math.max(1, imageWidth / 100));
                int shapeScore = box.width() > box.height() * 4 ? 60 : 0;
                if (shapeScore == 0) {
                    continue;
                }
                int score = digits.length() * 20 + widthScore + shapeScore;
                if (digits.length() >= REGISTER_DIGITS) {
                    score += 80;
                }
                if (inUsualTotalDisplayBand) {
                    score += 35;
                }
                if (score > bestScore) {
                    bestScore = score;
                    best = digits;
                }
            }
        }

        return best.length() >= 5 ? normalizeRegisterDigits(best) : "";
    }

    private String extractRegisterDigits(String text) {
        Pattern pattern = Pattern.compile("\\d+");
        Matcher matcher = pattern.matcher(text);
        List<String> groups = new ArrayList<>();

        while (matcher.find()) {
            String value = matcher.group();
            if (value.length() >= 2) {
                groups.add(value);
            }
        }

        for (String group : groups) {
            if (group.length() == REGISTER_DIGITS) {
                return group;
            }
        }

        StringBuilder joined = new StringBuilder();
        for (String group : groups) {
            joined.append(group);
        }

        if (joined.length() >= REGISTER_DIGITS) {
            String best = joined.substring(0, REGISTER_DIGITS);
            int bestScore = scoreRegisterCandidate(best);
            for (int start = 1; start <= joined.length() - REGISTER_DIGITS; start++) {
                String candidate = joined.substring(start, start + REGISTER_DIGITS);
                int score = scoreRegisterCandidate(candidate);
                if (score < bestScore) {
                    best = candidate;
                    bestScore = score;
                }
            }
            return best;
        }

        if (joined.length() >= 5) {
            return normalizeRegisterDigits(joined.toString());
        }

        return "";
    }

    private String normalizeRegisterDigits(String digits) {
        if (digits == null || digits.isEmpty()) {
            return "";
        }
        if (digits.length() >= REGISTER_DIGITS) {
            return digits.substring(0, REGISTER_DIGITS);
        }
        return String.format(Locale.US, "%8s", digits).replace(' ', '0');
    }

    private String registerDigitsOnly(String value) {
        StringBuilder builder = new StringBuilder();
        int invalidLetters = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isDigit(c)) {
                builder.append(c);
            } else if (isDigitLikeLetter(c)) {
                builder.append(toDigit(c));
            } else if (Character.isLetter(c)) {
                invalidLetters++;
            }
        }

        if (invalidLetters > 0) {
            return "";
        }
        return builder.toString();
    }

    private boolean isDigitLikeLetter(char c) {
        char normalized = Character.toUpperCase(c);
        return normalized == 'O' || normalized == 'I' || normalized == 'L'
                || normalized == 'S' || normalized == 'B';
    }

    private char toDigit(char c) {
        char normalized = Character.toUpperCase(c);
        if (normalized == 'O') {
            return '0';
        }
        if (normalized == 'I' || normalized == 'L') {
            return '1';
        }
        if (normalized == 'S') {
            return '5';
        }
        if (normalized == 'B') {
            return '8';
        }
        return c;
    }

    private int scoreRegisterCandidate(String value) {
        int leadingZeroBonus = 0;
        int max = Math.min(5, value.length());
        for (int i = 0; i < max; i++) {
            if (value.charAt(i) == '0') {
                leadingZeroBonus -= 2;
            }
        }

        Set<Character> unique = new HashSet<>();
        for (int i = 0; i < value.length(); i++) {
            unique.add(value.charAt(i));
        }
        int allSamePenalty = unique.size() == 1 ? 12 : 0;
        return allSamePenalty + leadingZeroBonus;
    }

    private DialRead readDial(Bitmap bitmap) {
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        int minY = (int) (h * 0.05f);
        int maxY = (int) (h * 0.62f);
        int minX = (int) (w * 0.20f);
        int maxX = (int) (w * 0.80f);

        List<Point> redPixels = new ArrayList<>(3500);
        int step = Math.max(1, Math.min(w, h) / 900);
        for (int y = minY; y < maxY; y += step) {
            for (int x = minX; x < maxX; x += step) {
                int c = bitmap.getPixel(x, y);
                int r = Color.red(c);
                int g = Color.green(c);
                int b = Color.blue(c);
                if (r > 120 && r > g * 1.35f && r > b * 1.2f) {
                    redPixels.add(new Point(x, y));
                }
            }
        }
        if (redPixels.size() < 20) {
            return null;
        }

        Point center = centroid(redPixels);
        Point endpoint = redPixels.get(0);
        float maxDistance = endpoint.distanceSquared(center);
        for (Point point : redPixels) {
            float distance = point.distanceSquared(center);
            if (distance > maxDistance) {
                endpoint = point;
                maxDistance = distance;
            }
        }

        float dx = endpoint.x - center.x;
        float dy = endpoint.y - center.y;
        double angle = Math.toDegrees(Math.atan2(dy, dx));
        double dialPosition = ((angle - METER_DIAL_ZERO_DEGREES + 360.0) % 360.0) / 36.0;
        int value = ((int) Math.round(dialPosition)) % 10;
        float confidence = clamp(
                endpoint.distance(center) / (Math.min(w, h) * 0.10f),
                0f,
                1f
        );
        return new DialRead(value, confidence);
    }

    private Point centroid(List<Point> points) {
        float sx = 0f;
        float sy = 0f;
        for (Point point : points) {
            sx += point.x;
            sy += point.y;
        }
        return new Point(sx / points.size(), sy / points.size());
    }

    private Bitmap scaleDown(Bitmap bitmap, int maxSide) {
        int largest = Math.max(bitmap.getWidth(), bitmap.getHeight());
        if (largest <= maxSide) {
            return bitmap;
        }
        float scale = (float) maxSide / largest;
        int width = Math.max(1, (int) (bitmap.getWidth() * scale));
        int height = Math.max(1, (int) (bitmap.getHeight() * scale));
        return Bitmap.createScaledBitmap(bitmap, width, height, true);
    }

    private float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static final class Point {
        final float x;
        final float y;

        Point(float x, float y) {
            this.x = x;
            this.y = y;
        }

        float distance(Point other) {
            return (float) Math.sqrt(distanceSquared(other));
        }

        float distanceSquared(Point other) {
            float dx = x - other.x;
            float dy = y - other.y;
            return dx * dx + dy * dy;
        }
    }

    private static final class DialRead {
        final int value;
        final float confidence;

        DialRead(int value, float confidence) {
            this.value = value;
            this.confidence = confidence;
        }
    }

    private static final class CropCandidate {
        final Bitmap bitmap;
        final int priority;
        final boolean enhance;

        CropCandidate(Bitmap bitmap, int priority, boolean enhance) {
            this.bitmap = bitmap;
            this.priority = priority;
            this.enhance = enhance;
        }
    }

    private static final class ScanRead {
        final String digits;
        final String ocrText;
        final Bitmap cropBitmap;
        final int score;

        ScanRead(String digits, String ocrText, Bitmap cropBitmap, int score) {
            this.digits = digits == null ? "" : digits;
            this.ocrText = ocrText == null ? "" : ocrText;
            this.cropBitmap = cropBitmap;
            this.score = score;
        }
    }
}
