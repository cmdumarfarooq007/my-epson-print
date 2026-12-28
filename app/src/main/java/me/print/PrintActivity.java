package me.print;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LocalPrefs;
import me.print.print.PrintHelper;
import me.print.ui.PrintCanvasView;

public class PrintActivity extends AppCompatActivity {
    private Uri fileUri;
    private boolean isPdf = false;
    private PrinterInfo printer;
    private Bitmap loadedBitmap;

    // Print Settings state (mirrors Epson iPrint Print Settings)
    private int copies = 1;
    private int paper = PrintHelper.PAPER_A4;
    private boolean borderless = false;
    private boolean grayscale = false;
    private int duplexIdx = 0; // 0=Off, 1=Long edge, 2=Short edge
    private int qualityIdx = 1; // 0=Draft, 1=Standard, 2=High
    private boolean useSystemPrint = false;
    private boolean fillMode = false;
    private androidx.appcompat.app.AlertDialog settingsDialog;

    private PrintCanvasView printCanvas;
    private ImageView imgPdfPreview;
    private TextView txtPaperBadge, txtPrintStatus;
    private MaterialButton btnReset, btnRotatePhoto, btnFill, btnPrint;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private static final String[] PAPER_LABELS = new String[]{
            "A4 210 × 297 mm", "Letter 8.5 × 11 in", "4 × 6 in Photo"
    };
    private static final String[] QUALITY_LABELS = new String[]{"Draft", "Standard", "High"};
    private static final String[] DUPLEX_LABELS = new String[]{"Off", "Long edge", "Short edge"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_print);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());

        printCanvas = findViewById(R.id.printCanvas);
        imgPdfPreview = findViewById(R.id.imgPdfPreview);
        txtPaperBadge = findViewById(R.id.txtPaperBadge);
        txtPrintStatus = findViewById(R.id.txtPrintStatus);
        btnReset = findViewById(R.id.btnReset);
        btnRotatePhoto = findViewById(R.id.btnRotatePhoto);
        btnFill = findViewById(R.id.btnFill);
        btnPrint = findViewById(R.id.btnPrint);

        resolveIntent(getIntent());
        toolbar.setTitle(isPdf ? "Print Documents" : "Print Photos");

        findViewById(R.id.btnPrintSettings).setOnClickListener(v -> showSettingsDialog());
        txtPaperBadge.setOnClickListener(v -> showSettingsDialog());

        btnReset.setOnClickListener(v -> {
            fillMode = false;
            btnFill.setText("FILL");
            printCanvas.resetPlacement();
        });
        btnRotatePhoto.setOnClickListener(v -> {
            if (loadedBitmap == null) return;
            Matrix m = new Matrix();
            m.postRotate(90);
            loadedBitmap = Bitmap.createBitmap(
                    loadedBitmap, 0, 0, loadedBitmap.getWidth(), loadedBitmap.getHeight(), m, true);
            printCanvas.setBitmap(loadedBitmap, true);
        });
        btnFill.setText("FILL");
        btnFill.setOnClickListener(v -> {
            fillMode = !fillMode;
            if (fillMode) {
                printCanvas.fillPage();
                btnFill.setText("FIT");
            } else {
                printCanvas.resetPlacement();
                btnFill.setText("FILL");
            }
        });

        btnPrint.setOnClickListener(v -> executePrint());

        if (isPdf) {
            printCanvas.setVisibility(View.GONE);
            imgPdfPreview.setVisibility(View.VISIBLE);
            btnReset.setVisibility(View.GONE);
            btnRotatePhoto.setVisibility(View.GONE);
            btnFill.setVisibility(View.GONE);
            txtPrintStatus.setText("Tap gear icon for Copies, Paper, Color & Duplex");
        }
        updatePaperBadge();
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
    }

    private void updatePaperBadge() {
        String label = PAPER_LABELS[paper];
        String colorTag = grayscale ? " · B&W" : "";
        txtPaperBadge.setText(label + colorTag);
    }

    private void loadPreview() {
        if (fileUri == null) {
            txtPrintStatus.setText("No file selected.");
            btnPrint.setEnabled(false);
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
                        bmp.eraseColor(Color.WHITE);
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        page.close();
                        renderer.close();
                        pfd.close();
                        mainHandler.post(() -> {
                            imgPdfPreview.setImageBitmap(bmp);
                            txtPrintStatus.setText("PDF · " + pageCount + (pageCount == 1 ? " page" : " pages"));
                        });
                    }
                } else {
                    loadedBitmap = PrintHelper.decodeBitmap(this, fileUri, 2400);
                    mainHandler.post(() -> {
                        printCanvas.setPaper(paper);
                        printCanvas.setBorderless(borderless);
                        printCanvas.setGrayscale(grayscale);
                        printCanvas.setBitmap(loadedBitmap, true);
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> txtPrintStatus.setText("Preview error: " + e.getMessage()));
            }
        });
    }

    private void reopenSettings() {
        if (settingsDialog != null && settingsDialog.isShowing()) {
            settingsDialog.dismiss();
        }
        showSettingsDialog();
    }

    private void showSettingsDialog() {
        if (settingsDialog != null && settingsDialog.isShowing()) {
            settingsDialog.dismiss();
        }
        float d = getResources().getDisplayMetrics().density;
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding((int) (16 * d), (int) (8 * d), (int) (16 * d), (int) (8 * d));
        sv.addView(list);

        // Printer row
        addSettingRow(list, "Printer", printer != null ? printer.getDisplayModel() : "None (System Print)", null);

        // Copies row
        LinearLayout copiesRow = new LinearLayout(this);
        copiesRow.setOrientation(LinearLayout.HORIZONTAL);
        copiesRow.setGravity(Gravity.CENTER_VERTICAL);
        copiesRow.setPadding(0, (int) (10 * d), 0, (int) (10 * d));
        TextView cTitle = new TextView(this);
        cTitle.setText("Copies");
        cTitle.setTextSize(15f);
        cTitle.setTextColor(Color.parseColor("#1A1F2B"));
        cTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        copiesRow.addView(cTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView cVal = new TextView(this);
        cVal.setText(String.valueOf(copies));
        cVal.setTextSize(16f);
        cVal.setGravity(Gravity.CENTER);
        cVal.setPadding((int) (14 * d), 0, (int) (14 * d), 0);

        MaterialButton minus = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        minus.setText("−");
        minus.setMinWidth(0);
        minus.setMinimumWidth((int) (42 * d));
        minus.setOnClickListener(v -> {
            if (copies > 1) copies--;
            cVal.setText(String.valueOf(copies));
        });
        MaterialButton plus = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        plus.setText("+");
        plus.setMinWidth(0);
        plus.setMinimumWidth((int) (42 * d));
        plus.setOnClickListener(v -> {
            if (copies < 99) copies++;
            cVal.setText(String.valueOf(copies));
        });
        copiesRow.addView(minus);
        copiesRow.addView(cVal);
        copiesRow.addView(plus);
        list.addView(copiesRow);
        addDivider(list);

        // Paper Size
        addSettingRow(list, "Paper Size", PAPER_LABELS[paper], v ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Paper Size")
                        .setSingleChoiceItems(PAPER_LABELS, paper, (d1, which) -> {
                            paper = which;
                            printCanvas.setPaper(paper);
                            updatePaperBadge();
                            d1.dismiss();
                            reopenSettings();
                        }).show());

        // Layout (Borders / Borderless)
        if (!isPdf) {
            addSettingRow(list, "Layout", borderless ? "Borderless" : "Borders", v -> {
                String[] opts = new String[]{"Borders", "Borderless"};
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Layout")
                        .setSingleChoiceItems(opts, borderless ? 1 : 0, (d1, which) -> {
                            borderless = (which == 1);
                            printCanvas.setBorderless(borderless);
                            d1.dismiss();
                            reopenSettings();
                        }).show();
            });
        }

        // Print Quality
        addSettingRow(list, "Print Quality", QUALITY_LABELS[qualityIdx], v ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Print Quality")
                        .setSingleChoiceItems(QUALITY_LABELS, qualityIdx, (d1, which) -> {
                            qualityIdx = which;
                            d1.dismiss();
                            reopenSettings();
                        }).show());

        // Color
        addSettingRow(list, "Color", grayscale ? "B&W" : "Color", v -> {
            String[] opts = new String[]{"Color", "B&W"};
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Color")
                    .setSingleChoiceItems(opts, grayscale ? 1 : 0, (d1, which) -> {
                        grayscale = (which == 1);
                        printCanvas.setGrayscale(grayscale);
                        updatePaperBadge();
                        d1.dismiss();
                        showSettingsDialog();
                    }).show();
        });

        // 2-Sided Printing
        addSettingRow(list, "2-Sided Printing", DUPLEX_LABELS[duplexIdx], v ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle("2-Sided Printing")
                        .setSingleChoiceItems(DUPLEX_LABELS, duplexIdx, (d1, which) -> {
                            duplexIdx = which;
                            d1.dismiss();
                            reopenSettings();
                        }).show());

        // Print Method
        addSettingRow(list, "Print Method", useSystemPrint ? "Android Print Service" : "Direct Wi-Fi IPP", v -> {
            String[] opts = new String[]{"Direct Wi-Fi IPP", "Android Print Service"};
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Print Method")
                    .setSingleChoiceItems(opts, useSystemPrint ? 1 : 0, (d1, which) -> {
                        useSystemPrint = (which == 1);
                        d1.dismiss();
                        showSettingsDialog();
                    }).show();
        });

        settingsDialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Print Settings")
                .setView(sv)
                .setPositiveButton("DONE", null)
                .show();
    }

    private void addSettingRow(LinearLayout parent, String title, String value, View.OnClickListener click) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, (int) (13 * d), 0, (int) (13 * d));
        if (click != null) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(click);
        }

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(15f);
        t.setTextColor(Color.parseColor("#1A1F2B"));
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setText(value + (click != null ? "  ›" : ""));
        v.setTextSize(14f);
        v.setTextColor(Color.parseColor("#5F6B7A"));
        row.addView(v);

        parent.addView(row);
        addDivider(parent);
    }

    private void addDivider(LinearLayout parent) {
        View line = new View(this);
        line.setBackgroundColor(Color.parseColor("#E2E7EF"));
        parent.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
    }

    private byte[] preparePdfBytes() throws Exception {
        if (isPdf) {
            return PrintHelper.readUriBytes(this, fileUri);
        } else {
            Bitmap bmp = loadedBitmap != null ? loadedBitmap : PrintHelper.decodeBitmap(this, fileUri, 3000);
            int[] sz = printCanvas.getPageSizePts();
            RectF rect = printCanvas.getPhotoRectOnPdfPage(sz[0], sz[1]);
            return PrintHelper.renderBitmapToPdfPlaced(bmp, sz[0], sz[1], rect, borderless, grayscale);
        }
    }

    private void executePrint() {
        if (useSystemPrint || printer == null) {
            btnPrint.setEnabled(false);
            txtPrintStatus.setText("Preparing print dialog...");
            executor.execute(() -> {
                try {
                    byte[] pdfBytes = preparePdfBytes();
                    mainHandler.post(() -> {
                        btnPrint.setEnabled(true);
                        txtPrintStatus.setText("Drag photo to move · Pinch or drag corner to resize");
                        PrintHelper.printViaAndroidManager(this, "My Epson Print", pdfBytes, paper, copies);
                    });
                } catch (Exception e) {
                    mainHandler.post(() -> {
                        btnPrint.setEnabled(true);
                        txtPrintStatus.setText("Error: " + e.getMessage());
                    });
                }
            });
            return;
        }

        btnPrint.setEnabled(false);
        txtPrintStatus.setText("Sending to " + printer.getDisplayModel() + "...");

        IppClient.PrintOptions opts = new IppClient.PrintOptions();
        opts.jobName = isPdf ? "PDF Document" : "Photo Print";
        opts.copies = copies;
        opts.media = PrintHelper.getIppMediaKeyword(paper);
        opts.colorMode = grayscale ? "monochrome" : "color";
        opts.sides = duplexIdx == 1 ? "two-sided-long-edge"
                : (duplexIdx == 2 ? "two-sided-short-edge" : "one-sided");
        opts.quality = qualityIdx == 0 ? 3 : (qualityIdx == 2 ? 5 : 4);

        executor.execute(() -> {
            try {
                IppClient.PrintResult res;
                if (!isPdf) {
                    // Epson L6390 / L6460 often reject application/pdf over IPP (0x40a),
                    // whereas image/jpeg is universally supported.
                    Bitmap bmp = loadedBitmap != null ? loadedBitmap : PrintHelper.decodeBitmap(this, fileUri, 3000);
                    int[] sz = printCanvas.getPageSizePts();
                    RectF rect = printCanvas.getPhotoRectOnPdfPage(sz[0], sz[1]);
                    byte[] jpegBytes = PrintHelper.renderBitmapToJpegPlaced(bmp, sz[0], sz[1], rect, borderless, grayscale);
                    opts.documentFormat = "image/jpeg";
                    res = IppClient.printJob(printer, jpegBytes, opts);
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED) {
                        byte[] pdfBytes = PrintHelper.renderBitmapToPdfPlaced(bmp, sz[0], sz[1], rect, borderless, grayscale);
                        opts.documentFormat = "application/pdf";
                        res = IppClient.printJob(printer, pdfBytes, opts);
                    }
                } else {
                    byte[] pdfBytes = PrintHelper.readUriBytes(this, fileUri);
                    opts.documentFormat = "application/pdf";
                    res = IppClient.printJob(printer, pdfBytes, opts);
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED) {
                        // Fallback: rasterize ALL PDF pages to JPEG for Epson IPP
                        int pageCount = Math.max(1, PrintHelper.getPdfPageCount(this, pdfBytes));
                        opts.documentFormat = "image/jpeg";
                        opts.sides = "one-sided";
                        for (int p = 0; p < pageCount; p++) {
                            final int cur = p + 1;
                            mainHandler.post(() ->
                                    txtPrintStatus.setText("Sending PDF page " + cur + " of " + pageCount + "..."));
                            byte[] jpegPage = PrintHelper.renderPdfBytesToJpeg(this, pdfBytes, p);
                            opts.jobName = "PDF Page " + cur + "/" + pageCount;
                            res = IppClient.printJob(printer, jpegPage, opts);
                            if (!res.ok) break;
                        }
                    }
                }
                final IppClient.PrintResult finalRes = res;
                mainHandler.post(() -> {
                    btnPrint.setEnabled(true);
                    if (finalRes.ok) {
                        txtPrintStatus.setText("✓ " + finalRes.message);
                        Toast.makeText(this, "Print job sent!", Toast.LENGTH_SHORT).show();
                    } else {
                        txtPrintStatus.setText("✗ " + finalRes.message);
                        new MaterialAlertDialogBuilder(this)
                                .setTitle("Direct Wi-Fi Print Failed")
                                .setMessage(finalRes.message + "\n\nWould you like to print using Android's Print Service instead?")
                                .setPositiveButton("Use System Print", (d, w) -> {
                                    useSystemPrint = true;
                                    executePrint();
                                })
                                .setNegativeButton("Close", null)
                                .show();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnPrint.setEnabled(true);
                    txtPrintStatus.setText("✗ Error: " + e.getMessage());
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
