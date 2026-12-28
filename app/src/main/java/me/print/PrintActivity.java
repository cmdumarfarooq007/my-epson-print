package me.print;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LocalPrefs;
import me.print.print.PrintHelper;

public class PrintActivity extends AppCompatActivity {
    private Uri fileUri;
    private boolean isPdf = false;
    private PrinterInfo printer;
    private int copies = 1;
    private Bitmap loadedBitmap;
    private int photoRotationDeg = 0;

    private ImageView imgPreview;
    private TextView txtPdfPreviewLabel, txtCopies, txtPrintStatus;
    private Spinner spPaper, spColor, spDuplex, spQuality;
    private CheckBox chkBorderless, chkCropFill;
    private MaterialButton btnPrintDirect, btnPrintSystem, btnRotatePhoto;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_print);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());

        imgPreview = findViewById(R.id.imgPreview);
        txtPdfPreviewLabel = findViewById(R.id.txtPdfPreviewLabel);
        txtCopies = findViewById(R.id.txtCopies);
        txtPrintStatus = findViewById(R.id.txtPrintStatus);
        spPaper = findViewById(R.id.spPaper);
        spColor = findViewById(R.id.spColor);
        spDuplex = findViewById(R.id.spDuplex);
        spQuality = findViewById(R.id.spQuality);
        chkBorderless = findViewById(R.id.chkBorderless);
        chkCropFill = findViewById(R.id.chkCropFill);
        btnPrintDirect = findViewById(R.id.btnPrintDirect);
        btnPrintSystem = findViewById(R.id.btnPrintSystem);
        btnRotatePhoto = findViewById(R.id.btnRotatePhoto);

        setupSpinners();
        resolveIntent(getIntent());

        btnRotatePhoto.setOnClickListener(v -> {
            if (loadedBitmap == null) return;
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.postRotate(90);
            loadedBitmap = Bitmap.createBitmap(
                    loadedBitmap, 0, 0, loadedBitmap.getWidth(), loadedBitmap.getHeight(), m, true);
            photoRotationDeg = (photoRotationDeg + 90) % 360;
            imgPreview.setImageBitmap(loadedBitmap);
        });

        findViewById(R.id.btnCopiesMinus).setOnClickListener(v -> {
            if (copies > 1) copies--;
            txtCopies.setText(String.valueOf(copies));
        });
        findViewById(R.id.btnCopiesPlus).setOnClickListener(v -> {
            if (copies < 99) copies++;
            txtCopies.setText(String.valueOf(copies));
        });
        chkCropFill.setOnCheckedChangeListener((b, checked) ->
                imgPreview.setScaleType(checked ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER));

        btnPrintDirect.setOnClickListener(v -> doDirectIppPrint());
        btnPrintSystem.setOnClickListener(v -> doAndroidSystemPrint());

        if (isPdf) {
            chkBorderless.setVisibility(View.GONE);
            chkCropFill.setVisibility(View.GONE);
            btnRotatePhoto.setVisibility(View.GONE);
        }
        loadPreview();
    }

    private void resolveIntent(Intent intent) {
        if (intent == null) return;
        printer = (PrinterInfo) intent.getSerializableExtra("printer");
        if (printer == null) printer = LocalPrefs.loadPrinter(this);

        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            fileUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            String type = intent.getType();
            isPdf = type != null && type.contains("pdf");
        } else {
            fileUri = intent.getData();
            isPdf = intent.getBooleanExtra("isPdf", false);
        }
        if (printer != null) {
            txtPrintStatus.setText("Printer: " + printer.getDisplayModel() + " (" + printer.host + ")");
        } else {
            txtPrintStatus.setText("No Wi-Fi printer saved — use Android Print Service or select one on Home.");
        }
    }

    private void setupSpinners() {
        spPaper.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"A4 (210 × 297 mm)", "Letter (8.5 × 11 in)", "4 × 6 in Photo"}));
        spColor.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Color", "Grayscale (Black & White)"}));
        spDuplex.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"One-sided", "Two-sided (Long edge)", "Two-sided (Short edge)"}));
        spQuality.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Draft", "Normal", "High"}));
        spQuality.setSelection(1);
    }

    private void loadPreview() {
        if (fileUri == null) {
            txtPrintStatus.setText("No file selected.");
            btnPrintDirect.setEnabled(false);
            btnPrintSystem.setEnabled(false);
            return;
        }
        executor.execute(() -> {
            try {
                if (isPdf) {
                    ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(fileUri, "r");
                    if (pfd != null) {
                        PdfRenderer renderer = new PdfRenderer(pfd);
                        int pageCount = renderer.getPageCount();
                        PdfRenderer.Page page = renderer.openPage(0);
                        Bitmap bmp = Bitmap.createBitmap(
                                Math.max(1, page.getWidth() * 2),
                                Math.max(1, page.getHeight() * 2),
                                Bitmap.Config.ARGB_8888);
                        bmp.eraseColor(android.graphics.Color.WHITE);
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        page.close();
                        renderer.close();
                        pfd.close();
                        mainHandler.post(() -> {
                            imgPreview.setImageBitmap(bmp);
                            txtPdfPreviewLabel.setText("PDF · " + pageCount + (pageCount == 1 ? " page" : " pages"));
                            txtPdfPreviewLabel.setVisibility(View.VISIBLE);
                        });
                    }
                } else {
                    loadedBitmap = PrintHelper.decodeBitmap(this, fileUri, 2400);
                    mainHandler.post(() -> imgPreview.setImageBitmap(loadedBitmap));
                }
            } catch (Exception e) {
                mainHandler.post(() -> txtPrintStatus.setText("Preview error: " + e.getMessage()));
            }
        });
    }

    private PrintHelper.LayoutSpec buildSpec() {
        PrintHelper.LayoutSpec spec = new PrintHelper.LayoutSpec();
        spec.paper = spPaper.getSelectedItemPosition();
        spec.borderless = chkBorderless.isChecked();
        spec.cropToFill = chkCropFill.isChecked();
        spec.grayscale = spColor.getSelectedItemPosition() == 1;
        return spec;
    }

    private byte[] preparePdfBytes() throws Exception {
        if (isPdf) {
            return PrintHelper.readUriBytes(this, fileUri);
        } else {
            Bitmap bmp = loadedBitmap != null ? loadedBitmap : PrintHelper.decodeBitmap(this, fileUri, 3000);
            return PrintHelper.renderBitmapToPdf(bmp, buildSpec());
        }
    }

    private void doDirectIppPrint() {
        if (printer == null) {
            Toast.makeText(this, "No Wi-Fi printer selected. Use Home → Find Printers.", Toast.LENGTH_LONG).show();
            return;
        }
        btnPrintDirect.setEnabled(false);
        txtPrintStatus.setText("Preparing and sending to " + printer.getDisplayModel() + "...");

        IppClient.PrintOptions opts = new IppClient.PrintOptions();
        opts.jobName = isPdf ? "PDF Document" : "Photo Print";
        opts.documentFormat = "application/pdf";
        opts.copies = copies;
        opts.media = PrintHelper.getIppMediaKeyword(spPaper.getSelectedItemPosition());
        opts.colorMode = spColor.getSelectedItemPosition() == 1 ? "monochrome" : "color";
        int duplexIdx = spDuplex.getSelectedItemPosition();
        opts.sides = duplexIdx == 1 ? "two-sided-long-edge"
                : (duplexIdx == 2 ? "two-sided-short-edge" : "one-sided");
        int qIdx = spQuality.getSelectedItemPosition();
        opts.quality = qIdx == 0 ? 3 : (qIdx == 2 ? 5 : 4);

        executor.execute(() -> {
            try {
                byte[] pdfBytes = preparePdfBytes();
                IppClient.PrintResult res = IppClient.printJob(printer, pdfBytes, opts);
                mainHandler.post(() -> {
                    btnPrintDirect.setEnabled(true);
                    if (res.ok) {
                        txtPrintStatus.setText("✓ " + res.message);
                        Toast.makeText(this, "Print job sent!", Toast.LENGTH_SHORT).show();
                    } else {
                        txtPrintStatus.setText("✗ " + res.message);
                        Toast.makeText(this, "Print failed: " + res.message, Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnPrintDirect.setEnabled(true);
                    txtPrintStatus.setText("✗ Error: " + e.getMessage());
                });
            }
        });
    }

    private void doAndroidSystemPrint() {
        btnPrintSystem.setEnabled(false);
        int paper = spPaper.getSelectedItemPosition();
        executor.execute(() -> {
            try {
                byte[] pdfBytes = preparePdfBytes();
                mainHandler.post(() -> {
                    btnPrintSystem.setEnabled(true);
                    PrintHelper.printViaAndroidManager(this, "My Epson Print", pdfBytes, paper, copies);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnPrintSystem.setEnabled(true);
                    txtPrintStatus.setText("Error preparing PDF: " + e.getMessage());
                });
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
