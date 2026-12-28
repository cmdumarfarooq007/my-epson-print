package me.print;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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
import me.print.net.IppClient;
import me.print.net.LocalPrefs;
import me.print.print.PrintHelper;

public class CaptureActivity extends AppCompatActivity {
    private PrinterInfo printer;
    private ImageView imgCapture;
    private TextView txtCaptureHint, txtCaptureStatus;
    private MaterialButton btnRotate, btnEnhance, btnShare, btnPrint;

    private Uri photoUri;
    private Bitmap originalBitmap;
    private Bitmap displayBitmap;
    private int rotationDeg = 0;
    private boolean bwEnhanced = false;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<Uri> takePictureLauncher =
            registerForActivityResult(new ActivityResultContracts.TakePicture(), success -> {
                if (Boolean.TRUE.equals(success) && photoUri != null) {
                    loadCapturedPhoto();
                } else {
                    txtCaptureStatus.setText("Capture cancelled.");
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_capture);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());

        printer = (PrinterInfo) getIntent().getSerializableExtra("printer");
        if (printer == null) printer = LocalPrefs.loadPrinter(this);

        imgCapture = findViewById(R.id.imgCapture);
        txtCaptureHint = findViewById(R.id.txtCaptureHint);
        txtCaptureStatus = findViewById(R.id.txtCaptureStatus);
        btnRotate = findViewById(R.id.btnCaptureRotate);
        btnEnhance = findViewById(R.id.btnCaptureEnhance);
        btnShare = findViewById(R.id.btnCaptureShare);
        btnPrint = findViewById(R.id.btnCapturePrint);

        findViewById(R.id.btnTakePhoto).setOnClickListener(v -> launchCamera());
        btnRotate.setOnClickListener(v -> {
            rotationDeg = (rotationDeg + 90) % 360;
            renderTransformed();
        });
        btnEnhance.setOnClickListener(v -> {
            bwEnhanced = !bwEnhanced;
            btnEnhance.setText(bwEnhanced ? "Color Original" : "B&W Contrast");
            renderTransformed();
        });
        btnShare.setOnClickListener(v -> shareAsPdf());
        btnPrint.setOnClickListener(v -> printCapture());
    }

    private void launchCamera() {
        try {
            File dir = new File(getCacheDir(), "scans");
            if (!dir.exists()) dir.mkdirs();
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File out = new File(dir, "capture_" + ts + ".jpg");
            photoUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", out);
            takePictureLauncher.launch(photoUri);
        } catch (Exception e) {
            Toast.makeText(this, "Could not launch camera: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void loadCapturedPhoto() {
        executor.execute(() -> {
            try {
                originalBitmap = PrintHelper.decodeBitmap(this, photoUri, 2400);
                rotationDeg = 0;
                bwEnhanced = false;
                mainHandler.post(() -> {
                    txtCaptureHint.setVisibility(View.GONE);
                    btnRotate.setEnabled(true);
                    btnEnhance.setEnabled(true);
                    btnShare.setEnabled(true);
                    btnPrint.setEnabled(true);
                    btnEnhance.setText("B&W Contrast");
                    txtCaptureStatus.setText("Ready to enhance, share as PDF, or print.");
                    renderTransformed();
                });
            } catch (Exception e) {
                mainHandler.post(() -> txtCaptureStatus.setText("Error loading photo: " + e.getMessage()));
            }
        });
    }

    private void renderTransformed() {
        if (originalBitmap == null) return;
        Matrix m = new Matrix();
        if (rotationDeg != 0) m.postRotate(rotationDeg);
        Bitmap rotated = Bitmap.createBitmap(
                originalBitmap, 0, 0, originalBitmap.getWidth(), originalBitmap.getHeight(), m, true);
        if (!bwEnhanced) {
            displayBitmap = rotated;
        } else {
            Bitmap out = Bitmap.createBitmap(rotated.getWidth(), rotated.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint();
            ColorMatrix sat = new ColorMatrix();
            sat.setSaturation(0f);
            float contrast = 1.4f;
            float translate = (-0.5f * contrast + 0.5f) * 255f;
            ColorMatrix con = new ColorMatrix(new float[]{
                    contrast, 0, 0, 0, translate,
                    0, contrast, 0, 0, translate,
                    0, 0, contrast, 0, translate,
                    0, 0, 0, 1, 0
            });
            sat.postConcat(con);
            p.setColorFilter(new ColorMatrixColorFilter(sat));
            c.drawBitmap(rotated, 0, 0, p);
            displayBitmap = out;
        }
        imgCapture.setImageBitmap(displayBitmap);
    }

    private void shareAsPdf() {
        if (displayBitmap == null) return;
        txtCaptureStatus.setText("Generating PDF...");
        executor.execute(() -> {
            try {
                PrintHelper.LayoutSpec spec = new PrintHelper.LayoutSpec();
                spec.paper = PrintHelper.PAPER_A4;
                spec.borderless = false;
                spec.cropToFill = false;
                spec.grayscale = bwEnhanced;
                byte[] pdf = PrintHelper.renderBitmapToPdf(displayBitmap, spec);

                File dir = new File(getCacheDir(), "scans");
                if (!dir.exists()) dir.mkdirs();
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                File out = new File(dir, "doc_" + ts + ".pdf");
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(pdf);
                }
                Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", out);
                mainHandler.post(() -> {
                    txtCaptureStatus.setText("PDF ready: " + out.getName());
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("application/pdf");
                    share.putExtra(Intent.EXTRA_STREAM, uri);
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(share, "Share or Save PDF"));
                });
            } catch (Exception e) {
                mainHandler.post(() -> txtCaptureStatus.setText("Error: " + e.getMessage()));
            }
        });
    }

    private void printCapture() {
        if (displayBitmap == null) return;
        txtCaptureStatus.setText("Preparing print job...");
        executor.execute(() -> {
            try {
                PrintHelper.LayoutSpec spec = new PrintHelper.LayoutSpec();
                spec.paper = PrintHelper.PAPER_A4;
                spec.grayscale = bwEnhanced;
                byte[] pdf = PrintHelper.renderBitmapToPdf(displayBitmap, spec);
                if (printer != null) {
                    IppClient.PrintOptions opts = new IppClient.PrintOptions();
                    opts.jobName = "Document Capture";
                    opts.documentFormat = "image/jpeg";
                    opts.colorMode = bwEnhanced ? "monochrome" : "color";
                    int[] sz = PrintHelper.getPageSizePts(PrintHelper.PAPER_A4);
                    float margin = 24f;
                    float availW = sz[0] - margin * 2f;
                    float availH = sz[1] - margin * 2f;
                    float s = Math.min(availW / displayBitmap.getWidth(), availH / displayBitmap.getHeight());
                    float dw = displayBitmap.getWidth() * s;
                    float dh = displayBitmap.getHeight() * s;
                    float ox = (sz[0] - dw) / 2f;
                    float oy = (sz[1] - dh) / 2f;
                    android.graphics.RectF dest = new android.graphics.RectF(ox, oy, ox + dw, oy + dh);
                    byte[] jpeg = PrintHelper.renderBitmapToJpegPlaced(displayBitmap, sz[0], sz[1], dest, false, bwEnhanced);
                    IppClient.PrintResult res = IppClient.printJob(printer, jpeg, opts);
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED) {
                        opts.documentFormat = "application/pdf";
                        res = IppClient.printJob(printer, pdf, opts);
                    }
                    final IppClient.PrintResult finalRes = res;
                    mainHandler.post(() -> {
                        if (finalRes.ok) {
                            txtCaptureStatus.setText("✓ Sent to " + printer.getDisplayModel());
                        } else {
                            txtCaptureStatus.setText("IPP failed, opening system print...");
                            PrintHelper.printViaAndroidManager(this, "Document Capture", pdf, PrintHelper.PAPER_A4, 1);
                        }
                    });
                } else {
                    mainHandler.post(() ->
                            PrintHelper.printViaAndroidManager(this, "Document Capture", pdf, PrintHelper.PAPER_A4, 1));
                }
            } catch (Exception e) {
                mainHandler.post(() -> txtCaptureStatus.setText("Error: " + e.getMessage()));
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
