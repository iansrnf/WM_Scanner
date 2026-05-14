package com.gscwd.wmscanner;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.media.Image;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.ImageProxy;
import androidx.camera.view.CameraController;
import androidx.camera.view.LifecycleCameraController;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.gscwd.wmscanner.vision.WaterMeterReader;
import com.gscwd.wmscanner.vision.WaterMeterReading;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.DateFormat;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends ComponentActivity {
    private static final int COLOR_BACKGROUND = Color.rgb(247, 248, 243);
    private static final int COLOR_BLACK_REGISTER = Color.rgb(16, 24, 40);
    private static final int COLOR_RED_REGISTER = Color.rgb(212, 61, 53);
    private static final int COLOR_PRIMARY = Color.rgb(29, 111, 95);
    private static final int REGISTER_DIGITS = 8;
    private static final String PREFS_NAME = "wm_scanner_prefs";
    private static final String PREF_DIGIT_LEFT = "digit_left_";
    private static final String PREF_DIGIT_TOP = "digit_top_";
    private static final String PREF_DIGIT_RIGHT = "digit_right_";
    private static final String PREF_DIGIT_BOTTOM = "digit_bottom_";
    private static final int MAX_DECODED_IMAGE_SIDE = 2000;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final WaterMeterReader reader = new WaterMeterReader();
    private MeterDatabaseHelper databaseHelper;
    private SharedPreferences preferences;
    private final TextRecognizer liveTextRecognizer =
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);

    private LifecycleCameraController cameraController;
    private FrameLayout rootView;
    private PreviewView previewView;
    private MeterGuideView meterGuideView;
    private ImageView resultImage;
    private LinearLayout bottomControls;
    private View readingPanel;
    private ImageView registerCropImage;
    private View calibrationCaptureOverlay;
    private TextView calibrationTitle;
    private Button calibrationCaptureButton;
    private FrameLayout cropEditorOverlay;
    private ImageView cropEditorImage;
    private DigitCropSelectionView cropSelectionView;
    private TextView snackbarText;
    private Button addDigitBoxButton;
    private Button removeDigitBoxButton;
    private LinearLayout blackDigitsRow;
    private LinearLayout redDigitsRow;
    private TextView dialText;
    private TextView ocrText;
    private TextView errorText;
    private ProgressBar progressBar;
    private Button scanButton;
    private Button importButton;
    private Button calibrateButton;
    private Button calibrationModeButton;
    private Button databaseButton;
    private Switch flashSwitch;
    private ImageButton resetButton;

    private boolean hasCameraPermission;
    private boolean liveTextRecognitionInFlight;
    private boolean readingInProgress;
    private boolean calibrationCaptureMode;
    private boolean cropEditorMode;
    private long lastLiveTextRecognitionAt;
    private Runnable snackbarHideRunnable;
    private WaterMeterReading currentReading;
    private Bitmap calibrationBitmap;
    private RectF[] calibratedDigitCrops;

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
        cameraController.setEnabledUseCases(
                CameraController.IMAGE_CAPTURE | CameraController.IMAGE_ANALYSIS
        );
        cameraController.setImageAnalysisAnalyzer(
                ioExecutor,
                this::analyzePreviewFrame
        );
        databaseHelper = new MeterDatabaseHelper(this);
        preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        hasCameraPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED;

        setContentView(createContentView());
        loadCalibratedCrop();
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
        liveTextRecognizer.close();
        databaseHelper.close();
    }

    private View createContentView() {
        FrameLayout root = new FrameLayout(this);
        rootView = root;
        root.setBackgroundColor(COLOR_BACKGROUND);

        previewView = new PreviewView(this);
        previewView.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        previewView.setController(cameraController);
        root.addView(previewView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        meterGuideView = new MeterGuideView(this);
        root.addView(meterGuideView, new FrameLayout.LayoutParams(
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
        bottomControls = bottom;
        bottom.setOrientation(LinearLayout.VERTICAL);
        int bottomHorizontalPadding = dp(16);
        int bottomTopPadding = dp(16);
        int bottomBasePadding = dp(16);
        bottom.setPadding(
                bottomHorizontalPadding,
                bottomTopPadding,
                bottomHorizontalPadding,
                bottomBasePadding
        );
        bottom.setBackgroundColor(Color.argb(238, 247, 248, 243));
        ViewCompat.setOnApplyWindowInsetsListener(bottom, (view, windowInsets) -> {
            Insets systemBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            view.setPadding(
                    bottomHorizontalPadding + systemBars.left,
                    bottomTopPadding,
                    bottomHorizontalPadding + systemBars.right,
                    bottomBasePadding + systemBars.bottom
            );
            return windowInsets;
        });

        FrameLayout.LayoutParams bottomParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
        );
        root.addView(bottom, bottomParams);

        readingPanel = createReadingPanel();
        bottom.addView(readingPanel);
        bottom.addView(createButtonsRow());
        bottom.addView(createUtilityRow());
        root.addView(createCalibrationCaptureOverlay());
        root.addView(createCropEditorOverlay());
        root.addView(createSnackbarView());
        return root;
    }

    private View createCalibrationCaptureOverlay() {
        FrameLayout overlay = new FrameLayout(this);
        calibrationCaptureOverlay = overlay;
        overlay.setVisibility(View.GONE);

        calibrationTitle = new TextView(this);
        calibrationTitle.setText("Calibration Mode");
        calibrationTitle.setTextColor(Color.WHITE);
        calibrationTitle.setTextSize(22);
        calibrationTitle.setGravity(Gravity.CENTER);
        calibrationTitle.setTypeface(calibrationTitle.getTypeface(), android.graphics.Typeface.BOLD);
        calibrationTitle.setShadowLayer(dp(4), 0, dp(1), Color.argb(180, 0, 0, 0));
        FrameLayout.LayoutParams titleParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL
        );
        titleParams.topMargin = dp(72);
        overlay.addView(calibrationTitle, titleParams);

        calibrationCaptureButton = new Button(this);
        calibrationCaptureButton.setText("Capture");
        calibrationCaptureButton.setTextColor(Color.WHITE);
        calibrationCaptureButton.setBackgroundColor(COLOR_PRIMARY);
        calibrationCaptureButton.setOnClickListener(view -> captureCalibrationPhoto());
        FrameLayout.LayoutParams buttonParams = new FrameLayout.LayoutParams(
                dp(180),
                dp(56),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        );
        int captureButtonBottomMargin = dp(44);
        buttonParams.bottomMargin = captureButtonBottomMargin;
        overlay.addView(calibrationCaptureButton, buttonParams);
        ViewCompat.setOnApplyWindowInsetsListener(overlay, (view, windowInsets) -> {
            Insets systemBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            FrameLayout.LayoutParams params =
                    (FrameLayout.LayoutParams) calibrationCaptureButton.getLayoutParams();
            params.bottomMargin = captureButtonBottomMargin + systemBars.bottom;
            calibrationCaptureButton.setLayoutParams(params);
            return windowInsets;
        });
        return overlay;
    }

    private View createCropEditorOverlay() {
        cropEditorOverlay = new FrameLayout(this);
        cropEditorOverlay.setBackgroundColor(Color.BLACK);
        cropEditorOverlay.setVisibility(View.GONE);

        cropEditorImage = new ImageView(this);
        cropEditorImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        cropEditorOverlay.addView(cropEditorImage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        cropSelectionView = new DigitCropSelectionView(this);
        cropEditorOverlay.addView(cropSelectionView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        addDigitBoxButton = new Button(this);
        addDigitBoxButton.setText("+");
        addDigitBoxButton.setTextSize(24);
        addDigitBoxButton.setTextColor(Color.WHITE);
        addDigitBoxButton.setBackgroundColor(COLOR_PRIMARY);
        addDigitBoxButton.setOnClickListener(view -> {
            if (cropSelectionView.addSelection()) {
                int count = cropSelectionView.getSelectionCount();
                showSnackbar("Added box " + count + " of 8.");
                updateDigitBoxButtons();
            } else {
                showSnackbar("All 8 boxes added.");
            }
        });
        FrameLayout.LayoutParams addParams = new FrameLayout.LayoutParams(
                dp(56),
                dp(56),
                Gravity.TOP | Gravity.RIGHT
        );
        addParams.topMargin = dp(72);
        addParams.rightMargin = dp(18);
        cropEditorOverlay.addView(addDigitBoxButton, addParams);

        removeDigitBoxButton = new Button(this);
        removeDigitBoxButton.setText("-");
        removeDigitBoxButton.setTextSize(24);
        removeDigitBoxButton.setTextColor(Color.WHITE);
        removeDigitBoxButton.setBackgroundColor(COLOR_RED_REGISTER);
        removeDigitBoxButton.setOnClickListener(view -> {
            if (cropSelectionView.removeLastSelection()) {
                int count = cropSelectionView.getSelectionCount();
                showSnackbar("Removed box. " + count + " remaining.");
                updateDigitBoxButtons();
            } else {
                showSnackbar("No boxes to remove.");
            }
        });
        FrameLayout.LayoutParams removeParams = new FrameLayout.LayoutParams(
                dp(56),
                dp(56),
                Gravity.TOP | Gravity.RIGHT
        );
        removeParams.topMargin = dp(72);
        removeParams.rightMargin = dp(84);
        cropEditorOverlay.addView(removeDigitBoxButton, removeParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        int actionsHorizontalPadding = dp(16);
        int actionsTopPadding = dp(12);
        int actionsBottomPadding = dp(12);
        actions.setPadding(
                actionsHorizontalPadding,
                actionsTopPadding,
                actionsHorizontalPadding,
                actionsBottomPadding
        );
        actions.setBackgroundColor(Color.argb(220, 247, 248, 243));

        Button cancelButton = new Button(this);
        cancelButton.setText("Cancel");
        cancelButton.setOnClickListener(view -> exitCalibrationMode());
        actions.addView(cancelButton, weightedButtonParams());

        Button testButton = new Button(this);
        testButton.setText("Test");
        testButton.setOnClickListener(view -> testCalibratedCrop());
        LinearLayout.LayoutParams testParams = weightedButtonParams();
        testParams.leftMargin = dp(10);
        actions.addView(testButton, testParams);

        Button saveButton = new Button(this);
        saveButton.setText("Save");
        saveButton.setTextColor(Color.WHITE);
        saveButton.setBackgroundColor(COLOR_PRIMARY);
        saveButton.setOnClickListener(view -> saveCalibratedCrop());
        LinearLayout.LayoutParams saveParams = weightedButtonParams();
        saveParams.leftMargin = dp(10);
        actions.addView(saveButton, saveParams);

        FrameLayout.LayoutParams actionParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
        );
        cropEditorOverlay.addView(actions, actionParams);
        ViewCompat.setOnApplyWindowInsetsListener(actions, (view, windowInsets) -> {
            Insets systemBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            view.setPadding(
                    actionsHorizontalPadding + systemBars.left,
                    actionsTopPadding,
                    actionsHorizontalPadding + systemBars.right,
                    actionsBottomPadding + systemBars.bottom
            );
            return windowInsets;
        });
        return cropEditorOverlay;
    }

    private View createSnackbarView() {
        snackbarText = new TextView(this);
        snackbarText.setVisibility(View.GONE);
        snackbarText.setTextColor(Color.WHITE);
        snackbarText.setTextSize(15);
        snackbarText.setGravity(Gravity.CENTER);
        snackbarText.setBackgroundColor(Color.rgb(32, 32, 32));
        snackbarText.setPadding(dp(18), dp(12), dp(18), dp(12));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
        );
        int snackbarSideMargin = dp(16);
        int snackbarBottomMargin = dp(110);
        params.leftMargin = snackbarSideMargin;
        params.rightMargin = snackbarSideMargin;
        params.bottomMargin = snackbarBottomMargin;
        snackbarText.setLayoutParams(params);
        ViewCompat.setOnApplyWindowInsetsListener(snackbarText, (view, windowInsets) -> {
            Insets systemBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            FrameLayout.LayoutParams layoutParams = (FrameLayout.LayoutParams) view.getLayoutParams();
            layoutParams.leftMargin = snackbarSideMargin + systemBars.left;
            layoutParams.rightMargin = snackbarSideMargin + systemBars.right;
            layoutParams.bottomMargin = snackbarBottomMargin + systemBars.bottom;
            view.setLayoutParams(layoutParams);
            return windowInsets;
        });
        return snackbarText;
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

        TextView cropLabel = new TextView(this);
        cropLabel.setText("OCR crop");
        cropLabel.setTextColor(Color.rgb(71, 84, 103));
        cropLabel.setTextSize(12);
        cropLabel.setPadding(0, dp(10), 0, dp(4));
        panel.addView(cropLabel);

        registerCropImage = new ImageView(this);
        registerCropImage.setAdjustViewBounds(true);
        registerCropImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        registerCropImage.setBackgroundColor(Color.rgb(231, 233, 221));
        LinearLayout.LayoutParams cropParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(72)
        );
        panel.addView(registerCropImage, cropParams);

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

    private View createUtilityRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, 0);

        calibrateButton = new Button(this);
        calibrateButton.setText("Calibrate");
        calibrateButton.setOnClickListener(view -> showCalibrationDialog());
        row.addView(calibrateButton, weightedButtonParams());

        calibrationModeButton = new Button(this);
        calibrationModeButton.setText("Calib Mode");
        calibrationModeButton.setOnClickListener(view -> enterCalibrationCaptureMode());
        LinearLayout.LayoutParams modeParams = weightedButtonParams();
        modeParams.leftMargin = dp(10);
        row.addView(calibrationModeButton, modeParams);

        databaseButton = new Button(this);
        databaseButton.setText("View DB");
        databaseButton.setOnClickListener(view -> showDatabaseDialog());
        LinearLayout.LayoutParams databaseParams = weightedButtonParams();
        databaseParams.leftMargin = dp(10);
        row.addView(databaseButton, databaseParams);

        flashSwitch = new Switch(this);
        flashSwitch.setText("Flash");
        flashSwitch.setTextColor(COLOR_BLACK_REGISTER);
        flashSwitch.setChecked(getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH));
        flashSwitch.setEnabled(getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH));
        LinearLayout.LayoutParams flashParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48)
        );
        flashParams.leftMargin = dp(10);
        row.addView(flashSwitch, flashParams);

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

        try {
            cameraController.setImageCaptureFlashMode(
                    flashSwitch != null && flashSwitch.isChecked()
                            ? ImageCapture.FLASH_MODE_ON
                            : ImageCapture.FLASH_MODE_OFF
            );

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
        } catch (RuntimeException exception) {
            showReadError("Unable to capture photo.", exception);
        }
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
                    validateAndSaveReading(reading);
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
            registerCropImage.setImageBitmap(null);
            resultImage.setImageBitmap(null);
            return;
        }

        String dial = reading.getDialValue() == null ? "-" : String.valueOf(reading.getDialValue());
        int confidence = (int) (reading.getDialConfidence() * 100f);
        dialText.setText(String.format(Locale.US, "Dial: %s   Confidence: %d%%", dial, confidence));
        ocrText.setText("OCR: " + firstOcrLines(reading.getOcrText()));
        registerCropImage.setImageBitmap(reading.getRegisterCropBitmap());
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
        boolean showCamera = hasCameraPermission && currentReading == null && !cropEditorMode;
        boolean showReadingPanel = !calibrationCaptureMode && !cropEditorMode
                && (currentReading != null || readingInProgress);
        previewView.setVisibility(showCamera ? View.VISIBLE : View.GONE);
        meterGuideView.setVisibility(showCamera && !calibrationCaptureMode ? View.VISIBLE : View.GONE);
        resultImage.setVisibility(showCamera || calibrationCaptureMode || cropEditorMode ? View.GONE : View.VISIBLE);
        bottomControls.setVisibility(calibrationCaptureMode || cropEditorMode ? View.GONE : View.VISIBLE);
        calibrationCaptureOverlay.setVisibility(calibrationCaptureMode ? View.VISIBLE : View.GONE);
        cropEditorOverlay.setVisibility(cropEditorMode ? View.VISIBLE : View.GONE);
        readingPanel.setVisibility(showReadingPanel ? View.VISIBLE : View.GONE);
        resetButton.setEnabled(currentReading != null);
        scanButton.setEnabled(hasCameraPermission);
        ViewCompat.requestApplyInsets(rootView);
    }

    private void setReadingInProgress(boolean isReading) {
        readingInProgress = isReading;
        progressBar.setVisibility(isReading ? View.VISIBLE : View.GONE);
        scanButton.setEnabled(hasCameraPermission && !isReading);
        importButton.setEnabled(!isReading);
        calibrateButton.setEnabled(!isReading);
        calibrationModeButton.setEnabled(!isReading);
        databaseButton.setEnabled(!isReading);
        flashSwitch.setEnabled(!isReading && getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH));
        resetButton.setEnabled(currentReading != null && !isReading);
        if (readingPanel != null) {
            readingPanel.setVisibility(isReading || currentReading != null ? View.VISIBLE : View.GONE);
        }
    }

    private void setError(String message) {
        errorText.setText(message == null ? "" : message);
        errorText.setVisibility(message == null ? View.GONE : View.VISIBLE);
    }

    private void enterCalibrationCaptureMode() {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA);
            return;
        }
        currentReading = null;
        calibrationCaptureMode = true;
        cropEditorMode = false;
        updateReading(null);
        updatePreviewMode();
    }

    private void captureCalibrationPhoto() {
        File dir = new File(getCacheDir(), "calibration");
        if (!dir.exists() && !dir.mkdirs()) {
            showSnackbar("Unable to prepare camera storage.");
            return;
        }

        calibrationCaptureButton.setEnabled(false);
        File file = new File(dir, "calibration-" + System.currentTimeMillis() + ".jpg");
        ImageCapture.OutputFileOptions options =
                new ImageCapture.OutputFileOptions.Builder(file).build();
        try {
            cameraController.setImageCaptureFlashMode(
                    flashSwitch != null && flashSwitch.isChecked()
                            ? ImageCapture.FLASH_MODE_ON
                            : ImageCapture.FLASH_MODE_OFF
            );
            cameraController.takePicture(
                    options,
                    ContextCompat.getMainExecutor(this),
                    new ImageCapture.OnImageSavedCallback() {
                        @Override
                        public void onImageSaved(@NonNull ImageCapture.OutputFileResults outputFileResults) {
                            ioExecutor.execute(() -> {
                                try {
                                    Bitmap bitmap = decodeBitmap(file);
                                    runOnUiThread(() -> showCropEditor(bitmap));
                                } catch (IOException exception) {
                                    runOnUiThread(() -> {
                                        calibrationCaptureButton.setEnabled(true);
                                        showSnackbar("Unable to read captured photo.");
                                    });
                                }
                            });
                        }

                        @Override
                        public void onError(@NonNull ImageCaptureException exception) {
                            calibrationCaptureButton.setEnabled(true);
                            showSnackbar("Unable to capture photo.");
                        }
                    }
            );
        } catch (RuntimeException exception) {
            calibrationCaptureButton.setEnabled(true);
            showSnackbar("Unable to capture photo.");
        }
    }

    private void showCropEditor(Bitmap bitmap) {
        calibrationBitmap = bitmap;
        cropEditorImage.setImageBitmap(bitmap);
        calibrationCaptureButton.setEnabled(true);
        calibrationCaptureMode = false;
        cropEditorMode = true;
        updatePreviewMode();
        cropEditorImage.post(() -> {
            RectF imageRect = displayedImageRect(cropEditorImage, calibrationBitmap);
            RectF[] initial = calibratedDigitCrops == null
                    ? defaultDigitCrops(1)
                    : copyCrops(calibratedDigitCrops);
            cropSelectionView.setSelections(normalizedToViewRects(initial, imageRect));
            updateDigitBoxButtons();
        });
    }

    private void testCalibratedCrop() {
        RectF[] normalized = selectedDigitCropsNormalized(false);
        if (calibrationBitmap == null || normalized == null) {
            showSnackbar("Add at least 1 digit box first.");
            return;
        }
        showSnackbar("Reading...");
        reader.readRegisterValue(calibrationBitmap, normalized, new WaterMeterReader.ValueCallback() {
            @Override
            public void onSuccess(String value) {
                runOnUiThread(() -> showSnackbar("value: " + (value.trim().isEmpty() ? "not detected" : value)));
            }

            @Override
            public void onError(Exception exception) {
                runOnUiThread(() -> showSnackbar("Unable to read this rectangle."));
            }
        });
    }

    private void saveCalibratedCrop() {
        RectF[] normalized = selectedDigitCropsNormalized(true);
        if (normalized == null) {
            showSnackbar("Place all 8 digit boxes first.");
            return;
        }
        calibratedDigitCrops = copyCrops(normalized);
        SharedPreferences.Editor editor = preferences.edit();
        for (int i = 0; i < REGISTER_DIGITS; i++) {
            editor.putFloat(PREF_DIGIT_LEFT + i, normalized[i].left);
            editor.putFloat(PREF_DIGIT_TOP + i, normalized[i].top);
            editor.putFloat(PREF_DIGIT_RIGHT + i, normalized[i].right);
            editor.putFloat(PREF_DIGIT_BOTTOM + i, normalized[i].bottom);
        }
        editor.apply();
        reader.setCalibratedDigitCrops(calibratedDigitCrops);
        meterGuideView.setCalibratedDigitRects(calibratedDigitCrops);
        showSnackbar("Digit guides saved.");
        exitCalibrationMode();
    }

    private void exitCalibrationMode() {
        calibrationCaptureMode = false;
        cropEditorMode = false;
        cropEditorImage.setImageBitmap(null);
        calibrationBitmap = null;
        if (addDigitBoxButton != null) {
            addDigitBoxButton.setEnabled(true);
        }
        if (removeDigitBoxButton != null) {
            removeDigitBoxButton.setEnabled(false);
        }
        updatePreviewMode();
    }

    private void updateDigitBoxButtons() {
        int count = cropSelectionView == null ? 0 : cropSelectionView.getSelectionCount();
        if (addDigitBoxButton != null) {
            addDigitBoxButton.setEnabled(count < REGISTER_DIGITS);
        }
        if (removeDigitBoxButton != null) {
            removeDigitBoxButton.setEnabled(count > 0);
        }
    }

    private void loadCalibratedCrop() {
        if (!preferences.contains(PREF_DIGIT_LEFT + 0)) {
            return;
        }
        RectF[] crops = new RectF[REGISTER_DIGITS];
        for (int i = 0; i < REGISTER_DIGITS; i++) {
            if (!preferences.contains(PREF_DIGIT_LEFT + i)) {
                return;
            }
            crops[i] = new RectF(
                    preferences.getFloat(PREF_DIGIT_LEFT + i, 0f),
                    preferences.getFloat(PREF_DIGIT_TOP + i, 0f),
                    preferences.getFloat(PREF_DIGIT_RIGHT + i, 0f),
                    preferences.getFloat(PREF_DIGIT_BOTTOM + i, 0f)
            );
        }
        calibratedDigitCrops = crops;
        reader.setCalibratedDigitCrops(calibratedDigitCrops);
        meterGuideView.setCalibratedDigitRects(calibratedDigitCrops);
    }

    private RectF[] selectedDigitCropsNormalized(boolean requireAllDigits) {
        RectF imageRect = displayedImageRect(cropEditorImage, calibrationBitmap);
        RectF[] selections = cropSelectionView.getSelections();
        if (selections == null || imageRect == null) {
            return null;
        }
        if (requireAllDigits && selections.length != REGISTER_DIGITS) {
            return null;
        }
        RectF[] normalized = new RectF[selections.length];
        for (int i = 0; i < selections.length; i++) {
            RectF clipped = new RectF(selections[i]);
            if (!RectF.intersects(clipped, imageRect)) {
                return null;
            }
            clipped.intersect(imageRect);
            if (clipped.width() <= 1f || clipped.height() <= 1f) {
                return null;
            }
            normalized[i] = new RectF(
                    clamp((clipped.left - imageRect.left) / imageRect.width(), 0f, 1f),
                    clamp((clipped.top - imageRect.top) / imageRect.height(), 0f, 1f),
                    clamp((clipped.right - imageRect.left) / imageRect.width(), 0f, 1f),
                    clamp((clipped.bottom - imageRect.top) / imageRect.height(), 0f, 1f)
            );
        }
        return normalized;
    }

    private RectF displayedImageRect(ImageView imageView, Bitmap bitmap) {
        if (bitmap == null || imageView.getWidth() <= 0 || imageView.getHeight() <= 0) {
            return null;
        }
        float viewWidth = imageView.getWidth();
        float viewHeight = imageView.getHeight();
        float scale = Math.min(viewWidth / bitmap.getWidth(), viewHeight / bitmap.getHeight());
        float width = bitmap.getWidth() * scale;
        float height = bitmap.getHeight() * scale;
        float left = (viewWidth - width) / 2f;
        float top = (viewHeight - height) / 2f;
        return new RectF(left, top, left + width, top + height);
    }

    private RectF normalizedToViewRect(RectF normalized, RectF imageRect) {
        if (imageRect == null) {
            return new RectF();
        }
        return new RectF(
                imageRect.left + normalized.left * imageRect.width(),
                imageRect.top + normalized.top * imageRect.height(),
                imageRect.left + normalized.right * imageRect.width(),
                imageRect.top + normalized.bottom * imageRect.height()
        );
    }

    private RectF[] normalizedToViewRects(RectF[] normalized, RectF imageRect) {
        if (normalized == null) {
            return new RectF[0];
        }
        RectF[] rects = new RectF[normalized.length];
        for (int i = 0; i < normalized.length; i++) {
            rects[i] = normalizedToViewRect(normalized[i], imageRect);
        }
        return rects;
    }

    private RectF[] defaultDigitCrops(int count) {
        RectF[] crops = new RectF[count];
        float left = 0.22f;
        float top = 0.63f;
        float size = 0.075f;
        float gap = 0.005f;
        for (int i = 0; i < count; i++) {
            float x = left + i * (size + gap);
            crops[i] = new RectF(x, top, x + size, top + size);
        }
        return crops;
    }

    private RectF[] copyCrops(RectF[] crops) {
        if (crops == null) {
            return null;
        }
        RectF[] copy = new RectF[crops.length];
        for (int i = 0; i < crops.length; i++) {
            copy[i] = new RectF(crops[i]);
        }
        return copy;
    }

    private void showSnackbar(String message) {
        snackbarText.setText(message);
        snackbarText.setVisibility(View.VISIBLE);
        snackbarText.bringToFront();
        if (snackbarHideRunnable != null) {
            snackbarText.removeCallbacks(snackbarHideRunnable);
        }
        snackbarHideRunnable = () -> snackbarText.setVisibility(View.GONE);
        snackbarText.postDelayed(snackbarHideRunnable, 2800L);
    }

    private void showCalibrationDialog() {
        EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("Example: 00001787");
        input.setSingleLine(true);
        input.setPadding(dp(18), dp(12), dp(18), dp(12));

        new AlertDialog.Builder(this)
                .setTitle("Calibration")
                .setMessage("Enter the current total consumption display.")
                .setView(input)
                .setPositiveButton("Save", (dialog, which) -> {
                    Integer value = parseReading(input.getText().toString());
                    if (value == null) {
                        Toast.makeText(this, "Enter a valid number.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    databaseHelper.insertReading(value, MeterDatabaseHelper.SOURCE_CALIBRATION);
                    Toast.makeText(this, "Calibration saved: " + formatReading(value), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showDatabaseDialog() {
        ScrollView scrollView = new ScrollView(this);
        TableLayout table = new TableLayout(this);
        table.setStretchAllColumns(true);
        int padding = dp(12);
        table.setPadding(padding, padding, padding, padding);
        scrollView.addView(table);

        addTableRow(table, "ID", "Reading", "Source", "Created");
        try (Cursor cursor = databaseHelper.getAllReadings()) {
            if (!cursor.moveToFirst()) {
                addTableRow(table, "-", "No data", "-", "-");
            } else {
                DateFormat dateFormat = DateFormat.getDateTimeInstance(
                        DateFormat.SHORT,
                        DateFormat.SHORT,
                        Locale.getDefault()
                );
                do {
                    addTableRow(
                            table,
                            String.valueOf(cursor.getLong(0)),
                            formatReading(cursor.getInt(1)),
                            cursor.getString(2),
                            dateFormat.format(cursor.getLong(3))
                    );
                } while (cursor.moveToNext());
            }
        }

        new AlertDialog.Builder(this)
                .setTitle("SQLite Readings")
                .setView(scrollView)
                .setPositiveButton("Close", null)
                .show();
    }

    private void addTableRow(TableLayout table, String id, String reading, String source, String created) {
        TableRow row = new TableRow(this);
        row.addView(tableCell(id));
        row.addView(tableCell(reading));
        row.addView(tableCell(source));
        row.addView(tableCell(created));
        table.addView(row);
    }

    private TextView tableCell(String text) {
        TextView cell = new TextView(this);
        cell.setText(text);
        cell.setTextSize(12);
        cell.setTextColor(COLOR_BLACK_REGISTER);
        cell.setPadding(dp(6), dp(6), dp(6), dp(6));
        return cell;
    }

    private void validateAndSaveReading(WaterMeterReading reading) {
        Integer latest = databaseHelper.getLatestReading();
        if (latest == null) {
            setError("Please calibrate first before saving scans.");
            return;
        }

        Integer detected = parseReading(reading.getRawDigits());
        if (detected == null) {
            setError("Unable to detect the total consumption display.");
            return;
        }

        Integer accepted = acceptedReading(latest, detected);
        if (accepted == null) {
            setError("Scan ignored. Expected " + formatReading(latest + 1)
                    + " to " + formatReading(latest + 5)
                    + ", detected " + formatReading(detected) + ".");
            return;
        }

        databaseHelper.insertReading(accepted, MeterDatabaseHelper.SOURCE_SCAN);
        setError(null);
        Toast.makeText(this, "Saved scan: " + formatReading(accepted), Toast.LENGTH_SHORT).show();
    }

    private Integer acceptedReading(int latest, int detected) {
        int difference = detected - latest;
        if (difference >= 1 && difference <= 5) {
            return detected;
        }

        int detectedWithoutLastDigit = detected / 10;
        for (int offset = 1; offset <= 5; offset++) {
            int expected = latest + offset;
            if (expected / 10 == detectedWithoutLastDigit) {
                return expected;
            }
        }
        return null;
    }

    private Integer parseReading(String value) {
        if (value == null) {
            return null;
        }
        String digits = value.replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private String formatReading(int reading) {
        return String.format(Locale.US, "%08d", reading);
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    private void analyzePreviewFrame(@NonNull ImageProxy imageProxy) {
        long now = System.currentTimeMillis();
        if (!hasCameraPermission || currentReading != null
                || calibrationCaptureMode
                || cropEditorMode
                || calibratedDigitCrops != null
                || liveTextRecognitionInFlight
                || now - lastLiveTextRecognitionAt < 350L) {
            imageProxy.close();
            return;
        }

        Image mediaImage = imageProxy.getImage();
        if (mediaImage == null) {
            imageProxy.close();
            return;
        }

        liveTextRecognitionInFlight = true;
        lastLiveTextRecognitionAt = now;
        int rotationDegrees = imageProxy.getImageInfo().getRotationDegrees();
        int imageWidth = rotationDegrees == 90 || rotationDegrees == 270
                ? imageProxy.getHeight()
                : imageProxy.getWidth();
        int imageHeight = rotationDegrees == 90 || rotationDegrees == 270
                ? imageProxy.getWidth()
                : imageProxy.getHeight();
        InputImage image = InputImage.fromMediaImage(mediaImage, rotationDegrees);

        liveTextRecognizer.process(image)
                .addOnSuccessListener(text -> updateLiveGuide(text, imageWidth, imageHeight))
                .addOnFailureListener(exception -> runOnUiThread(() -> meterGuideView.clearTrackedRect()))
                .addOnCompleteListener(task -> {
                    liveTextRecognitionInFlight = false;
                    imageProxy.close();
                });
    }

    private void updateLiveGuide(Text text, int imageWidth, int imageHeight) {
        Rect bestBox = null;
        int bestScore = 0;

        for (Text.TextBlock block : text.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                Rect box = line.getBoundingBox();
                if (box == null) {
                    continue;
                }
                int digitCount = countRegisterDigits(line.getText());
                int shapeScore = box.width() > box.height() * 4 ? 60 : 0;
                if (shapeScore == 0) {
                    continue;
                }
                int score = digitCount * 10 + Math.min(12, line.getText().length()) + shapeScore;
                if (digitCount >= 8) {
                    score += 60;
                }
                if (digitCount >= 2 && score > bestScore) {
                    bestBox = box;
                    bestScore = score;
                }
            }
        }

        RectF viewRect = bestBox == null
                ? null
                : mapImageRectToPreview(bestBox, imageWidth, imageHeight);
        runOnUiThread(() -> {
            if (viewRect == null) {
                meterGuideView.clearTrackedRect();
            } else {
                meterGuideView.setTrackedRect(viewRect);
            }
        });
    }

    private RectF mapImageRectToPreview(Rect imageRect, int imageWidth, int imageHeight) {
        float previewWidth = previewView.getWidth();
        float previewHeight = previewView.getHeight();
        if (previewWidth <= 0 || previewHeight <= 0 || imageWidth <= 0 || imageHeight <= 0) {
            return null;
        }

        float scale = Math.max(previewWidth / imageWidth, previewHeight / imageHeight);
        float scaledWidth = imageWidth * scale;
        float scaledHeight = imageHeight * scale;
        float offsetX = (previewWidth - scaledWidth) / 2f;
        float offsetY = (previewHeight - scaledHeight) / 2f;

        RectF rect = new RectF(
                offsetX + imageRect.left * scale,
                offsetY + imageRect.top * scale,
                offsetX + imageRect.right * scale,
                offsetY + imageRect.bottom * scale
        );
        rect.inset(-dp(18), -dp(12));
        return rect;
    }

    private int countRegisterDigits(String value) {
        int count = 0;
        int invalidLetters = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isDigit(c) || isDigitLikeLetter(c)) {
                count++;
            } else if (Character.isLetter(c)) {
                invalidLetters++;
            }
        }
        return invalidLetters == 0 ? count : 0;
    }

    private boolean isDigitLikeLetter(char c) {
        char normalized = Character.toUpperCase(c);
        return normalized == 'O' || normalized == 'I' || normalized == 'L'
                || normalized == 'S' || normalized == 'B';
    }

    private Bitmap decodeBitmap(Context context, Uri uri) throws IOException {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
                if (stream == null) {
                    throw new IOException("Image stream is empty.");
                }
                BitmapFactory.decodeStream(stream, null, bounds);
            }

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sampleSize(bounds, MAX_DECODED_IMAGE_SIDE);
            try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
                if (stream == null) {
                    throw new IOException("Image stream is empty.");
                }
                Bitmap bitmap = BitmapFactory.decodeStream(stream, null, options);
                if (bitmap == null) {
                    throw new IOException("Image could not be decoded.");
                }
                return rotateBitmap(bitmap, readExifRotation(context, uri));
            }
        } catch (OutOfMemoryError error) {
            throw new IOException("Image is too large to load.", error);
        }
    }

    private Bitmap decodeBitmap(File file) throws IOException {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sampleSize(bounds, MAX_DECODED_IMAGE_SIDE);
            Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
            if (bitmap == null) {
                throw new IOException("Image could not be decoded.");
            }
            ExifInterface exif = new ExifInterface(file.getAbsolutePath());
            return rotateBitmap(bitmap, exifRotationDegrees(exif));
        } catch (OutOfMemoryError error) {
            throw new IOException("Captured image is too large to load.", error);
        }
    }

    private int readExifRotation(Context context, Uri uri) {
        try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
            if (stream == null) {
                return 0;
            }
            ExifInterface exif = new ExifInterface(stream);
            return exifRotationDegrees(exif);
        } catch (IOException exception) {
            return 0;
        }
    }

    private int exifRotationDegrees(ExifInterface exif) {
        int orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
        );
        if (orientation == ExifInterface.ORIENTATION_ROTATE_90) {
            return 90;
        }
        if (orientation == ExifInterface.ORIENTATION_ROTATE_180) {
            return 180;
        }
        if (orientation == ExifInterface.ORIENTATION_ROTATE_270) {
            return 270;
        }
        return 0;
    }

    private Bitmap rotateBitmap(Bitmap bitmap, int degrees) {
        if (degrees == 0) {
            return bitmap;
        }
        Matrix matrix = new Matrix();
        matrix.postRotate(degrees);
        Bitmap rotated = Bitmap.createBitmap(
                bitmap,
                0,
                0,
                bitmap.getWidth(),
                bitmap.getHeight(),
                matrix,
                true
        );
        if (rotated != bitmap) {
            bitmap.recycle();
        }
        return rotated;
    }

    private int sampleSize(BitmapFactory.Options bounds, int maxSide) {
        int height = bounds.outHeight;
        int width = bounds.outWidth;
        int sampleSize = 1;
        while (Math.max(width / sampleSize, height / sampleSize) > maxSide) {
            sampleSize *= 2;
        }
        return sampleSize;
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

    private float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private class DigitCropSelectionView extends View {
        private static final int HANDLE_NONE = 0;
        private static final int HANDLE_MOVE = 1;
        private static final int HANDLE_LEFT = 2;
        private static final int HANDLE_TOP = 4;
        private static final int HANDLE_RIGHT = 8;
        private static final int HANDLE_BOTTOM = 16;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lockedStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint numberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private RectF[] selections = new RectF[0];
        private float lastX;
        private float lastY;
        private int activeHandle = HANDLE_NONE;
        private int activeIndex = -1;

        DigitCropSelectionView(Context context) {
            super(context);
            fillPaint.setColor(Color.argb(153, 29, 111, 95));
            strokePaint.setColor(Color.WHITE);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(dp(2));
            lockedStrokePaint.setColor(Color.argb(170, 255, 255, 255));
            lockedStrokePaint.setStyle(Paint.Style.STROKE);
            lockedStrokePaint.setStrokeWidth(dp(2));
            handlePaint.setColor(COLOR_PRIMARY);
            handlePaint.setStyle(Paint.Style.FILL);
            numberPaint.setColor(Color.WHITE);
            numberPaint.setTextAlign(Paint.Align.CENTER);
            numberPaint.setTextSize(dp(16));
            numberPaint.setFakeBoldText(true);
            setWillNotDraw(false);
        }

        void setSelections(RectF[] rects) {
            selections = new RectF[rects.length];
            for (int i = 0; i < rects.length; i++) {
                selections[i] = new RectF(rects[i]);
            }
            invalidate();
        }

        boolean addSelection() {
            if (selections.length >= REGISTER_DIGITS) {
                return false;
            }
            RectF next;
            if (selections.length == 0) {
                float size = dp(64);
                next = new RectF(
                        getWidth() / 2f - size / 2f,
                        getHeight() / 2f - size / 2f,
                        getWidth() / 2f + size / 2f,
                        getHeight() / 2f + size / 2f
                );
            } else {
                RectF previous = selections[selections.length - 1];
                float size = previous.width();
                next = new RectF(previous);
                next.offset(size + dp(6), 0);
                if (next.right > getWidth()) {
                    next.offset(getWidth() - next.right, size + dp(6));
                }
            }
            constrainSelection(next);

            RectF[] updated = new RectF[selections.length + 1];
            for (int i = 0; i < selections.length; i++) {
                updated[i] = selections[i];
            }
            updated[selections.length] = next;
            selections = updated;
            invalidate();
            return true;
        }

        boolean removeLastSelection() {
            if (selections.length == 0) {
                return false;
            }
            RectF[] updated = new RectF[selections.length - 1];
            for (int i = 0; i < updated.length; i++) {
                updated[i] = selections[i];
            }
            selections = updated;
            activeHandle = HANDLE_NONE;
            activeIndex = -1;
            invalidate();
            return true;
        }

        int getSelectionCount() {
            return selections.length;
        }

        RectF[] getSelections() {
            if (selections.length == 0) {
                return null;
            }
            for (RectF selection : selections) {
                if (selection == null || selection.isEmpty()) {
                    return null;
                }
            }
            RectF[] copy = new RectF[selections.length];
            for (int i = 0; i < selections.length; i++) {
                copy[i] = new RectF(selections[i]);
            }
            return copy;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            for (int i = 0; i < selections.length; i++) {
                RectF selection = selections[i];
                if (selection == null || selection.isEmpty()) {
                    continue;
                }
                canvas.drawRect(selection, fillPaint);
                boolean editable = isEditableSelection(i);
                canvas.drawRect(selection, editable ? strokePaint : lockedStrokePaint);
                if (editable) {
                    float radius = dp(7);
                    canvas.drawCircle(selection.left, selection.top, radius, handlePaint);
                    canvas.drawCircle(selection.right, selection.top, radius, handlePaint);
                    canvas.drawCircle(selection.left, selection.bottom, radius, handlePaint);
                    canvas.drawCircle(selection.right, selection.bottom, radius, handlePaint);
                }
                float textY = selection.centerY() - (numberPaint.descent() + numberPaint.ascent()) / 2f;
                canvas.drawText(String.valueOf(i + 1), selection.centerX(), textY, numberPaint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float x = event.getX();
            float y = event.getY();
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                activeIndex = hitIndex(x, y);
                if (activeIndex < 0) {
                    return true;
                }
                activeHandle = hitHandle(selections[activeIndex], x, y);
                lastX = x;
                lastY = y;
                return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                if (activeIndex < 0) {
                    return true;
                }
                RectF selection = selections[activeIndex];
                float dx = x - lastX;
                float dy = y - lastY;
                if (activeHandle == HANDLE_MOVE) {
                    selection.offset(dx, dy);
                } else {
                    if ((activeHandle & HANDLE_LEFT) != 0) {
                        selection.left += dx;
                    }
                    if ((activeHandle & HANDLE_TOP) != 0) {
                        selection.top += dy;
                    }
                    if ((activeHandle & HANDLE_RIGHT) != 0) {
                        selection.right += dx;
                    }
                    if ((activeHandle & HANDLE_BOTTOM) != 0) {
                        selection.bottom += dy;
                    }
                }
                normalizeSelection(selection);
                constrainSelection(selection);
                lastX = x;
                lastY = y;
                invalidate();
                return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                activeHandle = HANDLE_NONE;
                activeIndex = -1;
                return true;
            }
            return true;
        }

        private int hitIndex(float x, float y) {
            int editableIndex = selections.length - 1;
            if (editableIndex < 0) {
                return -1;
            }
            RectF selection = selections[editableIndex];
            if (selection == null) {
                return -1;
            }
            float touchSlop = dp(18);
            RectF hitRect = new RectF(selection);
            hitRect.inset(-touchSlop, -touchSlop);
            if (hitRect.contains(x, y)) {
                return editableIndex;
            }
            return -1;
        }

        private boolean isEditableSelection(int index) {
            return index == selections.length - 1;
        }

        private int hitHandle(RectF selection, float x, float y) {
            float handleSize = dp(28);
            int horizontal = HANDLE_NONE;
            int vertical = HANDLE_NONE;
            if (Math.abs(x - selection.left) <= handleSize) {
                horizontal = HANDLE_LEFT;
            } else if (Math.abs(x - selection.right) <= handleSize) {
                horizontal = HANDLE_RIGHT;
            }
            if (Math.abs(y - selection.top) <= handleSize) {
                vertical = HANDLE_TOP;
            } else if (Math.abs(y - selection.bottom) <= handleSize) {
                vertical = HANDLE_BOTTOM;
            }
            if (horizontal != HANDLE_NONE || vertical != HANDLE_NONE) {
                return horizontal | vertical;
            }
            return selection.contains(x, y) ? HANDLE_MOVE : HANDLE_MOVE;
        }

        private void normalizeSelection(RectF selection) {
            if (selection.left > selection.right) {
                float tmp = selection.left;
                selection.left = selection.right;
                selection.right = tmp;
            }
            if (selection.top > selection.bottom) {
                float tmp = selection.top;
                selection.top = selection.bottom;
                selection.bottom = tmp;
            }
        }

        private void constrainSelection(RectF selection) {
            if (selection.left < 0) {
                selection.offset(-selection.left, 0);
            }
            if (selection.top < 0) {
                selection.offset(0, -selection.top);
            }
            if (selection.right > getWidth()) {
                selection.offset(getWidth() - selection.right, 0);
            }
            if (selection.bottom > getHeight()) {
                selection.offset(0, getHeight() - selection.bottom);
            }
        }
    }

    private class MeterGuideView extends View {
        private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint numberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF guideRect = new RectF();
        private final RectF trackedRect = new RectF();
        private RectF[] calibratedDigitRects;
        private boolean hasTrackedRect;

        MeterGuideView(Context context) {
            super(context);
            setWillNotDraw(false);
            dimPaint.setColor(Color.argb(92, 0, 0, 0));
            borderPaint.setColor(Color.argb(210, 255, 255, 255));
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(dp(2));
            cornerPaint.setColor(COLOR_PRIMARY);
            cornerPaint.setStyle(Paint.Style.STROKE);
            cornerPaint.setStrokeWidth(dp(5));
            cornerPaint.setStrokeCap(Paint.Cap.ROUND);
            labelPaint.setColor(Color.WHITE);
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setTextSize(dp(14));
            labelPaint.setFakeBoldText(true);
            numberPaint.setColor(Color.WHITE);
            numberPaint.setTextAlign(Paint.Align.CENTER);
            numberPaint.setTextSize(dp(12));
            numberPaint.setFakeBoldText(true);
        }

        void setTrackedRect(RectF rect) {
            trackedRect.set(rect);
            hasTrackedRect = true;
            invalidate();
        }

        void clearTrackedRect() {
            hasTrackedRect = false;
            invalidate();
        }

        void setCalibratedDigitRects(RectF[] rects) {
            calibratedDigitRects = rects == null ? null : copyCrops(rects);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);

            float width = getWidth();
            float height = getHeight();
            if (width <= 0 || height <= 0) {
                return;
            }

            if (calibratedDigitRects != null) {
                guideRect.set(
                        calibratedDigitRects[0].left * width,
                        calibratedDigitRects[0].top * height,
                        calibratedDigitRects[0].right * width,
                        calibratedDigitRects[0].bottom * height
                );
                for (int i = 1; i < calibratedDigitRects.length; i++) {
                    guideRect.union(
                            calibratedDigitRects[i].left * width,
                            calibratedDigitRects[i].top * height,
                            calibratedDigitRects[i].right * width,
                            calibratedDigitRects[i].bottom * height
                    );
                }
                guideRect.inset(-dp(10), -dp(10));
                guideRect.intersect(dp(12), dp(48), width - dp(12), height - dp(96));
            } else if (hasTrackedRect) {
                guideRect.set(trackedRect);
                guideRect.intersect(dp(12), dp(48), width - dp(12), height - dp(96));
            } else {
                float guideWidth = Math.min(width - dp(48), dp(340));
                float guideHeight = guideWidth * 0.36f;
                float left = (width - guideWidth) / 2f;
                float top = height * 0.38f - guideHeight / 2f;
                guideRect.set(left, top, left + guideWidth, top + guideHeight);
            }

            canvas.drawRect(0, 0, width, guideRect.top, dimPaint);
            canvas.drawRect(0, guideRect.bottom, width, height, dimPaint);
            canvas.drawRect(0, guideRect.top, guideRect.left, guideRect.bottom, dimPaint);
            canvas.drawRect(guideRect.right, guideRect.top, width, guideRect.bottom, dimPaint);

            float radius = dp(8);
            canvas.drawRoundRect(guideRect, radius, radius, borderPaint);
            drawCorners(canvas, dp(32));
            if (calibratedDigitRects != null) {
                for (int i = 0; i < calibratedDigitRects.length; i++) {
                    RectF digit = new RectF(
                            calibratedDigitRects[i].left * width,
                            calibratedDigitRects[i].top * height,
                            calibratedDigitRects[i].right * width,
                            calibratedDigitRects[i].bottom * height
                    );
                    canvas.drawRect(digit, borderPaint);
                    float textY = digit.centerY() - (numberPaint.descent() + numberPaint.ascent()) / 2f;
                    canvas.drawText(String.valueOf(i + 1), digit.centerX(), textY, numberPaint);
                }
            }
            String label = calibratedDigitRects != null
                    ? "Align saved digit guides"
                    : hasTrackedRect ? "Meter numbers detected" : "Align meter numbers here";
            canvas.drawText(label, width / 2f, Math.max(dp(32), guideRect.top - dp(14)), labelPaint);
        }

        private void drawCorners(Canvas canvas, float length) {
            float left = guideRect.left;
            float top = guideRect.top;
            float right = guideRect.right;
            float bottom = guideRect.bottom;

            canvas.drawLine(left, top, left + length, top, cornerPaint);
            canvas.drawLine(left, top, left, top + length, cornerPaint);
            canvas.drawLine(right, top, right - length, top, cornerPaint);
            canvas.drawLine(right, top, right, top + length, cornerPaint);
            canvas.drawLine(left, bottom, left + length, bottom, cornerPaint);
            canvas.drawLine(left, bottom, left, bottom - length, cornerPaint);
            canvas.drawLine(right, bottom, right - length, bottom, cornerPaint);
            canvas.drawLine(right, bottom, right, bottom - length, cornerPaint);
        }
    }
}
