package me.print.print;

/**
 * Pure monotonic progress calculation helpers for Epson iPrint-style dual-bar progress:
 * - Total / Overall bar (0 -> 100%, never jumps backwards)
 * - Current Page / Step bar (0 -> 100%, resets per page/phase)
 */
public final class PrintProgressMath {

    private PrintProgressMath() {}

    public static int clamp(int pct) {
        return Math.max(0, Math.min(100, pct));
    }

    /** Multi-job loop (multi-photo 1-up, 2-up/4-up sheets, PDF JPEG fallback): render step total %. */
    public static int multiJobRenderTotal(int indexZeroBased, int totalItems) {
        int tot = Math.max(1, totalItems);
        int idx = Math.max(0, Math.min(indexZeroBased, tot - 1));
        return (idx * 90) / tot;
    }

    /** Multi-job loop: upload step total % for 0-based item index and upload percent [0..100]. */
    public static int multiJobUploadTotal(int indexZeroBased, int totalItems, int pagePct) {
        int tot = Math.max(1, totalItems);
        int idx = Math.max(0, Math.min(indexZeroBased, tot - 1));
        int p = clamp(pagePct);
        return ((idx * 100 + p) * 90) / (tot * 100);
    }

    /** Single-job PWG duplex PDF: encode phase page % (0 -> 100%). */
    public static int pwgEncodePage(int current, int total) {
        int tot = Math.max(1, total);
        return clamp((Math.max(0, current) * 100) / tot);
    }

    /** Single-job PWG duplex PDF: encode phase total % (0 -> 35%). */
    public static int pwgEncodeTotal(int current, int total) {
        int tot = Math.max(1, total);
        return clamp((Math.max(0, current) * 35) / tot);
    }

    /** Single-job PWG duplex PDF: stream upload phase total % (35 -> 85%). */
    public static int pwgUploadTotal(int pagePct) {
        return 35 + (clamp(pagePct) * 50) / 100;
    }

    /** Single-job PDF (application/pdf) or single photo: upload phase total % (10 -> 85%). */
    public static int singleUploadTotal(int pagePct) {
        return 10 + (clamp(pagePct) * 75) / 100;
    }

    /** Completion poll phase: climbs smoothly from basePct (85 or 90) up to 98%. */
    public static int pollTotal(int basePct, int attempt, int maxAttempts) {
        int base = Math.max(0, Math.min(98, basePct));
        int max = Math.max(1, maxAttempts);
        int a = Math.max(0, Math.min(attempt + 1, max));
        int span = 98 - base;
        return Math.min(98, base + (a * span) / max);
    }

    /** Adaptive poll attempt cap (~1.5s each) scaled by page count so large jobs don't cut off early. */
    public static int maxPollAttempts(int pageCount) {
        return Math.max(30, Math.min(180, Math.max(1, pageCount) * 15));
    }

    /**
     * Progress during completion polling when the printer reports real job-impressions-completed.
     * Falls back monotonically to {@link #pollTotal(int, int, int)} when impressionsCompleted &lt;= 0.
     */
    public static int pollTotalWithImpressions(int basePct, int impressionsCompleted,
                                               int totalPages, int fallbackAttempt, int maxAttempts) {
        int base = Math.max(0, Math.min(98, basePct));
        int fallback = pollTotal(base, fallbackAttempt, maxAttempts);
        if (impressionsCompleted <= 0 || totalPages <= 0) {
            return fallback;
        }
        int done = Math.min(impressionsCompleted, totalPages);
        int span = 98 - base;
        int byPages = Math.min(98, base + (done * span) / totalPages);
        return Math.max(fallback, byPages);
    }

    /** Total physical photo sheets across per-photo copy counts (for 1-up photo printing). */
    public static int totalPhotoCopies(int[] copiesPerPhoto) {
        if (copiesPerPhoto == null || copiesPerPhoto.length == 0) return 0;
        int total = 0;
        for (int c : copiesPerPhoto) {
            total += Math.max(1, c);
        }
        return total;
    }
}
