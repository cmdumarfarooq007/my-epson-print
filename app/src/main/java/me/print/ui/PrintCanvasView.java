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
    private final RectF handleRect = new RectF();
    private final RectF visibleOutline = new RectF();
    private final RectF shadowRect = new RectF();

    private final Paint paperPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint photoPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint marginPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleStroke = new Paint(Paint.ANTI_ALIAS_FLAG);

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
        // Hardware-accelerated lightweight drop shadow (avoids slow LAYER_TYPE_SOFTWARE!)
        shadowPaint.setColor(Color.argb(38, 0, 0, 0));

        marginPaint.setStyle(Paint.Style.STROKE);
        marginPaint.setColor(Color.argb(90, 120, 130, 150));
        marginPaint.setStrokeWidth(1f * d);
        marginPaint.setPathEffect(new DashPathEffect(new float[]{6 * d, 6 * d}, 0));

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setColor(Color.parseColor("#003399"));
        borderPaint.setStrokeWidth(1.5f * d);

        handlePaint.setStyle(Paint.Style.FILL);
        handlePaint.setColor(Color.parseColor("#003399"));

        handleStroke.setStyle(Paint.Style.STROKE);
        handleStroke.setColor(Color.WHITE);
        handleStroke.setStrokeWidth(2f * d);

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                if (bitmap == null) return false;
                widthFrac *= detector.getScaleFactor();
                widthFrac = Math.max(0.15f, Math.min(1.5f, widthFrac));
                invalidate();
                return true;
            }
        });
    }

    public void setBitmap(Bitmap bmp, boolean resetPlacement) {
        this.bitmap = bmp;
        if (resetPlacement || !initialized) {
            isLandscapePage = false;
            fitToPage();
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
        this.widthFrac = Math.max(0.15f, Math.min(1.5f, wf));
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
        float usable = borderless ? 1.0f : (1.0f - (48f / sz[0]));
        if (bmpAspect >= pageAspect) {
            // match height
            widthFrac = (usable * sz[1] / sz[0]) * bmpAspect;
        } else {
            widthFrac = usable;
        }
        centerXNorm = 0.5f;
        centerYNorm = 0.5f;
        invalidate();
    }

    public boolean isLandscapePage() {
        return isLandscapePage;
    }

    public int[] getPageSizePts() {
        int[] sz = (customWidthPts > 0 && customHeightPts > 0)
                ? new int[]{customWidthPts, customHeightPts}
                : PrintHelper.getPageSizePts(paper);
        if (isLandscapePage && sz[0] < sz[1]) {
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
        float pad = 20f * d;
        float availW = Math.max(1f, getWidth() - pad * 2f);
        float availH = Math.max(1f, getHeight() - pad * 2f);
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
        float top = (getHeight() - ph) / 2f;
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
        canvas.drawColor(Color.parseColor("#DDE1E6"));
        computePaperRect();
        float sd = 3f * getResources().getDisplayMetrics().density;
        shadowRect.set(paperRect.left + sd * 0.4f, paperRect.top + sd, paperRect.right + sd * 0.4f, paperRect.bottom + sd);
        canvas.drawRect(shadowRect, shadowPaint);
        canvas.drawRect(paperRect, paperPaint);

        if (!borderless) {
            int[] sz = getPageSizePts();
            float m = (24f / sz[0]) * paperRect.width();
            canvas.drawRect(
                    paperRect.left + m,
                    paperRect.top + m,
                    paperRect.right - m,
                    paperRect.bottom - m,
                    marginPaint
            );
        }

        if (bitmap == null) return;
        computePhotoRect();

        canvas.save();
        canvas.clipRect(paperRect);
        canvas.drawBitmap(bitmap, null, photoRect, photoPaint);
        canvas.restore();

        // Draw selection outline and bottom-right resize handle (zero per-frame alloc)
        visibleOutline.set(
                Math.max(paperRect.left, photoRect.left),
                Math.max(paperRect.top, photoRect.top),
                Math.min(paperRect.right, photoRect.right),
                Math.min(paperRect.bottom, photoRect.bottom)
        );
        canvas.drawRect(visibleOutline, borderPaint);

        float hx = Math.min(paperRect.right, Math.max(paperRect.left, photoRect.right));
        float hy = Math.min(paperRect.bottom, Math.max(paperRect.top, photoRect.bottom));
        float hr = handleRadiusPx * 0.72f;
        canvas.drawCircle(hx, hy, hr, handlePaint);
        canvas.drawCircle(hx, hy, hr, handleStroke);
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
                if (handleRect.contains(x, y)) {
                    draggingResize = true;
                    draggingMove = false;
                } else if (photoRect.contains(x, y)) {
                    draggingMove = true;
                    draggingResize = false;
                }
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                draggingMove = false;
                draggingResize = false;
                return true;

            case MotionEvent.ACTION_MOVE:
                if (scaleDetector.isInProgress()) return true;
                float dx = x - lastTouchX;
                float dy = y - lastTouchY;
                lastTouchX = x;
                lastTouchY = y;

                if (draggingResize && paperRect.width() > 0 && bitmap != null) {
                    // Use radial/diagonal scaling so vertical and horizontal drags both feel natural
                    float cx = paperRect.left + centerXNorm * paperRect.width();
                    float cy = paperRect.top + centerYNorm * paperRect.height();
                    float prevDist = (float) Math.hypot(lastTouchX - dx - cx, lastTouchY - dy - cy);
                    float currDist = (float) Math.hypot(x - cx, y - cy);
                    if (prevDist > 10f) {
                        widthFrac *= (currDist / prevDist);
                    } else {
                        widthFrac = (photoRect.width() + dx * 2f) / paperRect.width();
                    }
                    widthFrac = Math.max(0.15f, Math.min(1.5f, widthFrac));
                    invalidate();
                } else if (draggingMove && paperRect.width() > 0 && paperRect.height() > 0) {
                    centerXNorm += dx / paperRect.width();
                    centerYNorm += dy / paperRect.height();
                    centerXNorm = Math.max(0.05f, Math.min(0.95f, centerXNorm));
                    centerYNorm = Math.max(0.05f, Math.min(0.95f, centerYNorm));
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
