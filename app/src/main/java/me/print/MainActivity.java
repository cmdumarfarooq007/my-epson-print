package me.print;

import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.print.*;
import android.print.pdf.PrintedPdfDocument;
import android.widget.*;
import java.io.*;

public class MainActivity extends Activity {
    private CheckBox fill;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(48, 96, 48, 48);
        button(v, "Print photo", () -> pick("image/*", 1));
        button(v, "Print PDF", () -> pick("application/pdf", 2));
        button(v, "Print test page", () -> print(null, false));
        fill = new CheckBox(this);
        fill.setText("Photo fills the page (crops edges)");
        v.addView(fill);
        setContentView(v);
    }

    private void button(LinearLayout v, String text, Runnable action) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setOnClickListener(x -> action.run());
        v.addView(btn);
    }

    private void pick(String type, int code) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(type);
        startActivityForResult(i, code);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (result == RESULT_OK && data != null) print(data.getData(), code == 2);
    }

    private void print(Uri uri, boolean pdf) {
        boolean crop = fill.isChecked();
        PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
        pm.print("My Epson Print", new PrintDocumentAdapter() {
            PrintAttributes attrs;

            @Override public void onLayout(PrintAttributes old, PrintAttributes now,
                    CancellationSignal c, LayoutResultCallback cb, Bundle extras) {
                attrs = now;
                PrintDocumentInfo info = new PrintDocumentInfo.Builder("print.pdf")
                    .setPageCount(pdf ? PrintDocumentInfo.PAGE_COUNT_UNKNOWN : 1).build();
                cb.onLayoutFinished(info, !now.equals(old));
            }

            @Override public void onWrite(PageRange[] pages, ParcelFileDescriptor dest,
                    CancellationSignal c, WriteResultCallback cb) {
                try (OutputStream out = new FileOutputStream(dest.getFileDescriptor())) {
                    if (pdf) {
                        try (InputStream in = getContentResolver().openInputStream(uri)) {
                            byte[] buf = new byte[8192];
                            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                        }
                    } else {
                        draw(out);
                    }
                    cb.onWriteFinished(new PageRange[]{PageRange.ALL_PAGES});
                } catch (Exception e) {
                    cb.onWriteFailed(e.getMessage());
                }
            }

            private void draw(OutputStream out) throws IOException {
                PrintedPdfDocument doc = new PrintedPdfDocument(MainActivity.this, attrs);
                android.graphics.pdf.PdfDocument.Page page = doc.startPage(0);
                Canvas canvas = page.getCanvas();
                Rect area = page.getInfo().getContentRect();
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
                if (uri == null) {
                    paint.setTextSize(24);
                    canvas.drawText("Test page OK", area.left + 36, area.top + 60, paint);
                } else {
                    Bitmap bmp = ImageDecoder.decodeBitmap(
                        ImageDecoder.createSource(getContentResolver(), uri), (d, info, s) -> {
                            d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                            int big = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                            d.setTargetSampleSize(Math.max(1, big / 3000));
                        });
                    float sx = (float) area.width() / bmp.getWidth();
                    float sy = (float) area.height() / bmp.getHeight();
                    float scale = crop ? Math.max(sx, sy) : Math.min(sx, sy);
                    float w = bmp.getWidth() * scale, h = bmp.getHeight() * scale;
                    float x = area.exactCenterX() - w / 2, y = area.exactCenterY() - h / 2;
                    canvas.clipRect(area);
                    canvas.drawBitmap(bmp, null, new RectF(x, y, x + w, y + h), paint);
                }
                doc.finishPage(page);
                doc.writeTo(out);
                doc.close();
            }
        }, null);
    }
}
