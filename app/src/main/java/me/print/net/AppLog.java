package me.print.net;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight, privacy-safe, thread-safe rolling event ring buffer (last 60 entries).
 * Used to enrich Connection Diagnostics without logging Wi-Fi passwords or document content.
 */
public final class AppLog {
    public static final int MAX_ENTRIES = 60;
    private static final String[] RING = new String[MAX_ENTRIES];
    private static int head = 0; // next write index
    private static int count = 0;
    private static final SimpleDateFormat TIME_FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private AppLog() {}

    public static void log(String tag, String message) {
        String safeTag = (tag == null || tag.trim().isEmpty()) ? "APP" : tag.trim();
        String safeMsg = message == null ? "" : message.replace('\n', ' ').replace('\r', ' ').trim();
        if (safeMsg.length() > 300) {
            safeMsg = safeMsg.substring(0, 297) + "...";
        }
        String ts;
        synchronized (TIME_FMT) {
            ts = TIME_FMT.format(new Date());
        }
        String entry = ts + " [" + safeTag + "] " + safeMsg;
        synchronized (RING) {
            RING[head] = entry;
            head = (head + 1) % MAX_ENTRIES;
            if (count < MAX_ENTRIES) count++;
        }
    }

    public static List<String> getEntries() {
        List<String> out = new ArrayList<>();
        synchronized (RING) {
            int start = (head - count + MAX_ENTRIES) % MAX_ENTRIES;
            for (int i = 0; i < count; i++) {
                String e = RING[(start + i) % MAX_ENTRIES];
                if (e != null) out.add(e);
            }
        }
        return out;
    }

    public static String dump() {
        List<String> entries = getEntries();
        if (entries.isEmpty()) return "  (no events recorded yet)\n";
        StringBuilder sb = new StringBuilder();
        for (String e : entries) {
            sb.append("  ").append(e).append("\n");
        }
        return sb.toString();
    }

    public static int size() {
        synchronized (RING) {
            return count;
        }
    }

    public static void clear() {
        synchronized (RING) {
            for (int i = 0; i < MAX_ENTRIES; i++) RING[i] = null;
            head = 0;
            count = 0;
        }
    }
}
