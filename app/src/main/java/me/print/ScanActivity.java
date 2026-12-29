package me.print;

import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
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
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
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

public class ScanActivity extends AppCompatActivity {
    private PrinterInfo printer;
    private LocalPrefs.ScanSettings scanSettings;

    private TextView txtScanPrompt, txtScanStatus, txtScanPrinterBadge;
    private View layoutScanProgress;
    private ProgressBar scanProgressBar;
    private ImageView imgScanned;
    private ImageButton btnSaveScan, btnShareScan, btnPrintScan, btnRotateScan;
    private Button btnStartScan;

    private File lastScanFile;
    private Bitmap lastScanBitmap;
    private String lastScanMime = "image/jpeg";
    private boolean pendingAutoScan = false;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<Intent> scanSettingsLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                scanSettings = LocalPrefs.loadScanSettings(this);
                printer = LocalPrefs.loadPrinter(this);
                updateScanPrinterBadge();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        me.print.net.LanHttp.init(this);
        setContentView(R.layout.activity_scan);

        printer = (PrinterInfo) getIntent().getSerializableExtra("printer");
        if (printer == null) printer = LocalPrefs.loadPrinter(this);
        scanSettings = LocalPrefs.loadScanSettings(this);

        txtScanPrompt = findViewById(R.id.txtScanPrompt);
        txtScanStatus = findViewById(R.id.txtScanStatus);
        txtScanPrinterBadge = findViewById(R.id.txtScanPrinterBadge);
        layoutScanProgress = findViewById(R.id.layoutScanProgress);
        scanProgressBar = findViewById(R.id.scanProgressBar);
        imgScanned = findViewById(R.id.imgScanned);
        btnSaveScan = findViewById(R.id.btnSaveScan);
        btnShareScan = findViewById(R.id.btnShareScan);
        btnPrintScan = findViewById(R.id.btnPrintScan);
        btnRotateScan = findViewById(R.id.btnRotateScan);
        btnStartScan = findViewById(R.id.btnStartScan);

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
                                        }
                                    }
                                    @Override public void onUnavailable(String reason) {
                                        if (!isFinishing()) {
                                            Toast.makeText(ScanActivity.this, reason, Toast.LENGTH_LONG).show();
                                        }
                                    }
                                });
                    } else {
                        PrinterWifiHelper.release(this);
                    }
                }));

        findViewById(R.id.btnScanBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnScanSettings).setOnClickListener(v ->
                scanSettingsLauncher.launch(new Intent(this, ScanSettingsActivity.class)));

        btnStartScan.setOnClickListener(v -> startScan());
        btnSaveScan.setOnClickListener(v -> saveToDownloads());
        btnShareScan.setOnClickListener(v -> shareLastScan());
        btnPrintScan.setOnClickListener(v -> printLastScan());
        btnRotateScan.setOnClickListener(v -> rotateLastScan());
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

    private void setActionIconsEnabled(boolean enabled) {
        float alpha = enabled ? 1.0f : 0.3f;
        btnSaveScan.setEnabled(enabled);
        btnSaveScan.setAlpha(alpha);
        btnShareScan.setEnabled(enabled);
        btnShareScan.setAlpha(alpha);
        btnPrintScan.setEnabled(enabled);
        btnPrintScan.setAlpha(alpha);
        boolean canRotate = enabled && lastScanBitmap != null && "image/jpeg".equals(lastScanMime);
        btnRotateScan.setEnabled(canRotate);
        btnRotateScan.setAlpha(canRotate ? 1.0f : 0.3f);
    }

    private void rotateLastScan() {
        if (lastScanBitmap == null || lastScanFile == null || !"image/jpeg".equals(lastScanMime)) return;
        btnRotateScan.setEnabled(false);
        final Bitmap src = lastScanBitmap;
        final File target = lastScanFile;
        executor.execute(() -> {
            try {
                Matrix m = new Matrix();
                m.postRotate(90f);
                Bitmap rotated = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    rotated.compress(Bitmap.CompressFormat.JPEG, 92, fos);
                }
                mainHandler.post(() -> {
                    if (isFinishing()) {
                        if (rotated != src) rotated.recycle();
                        return;
                    }
                    lastScanBitmap = rotated;
                    imgScanned.setImageBitmap(rotated);
                    btnRotateScan.setEnabled(true);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnRotateScan.setEnabled(true);
                    Toast.makeText(this, "Rotate failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void startScan() {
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

        btnStartScan.setEnabled(false);
        layoutScanProgress.setVisibility(View.VISIBLE);
        scanProgressBar.setProgress(5);
        txtScanStatus.setText("5% · Connecting to " + printer.getDisplayModel() + "...");

        EsclClient.ScanOptions opts = new EsclClient.ScanOptions();
        opts.inputSource = scanSettings.sourceIdx == 1 ? "Feeder" : "Platen";
        opts.isA4 = scanSettings.sizeIdx == 0;
        opts.colorMode = scanSettings.colorIdx == 1 ? "Grayscale8"
                : (scanSettings.colorIdx == 2 ? "BlackAndWhite1" : "RGB24");
        opts.resolutionDpi = scanSettings.dpiIdx == 1 ? 300
                : (scanSettings.dpiIdx == 2 ? 600 : 150);
        boolean asPdf = scanSettings.formatIdx == 1;
        opts.format = asPdf ? "application/pdf" : "image/jpeg";

        executor.execute(() -> {
            try {
                List<byte[]> pages = EsclClient.scanAllPages(printer, opts, (pct, stage) ->
                        mainHandler.post(() -> {
                            scanProgressBar.setProgress(pct);
                            txtScanStatus.setText(pct + "% · " + stage);
                        }));
                LocalPrefs.updatePrinterMetadata(this, printer);

                byte[] firstPage = pages.get(0);
                boolean firstIsPdf = firstPage.length >= 4
                        && firstPage[0] == 0x25 && firstPage[1] == 0x50
                        && firstPage[2] == 0x44 && firstPage[3] == 0x46;
                boolean saveAsPdf = asPdf || pages.size() > 1 || firstIsPdf;
                byte[] outputBytes = (saveAsPdf && !firstIsPdf)
                        ? PrintHelper.mergeImagesToPdf(pages)
                        : firstPage;

                lastScanMime = saveAsPdf ? "application/pdf" : "image/jpeg";
                File dir = new File(getCacheDir(), "scans");
                if (!dir.exists()) dir.mkdirs();
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                File out = new File(dir, "scan_" + ts + (saveAsPdf ? ".pdf" : ".jpg"));
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(outputBytes);
                }
                lastScanFile = out;

                Bitmap preview = null;
                int pdfPages = pages.size();
                if (!saveAsPdf) {
                    preview = BitmapFactory.decodeByteArray(outputBytes, 0, outputBytes.length);
                } else {
                    try {
                        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY);
                        PdfRenderer renderer = new PdfRenderer(pfd);
                        pdfPages = renderer.getPageCount();
                        if (pdfPages > 0) {
                            PdfRenderer.Page page = renderer.openPage(0);
                            preview = Bitmap.createBitmap(
                                    Math.max(1, page.getWidth() * 2),
                                    Math.max(1, page.getHeight() * 2),
                                    Bitmap.Config.ARGB_8888);
                            preview.eraseColor(Color.WHITE);
                            page.render(preview, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            page.close();
                        }
                        renderer.close();
                        pfd.close();
                    } catch (Exception ignored) {}
                }

                final Bitmap finalPreview = preview;
                final int finalPages = pdfPages;
                mainHandler.post(() -> {
                    btnStartScan.setEnabled(true);
                    scanProgressBar.setProgress(100);
                    txtScanStatus.setText("100% · Done (" + finalPages + (finalPages == 1 ? " page)" : " pages)"));
                    if (finalPreview != null) {
                        lastScanBitmap = finalPreview;
                        txtScanPrompt.setVisibility(View.GONE);
                        imgScanned.setVisibility(View.VISIBLE);
                        imgScanned.setImageBitmap(finalPreview);
                    }
                    setActionIconsEnabled(true);
                    mainHandler.postDelayed(() -> {
                        if (!isFinishing()) layoutScanProgress.setVisibility(View.GONE);
                    }, 1800);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnStartScan.setEnabled(true);
                    layoutScanProgress.setVisibility(View.GONE);
                    me.print.ui.FriendlyError.show(this,
                            e.getMessage() != null ? e.getMessage() : "Scan error",
                            "Retry", this::startScan);
                });
            }
        });
    }

    private void saveToDownloads() {
        if (lastScanFile == null || !lastScanFile.exists()) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, lastScanFile.getName());
                values.put(MediaStore.Downloads.MIME_TYPE, lastScanMime);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MyEpsonPrint");
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) throw new Exception("Could not create Downloads entry");
                try (InputStream in = new FileInputStream(lastScanFile);
                     OutputStream out = getContentResolver().openOutputStream(uri)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                Toast.makeText(this, "Saved to Downloads/MyEpsonPrint/" + lastScanFile.getName(), Toast.LENGTH_LONG).show();
            } else {
                shareLastScan();
            }
        } catch (Exception e) {
            Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void shareLastScan() {
        if (lastScanFile == null) return;
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", lastScanFile);
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType(lastScanMime);
        share.putExtra(Intent.EXTRA_STREAM, uri);
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(share, "Save or Share Scan"));
    }

    private void printLastScan() {
        if (lastScanFile == null) return;
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", lastScanFile);
        Intent i = new Intent(this, PrintActivity.class);
        i.setData(uri);
        i.putExtra("isPdf", lastScanMime.equals("application/pdf"));
        i.putExtra("printer", printer);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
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
        executor.shutdownNow();
    }
}
