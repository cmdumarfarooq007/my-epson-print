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
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;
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
    private final List<Bitmap> photoList = new ArrayList<>();
    private int photosPerPage = 1;

    private int pdfPageCount = 1;
    private int currentPdfPage = 0;
    private int copies = 1;
    private LocalPrefs.PrintSettings settings;

    private PrintCanvasView printCanvas;
    private ImageView imgPdfPreview;
    private View layoutPdfPager, layoutFilmstripBar;
    private LinearLayout layoutThumbnails;
    private TextView txtScreenTitle, txtPaperBadge, txtPrintStatus, txtPageCounter, txtThumbCount;
    private TextView btnClear, btnRotatePhoto;
    private EditText edtPageFrom, edtPageTo;
    private Button btnPrint;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private static final String[] PAPER_LABELS = new String[]{
            "A4 210 x 297 mm", "Letter 8.5 x 11 in", "4 x 6 in Photo"
    };
    private static final String[] MEDIA_TYPE_IPP = new String[]{"stationery", "photographic-glossy", "stationery-coated"};
    private static final String[] PAPER_SOURCE_IPP = new String[]{"auto", "main", "rear"};

    private final ActivityResultLauncher<String[]> addPhotoPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) addExtraPhoto(uri);
            });

    private final ActivityResultLauncher<Intent> settingsLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                settings = LocalPrefs.loadPrintSettings(this);
                printer = LocalPrefs.loadPrinter(this);
                if (result.getData() != null) {
                    copies = result.getData().getIntExtra(PrintSettingsActivity.EXTRA_COPIES, copies);
                    photosPerPage = result.getData().getIntExtra(PrintSettingsActivity.EXTRA_NUP, photosPerPage);
                }
                updatePaperBadge();
                if (!isPdf) refreshPhotoCanvas();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_print);

        settings = LocalPrefs.loadPrintSettings(this);

        txtScreenTitle = findViewById(R.id.txtScreenTitle);
        printCanvas = findViewById(R.id.printCanvas);
        imgPdfPreview = findViewById(R.id.imgPdfPreview);
        layoutPdfPager = findViewById(R.id.layoutPdfPager);
        layoutFilmstripBar = findViewById(R.id.layoutFilmstripBar);
        layoutThumbnails = findViewById(R.id.layoutThumbnails);
        txtPaperBadge = findViewById(R.id.txtPaperBadge);
        txtPrintStatus = findViewById(R.id.txtPrintStatus);
        txtPageCounter = findViewById(R.id.txtPageCounter);
        txtThumbCount = findViewById(R.id.txtThumbCount);
        edtPageFrom = findViewById(R.id.edtPageFrom);
        edtPageTo = findViewById(R.id.edtPageTo);
        btnClear = findViewById(R.id.btnClear);
        btnRotatePhoto = findViewById(R.id.btnRotatePhoto);
        btnPrint = findViewById(R.id.btnPrint);

        resolveIntent(getIntent());
        txtScreenTitle.setText(isPdf ? "Print Documents" : "Print Photos");

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnPrintSettings).setOnClickListener(v -> openSettingsScreen());
        txtPaperBadge.setOnClickListener(v -> openSettingsScreen());

        findViewById(R.id.btnAddPhoto).setOnClickListener(v -> {
            if (photoList.size() >= 4) {
                Toast.makeText(this, "Maximum 4 photos per sheet", Toast.LENGTH_SHORT).show();
                return;
            }
            addPhotoPicker.launch(new String[]{"image/*"});
        });

        btnClear.setOnClickListener(v -> {
            if (isPdf) {
                finish();
                return;
            }
            if (photoList.size() > 1) {
                photoList.remove(photoList.size() - 1);
                if (photoList.size() == 1) photosPerPage = 1;
                updatePaperBadge();
                refreshPhotoCanvas();
                renderFilmstrip();
            } else {
                finish();
            }
        });

        btnRotatePhoto.setOnClickListener(v -> {
            if (photoList.isEmpty()) return;
            if (photosPerPage == 1 && loadedBitmap != null) {
                Matrix m = new Matrix();
                m.postRotate(90);
                Bitmap rotated = Bitmap.createBitmap(
                        photoList.get(0), 0, 0, photoList.get(0).getWidth(), photoList.get(0).getHeight(), m, true);
                photoList.set(0, rotated);
                refreshPhotoCanvas();
            } else {
                int idx = photoList.size() - 1;
                Bitmap b = photoList.get(idx);
                Matrix m = new Matrix();
                m.postRotate(90);
                photoList.set(idx, Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true));
                refreshPhotoCanvas();
            }
            renderFilmstrip();
        });

        findViewById(R.id.btnPrevPage).setOnClickListener(v -> {
            if (currentPdfPage > 0) {
                currentPdfPage--;
                renderPdfPreviewPage(currentPdfPage);
            }
        });
        findViewById(R.id.btnNextPage).setOnClickListener(v -> {
            if (currentPdfPage < pdfPageCount - 1) {
                currentPdfPage++;
                renderPdfPreviewPage(currentPdfPage);
            }
        });

        btnPrint.setOnClickListener(v -> executePrint());

        if (isPdf) {
            printCanvas.setVisibility(View.GONE);
            imgPdfPreview.setVisibility(View.VISIBLE);
            layoutFilmstripBar.setVisibility(View.GONE);
            btnRotatePhoto.setVisibility(View.GONE);
            txtThumbCount.setVisibility(View.GONE);
            txtPrintStatus.setText("Tap gear icon for Print Settings");
        }
        updatePaperBadge();
        loadPreview();
    }

    private void openSettingsScreen() {
        Intent i = new Intent(this, PrintSettingsActivity.class);
        i.putExtra(PrintSettingsActivity.EXTRA_COPIES, copies);
        i.putExtra(PrintSettingsActivity.EXTRA_NUP, photosPerPage);
        i.putExtra(PrintSettingsActivity.EXTRA_IS_PDF, isPdf);
        settingsLauncher.launch(i);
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
        String label = PAPER_LABELS[settings.paper];
        txtPaperBadge.setText(label);
    }

    private void addExtraPhoto(Uri uri) {
        executor.execute(() -> {
            try {
                Bitmap b = PrintHelper.decodeBitmap(this, uri, 2000);
                photoList.add(b);
                if (photoList.size() == 2 && photosPerPage < 2) photosPerPage = 2;
                else if (photoList.size() >= 3 && photosPerPage < 4) photosPerPage = 4;
                mainHandler.post(() -> {
                    updatePaperBadge();
                    refreshPhotoCanvas();
                    renderFilmstrip();
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Could not load photo: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void renderFilmstrip() {
        layoutThumbnails.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        int w = (int) (74 * d);
        int h = (int) (54 * d);
        int m = (int) (4 * d);
        for (int i = 0; i < photoList.size(); i++) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(photoList.get(i));
            iv.setPadding(m / 2, m / 2, m / 2, m / 2);
            iv.setBackgroundColor(Color.parseColor("#4D79FF"));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
            lp.setMargins(0, 0, m * 2, 0);
            iv.setLayoutParams(lp);
            layoutThumbnails.addView(iv);
        }
        txtThumbCount.setText(photoList.size() + "/" + photoList.size());
    }

    private void refreshPhotoCanvas() {
        if (photoList.isEmpty()) return;
        printCanvas.setPaper(settings.paper);
        printCanvas.setBorderless(settings.borderless);
        printCanvas.setGrayscale(settings.grayscale);
        if (photosPerPage == 1 || photoList.size() == 1) {
            loadedBitmap = PrintHelper.applyPhotoEffects(
                    photoList.get(0), settings.autoCorrect, settings.sharpness, settings.printDate);
            printCanvas.setBitmap(loadedBitmap, true);
        } else {
            int[] sz = printCanvas.getPageSizePts();
            Bitmap sheet = PrintHelper.renderNupSheet(
                    photoList, photosPerPage, sz[0], sz[1], settings.borderless, settings.grayscale);
            sheet = PrintHelper.applyPhotoEffects(
                    sheet, settings.autoCorrect, settings.sharpness, settings.printDate);
            printCanvas.setBitmap(sheet, true);
        }
    }

    private void loadPreview() {
        if (fileUri == null) {
            txtPrintStatus.setText("No file selected.");
            btnPrint.setEnabled(false);
            return;
        }
        if (isPdf) {
            renderPdfPreviewPage(0);
        } else {
            executor.execute(() -> {
                try {
                    loadedBitmap = PrintHelper.decodeBitmap(this, fileUri, 2400);
                    photoList.clear();
                    photoList.add(loadedBitmap);
                    mainHandler.post(() -> {
                        refreshPhotoCanvas();
                        renderFilmstrip();
                    });
                } catch (Exception e) {
                    mainHandler.post(() -> txtPrintStatus.setText("Preview error: " + e.getMessage()));
                }
            });
        }
    }

    private void renderPdfPreviewPage(int pageIndex) {
        executor.execute(() -> {
            try {
                ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(fileUri, "r");
                if (pfd != null) {
                    PdfRenderer renderer = new PdfRenderer(pfd);
                    pdfPageCount = Math.max(1, renderer.getPageCount());
                    currentPdfPage = Math.max(0, Math.min(pageIndex, pdfPageCount - 1));
                    PdfRenderer.Page page = renderer.openPage(currentPdfPage);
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
                        txtPageCounter.setText((currentPdfPage + 1) + " / " + pdfPageCount);
                        if (pdfPageCount > 1 && edtPageTo.getText().toString().equals("1")) {
                            edtPageFrom.setText("1");
                            edtPageTo.setText(String.valueOf(pdfPageCount));
                        }
                        layoutPdfPager.setVisibility(pdfPageCount > 1 ? View.VISIBLE : View.GONE);
                        txtPrintStatus.setText("PDF · " + pdfPageCount + (pdfPageCount == 1 ? " page" : " pages"));
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> txtPrintStatus.setText("Preview error: " + e.getMessage()));
            }
        });
    }

    private String resolveActivePageRange(int totalPages) {
        if (!isPdf || totalPages <= 1) return "All";
        try {
            String fs = edtPageFrom.getText().toString().trim();
            String ts = edtPageTo.getText().toString().trim();
            if (!fs.isEmpty() && !ts.isEmpty()) {
                int f = Math.max(1, Math.min(totalPages, Integer.parseInt(fs)));
                int t = Math.max(1, Math.min(totalPages, Integer.parseInt(ts)));
                if (f > t) { int tmp = f; f = t; t = tmp; }
                if (f == 1 && t == totalPages) return "All";
                return f + "-" + t;
            }
        } catch (Exception ignored) {}
        return "All";
    }

    private byte[] preparePdfBytes() throws Exception {
        if (isPdf) {
            byte[] raw = PrintHelper.readUriBytes(this, fileUri);
            int total = Math.max(1, PrintHelper.getPdfPageCount(this, raw));
            String range = resolveActivePageRange(total);
            if ("All".equalsIgnoreCase(range)) return raw;
            List<Integer> selected = PrintHelper.parsePageRange(range, total);
            return PrintHelper.extractPdfPages(this, raw, selected);
        } else {
            Bitmap bmp = printCanvas.getBitmap() != null ? printCanvas.getBitmap() : PrintHelper.decodeBitmap(this, fileUri, 3000);
            int[] sz = printCanvas.getPageSizePts();
            RectF rect = printCanvas.getPhotoRectOnPdfPage(sz[0], sz[1]);
            return PrintHelper.renderBitmapToPdfPlaced(bmp, sz[0], sz[1], rect, settings.borderless, settings.grayscale);
        }
    }

    private void showPrinterErrorDialog(IppClient.PrintResult res) {
        String title;
        String advice;
        if (res.ippStatus == 0x0507) {
            title = "Printer Busy";
            advice = "The printer is currently printing or processing another job. Wait until it finishes, then try again.";
        } else if (res.ippStatus == 0x040A) {
            title = "Unsupported Format";
            advice = "This printer rejected the document format over Wi-Fi IPP. You can print using Android Print Service instead.";
        } else if (res.ippStatus == 0x040B) {
            title = "Invalid Print Option";
            advice = "One of the selected options (e.g. Media Type or 2-Sided) is not supported by this model.";
        } else {
            title = "Communication Error";
            advice = "Could not complete the print job. Check that the printer is turned on and connected to the same Wi-Fi network.";
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(res.message + "\n\n" + advice)
                .setPositiveButton("Use System Print", (d, w) -> {
                    settings.useSystemPrint = true;
                    executePrint();
                })
                .setNeutralButton("Retry", (d, w) -> executePrint())
                .setNegativeButton("Close", null)
                .show();
    }

    private void executePrint() {
        if (printer == null && !settings.useSystemPrint) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Printer Is Not Selected")
                    .setMessage("Select a printer on the Home screen, or print using Android Print Service.")
                    .setPositiveButton("Use System Print", (d, w) -> {
                        settings.useSystemPrint = true;
                        executePrint();
                    })
                    .setNegativeButton("Close", null)
                    .show();
            return;
        }

        if (settings.useSystemPrint) {
            btnPrint.setEnabled(false);
            txtPrintStatus.setText("Preparing print job...");
            executor.execute(() -> {
                try {
                    byte[] pdfBytes = preparePdfBytes();
                    mainHandler.post(() -> {
                        btnPrint.setEnabled(true);
                        txtPrintStatus.setText("Drag to place · Pinch or drag corner to resize");
                        PrintHelper.printViaAndroidManager(this, "My Epson Print", pdfBytes, settings.paper, copies);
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
        opts.media = PrintHelper.getIppMediaKeyword(settings.paper);
        opts.colorMode = settings.grayscale ? "monochrome" : "color";
        opts.sides = settings.duplexIdx == 1 ? "two-sided-long-edge"
                : (settings.duplexIdx == 2 ? "two-sided-short-edge" : "one-sided");
        opts.quality = settings.qualityIdx == 0 ? 3 : (settings.qualityIdx == 2 ? 5 : 4);
        opts.mediaType = MEDIA_TYPE_IPP[settings.mediaTypeIdx];
        opts.mediaSource = PAPER_SOURCE_IPP[settings.paperSourceIdx];

        executor.execute(() -> {
            try {
                IppClient.PrintResult res;
                if (!isPdf) {
                    Bitmap bmp = printCanvas.getBitmap() != null ? printCanvas.getBitmap() : PrintHelper.decodeBitmap(this, fileUri, 3000);
                    int[] sz = printCanvas.getPageSizePts();
                    RectF rect = printCanvas.getPhotoRectOnPdfPage(sz[0], sz[1]);
                    byte[] jpegBytes = PrintHelper.renderBitmapToJpegPlaced(bmp, sz[0], sz[1], rect, settings.borderless, settings.grayscale);
                    opts.documentFormat = "image/jpeg";
                    res = IppClient.printJob(printer, jpegBytes, opts);
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED) {
                        byte[] pdfBytes = PrintHelper.renderBitmapToPdfPlaced(bmp, sz[0], sz[1], rect, settings.borderless, settings.grayscale);
                        opts.documentFormat = "application/pdf";
                        res = IppClient.printJob(printer, pdfBytes, opts);
                    }
                } else {
                    byte[] pdfBytes = PrintHelper.readUriBytes(this, fileUri);
                    int total = Math.max(1, PrintHelper.getPdfPageCount(this, pdfBytes));
                    String activeRange = resolveActivePageRange(total);
                    List<Integer> selectedPages = PrintHelper.parsePageRange(activeRange, total);
                    byte[] jobPdf = "All".equalsIgnoreCase(activeRange)
                            ? pdfBytes
                            : PrintHelper.extractPdfPages(this, pdfBytes, selectedPages);

                    opts.documentFormat = "application/pdf";
                    res = IppClient.printJob(printer, jobPdf, opts);
                    if (!res.ok && res.ippStatus == IppClient.IPP_FORMAT_NOT_SUPPORTED) {
                        opts.documentFormat = "image/jpeg";
                        opts.sides = "one-sided";
                        int totalSel = selectedPages.size();
                        for (int i = 0; i < totalSel; i++) {
                            int pageIdx = selectedPages.get(i);
                            final int num = i + 1;
                            final int dispPage = pageIdx + 1;
                            mainHandler.post(() ->
                                    txtPrintStatus.setText("Sending page " + dispPage + " (" + num + "/" + totalSel + ")..."));
                            byte[] jpegPage = PrintHelper.renderPdfBytesToJpeg(this, pdfBytes, pageIdx);
                            opts.jobName = "PDF Page " + dispPage;
                            res = IppClient.printJob(printer, jpegPage, opts);
                            if (!res.ok) break;
                        }
                    }
                }
                if (res.ok) {
                    LocalPrefs.savePrinter(this, printer);
                }
                final IppClient.PrintResult finalRes = res;
                mainHandler.post(() -> {
                    btnPrint.setEnabled(true);
                    if (finalRes.ok) {
                        txtPrintStatus.setText("✓ " + finalRes.message);
                        Toast.makeText(this, "Printing...", Toast.LENGTH_SHORT).show();
                    } else {
                        txtPrintStatus.setText("✗ " + finalRes.message);
                        showPrinterErrorDialog(finalRes);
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
