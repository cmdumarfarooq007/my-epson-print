package me.print.model;

import java.util.Collections;
import java.util.List;

/**
 * Pure-Java per-photo print metadata (placement, rotation, copies, reordering).
 * Kept free of Android Uri so core ordering & copy-count math is directly unit-testable.
 */
public class PhotoItem {
    public String uriString;
    public int rotationDeg = 0;
    public int copies = 1;
    public boolean landscapePage = false;
    public float centerXNorm = 0.5f;
    public float centerYNorm = 0.5f;
    public float widthFrac = 0.9f;

    public PhotoItem() {}

    public PhotoItem(String uriString) {
        this.uriString = uriString == null ? "" : uriString;
    }

    public PhotoItem(String uriString, int rotationDeg, int copies) {
        this.uriString = uriString == null ? "" : uriString;
        this.rotationDeg = normalizeRotation(rotationDeg);
        this.copies = clampCopies(copies);
    }

    public void rotate90() {
        rotationDeg = normalizeRotation(rotationDeg + 90);
    }

    public void setCopies(int copies) {
        this.copies = clampCopies(copies);
    }

    public static int normalizeRotation(int deg) {
        int r = deg % 360;
        return r < 0 ? r + 360 : r;
    }

    public static int clampCopies(int c) {
        return Math.max(1, Math.min(99, c));
    }

    /** Total printed pages across a list of PhotoItem entries (1-up mode). */
    public static int totalCopies(List<PhotoItem> items) {
        if (items == null || items.isEmpty()) return 0;
        int sum = 0;
        for (PhotoItem item : items) {
            sum += clampCopies(item == null ? 1 : item.copies);
        }
        return sum;
    }

    /**
     * Moves item at {@code fromIdx} by {@code delta} (-1 left, +1 right).
     * Returns the new index (or {@code fromIdx} if out of bounds).
     */
    public static int move(List<?> list, int fromIdx, int delta) {
        if (list == null || list.size() <= 1) return fromIdx;
        int toIdx = fromIdx + delta;
        if (fromIdx < 0 || fromIdx >= list.size() || toIdx < 0 || toIdx >= list.size()) {
            return fromIdx;
        }
        Collections.swap(list, fromIdx, toIdx);
        return toIdx;
    }
}
