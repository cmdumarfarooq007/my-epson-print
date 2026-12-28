package me.print;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterInfo;
import me.print.net.EsclClient;
import me.print.net.LocalPrefs;

public class ScanActivity extends AppCompatActivity {
    private PrinterInfo printer;
    private TextView txtScannerCap, txtScanStatus, txtScanInfo;
    private Spinner spSource, spScanColor, spDpi, spFormat;
    private MaterialButton btnStartScan;
    private View cardScanResult;
    private ImageView imgScanned;
    private android.widget.ProgressBar scanProgressBar;

    private File lastScanFile;
    private String lastScanMime = "image/jpeg";
    private boolean pendingAutoScan = false;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_scan);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());

        printer = (PrinterInfo) getIntent().getSerializableExtra("printer");
        if (printer == null) printer = LocalPrefs.loadPrinter(this);

        txtScannerCap = findViewById(R.id.txtScannerCap);
        txtScanStatus = findViewById(R.id.txtScanStatus);
        txtScanInfo = findViewById(R.id.txtScanInfo);
        spSource = findViewById(R.id.spSource);
        spScanColor = findViewById(R.id.spScanColor);
        spDpi = findViewById(R.id.spDpi);
        spFormat = findViewById(R.id.spFormat);
        btnStartScan = findViewById(R.id.btnStartScan);
        cardScanResult = findViewById(R.id.cardScanResult);
        imgScanned = findViewById(R.id.imgScanned);
        scanProgressBar = findViewById(R.id.scanProgressBar);

        spSource.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Flatbed (Glass)", "ADF (Document Feeder)"}));
        spScanColor.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Color", "Grayscale", "Black & White"}));
        spDpi.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"150 DPI (Fast)", "300 DPI (Standard)", "600 DPI (High)"}));
        spDpi.setSelection(1);
        spFormat.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"JPEG Image (.jpg)", "PDF Document (.pdf)"}));

        btnStartScan.setOnClickListener(v -> startScan());
        findViewById(R.id.btnShareScan).setOnClickListener(v -> shareLastScan());
        findViewById(R.id.btnPrintScan).setOnClickListener(v -> printLastScan());
        findViewById(R.id.btnSaveScan).setOnClickListener(v -> saveToDownloads());

        if (printer != null) {
            checkCapabilities();
        } else {
            txtScannerCap.setText("No printer selected.");
            btnStartScan.setEnabled(false);
        }
    }

    private void checkCapabilities() {
        executor.execute(() -> {
            EsclClient.ScanCapabilities caps = EsclClient.getCapabilities(printer);
            mainHandler.post(() -> {
                if (isFinishing()) return;
                if (caps.available) {
                    printer.esclPort = caps.workingPort;
                    printer.esclUseTls = caps.workingTls;
                    LocalPrefs.savePrinter(this, printer);
                    String model = caps.makeAndModel.isEmpty() ? printer.getDisplayModel() : caps.makeAndModel;
                    txtScannerCap.setText("Ready: " + model
                            + (caps.hasAdf ? " (Flatbed + ADF)" : " (Flatbed)"));
                } else {
                    txtScannerCap.setText("eSCL scanner check: " + caps.error);
                }
            });
        });
    }

    private void startScan() {
        if (printer == null) return;
        if (!me.print.net.PrinterWifiHelper.isWifiConnected(this)) {
            pendingAutoScan = true;
            me.print.net.PrinterWifiHelper.showConnectToPrinterDialog(this, printer, () -> pendingAutoScan = false);
            return;
        }
        btnStartScan.setEnabled(false);
        scanProgressBar.setVisibility(View.VISIBLE);
        scanProgressBar.setProgress(5);
        txtScanStatus.setText("5% · Connecting to " + printer.getDisplayModel() + "...");

        EsclClient.ScanOptions opts = new EsclClient.ScanOptions();
        opts.inputSource = spSource.getSelectedItemPosition() == 1 ? "Feeder" : "Platen";
        int cIdx = spScanColor.getSelectedItemPosition();
        opts.colorMode = cIdx == 1 ? "Grayscale8" : (cIdx == 2 ? "BlackAndWhite1" : "RGB24");
        int dIdx = spDpi.getSelectedItemPosition();
        opts.resolutionDpi = dIdx == 0 ? 150 : (dIdx == 2 ? 600 : 300);
        boolean asPdf = spFormat.getSelectedItemPosition() == 1;
        opts.format = asPdf ? "application/pdf" : "image/jpeg";
        lastScanMime = opts.format;

        executor.execute(() -> {
            try {
                java.util.List<byte[]> pages = EsclClient.scanAllPages(printer, opts, (pct, stage) ->
                        mainHandler.post(() -> {
                            scanProgressBar.setProgress(pct);
                            txtScanStatus.setText(pct + "% · " + stage);
                        }));
                // Persist any auto-discovered port/TLS switch made during scan
                LocalPrefs.savePrinter(this, printer);

                boolean saveAsPdf = asPdf || pages.size() > 1;
                byte[] outputBytes;
                if (pages.size() > 1 && !asPdf) {
                    // Multiple ADF pages scanned as JPEG -> merge into single multi-page PDF
                    outputBytes = me.print.print.PrintHelper.mergeImagesToPdf(pages);
                } else {
                    outputBytes = pages.get(0);
                }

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
                        android.os.ParcelFileDescriptor pfd = android.os.ParcelFileDescriptor.open(
                                out, android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                        android.graphics.pdf.PdfRenderer renderer = new android.graphics.pdf.PdfRenderer(pfd);
                        pdfPages = renderer.getPageCount();
                        if (pdfPages > 0) {
                            android.graphics.pdf.PdfRenderer.Page page = renderer.openPage(0);
                            preview = Bitmap.createBitmap(
                                    Math.max(1, page.getWidth() * 2),
                                    Math.max(1, page.getHeight() * 2),
                                    Bitmap.Config.ARGB_8888);
                            preview.eraseColor(android.graphics.Color.WHITE);
                            page.render(preview, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            page.close();
                        }
                        renderer.close();
                        pfd.close();
                    } catch (Exception ignored) {}
                }
                final Bitmap finalPreview = preview;
                final int finalPages = pdfPages;
                final int kb = Math.max(1, outputBytes.length / 1024);

                mainHandler.post(() -> {
                    btnStartScan.setEnabled(true);
                    scanProgressBar.setProgress(100);
                    cardScanResult.setVisibility(View.VISIBLE);
                    txtScanStatus.setText("100% · ✓ Scan complete! (" + finalPages + (finalPages == 1 ? " page)" : " pages)"));
                    txtScanInfo.setText(out.getName() + "  ·  " + kb + " KB");
                    if (finalPreview != null) {
                        imgScanned.setVisibility(View.VISIBLE);
                        imgScanned.setImageBitmap(finalPreview);
                    } else {
                        imgScanned.setVisibility(View.GONE);
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnStartScan.setEnabled(true);
                    scanProgressBar.setVisibility(View.GONE);
                    txtScanStatus.setText("✗ Scan failed: " + e.getMessage());
                    Toast.makeText(this, "Scan failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void saveToDownloads() {
        if (lastScanFile == null || !lastScanFile.exists()) return;
        try {
            android.content.ContentValues values = new android.content.ContentValues();
            values.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, lastScanFile.getName());
            values.put(android.provider.MediaStore.Downloads.MIME_TYPE, lastScanMime);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                values.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/MyEpsonPrint");
                Uri uri = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) throw new Exception("Could not create Downloads entry");
                try (java.io.InputStream in = new java.io.FileInputStream(lastScanFile);
                     java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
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
        if (pendingAutoScan && me.print.net.PrinterWifiHelper.isWifiConnected(this)) {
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
