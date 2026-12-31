package me.print.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import me.print.print.PrintHelper;

/**
 * Interactive paper sheet canvas inspired by Epson iPrint.
 * Users can drag the photo anywhere on the sheet, pinch to resize,
 * or drag the bottom-right corner handle to scale precisely.
 */
public class PrintCanvasView extends View {
    private Bitmap bitmap;
    private int paper = PrintHelper.PAPER_A4;
    private int customWidthPts = 0;
    private int customHeightPts = 0;
    private boolean borderless = false;
    private boolean grayscale = false;
    private boolean isLandscapePage = false;

    // Normalized placement relative to the paper sheet [0..1]
    private float centerXNorm = 0.5f;
    private float centerYNorm = 0.5f;
    private float widthFrac = 0.9f;
    private boolean initialized = false;

    private final RectF paperRect = new RectF();
    private final RectF photoRect = new RectF();
    private final RectF printableRect = new RectF();
    private final RectF handleRect = new RectF();

    private final Paint paperPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint maskPaint = new Paint();
    private final Paint photoPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final ScaleGestureDetector scaleDetector;
    private float lastTouchX, lastTouchY;
    private boolean draggingMove = false;
    private boolean draggingResize = false;
    private float handleRadiusPx;

    public PrintCanvasView(Context context) {
        this(context, null);
    }

    public PrintCanvasView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = getResources().getDisplayMetrics().density;
        handleRadiusPx = 14f * d;

        paperPaint.setColor(Color.WHITE);
        // Soft light-gray veil over any photo portion extending past the paper edge (Epson iPrint preview)
        maskPaint.setColor(Color.argb(185, 226, 226, 226));

        framePaint.setStyle(Paint.Style.STROKE);
        framePaint.setColor(Color.WHITE);
        framePaint.setStrokeWidth(2.6f * d);

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                if (bitmap == null) return false;
                widthFrac *= detector.getScaleFactor();
                widthFrac = Math.max(0.20f, Math.min(2.5f, widthFrac));
                invalidate();
                return true;
            }
        });
    }

    public void setBitmap(Bitmap bmp, boolean resetPlacement) {
        this.bitmap = bmp;
        if (resetPlacement || !initialized) {
            if (borderless) {
                fillPage();
                initialized = true;
            } else {
                fitToPage();
            }
        }
        invalidate();
    }

    public Bitmap getBitmap() {
        return bitmap;
    }

    public float getCenterXNorm() {
        return centerXNorm;
    }

    public float getCenterYNorm() {
        return centerYNorm;
    }

    public float getWidthFrac() {
        return widthFrac;
    }

    public void setPlacement(float cx, float cy, float wf) {
        this.centerXNorm = Math.max(0f, Math.min(1f, cx));
        this.centerYNorm = Math.max(0f, Math.min(1f, cy));
        this.widthFrac = Math.max(0.20f, Math.min(2.5f, wf));
        this.initialized = true;
        invalidate();
    }

    public void setPaper(int paper) {
        this.paper = paper;
        this.customWidthPts = 0;
        this.customHeightPts = 0;
        invalidate();
    }

    public void setCustomPageSizePts(int widthPts, int heightPts) {
        this.customWidthPts = widthPts;
        this.customHeightPts = heightPts;
        invalidate();
    }

    public void setBorderless(boolean borderless) {
        this.borderless = borderless;
        invalidate();
    }

    public void setGrayscale(boolean grayscale) {
        this.grayscale = grayscale;
        if (grayscale) {
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0f);
            photoPaint.setColorFilter(new ColorMatrixColorFilter(cm));
        } else {
            photoPaint.setColorFilter(null);
        }
        invalidate();
    }

    public void resetPlacement() {
        fitToPage();
        invalidate();
    }

    public void fillPage() {
        if (bitmap == null) return;
        int[] sz = getPageSizePts();
        float pageAspect = (float) sz[0] / sz[1];
        float bmpAspect = (float) bitmap.getWidth() / bitmap.getHeight();
        float usableW = borderless ? 1.0f : (1.0f - (48f / sz[0]));
        float usableH = borderless ? 1.0f : (1.0f - (48f / sz[1]));
        if (bmpAspect >= pageAspect) {
            // match height
            widthFrac = (usableH * sz[1] / sz[0]) * bmpAspect;
        } else {
            widthFrac = usableW;
        }
        centerXNorm = 0.5f;
        centerYNorm = 0.5f;
        invalidate();
    }

    public boolean isLandscapePage() {
        return isLandscapePage;
    }

    public void setLandscapePage(boolean landscape) {
        this.isLandscapePage = landscape;
        invalidate();
    }

    public int[] getPageSizePts() {
        int[] sz = (customWidthPts > 0 && customHeightPts > 0)
                ? new int[]{customWidthPts, customHeightPts}
                : PrintHelper.getPageSizePts(paper);
        if (isLandscapePage && sz[0] < sz[1]) {
            return new int[]{sz[1], sz[0]};
        }
        if (!isLandscapePage && sz[0] > sz[1]) {
            return new int[]{sz[1], sz[0]};
        }
        return sz;
    }

    /**
     * Returns the exact photo placement rectangle in PDF page points for rendering.
     */
    public RectF getPhotoRectOnPdfPage(int pageWidthPts, int pageHeightPts) {
        if (bitmap == null) return new RectF(0, 0, pageWidthPts, pageHeightPts);
        float drawW = widthFrac * pageWidthPts;
        float aspect = (float) bitmap.getHeight() / bitmap.getWidth();
        float drawH = drawW * aspect;
        float cx = centerXNorm * pageWidthPts;
        float cy = centerYNorm * pageHeightPts;
        return new RectF(cx - drawW / 2f, cy - drawH / 2f, cx + drawW / 2f, cy + drawH / 2f);
    }

    private void fitToPage() {
        if (bitmap == null) return;
        int[] sz = getPageSizePts();
        float marginPts = borderless ? 0f : 24f;
        float availW = sz[0] - marginPts * 2f;
        float availH = sz[1] - marginPts * 2f;
        float sx = availW / bitmap.getWidth();
        float sy = availH / bitmap.getHeight();
        float scale = Math.min(sx, sy);
        float drawW = bitmap.getWidth() * scale;
        widthFrac = drawW / sz[0];
        centerXNorm = 0.5f;
        centerYNorm = 0.5f;
        initialized = true;
    }

    private void computePaperRect() {
        float d = getResources().getDisplayMetrics().density;
        boolean shortHeight = getHeight() < getWidth();
        float topPad = (shortHeight ? 24f : 42f) * d;
        float bottomPad = (shortHeight ? 16f : 32f) * d;
        float sidePad = (shortHeight ? 24f : 28f) * d;
        float availW = Math.max(1f, getWidth() - sidePad * 2f);
        float availH = Math.max(1f, getHeight() - topPad - bottomPad);
        int[] sz = getPageSizePts();
        float pageAspect = (float) sz[0] / sz[1];
        float pw, ph;
        if (availW / availH > pageAspect) {
            ph = availH;
            pw = ph * pageAspect;
        } else {
            pw = availW;
            ph = pw / pageAspect;
        }
        float left = (getWidth() - pw) / 2f;
        float top = topPad + (availH - ph) / 2f;
        paperRect.set(left, top, left + pw, top + ph);
    }

    private void computePhotoRect() {
        if (bitmap == null) return;
        float pw = paperRect.width();
        float ph = paperRect.height();
        float drawW = widthFrac * pw;
        float aspect = (float) bitmap.getHeight() / bitmap.getWidth();
        float drawH = drawW * aspect;
        float cx = paperRect.left + centerXNorm * pw;
        float cy = paperRect.top + centerYNorm * ph;
        photoRect.set(cx - drawW / 2f, cy - drawH / 2f, cx + drawW / 2f, cy + drawH / 2f);
        float hx = Math.min(paperRect.right, Math.max(paperRect.left, photoRect.right));
        float hy = Math.min(paperRect.bottom, Math.max(paperRect.top, photoRect.bottom));
        handleRect.set(
                hx - handleRadiusPx * 1.4f,
                hy - handleRadiusPx * 1.4f,
                hx + handleRadiusPx * 1.4f,
                hy + handleRadiusPx * 1.4f
        );
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        // Flat neutral Epson iPrint canvas background
        canvas.drawColor(Color.parseColor("#E2E2E2"));
        computePaperRect();

        if (bitmap == null) {
            canvas.drawRect(paperRect, paperPaint);
            return;
        }
        computePhotoRect();

        // 1. Printable region matches exact 24pt PrintHelper clip margin (or full sheet if borderless)
        int[] sz = getPageSizePts();
        float inset = borderless ? 0f : Math.max(2f, (24f / sz[0]) * paperRect.width());
        printableRect.set(
                paperRect.left + inset,
                paperRect.top + inset,
                paperRect.right - inset,
                paperRect.bottom - inset
        );

        // 2. Draw full photo first so overflow outside the paper edge is softly visible (like iPrint)
        canvas.drawBitmap(bitmap, null, photoRect, photoPaint);

        // 3. Dim everything outside the paper edge with a translucent light-gray veil
        float vw = getWidth();
        float vh = getHeight();
        canvas.drawRect(0, 0, vw, paperRect.top, maskPaint);
        canvas.drawRect(0, paperRect.bottom, vw, vh, maskPaint);
        canvas.drawRect(0, paperRect.top, paperRect.left, paperRect.bottom, maskPaint);
        canvas.drawRect(paperRect.right, paperRect.top, vw, paperRect.bottom, maskPaint);

        // 4. White paper background behind printable photo + crisp solid white border frame
        canvas.drawRect(paperRect, paperPaint);
        canvas.save();
        canvas.clipRect(printableRect);
        canvas.drawBitmap(bitmap, null, photoRect, photoPaint);
        canvas.restore();

        // 5. Crisp solid white outer frame edge in Borders mode only (don't cover borderless photo edge)
        if (!borderless) {
            canvas.drawRect(printableRect, framePaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (bitmap == null) return false;
        scaleDetector.onTouchEvent(event);

        float x = event.getX();
        float y = event.getY();

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                computePaperRect();
                computePhotoRect();
                lastTouchX = x;
                lastTouchY = y;
                if (photoRect.contains(x, y) || paperRect.contains(x, y)) {
                    draggingMove = true;
                    draggingResize = false;
                }
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                draggingMove = false;
                draggingResize = false;
                return true;

            case MotionEvent.ACTION_POINTER_UP:
                if (event.getPointerCount() == 2) {
                    int upIdx = event.getActionIndex();
                    int remIdx = (upIdx == 0) ? 1 : 0;
                    lastTouchX = event.getX(remIdx);
                    lastTouchY = event.getY(remIdx);
                    draggingMove = true;
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (scaleDetector.isInProgress()) return true;
                float dx = x - lastTouchX;
                float dy = y - lastTouchY;
                lastTouchX = x;
                lastTouchY = y;

                if (draggingMove && paperRect.width() > 0 && paperRect.height() > 0 && bitmap != null) {
                    centerXNorm += dx / paperRect.width();
                    centerYNorm += dy / paperRect.height();
                    float halfW = widthFrac / 2f;
                    float halfH = (widthFrac * ((float) bitmap.getHeight() / bitmap.getWidth()) * paperRect.width() / paperRect.height()) / 2f;
                    float minX = Math.min(0.05f, 1f - halfW);
                    float maxX = Math.max(0.95f, halfW);
                    float minY = Math.min(0.05f, 1f - halfH);
                    float maxY = Math.max(0.95f, halfH);
                    centerXNorm = Math.max(minX, Math.min(maxX, centerXNorm));
                    centerYNorm = Math.max(minY, Math.min(maxY, centerYNorm));
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                draggingMove = false;
                draggingResize = false;
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
        }
        return super.onTouchEvent(event);
    }
}
