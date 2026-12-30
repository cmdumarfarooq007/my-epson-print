package me.print.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java mapper converting IPP printer-state-reasons / job-state-reasons keywords
 * into clear, Epson iPrint-style mid-job alert banners with recovery guidance.
 */
public final class PrinterAlertMapper {

    public static final class Alert {
        public final String title;
        public final String guidance;
        public final boolean blocking;
        public final String rawReason;

        public Alert(String title, String guidance, boolean blocking, String rawReason) {
            this.title = title;
            this.guidance = guidance;
            this.blocking = blocking;
            this.rawReason = rawReason == null ? "" : rawReason;
        }
    }

    private PrinterAlertMapper() {}

    /**
     * Strips optional IPP severity suffixes (-error, -warning, -report) and normalizes case.
     */
    public static String normalizeReason(String raw) {
        if (raw == null) return "";
        String r = raw.trim().toLowerCase();
        if (r.endsWith("-error")) r = r.substring(0, r.length() - 6);
        else if (r.endsWith("-warning")) r = r.substring(0, r.length() - 8);
        else if (r.endsWith("-report")) r = r.substring(0, r.length() - 7);
        return r;
    }

    /**
     * Maps a single IPP reason keyword to an Alert, or null if benign/unknown.
     */
    public static Alert mapSingle(String rawReason) {
        String key = normalizeReason(rawReason);
        if (key.isEmpty() || "none".equals(key)) return null;

        if (key.contains("media-jam")) {
            return new Alert(
                    "Paper Jam",
                    "Clear the jammed paper carefully from the printer.",
                    true,
                    rawReason);
        }
        if (key.contains("media-empty") || key.contains("media-needed")) {
            return new Alert(
                    "Paper Out",
                    "Load paper in the tray, then tap Resume / wait for printer.",
                    true,
                    rawReason);
        }
        if (key.contains("cover-open") || key.contains("door-open") || key.contains("interlock-open")) {
            return new Alert(
                    "Cover Open",
                    "Close the printer scanner unit / cover.",
                    true,
                    rawReason);
        }
        if (key.contains("media-size-mismatch") || key.contains("wrong-paper")) {
            return new Alert(
                    "Paper Size Mismatch",
                    "Selected size doesn't match the loaded tray.",
                    true,
                    rawReason);
        }
        if (key.contains("marker-waste-full")) {
            return new Alert(
                    "Maintenance Box Full",
                    "Replace the printer maintenance box to continue printing.",
                    true,
                    rawReason);
        }
        if (key.contains("marker-waste-almost-full")) {
            return new Alert(
                    "Maintenance Box Nearly Full",
                    "Prepare a replacement maintenance box soon.",
                    false,
                    rawReason);
        }
        if (key.contains("marker-supply-empty") || key.contains("toner-empty")) {
            return new Alert(
                    "Ink Empty",
                    "Refill the empty ink tank to avoid print gaps.",
                    false,
                    rawReason);
        }
        if (key.contains("marker-supply-low")) {
            return new Alert(
                    "Ink Low",
                    "One or more ink tanks are running low.",
                    false,
                    rawReason);
        }
        if (key.contains("cleaning-page-requested")) {
            return new Alert(
                    "Head Cleaning in Progress",
                    "Please wait until printer maintenance finishes.",
                    false,
                    rawReason);
        }
        String rawLower = rawReason == null ? "" : rawReason.trim().toLowerCase();
        if (key.contains("paused") || rawLower.contains("other-error")) {
            return new Alert(
                    "Printer Paused / Error",
                    "Check the printer display and clear any alert to continue.",
                    true,
                    rawReason);
        }
        return null;
    }

    /**
     * Maps all supplied IPP reason keywords into deduplicated Alert entries.
     */
    public static List<Alert> mapAll(List<String> reasons) {
        List<Alert> out = new ArrayList<>();
        if (reasons == null) return out;
        for (String r : reasons) {
            Alert a = mapSingle(r);
            if (a == null) continue;
            boolean dup = false;
            for (Alert existing : out) {
                if (existing.title.equals(a.title)) {
                    dup = true;
                    break;
                }
            }
            if (!dup) out.add(a);
        }
        return out;
    }

    /**
     * Returns the most severe active alert (blocking alerts take priority over warnings).
     */
    public static Alert mostSevere(List<String> reasons) {
        Alert warning = null;
        for (Alert a : mapAll(reasons)) {
            if (a.blocking) return a;
            if (warning == null) warning = a;
        }
        return warning;
    }
}
