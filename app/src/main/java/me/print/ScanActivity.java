package me.print;

import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import me.print.ui.AppDialog;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterInfo;
import me.print.net.EsclClient;
import me.print.net.LocalPrefs;
import me.print.net.PrinterWifiHelper;
import me.print.print.PrintHelper;
import me.print.ui.CropOverlayView;

public class ScanActivity extends AppCompatActivity {
    private PrinterInfo printer;
    private LocalPrefs.ScanSettings scanSettings;

    private TextView txtScanPrompt, txtScanStatus, txtScanPrinterBadge;
    private View layoutScanProgress, layoutCropBar, layoutScanPagesBar;
    private LinearLayout layoutScanThumbs;
    private ProgressBar scanProgressBar;
    private ImageView imgScanned;
    private CropOverlayView cropOverlay;
    private ImageButton btnSaveScan, btnShareScan, btnPrintScan, btnRotateScan, btnCropScan, btnAdjustScan;
    private Button btnStartScan;

    private File lastScanFile; // Raw PDF if scanner returned native PDF directly
    private final List<File> scannedPageFiles = new ArrayList<>(); // Disk-backed JPEGs for multi-page editing
    private final List<Bitmap> pageThumbs = new ArrayList<>();
    private int activePageIdx = 0;
    private Bitmap lastScanBitmap;
    private String lastScanMime = "image/jpeg";
    private boolean pendingAutoScan = false;
    private boolean cropping = false;
    private final java.util.concurrent.atomic.AtomicBoolean scanCancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicReference<java.net.HttpURLConnection> activeScanConn = new java.util.concurrent.atomic.AtomicReference<>(null);
    private TextView btnCancelScan;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService scanCancelExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<Intent> scanSettingsLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                printer = LocalPrefs.loadPrinter(this);
                scanSettings = LocalPrefs.loadScanSettings(this, printer != null ? printer.getUniqueKey() : "");
                updateScanPrinterBadge();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_scan);

        printer = (PrinterInfo) getIntent().getSerializableExtra("printer");
        if (printer == null) printer = LocalPrefs.loadPrinter(this);
        scanSettings = LocalPrefs.loadScanSettings(this, printer != null ? printer.getUniqueKey() : "");
        cleanupOldCacheExports();

        txtScanPrompt = findViewById(R.id.txtScanPrompt);
        txtScanStatus = findViewById(R.id.txtScanStatus);
        txtScanPrinterBadge = findViewById(R.id.txtScanPrinterBadge);
        layoutScanProgress = findViewById(R.id.layoutScanProgress);
        layoutCropBar = findViewById(R.id.layoutCropBar);
        layoutScanPagesBar = findViewById(R.id.layoutScanPagesBar);
        layoutScanThumbs = findViewById(R.id.layoutScanThumbs);
        scanProgressBar = findViewById(R.id.scanProgressBar);
        imgScanned = findViewById(R.id.imgScanned);
        cropOverlay = findViewById(R.id.cropOverlay);
        btnSaveScan = findViewById(R.id.btnSaveScan);
        btnShareScan = findViewById(R.id.btnShareScan);
        btnPrintScan = findViewById(R.id.btnPrintScan);
        btnRotateScan = findViewById(R.id.btnRotateScan);
        btnCropScan = findViewById(R.id.btnCropScan);
        btnAdjustScan = findViewById(R.id.btnAdjustScan);
        btnStartScan = findViewById(R.id.btnStartScan);
        btnCancelScan = findViewById(R.id.btnCancelScan);

        updateScanPrinterBadge();
        txtScanPrinterBadge.setOnClickListener(v ->
                me.print.ui.PrinterPickerDialog.show(this, printer, "Scanner", false, picked -> {
                    printer = picked;
                    LocalPrefs.savePrinter(this, picked);
                    updateScanPrinterBadge();
                    if (picked.wifiSsid != null && !picked.wifiSsid.trim().isEmpty()) {
                        PrinterWifiHelper.connect(this, picked.wifiSsid, picked.wifiPassword,
                                new PrinterWifiHelper.Callback() {
                                    @Override public void onConnected() {
                                        if (!isFinishing()) {
                                            Toast.makeText(ScanActivity.this,
                                                    "Connected to " + picked.getDisplayModel(),
                                                    Toast.LENGTH_SHORT).show();
                                            probeSelectedScanner(picked);
                                        }
                                    }
                                    @Override public void onUnavailable(String reason) {
                                        if (!isFinishing()) {
                                            Toast.makeText(ScanActivity.this, reason, Toast.LENGTH_LONG).show();
                                        }
                                    }
                                });
                    } else {
                        PrinterWifiHelper.releaseIfNotSameNetwork(this, picked);
                        probeSelectedScanner(picked);
                    }
                }));

        findViewById(R.id.btnScanBack).setOnClickListener(v -> confirmExitIfUnsaved());
        findViewById(R.id.btnScanSettings).setOnClickListener(v ->
                scanSettingsLauncher.launch(new Intent(this, ScanSettingsActivity.class)));

        btnStartScan.setOnClickListener(v -> startScan(false));
        btnCancelScan.setOnClickListener(v -> {
            if (!scanCancelled.compareAndSet(false, true)) return;
            btnCancelScan.setEnabled(false);
            txtScanStatus.setText("Cancelling scan...");
            scanCancelExecutor.execute(() -> EsclClient.abortConnection(activeScanConn));
        });
        btnSaveScan.setOnClickListener(v -> showSaveDialog());
        btnShareScan.setOnClickListener(v -> shareLastScan());
        btnPrintScan.setOnClickListener(v -> printLastScan());
        btnRotateScan.setOnClickListener(v -> rotateActivePage());
        btnCropScan.setOnClickListener(v -> enterCropMode());
        btnAdjustScan.setOnClickListener(v -> showAdjustDialog());

        findViewById(R.id.btnCropCancel).setOnClickListener(v -> exitCropMode());
        findViewById(R.id.btnCropApply).setOnClickListener(v -> applyCrop());

        findViewById(R.id.btnScanAddPage).setOnClickListener(v -> startScan(true));
        findViewById(R.id.btnScanPageLeft).setOnClickListener(v -> moveActivePage(-1));
        findViewById(R.id.btnScanPageRight).setOnClickListener(v -> moveActivePage(1));
        findViewById(R.id.btnScanPageDelete).setOnClickListener(v -> deleteActivePage());

        me.print.ui.UiTooltips.set(findViewById(R.id.btnScanAddPage), "Scan and add another page");
        me.print.ui.UiTooltips.set(btnCancelScan, "Cancel active scan");

        me.print.ui.UiTooltips.set(findViewById(R.id.btnScanBack), "Back");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnScanSettings), "Scan settings & scanner selection");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnCropCancel), "Cancel crop");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnCropApply), "Apply crop");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnScanPageLeft), "Move page left");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnScanPageRight), "Move page right");
        me.print.ui.UiTooltips.set(findViewById(R.id.btnScanPageDelete), "Delete this scanned page");
        me.print.ui.UiTooltips.set(btnSaveScan, "Save scan (PDF or JPEG)");
        me.print.ui.UiTooltips.set(btnShareScan, "Share scan");
        me.print.ui.UiTooltips.set(btnPrintScan, "Print this scan");
        me.print.ui.UiTooltips.set(btnRotateScan, "Rotate page 90°");
        me.print.ui.UiTooltips.set(btnCropScan, "Crop scanned page");
        me.print.ui.UiTooltips.set(btnAdjustScan, "Adjust brightness, contrast & enhance");
        me.print.ui.UiTooltips.set(btnStartScan, "Start scanning");
    }

    private void updateScanPrinterBadge() {
        if (txtScanPrinterBadge == null) return;
        if (printer == null) {
            txtScanPrinterBadge.setText("Select Scanner ›");
        } else {
            String shortName = printer.getDisplayModel()
                    .replace("EPSON ", "")
                    .replace(" Series", "")
                    .trim();
            txtScanPrinterBadge.setText(shortName + " ›");
        }
    }

    private boolean isEditableImageMode() {
        return !scannedPageFiles.isEmpty() && activePageIdx >= 0 && activePageIdx < scannedPageFiles.size();
    }

    private void setActionIconsEnabled(boolean enabled) {
        float alpha = enabled ? 1.0f : 0.3f;
        btnSaveScan.setEnabled(enabled);
        btnSaveScan.setAlpha(alpha);
        btnShareScan.setEnabled(enabled);
        btnShareScan.setAlpha(alpha);
        btnPrintScan.setEnabled(enabled);
        btnPrintScan.setAlpha(alpha);
        boolean canEdit = enabled && isEditableImageMode() && lastScanBitmap != null;
        btnRotateScan.setEnabled(canEdit);
        btnRotateScan.setAlpha(canEdit ? 1.0f : 0.3f);
        btnCropScan.setEnabled(canEdit);
        btnCropScan.setAlpha(canEdit ? 1.0f : 0.3f);
        btnAdjustScan.setEnabled(canEdit);
        btnAdjustScan.setAlpha(canEdit ? 1.0f : 0.3f);
    }

    private void clearPageFiles() {
        for (Bitmap b : pageThumbs) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
        pageThumbs.clear();
        for (File f : scannedPageFiles) {
            try { if (f != null && f.exists()) f.delete(); } catch (Exception ignored) {}
        }
        scannedPageFiles.clear();
        activePageIdx = 0;
        layoutScanPagesBar.setVisibility(View.GONE);
    }

    private Bitmap makeThumb(Bitmap src) {
        if (src == null) return null;
        int max = 140;
        float sc = Math.min((float) max / src.getWidth(), (float) max / src.getHeight());
        return Bitmap.createScaledBitmap(src,
                Math.max(1, Math.round(src.getWidth() * sc)),
                Math.max(1, Math.round(src.getHeight() * sc)), true);
    }

    private void renderPageStrip() {
        if (scannedPageFiles.isEmpty()) {
            layoutScanPagesBar.setVisibility(View.GONE);
            return;
        }
        layoutScanPagesBar.setVisibility(View.VISIBLE);
        boolean multi = scannedPageFiles.size() > 1;
        findViewById(R.id.btnScanPageLeft).setVisibility(multi ? View.VISIBLE : View.GONE);
        findViewById(R.id.btnScanPageRight).setVisibility(multi ? View.VISIBLE : View.GONE);
        layoutScanThumbs.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        int w = (int) (54 * d);
        int h = (int) (56 * d);
        int m = (int) (4 * d);
        for (int i = 0; i < scannedPageFiles.size(); i++) {
            final int idx = i;
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (i < pageThumbs.size() && pageThumbs.get(i) != null) {
                iv.setImageBitmap(pageThumbs.get(i));
            }
            iv.setPadding(m / 2, m / 2, m / 2, m / 2);
            iv.setBackgroundColor(i == activePageIdx ? Color.parseColor("#4D79FF") : Color.parseColor("#555555"));
            iv.setOnClickListener(v -> {
                if (activePageIdx == idx) return;
                exitCropMode();
                activePageIdx = idx;
                loadActivePagePreview();
                renderPageStrip();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
            lp.setMargins(0, 0, m * 2, 0);
            layoutScanThumbs.addView(iv, lp);
        }
    }

    private void loadActivePagePreview() {
        if (!isEditableImageMode()) return;
        File f = scannedPageFiles.get(activePageIdx);
        executor.execute(() -> {
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
            mainHandler.post(() -> {
                if (isFinishing() || bmp == null) return;
                lastScanBitmap = bmp;
                txtScanPrompt.setVisibility(View.GONE);
                imgScanned.setVisibility(View.VISIBLE);
                imgScanned.setImageBitmap(bmp);
                setActionIconsEnabled(true);
            });
        });
    }

    private void moveActivePage(int delta) {
        if (scannedPageFiles.size() <= 1) return;
        exitCropMode();
        int target = activePageIdx + delta;
        if (target < 0 || target >= scannedPageFiles.size()) return;
        Collections.swap(scannedPageFiles, activePageIdx, target);
        if (activePageIdx < pageThumbs.size() && target < pageThumbs.size()) {
            Collections.swap(pageThumbs, activePageIdx, target);
        }
        activePageIdx = target;
        renderPageStrip();
    }

    private void cleanupOldCacheExports() {
        executor.execute(() -> {
            try {
                File dir = new File(getCacheDir(), "scans");
                if (!dir.exists()) return;
                long cutoff = System.currentTimeMillis() - (60L * 60L * 1000L);
                File[] files = dir.listFiles();
                if (files == null) return;
                for (File f : files) {
                    if (f != null && f.isFile() && f.lastModified() < cutoff) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    private void probeSelectedScanner(PrinterInfo target) {
        if (target == null) return;
        executor.execute(() -> {
            EsclClient.ScanCapabilities caps = EsclClient.getCapabilities(target);
            if (caps.available) {
                target.esclPort = caps.workingPort;
                target.esclUseTls = caps.workingTls;
                LocalPrefs.updatePrinterMetadata(this, target);
            } else {
                mainHandler.post(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, "Scanner check: " + (caps.error != null ? caps.error : "not reachable"),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void confirmExitIfUnsaved() {
        if (!scannedPageFiles.isEmpty() || (lastScanFile != null && lastScanFile.exists())) {
            AppDialog.confirm(this, "Discard Scan?",
                    "Leaving now will discard your unsaved scanned pages.",
                    "Stay", "Discard", this::finish);
        } else {
            finish();
        }
    }

    @Override
    public void onBackPressed() {
        confirmExitIfUnsaved();
    }

    private void deleteActivePage() {
        if (scannedPageFiles.isEmpty()) return;
        AppDialog.confirm(this, "Delete Page?",
                "Remove page " + (activePageIdx + 1) + " from this scan?",
                "Cancel", "Delete", this::deleteActivePageConfirmed);
    }

    private void deleteActivePageConfirmed() {
        if (scannedPageFiles.isEmpty()) return;
        exitCropMode();
        if (scannedPageFiles.size() == 1) {
            clearPageFiles();
            lastScanFile = null;
            lastScanBitmap = null;
            lastScanMime = "image/jpeg";
            imgScanned.setImageDrawable(null);
            imgScanned.setVisibility(View.GONE);
            txtScanPrompt.setVisibility(View.VISIBLE);
            setActionIconsEnabled(false);
            return;
        }
        File removed = scannedPageFiles.remove(activePageIdx);
        try { if (removed != null && removed.exists()) removed.delete(); } catch (Exception ignored) {}
        if (activePageIdx < pageThumbs.size()) {
            Bitmap t = pageThumbs.remove(activePageIdx);
            if (t != null && !t.isRecycled()) t.recycle();
        }
        if (activePageIdx >= scannedPageFiles.size()) activePageIdx = scannedPageFiles.size() - 1;
        if (scannedPageFiles.size() == 1 && scanSettings.formatIdx == 0) {
            lastScanMime = "image/jpeg";
        }
        lastScanBitmap = null;
        setActionIconsEnabled(false);
        loadActivePagePreview();
        renderPageStrip();
    }

    private void updateActivePageBitmap(Bitmap updated) {
        if (!isEditableImageMode() || updated == null) return;
        final File target = scannedPageFiles.get(activePageIdx);
        final int idx = activePageIdx;
        executor.execute(() -> {
            try {
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    updated.compress(Bitmap.CompressFormat.JPEG, 92, fos);
                }
                Bitmap newThumb = makeThumb(updated);
                mainHandler.post(() -> {
                    if (isFinishing()) return;
                    lastScanBitmap = updated;
                    if (idx < pageThumbs.size()) {
                        Bitmap old = pageThumbs.set(idx, newThumb);
                        if (old != null && !old.isRecycled()) old.recycle();
                    }
                    imgScanned.setImageBitmap(updated);
                    renderPageStrip();
                    setActionIconsEnabled(true);
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Edit failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void rotateActivePage() {
        if (!isEditableImageMode() || lastScanBitmap == null) return;
        btnRotateScan.setEnabled(false);
        Bitmap src = lastScanBitmap;
        executor.execute(() -> {
            Matrix m = new Matrix();
            m.postRotate(90f);
            Bitmap rotated = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            mainHandler.post(() -> updateActivePageBitmap(rotated));
        });
    }

    private RectF computeDisplayedImageRect() {
        if (lastScanBitmap == null || imgScanned.getWidth() <= 0 || imgScanned.getHeight() <= 0) {
            return new RectF(0, 0, imgScanned.getWidth(), imgScanned.getHeight());
        }
        int padL = imgScanned.getPaddingLeft();
        int padT = imgScanned.getPaddingTop();
        float availW = imgScanned.getWidth() - padL - imgScanned.getPaddingRight();
        float availH = imgScanned.getHeight() - padT - imgScanned.getPaddingBottom();
        float sc = Math.min(availW / lastScanBitmap.getWidth(), availH / lastScanBitmap.getHeight());
        float dw = lastScanBitmap.getWidth() * sc;
        float dh = lastScanBitmap.getHeight() * sc;
        float left = padL + (availW - dw) / 2f;
        float top = padT + (availH - dh) / 2f;
        return new RectF(left, top, left + dw, top + dh);
    }

    private void enterCropMode() {
        if (!isEditableImageMode() || lastScanBitmap == null) return;
        cropping = true;
        cropOverlay.setImageBounds(computeDisplayedImageRect());
        cropOverlay.setVisibility(View.VISIBLE);
        layoutCropBar.setVisibility(View.VISIBLE);
    }

    private void exitCropMode() {
        cropping = false;
        if (cropOverlay != null) cropOverlay.setVisibility(View.GONE);
        if (layoutCropBar != null) layoutCropBar.setVisibility(View.GONE);
    }

    private void applyCrop() {
        if (!cropping || lastScanBitmap == null) return;
        RectF norm = cropOverlay.getNormalizedCropRect();
        exitCropMode();
        Bitmap src = lastScanBitmap;
        int x = Math.max(0, Math.min(src.getWidth() - 1, Math.round(norm.left * src.getWidth())));
        int y = Math.max(0, Math.min(src.getHeight() - 1, Math.round(norm.top * src.getHeight())));
        int w = Math.max(1, Math.min(src.getWidth() - x, Math.round(norm.width() * src.getWidth())));
        int h = Math.max(1, Math.min(src.getHeight() - y, Math.round(norm.height() * src.getHeight())));
        Bitmap cropped = Bitmap.createBitmap(src, x, y, w, h);
        updateActivePageBitmap(cropped);
    }

    private void showAdjustDialog() {
        if (!isEditableImageMode() || lastScanBitmap == null) return;
        exitCropMode();
        final Bitmap original = lastScanBitmap;
        float d = getResources().getDisplayMetrics().density;

        android.app.Dialog sheet = new android.app.Dialog(this);
        sheet.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadii(new float[]{14 * d, 14 * d, 14 * d, 14 * d, 0, 0, 0, 0});
        bg.setStroke((int) Math.max(1f, d), Color.parseColor("#CBD5E1"));
        panel.setBackground(bg);
        int pad = (int) (18 * d);
        panel.setPadding(pad, (int) (12 * d), pad, (int) (12 * d));

        TextView lblBright = new TextView(this);
        lblBright.setText("Brightness: 0");
        lblBright.setTextColor(Color.parseColor("#111827"));
        panel.addView(lblBright);

        SeekBar sbBright = new SeekBar(this);
        sbBright.setMax(200);
        sbBright.setProgress(100);
        panel.addView(sbBright);

        TextView lblContrast = new TextView(this);
        lblContrast.setText("Contrast: 1.00x");
        lblContrast.setTextColor(Color.parseColor("#111827"));
        lblContrast.setPadding(0, (int) (6 * d), 0, 0);
        panel.addView(lblContrast);

        SeekBar sbContrast = new SeekBar(this);
        sbContrast.setMax(150);
        sbContrast.setProgress(50);
        panel.addView(sbContrast);

        TextView lblGamma = new TextView(this);
        lblGamma.setText("Gamma: 1.00");
        lblGamma.setTextColor(Color.parseColor("#111827"));
        lblGamma.setPadding(0, (int) (6 * d), 0, 0);
        panel.addView(lblGamma);

        SeekBar sbGamma = new SeekBar(this);
        sbGamma.setMax(150); // 0.50 .. 2.00
        sbGamma.setProgress(50);
        panel.addView(sbGamma);

        CheckBox chkAuto = new CheckBox(this);
        chkAuto.setText("Auto Enhance");
        panel.addView(chkAuto);

        Runnable previewUpdate = () -> {
            float bright = sbBright.getProgress() - 100f;
            float contrast = 0.5f + (sbContrast.getProgress() / 100f);
            float gamma = 0.5f + (sbGamma.getProgress() / 100f);
            boolean auto = chkAuto.isChecked();
            lblBright.setText("Brightness: " + Math.round(bright));
            lblContrast.setText(String.format(Locale.US, "Contrast: %.2fx", contrast));
            lblGamma.setText(String.format(Locale.US, "Gamma: %.2f", gamma));
            imgScanned.setColorFilter(buildColorMatrixFilter(bright, contrast, gamma, auto));
        };

        SeekBar.OnSeekBarChangeListener listener = new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) { previewUpdate.run(); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        };
        sbBright.setOnSeekBarChangeListener(listener);
        sbContrast.setOnSeekBarChangeListener(listener);
        sbGamma.setOnSeekBarChangeListener(listener);
        chkAuto.setOnCheckedChangeListener((b, c) -> previewUpdate.run());

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, (int) (8 * d), 0, 0);

        TextView btnReset = new TextView(this);
        btnReset.setText("RESET");
        btnReset.setTextColor(Color.parseColor("#5F6B7A"));
        btnReset.setTypeface(null, android.graphics.Typeface.BOLD);
        btnReset.setPadding((int) (8 * d), (int) (8 * d), (int) (12 * d), (int) (8 * d));
        btnReset.setOnClickListener(v -> {
            sbBright.setProgress(100);
            sbContrast.setProgress(50);
            sbGamma.setProgress(50);
            chkAuto.setChecked(false);
            previewUpdate.run();
        });
        btnRow.addView(btnReset);

        View sp = new View(this);
        btnRow.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView btnCancel = new TextView(this);
        btnCancel.setText("CANCEL");
        btnCancel.setTextColor(Color.parseColor("#111827"));
        btnCancel.setTypeface(null, android.graphics.Typeface.BOLD);
        btnCancel.setPadding((int) (12 * d), (int) (8 * d), (int) (12 * d), (int) (8 * d));
        btnCancel.setOnClickListener(v -> {
            imgScanned.clearColorFilter();
            sheet.dismiss();
        });
        btnRow.addView(btnCancel);

        TextView btnApply = new TextView(this);
        btnApply.setText("APPLY");
        btnApply.setTextColor(Color.parseColor("#002B80"));
        btnApply.setTypeface(null, android.graphics.Typeface.BOLD);
        btnApply.setPadding((int) (14 * d), (int) (8 * d), (int) (8 * d), (int) (8 * d));
        btnApply.setOnClickListener(v -> {
            float bright = sbBright.getProgress() - 100f;
            float contrast = 0.5f + (sbContrast.getProgress() / 100f);
            float gamma = 0.5f + (sbGamma.getProgress() / 100f);
            boolean auto = chkAuto.isChecked();
            imgScanned.clearColorFilter();
            sheet.dismiss();
            executor.execute(() -> {
                Bitmap adjusted = Bitmap.createBitmap(
                        original.getWidth(), original.getHeight(), Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(adjusted);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColorFilter(buildColorMatrixFilter(bright, contrast, gamma, auto));
                c.drawBitmap(original, 0, 0, p);
                if (Math.abs(gamma - 1.0f) > 0.02f) {
                    applyGammaInPlace(adjusted, gamma);
                }
                mainHandler.post(() -> updateActivePageBitmap(adjusted));
            });
        });
        btnRow.addView(btnApply);
        panel.addView(btnRow);

        sheet.setContentView(panel);
        sheet.setOnCancelListener(dlg -> imgScanned.clearColorFilter());
        android.view.Window w = sheet.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setGravity(android.view.Gravity.BOTTOM);
            w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setDimAmount(0f); // Keep live scan preview completely bright & unobstructed
        }
        sheet.show();
    }

    private static ColorMatrixColorFilter buildColorMatrixFilter(float brightness, float contrast,
                                                                   float gamma, boolean autoEnhance) {
        float c = autoEnhance ? Math.max(contrast, 1.25f) : contrast;
        float b = autoEnhance ? (brightness + 12f) : brightness;
        // Approximate gamma visually in live preview via gentle exposure offset
        b += (gamma - 1.0f) * 35f;
        float t = (-0.5f * c + 0.5f) * 255f + b;
        ColorMatrix cm = new ColorMatrix(new float[]{
                c, 0, 0, 0, t,
                0, c, 0, 0, t,
                0, 0, c, 0, t,
                0, 0, 0, 1, 0
        });
        return new ColorMatrixColorFilter(cm);
    }

    private static void applyGammaInPlace(Bitmap bmp, float gamma) {
        if (bmp == null || !bmp.isMutable()) return;
        float inv = 1.0f / Math.max(0.25f, gamma);
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) {
            lut[i] = Math.max(0, Math.min(255, Math.round((float) Math.pow(i / 255.0, inv) * 255.0f)));
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int px = row[x];
                int r = lut[(px >> 16) & 0xFF];
                int g = lut[(px >> 8) & 0xFF];
                int b = lut[px & 0xFF];
                row[x] = (px & 0xFF000000) | (r << 16) | (g << 8) | b;
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1);
        }
    }

    private void startScan() {
        startScan(false);
    }

    private void startScan(boolean append) {
        printer = LocalPrefs.loadPrinter(this);
        if (printer == null) {
            Toast.makeText(this, "Please select a scanner first", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!PrinterWifiHelper.isWifiConnected(this)) {
            pendingAutoScan = true;
            PrinterWifiHelper.showConnectToPrinterDialog(this, printer, () -> pendingAutoScan = false);
            return;
        }

        exitCropMode();
        scanCancelled.set(false);
        activeScanConn.set(null);
        btnStartScan.setEnabled(false);
        btnCancelScan.setEnabled(true);
        setActionIconsEnabled(false);
        layoutScanProgress.setVisibility(View.VISIBLE);
        scanProgressBar.setProgress(5);
        txtScanStatus.setText("5% · Connecting to " + printer.getDisplayModel() + "...");

        EsclClient.ScanOptions opts = new EsclClient.ScanOptions();
        opts.inputSource = scanSettings.sourceIdx == 1 ? "Feeder" : "Platen";
        opts.isA4 = scanSettings.sizeIdx == 0;
        switch (scanSettings.sizeIdx) {
            case 1: opts.regionWidthPx = 2550; opts.regionHeightPx = 3300; break; // Letter
            case 2: opts.regionWidthPx = 2550; opts.regionHeightPx = 4200; break; // Legal
            case 3: opts.regionWidthPx = 1748; opts.regionHeightPx = 2480; break; // A5
            case 4: opts.regionWidthPx = 1200; opts.regionHeightPx = 1800; break; // 4x6
            case 5: opts.regionWidthPx = -1; opts.regionHeightPx = -1; break;     // Auto / Max Area
            default: opts.regionWidthPx = 2480; opts.regionHeightPx = 3507; break; // A4
        }
        opts.colorMode = scanSettings.colorIdx == 1 ? "Grayscale8"
                : (scanSettings.colorIdx == 2 ? "BlackAndWhite1" : "RGB24");
        switch (scanSettings.dpiIdx) {
            case 1: opts.resolutionDpi = 300; break;
            case 2: opts.resolutionDpi = 600; break;
            case 3: opts.resolutionDpi = 100; break;
            case 4: opts.resolutionDpi = 200; break;
            case 5: opts.resolutionDpi = 75; break;
            default: opts.resolutionDpi = 150; break;
        }
        opts.duplex = scanSettings.sourceIdx == 1 && scanSettings.duplex;
        boolean asPdf = scanSettings.formatIdx == 1;
        // Request image/jpeg so multi-page editing (rotate/crop/adjust/append/reorder) always works;
        // PDF export happens seamlessly on Save/Share/Print. (If scanner only returns PDF, all pages are rasterized.)
        opts.format = "image/jpeg";

        executor.execute(() -> {
            try {
                List<byte[]> pages = EsclClient.scanAllPages(printer, opts, (pct, stage) ->
                        mainHandler.post(() -> {
                            if (scanCancelled.get()) return;
                            scanProgressBar.setProgress(pct);
                            txtScanStatus.setText(pct + "% · " + stage);
                        }), scanCancelled, activeScanConn);
                LocalPrefs.updatePrinterMetadata(this, printer);

                File dir = new File(getCacheDir(), "scans");
                if (!dir.exists()) dir.mkdirs();
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());

                // Convert all returned pages (JPEG or native PDF, including multi-page ADF PDFs)
                // into disk-backed JPEGs so zero pages are ever silently dropped and editing works consistently.
                List<File> savedFiles = new ArrayList<>();
                List<Bitmap> thumbs = new ArrayList<>();
                int outPageNum = 0;
                for (int i = 0; i < pages.size(); i++) {
                    byte[] raw = pages.get(i);
                    boolean isPdfBytes = raw.length >= 4
                            && raw[0] == 0x25 && raw[1] == 0x50
                            && raw[2] == 0x44 && raw[3] == 0x46;
                    if (isPdfBytes) {
                        File tmpPdf = new File(dir, "scan_tmp_" + ts + "_" + i + ".pdf");
                        try (FileOutputStream fos = new FileOutputStream(tmpPdf)) {
                            fos.write(raw);
                        }
                        try {
                            ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmpPdf, ParcelFileDescriptor.MODE_READ_ONLY);
                            PdfRenderer renderer = new PdfRenderer(pfd);
                            for (int pIdx = 0; pIdx < renderer.getPageCount(); pIdx++) {
                                PdfRenderer.Page pg = renderer.openPage(pIdx);
                                Bitmap bmp = Bitmap.createBitmap(
                                        Math.max(1, pg.getWidth() * 2),
                                        Math.max(1, pg.getHeight() * 2),
                                        Bitmap.Config.ARGB_8888);
                                bmp.eraseColor(Color.WHITE);
                                pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                                pg.close();
                                outPageNum++;
                                File pf = new File(dir, "scan_" + ts + "_p" + outPageNum + ".jpg");
                                try (FileOutputStream fos = new FileOutputStream(pf)) {
                                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, fos);
                                }
                                savedFiles.add(pf);
                                thumbs.add(makeThumb(bmp));
                                bmp.recycle();
                            }
                            renderer.close();
                            pfd.close();
                        } finally {
                            //noinspection ResultOfMethodCallIgnored
                            tmpPdf.delete();
                        }
                    } else {
                        outPageNum++;
                        File pf = new File(dir, "scan_" + ts + "_p" + outPageNum + ".jpg");
                        try (FileOutputStream fos = new FileOutputStream(pf)) {
                            fos.write(raw);
                        }
                        savedFiles.add(pf);
                        Bitmap tb = BitmapFactory.decodeFile(pf.getAbsolutePath());
                        thumbs.add(makeThumb(tb));
                        if (tb != null) tb.recycle();
                    }
                }
                if (savedFiles.isEmpty()) {
                    throw new java.io.IOException("No pages could be decoded from scanner output.");
                }
                Bitmap newPreview = BitmapFactory.decodeFile(savedFiles.get(0).getAbsolutePath());
                lastScanFile = null;

                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (!append) clearPageFiles();
                    int firstNewIdx = scannedPageFiles.size();
                    scannedPageFiles.addAll(savedFiles);
                    pageThumbs.addAll(thumbs);
                    activePageIdx = firstNewIdx;
                    lastScanMime = (asPdf || scannedPageFiles.size() > 1) ? "application/pdf" : "image/jpeg";
                    btnStartScan.setEnabled(true);
                    btnCancelScan.setEnabled(false);
                    scanProgressBar.setProgress(100);
                    int total = scannedPageFiles.size();
                    txtScanStatus.setText("100% · Done (" + total + (total == 1 ? " page)" : " pages)"));
                    if (newPreview != null) {
                        lastScanBitmap = newPreview;
                        txtScanPrompt.setVisibility(View.GONE);
                        imgScanned.setVisibility(View.VISIBLE);
                        imgScanned.setImageBitmap(newPreview);
                    }
                    renderPageStrip();
                    setActionIconsEnabled(true);
                    mainHandler.postDelayed(() -> {
                        if (!isFinishing()) layoutScanProgress.setVisibility(View.GONE);
                    }, 1800);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    btnStartScan.setEnabled(true);
                    btnCancelScan.setEnabled(false);
                    layoutScanProgress.setVisibility(View.GONE);
                    boolean hasExisting = !scannedPageFiles.isEmpty() || (lastScanFile != null && lastScanFile.exists());
                    setActionIconsEnabled(hasExisting);
                    if (scanCancelled.get() || e instanceof EsclClient.ScanCancelledException) {
                        Toast.makeText(this, "Scan canceled", Toast.LENGTH_SHORT).show();
                    } else {
                        me.print.ui.FriendlyError.show(this,
                                e.getMessage() != null ? e.getMessage() : "Scan error",
                                true, "Retry", () -> startScan(append));
                    }
                });
            }
        });
    }

    private File buildExportFile(String baseName, boolean asPdf) throws Exception {
        File dir = new File(getCacheDir(), "scans");
        if (!dir.exists()) dir.mkdirs();
        String safe = baseName.replaceAll("[^a-zA-Z0-9._-]", "_").trim();
        if (safe.isEmpty()) safe = "Scan_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(new Date());

        if (lastScanFile != null && lastScanFile.exists() && scannedPageFiles.isEmpty()) {
            return lastScanFile;
        }
        if (asPdf || scannedPageFiles.size() > 1) {
            List<byte[]> pageBytes = new ArrayList<>();
            for (File f : scannedPageFiles) {
                try (FileInputStream fis = new FileInputStream(f);
                     ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
                    pageBytes.add(bos.toByteArray());
                }
            }
            byte[] merged = PrintHelper.mergeImagesToPdf(pageBytes);
            File out = new File(dir, safe.endsWith(".pdf") ? safe : (safe + ".pdf"));
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(merged);
            }
            return out;
        }
        File out = new File(dir, safe.endsWith(".jpg") ? safe : (safe + ".jpg"));
        copyFile(scannedPageFiles.get(0), out);
        return out;
    }

    private void showSaveDialog() {
        if (lastScanFile == null && scannedPageFiles.isEmpty()) return;
        float d = getResources().getDisplayMetrics().density;
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (18 * d);
        panel.setPadding(pad, (int) (10 * d), pad, 0);

        String defaultName = "Scan_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(new Date());
        EditText edtName = new EditText(this);
        edtName.setSingleLine(true);
        edtName.setText(defaultName);
        edtName.setHint("File name");
        panel.addView(edtName);

        boolean multi = scannedPageFiles.size() > 1;
        boolean nativePdf = lastScanFile != null && scannedPageFiles.isEmpty();

        RadioGroup rg = new RadioGroup(this);
        RadioButton rbPdf = new RadioButton(this);
        rbPdf.setId(View.generateViewId());
        rbPdf.setText(multi ? "Single PDF (" + scannedPageFiles.size() + " pages)" : "PDF (.pdf)");
        rg.addView(rbPdf);

        RadioButton rbJpg = new RadioButton(this);
        rbJpg.setId(View.generateViewId());
        rbJpg.setText(multi ? "Multiple JPEGs (.jpg)" : "JPEG (.jpg)");
        if (nativePdf) rbJpg.setEnabled(false);
        rg.addView(rbJpg);

        boolean defaultPdf = nativePdf || multi || "application/pdf".equals(lastScanMime);
        rg.check(defaultPdf ? rbPdf.getId() : rbJpg.getId());
        panel.addView(rg);

        AppDialog.customView(
                this,
                "Save Scan",
                null,
                panel,
                true,
                "Cancel",
                null,
                "Save",
                () -> {
                    String name = edtName.getText() == null ? defaultName : edtName.getText().toString().trim();
                    if (name.isEmpty()) name = defaultName;
                    boolean savePdf = rg.getCheckedRadioButtonId() == rbPdf.getId();
                    saveWithOptions(name, savePdf, multi && !savePdf);
                });
    }

    private void saveWithOptions(String baseName, boolean asPdf, boolean multipleJpegs) {
        final List<File> pagesSnapshot = new ArrayList<>(scannedPageFiles);
        executor.execute(() -> {
            try {
                if (multipleJpegs) {
                    String safeBase = baseName.replaceAll("[^a-zA-Z0-9._-]", "_").trim();
                    if (safeBase.isEmpty()) safeBase = "Scan_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(new Date());
                    int saved = 0;
                    boolean wroteAll = true;
                    for (int i = 0; i < pagesSnapshot.size(); i++) {
                        String fileName = safeBase + "_page" + (i + 1) + ".jpg";
                        if (writeToDownloads(pagesSnapshot.get(i), fileName, "image/jpeg")) {
                            saved++;
                        } else {
                            wroteAll = false;
                            break;
                        }
                    }
                    final int count = saved;
                    final boolean didSave = wroteAll && saved > 0;
                    mainHandler.post(() -> {
                        if (didSave && !isFinishing() && !isDestroyed()) {
                            Toast.makeText(this, "Saved " + count + " JPEGs to Downloads/MyEpsonPrint", Toast.LENGTH_LONG).show();
                        }
                    });
                } else {
                    File export = buildExportFile(baseName, asPdf);
                    String safeBase = baseName.replaceAll("[^a-zA-Z0-9._-]", "_").trim();
                    if (safeBase.isEmpty()) safeBase = "Scan_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(new Date());
                    String ext = asPdf ? ".pdf" : ".jpg";
                    String displayName = safeBase.endsWith(ext) ? safeBase : (safeBase + ext);
                    String mime = asPdf ? "application/pdf" : "image/jpeg";
                    boolean didSave = writeToDownloads(export, displayName, mime);
                    mainHandler.post(() -> {
                        if (didSave && !isFinishing() && !isDestroyed()) {
                            Toast.makeText(this, "Saved to Downloads/MyEpsonPrint/" + displayName, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private boolean writeToDownloads(File src, String displayName, String mime) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, displayName);
            values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MyEpsonPrint");
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("Could not create Downloads entry");
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = getContentResolver().openOutputStream(uri)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return true;
        } else {
            mainHandler.post(() -> {
                Toast.makeText(this, "Choose where to save your scan", Toast.LENGTH_SHORT).show();
                shareLastScan();
            });
            return false;
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private void shareLastScan() {
        if (lastScanFile == null && scannedPageFiles.isEmpty()) return;
        if (scannedPageFiles.size() > 1) {
            me.print.ui.BoxPickerDialog.show(
                    this,
                    "Share Format",
                    new String[]{"PDF (Single File)", "JPEGs (" + scannedPageFiles.size() + " Images)"},
                    0,
                    which -> shareScanWithFormat(which == 0));
        } else {
            boolean asPdf = "application/pdf".equals(lastScanMime);
            shareScanWithFormat(asPdf);
        }
    }

    private void shareScanWithFormat(boolean asPdf) {
        executor.execute(() -> {
            try {
                if (!asPdf && scannedPageFiles.size() > 1) {
                    ArrayList<Uri> uris = new ArrayList<>();
                    for (File f : scannedPageFiles) {
                        uris.add(FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f));
                    }
                    mainHandler.post(() -> {
                        Intent share = new Intent(Intent.ACTION_SEND_MULTIPLE);
                        share.setType("image/jpeg");
                        share.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(share, "Share Scanned Images"));
                    });
                } else {
                    File export = buildExportFile("Scan_" + System.currentTimeMillis(), asPdf);
                    String mime = asPdf ? "application/pdf" : "image/jpeg";
                    mainHandler.post(() -> {
                        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", export);
                        Intent share = new Intent(Intent.ACTION_SEND);
                        share.setType(mime);
                        share.putExtra(Intent.EXTRA_STREAM, uri);
                        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(share, "Save or Share Scan"));
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Share failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void printLastScan() {
        if (lastScanFile == null && scannedPageFiles.isEmpty()) return;
        executor.execute(() -> {
            try {
                boolean asPdf = "application/pdf".equals(lastScanMime) || scannedPageFiles.size() > 1;
                File export = buildExportFile("Scan_" + System.currentTimeMillis(), asPdf);
                mainHandler.post(() -> {
                    Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", export);
                    Intent i = new Intent(this, PrintActivity.class);
                    i.setData(uri);
                    i.putExtra("isPdf", asPdf);
                    i.putExtra("printer", printer);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(i);
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Print failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingAutoScan && PrinterWifiHelper.isWifiConnected(this)) {
            pendingAutoScan = false;
            startScan();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        clearPageFiles();
        lastScanBitmap = null;
        executor.shutdownNow();
        scanCancelExecutor.shutdownNow();
    }
}
