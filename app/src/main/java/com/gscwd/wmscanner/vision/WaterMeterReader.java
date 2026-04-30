package com.gscwd.wmscanner.vision;

import android.graphics.Bitmap;
import android.graphics.Color;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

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

    public interface Callback {
        void onSuccess(WaterMeterReading reading);

        void onError(Exception exception);
    }

    public void read(Bitmap bitmap, Callback callback) {
        visionExecutor.execute(() -> {
            Bitmap normalized = scaleDown(bitmap, 1600);
            InputImage image = InputImage.fromBitmap(normalized, 0);
            recognizer.process(image)
                    .addOnSuccessListener(text -> buildReading(normalized, text, callback))
                    .addOnFailureListener(callback::onError);
        });
    }

    public void shutdown() {
        recognizer.close();
        visionExecutor.shutdown();
    }

    private void buildReading(Bitmap normalized, Text text, Callback callback) {
        visionExecutor.execute(() -> {
            String ocrText = text.getText();
            String digits = extractRegisterDigits(ocrText);
            DialRead dial = readDial(normalized);
            Integer dialValue = dial == null ? null : dial.value;
            float dialConfidence = dial == null ? 0f : dial.confidence;

            callback.onSuccess(new WaterMeterReading(
                    digits,
                    digits.substring(0, Math.min(5, digits.length())),
                    digits.length() > 5 ? digits.substring(5, Math.min(8, digits.length())) : "",
                    dialValue,
                    dialConfidence,
                    ocrText,
                    normalized
            ));
        });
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

        return String.format(Locale.US, "%8s", joined.toString())
                .replace(' ', '0')
                .substring(Math.max(0, Math.min(0, joined.length())));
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
}
