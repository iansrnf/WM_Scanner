package com.gscwd.wmscanner;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.view.CameraController;
import androidx.camera.view.LifecycleCameraController;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.gscwd.wmscanner.vision.WaterMeterReader;
import com.gscwd.wmscanner.vision.WaterMeterReading;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends ComponentActivity {
    private static final int COLOR_BACKGROUND = Color.rgb(247, 248, 243);
    private static final int COLOR_BLACK_REGISTER = Color.rgb(16, 24, 40);
    private static final int COLOR_RED_REGISTER = Color.rgb(212, 61, 53);
    private static final int COLOR_PRIMARY = Color.rgb(29, 111, 95);

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final WaterMeterReader reader = new WaterMeterReader();

    private LifecycleCameraController cameraController;
    private PreviewView previewView;
    private ImageView resultImage;
    private LinearLayout blackDigitsRow;
    private LinearLayout redDigitsRow;
    private TextView dialText;
    private TextView ocrText;
    private TextView errorText;
    private ProgressBar progressBar;
    private Button scanButton;
    private Button importButton;
    private ImageButton resetButton;

    private boolean hasCameraPermission;
    private WaterMeterReading currentReading;

    private ActivityResultLauncher<String> permissionLauncher;
    private ActivityResultLauncher<String> galleryLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        permissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                granted -> {
                    hasCameraPermission = granted;
                    if (granted) {
                        bindCamera();
                    }
                    updatePreviewMode();
                }
        );
        galleryLauncher = registerForActivityResult(
                new ActivityResultContracts.GetContent(),
                uri -> {
                    if (uri != null) {
                        readImportedImage(uri);
                    }
                }
        );

        cameraController = new LifecycleCameraController(this);
        cameraController.setCameraSelector(CameraSelector.DEFAULT_BACK_CAMERA);
        cameraController.setEnabledUseCases(CameraController.IMAGE_CAPTURE);

        hasCameraPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED;

        setContentView(createContentView());
        updateReading(null);
        updatePreviewMode();

        if (hasCameraPermission) {
            bindCamera();
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ioExecutor.shutdown();
        reader.shutdown();
    }

    private View createContentView() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(COLOR_BACKGROUND);

        previewView = new PreviewView(this);
        previewView.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        previewView.setController(cameraController);
        root.addView(previewView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        resultImage = new ImageView(this);
        resultImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        resultImage.setBackgroundColor(Color.rgb(231, 233, 221));
        root.addView(resultImage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(16), dp(16), dp(16), dp(16));
        bottom.setBackgroundColor(Color.argb(238, 247, 248, 243));

        FrameLayout.LayoutParams bottomParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
        );
        root.addView(bottom, bottomParams);

        bottom.addView(createReadingPanel());
        bottom.addView(createButtonsRow());
        return root;
    }

    private View createReadingPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(16), dp(16), dp(16));
        panel.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText("Water Meter");
        title.setTextColor(COLOR_BLACK_REGISTER);
        title.setTextSize(18);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        panel.addView(title);

        LinearLayout registerRow = new LinearLayout(this);
        registerRow.setOrientation(LinearLayout.HORIZONTAL);
        registerRow.setGravity(Gravity.CENTER_VERTICAL);
        registerRow.setPadding(0, dp(8), 0, 0);
        panel.addView(registerRow);

        blackDigitsRow = new LinearLayout(this);
        blackDigitsRow.setOrientation(LinearLayout.HORIZONTAL);
        registerRow.addView(blackDigitsRow);

        TextView dot = new TextView(this);
        dot.setText(".");
        dot.setTextSize(30);
        dot.setTextColor(COLOR_BLACK_REGISTER);
        dot.setTypeface(dot.getTypeface(), android.graphics.Typeface.BOLD);
        registerRow.addView(dot);

        redDigitsRow = new LinearLayout(this);
        redDigitsRow.setOrientation(LinearLayout.HORIZONTAL);
        registerRow.addView(redDigitsRow);

        progressBar = new ProgressBar(this);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(dp(28), dp(28));
        progressParams.leftMargin = dp(12);
        registerRow.addView(progressBar, progressParams);

        dialText = new TextView(this);
        dialText.setTextColor(COLOR_BLACK_REGISTER);
        dialText.setTextSize(15);
        dialText.setPadding(0, dp(10), 0, 0);
        panel.addView(dialText);

        errorText = new TextView(this);
        errorText.setTextColor(Color.rgb(180, 35, 24));
        errorText.setTextSize(14);
        errorText.setPadding(0, dp(8), 0, 0);
        panel.addView(errorText);

        ocrText = new TextView(this);
        ocrText.setTextColor(Color.rgb(71, 84, 103));
        ocrText.setTextSize(12);
        ocrText.setPadding(0, dp(8), 0, 0);
        panel.addView(ocrText);

        LinearLayout.LayoutParams panelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        panelParams.bottomMargin = dp(12);
        panel.setLayoutParams(panelParams);
        return panel;
    }

    private View createButtonsRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        scanButton = new Button(this);
        scanButton.setText("Scan");
        scanButton.setTextColor(Color.WHITE);
        scanButton.setBackgroundColor(COLOR_PRIMARY);
        scanButton.setOnClickListener(view -> captureAndRead());
        row.addView(scanButton, weightedButtonParams());

        importButton = new Button(this);
        importButton.setText("Import");
        importButton.setOnClickListener(view -> galleryLauncher.launch("image/*"));
        LinearLayout.LayoutParams importParams = weightedButtonParams();
        importParams.leftMargin = dp(10);
        row.addView(importButton, importParams);

        resetButton = new ImageButton(this);
        resetButton.setImageResource(android.R.drawable.ic_menu_rotate);
        resetButton.setContentDescription("New scan");
        resetButton.setOnClickListener(view -> {
            currentReading = null;
            updateReading(null);
            updatePreviewMode();
        });
        LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(dp(52), dp(48));
        resetParams.leftMargin = dp(10);
        row.addView(resetButton, resetParams);

        return row;
    }

    private LinearLayout.LayoutParams weightedButtonParams() {
        return new LinearLayout.LayoutParams(0, dp(48), 1f);
    }

    private void bindCamera() {
        cameraController.bindToLifecycle(this);
    }

    private void captureAndRead() {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA);
            return;
        }

        setReadingInProgress(true);
        setError(null);

        File dir = new File(getCacheDir(), "captured");
        if (!dir.exists() && !dir.mkdirs()) {
            setReadingInProgress(false);
            setError("Unable to prepare camera storage.");
            return;
        }

        File file = new File(dir, "meter-" + System.currentTimeMillis() + ".jpg");
        ImageCapture.OutputFileOptions options =
                new ImageCapture.OutputFileOptions.Builder(file).build();

        cameraController.takePicture(
                options,
                ContextCompat.getMainExecutor(this),
                new ImageCapture.OnImageSavedCallback() {
                    @Override
                    public void onImageSaved(@NonNull ImageCapture.OutputFileResults outputFileResults) {
                        ioExecutor.execute(() -> {
                            try {
                                Bitmap bitmap = decodeBitmap(file);
                                readBitmap(bitmap);
                            } catch (IOException exception) {
                                showReadError("Unable to read captured photo.", exception);
                            }
                        });
                    }

                    @Override
                    public void onError(@NonNull ImageCaptureException exception) {
                        showReadError("Unable to capture photo.", exception);
                    }
                }
        );
    }

    private void readImportedImage(Uri uri) {
        setReadingInProgress(true);
        setError(null);
        ioExecutor.execute(() -> {
            try {
                Bitmap bitmap = decodeBitmap(this, uri);
                readBitmap(bitmap);
            } catch (IOException exception) {
                showReadError("Unable to read this image.", exception);
            }
        });
    }

    private void readBitmap(Bitmap bitmap) {
        reader.read(bitmap, new WaterMeterReader.Callback() {
            @Override
            public void onSuccess(WaterMeterReading reading) {
                runOnUiThread(() -> {
                    currentReading = reading;
                    updateReading(reading);
                    setReadingInProgress(false);
                    updatePreviewMode();
                });
            }

            @Override
            public void onError(Exception exception) {
                showReadError("Unable to scan the meter.", exception);
            }
        });
    }

    private void showReadError(String message, Exception exception) {
        runOnUiThread(() -> {
            setReadingInProgress(false);
            setError(message + " " + safeMessage(exception));
        });
    }

    private void updateReading(WaterMeterReading reading) {
        String blackDigits = reading == null ? "" : reading.getBlackDigits();
        String redDigits = reading == null ? "" : reading.getRedDigits();
        setDigitBoxes(blackDigitsRow, padRight(blackDigits, 5), COLOR_BLACK_REGISTER);
        setDigitBoxes(redDigitsRow, padRight(redDigits, 3), COLOR_RED_REGISTER);

        if (reading == null) {
            dialText.setText("Dial: -   Confidence: 0%");
            ocrText.setText("");
            resultImage.setImageBitmap(null);
            return;
        }

        String dial = reading.getDialValue() == null ? "-" : String.valueOf(reading.getDialValue());
        int confidence = (int) (reading.getDialConfidence() * 100f);
        dialText.setText(String.format(Locale.US, "Dial: %s   Confidence: %d%%", dial, confidence));
        ocrText.setText("OCR: " + firstOcrLines(reading.getOcrText()));
        resultImage.setImageBitmap(reading.getPreviewBitmap());
    }

    private void setDigitBoxes(LinearLayout row, String value, int color) {
        row.removeAllViews();
        for (int i = 0; i < value.length(); i++) {
            TextView digit = new TextView(this);
            digit.setText(String.valueOf(value.charAt(i)));
            digit.setTextColor(Color.WHITE);
            digit.setTextSize(20);
            digit.setGravity(Gravity.CENTER);
            digit.setTypeface(digit.getTypeface(), android.graphics.Typeface.BOLD);
            digit.setBackgroundColor(color);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(24), dp(38));
            params.rightMargin = dp(3);
            row.addView(digit, params);
        }
    }

    private void updatePreviewMode() {
        boolean showCamera = hasCameraPermission && currentReading == null;
        previewView.setVisibility(showCamera ? View.VISIBLE : View.GONE);
        resultImage.setVisibility(showCamera ? View.GONE : View.VISIBLE);
        resetButton.setEnabled(currentReading != null);
        scanButton.setEnabled(hasCameraPermission);
    }

    private void setReadingInProgress(boolean isReading) {
        progressBar.setVisibility(isReading ? View.VISIBLE : View.GONE);
        scanButton.setEnabled(hasCameraPermission && !isReading);
        importButton.setEnabled(!isReading);
        resetButton.setEnabled(currentReading != null && !isReading);
    }

    private void setError(String message) {
        errorText.setText(message == null ? "" : message);
        errorText.setVisibility(message == null ? View.GONE : View.VISIBLE);
    }

    private Bitmap decodeBitmap(Context context, Uri uri) throws IOException {
        try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
            if (stream == null) {
                throw new IOException("Image stream is empty.");
            }
            Bitmap bitmap = BitmapFactory.decodeStream(stream);
            if (bitmap == null) {
                throw new IOException("Image could not be decoded.");
            }
            return bitmap;
        }
    }

    private Bitmap decodeBitmap(File file) throws IOException {
        Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath());
        if (bitmap == null) {
            throw new IOException("Image could not be decoded.");
        }
        return bitmap;
    }

    private String padRight(String value, int length) {
        StringBuilder builder = new StringBuilder(value == null ? "" : value);
        while (builder.length() < length) {
            builder.append('-');
        }
        if (builder.length() > length) {
            return builder.substring(0, length);
        }
        return builder.toString();
    }

    private String firstOcrLines(String text) {
        if (text == null || text.trim().isEmpty()) {
            return "";
        }
        String[] lines = text.split("\\R");
        StringBuilder builder = new StringBuilder();
        int max = Math.min(4, lines.length);
        for (int i = 0; i < max; i++) {
            if (i > 0) {
                builder.append(" / ");
            }
            builder.append(lines[i].trim());
        }
        return builder.toString();
    }

    private String safeMessage(Exception exception) {
        return exception.getMessage() == null ? "" : exception.getMessage();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
