package me.print.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * Lightweight interactive crop overlay with 4 draggable corner handles and
 * bounds clamping against the displayed image rect.
 */
public class CropOverlayView extends View {
    private static final int HANDLE_NONE = -1;
    private static final int HANDLE_TL = 0;
    private static final int HANDLE_TR = 1;
    private static final int HANDLE_BL = 2;
    private static final int HANDLE_BR = 3;

    private final Paint dimPaint = new Paint();
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF boundsRect = new RectF();
    private final RectF cropRect = new RectF();
    private int activeHandle = HANDLE_NONE;
    private float touchRadiusPx;
    private float minSizePx;

    public CropOverlayView(Context context) {
        super(context);
        init();
    }

    public CropOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        float d = getResources().getDisplayMetrics().density;
        touchRadiusPx = 28 * d;
        minSizePx = 48 * d;

        dimPaint.setColor(0x88000000);
        borderPaint.setColor(Color.WHITE);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(2.2f * d);

        gridPaint.setColor(0x88FFFFFF);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1f * d);

        handlePaint.setColor(Color.parseColor("#002B80"));
        handlePaint.setStyle(Paint.Style.FILL);
    }

    /**
     * Sets the displayed image bounds in this view's coordinate space and resets the crop box to 8% inset.
     */
    public void setImageBounds(RectF rect) {
        if (rect == null || rect.width() <= 0 || rect.height() <= 0) return;
        boundsRect.set(rect);
        float insetX = rect.width() * 0.06f;
        float insetY = rect.height() * 0.06f;
        cropRect.set(rect.left + insetX, rect.top + insetY, rect.right - insetX, rect.bottom - insetY);
        invalidate();
    }

    /**
     * Returns the crop region normalized [0..1] relative to the supplied image bounds.
     */
    public RectF getNormalizedCropRect() {
        if (boundsRect.width() <= 0 || boundsRect.height() <= 0) {
            return new RectF(0f, 0f, 1f, 1f);
        }
        float l = Math.max(0f, Math.min(0.95f, (cropRect.left - boundsRect.left) / boundsRect.width()));
        float t = Math.max(0f, Math.min(0.95f, (cropRect.top - boundsRect.top) / boundsRect.height()));
        float r = Math.min(1f, Math.max(l + 0.05f, (cropRect.right - boundsRect.left) / boundsRect.width()));
        float b = Math.min(1f, Math.max(t + 0.05f, (cropRect.bottom - boundsRect.top) / boundsRect.height()));
        return new RectF(l, t, r, b);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0 && (boundsRect.isEmpty() || w != oldw || h != oldh)) {
            setImageBounds(new RectF(0, 0, w, h));
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (cropRect.isEmpty()) return;

        // Dim outside regions
        canvas.drawRect(boundsRect.left, boundsRect.top, boundsRect.right, cropRect.top, dimPaint);
        canvas.drawRect(boundsRect.left, cropRect.bottom, boundsRect.right, boundsRect.bottom, dimPaint);
        canvas.drawRect(boundsRect.left, cropRect.top, cropRect.left, cropRect.bottom, dimPaint);
        canvas.drawRect(cropRect.right, cropRect.top, boundsRect.right, cropRect.bottom, dimPaint);

        // Rule-of-thirds grid
        float thirdW = cropRect.width() / 3f;
        float thirdH = cropRect.height() / 3f;
        canvas.drawLine(cropRect.left + thirdW, cropRect.top, cropRect.left + thirdW, cropRect.bottom, gridPaint);
        canvas.drawLine(cropRect.left + thirdW * 2, cropRect.top, cropRect.left + thirdW * 2, cropRect.bottom, gridPaint);
        canvas.drawLine(cropRect.left, cropRect.top + thirdH, cropRect.right, cropRect.top + thirdH, gridPaint);
        canvas.drawLine(cropRect.left, cropRect.top + thirdH * 2, cropRect.right, cropRect.top + thirdH * 2, gridPaint);

        // Border
        canvas.drawRect(cropRect, borderPaint);

        // 4 corner handles
        float r = 9f * getResources().getDisplayMetrics().density;
        drawHandle(canvas, cropRect.left, cropRect.top, r);
        drawHandle(canvas, cropRect.right, cropRect.top, r);
        drawHandle(canvas, cropRect.left, cropRect.bottom, r);
        drawHandle(canvas, cropRect.right, cropRect.bottom, r);
    }

    private void drawHandle(Canvas canvas, float cx, float cy, float r) {
        canvas.drawCircle(cx, cy, r, handlePaint);
        canvas.drawCircle(cx, cy, r, borderPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                activeHandle = findHandle(x, y);
                return activeHandle != HANDLE_NONE;
            case MotionEvent.ACTION_MOVE:
                if (activeHandle == HANDLE_NONE) return false;
                float cx = Math.max(boundsRect.left, Math.min(boundsRect.right, x));
                float cy = Math.max(boundsRect.top, Math.min(boundsRect.bottom, y));
                float minW = Math.min(minSizePx, boundsRect.width() * 0.9f);
                float minH = Math.min(minSizePx, boundsRect.height() * 0.9f);
                if (activeHandle == HANDLE_TL) {
                    cropRect.left = Math.max(boundsRect.left, Math.min(cx, cropRect.right - minW));
                    cropRect.top = Math.max(boundsRect.top, Math.min(cy, cropRect.bottom - minH));
                } else if (activeHandle == HANDLE_TR) {
                    cropRect.right = Math.min(boundsRect.right, Math.max(cx, cropRect.left + minW));
                    cropRect.top = Math.max(boundsRect.top, Math.min(cy, cropRect.bottom - minH));
                } else if (activeHandle == HANDLE_BL) {
                    cropRect.left = Math.max(boundsRect.left, Math.min(cx, cropRect.right - minW));
                    cropRect.bottom = Math.min(boundsRect.bottom, Math.max(cy, cropRect.top + minH));
                } else if (activeHandle == HANDLE_BR) {
                    cropRect.right = Math.min(boundsRect.right, Math.max(cx, cropRect.left + minW));
                    cropRect.bottom = Math.min(boundsRect.bottom, Math.max(cy, cropRect.top + minH));
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                activeHandle = HANDLE_NONE;
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private int findHandle(float x, float y) {
        int best = HANDLE_NONE;
        float bestDist = touchRadiusPx;
        float dTL = dist(x, y, cropRect.left, cropRect.top);
        if (dTL <= bestDist) { bestDist = dTL; best = HANDLE_TL; }
        float dTR = dist(x, y, cropRect.right, cropRect.top);
        if (dTR <= bestDist) { bestDist = dTR; best = HANDLE_TR; }
        float dBL = dist(x, y, cropRect.left, cropRect.bottom);
        if (dBL <= bestDist) { bestDist = dBL; best = HANDLE_BL; }
        float dBR = dist(x, y, cropRect.right, cropRect.bottom);
        if (dBR <= bestDist) { best = HANDLE_BR; }
        return best;
    }

    private float dist(float x1, float y1, float x2, float y2) {
        return (float) Math.hypot(x2 - x1, y2 - y1);
    }
}
