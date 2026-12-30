package me.print.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import me.print.net.LocalPrefs;

/**
 * Pure-Java representation of a printer's advertised IPP capabilities.
 * Cached per printer uniqueKey in LocalPrefs so PrintSettingsActivity can
 * hide unsupported options immediately and clamp stale settings before printing.
 */
public class PrinterCapabilities implements Serializable {
    public boolean fromPrinter = false;

    public boolean supportsDuplexLongEdge = true;
    public boolean supportsDuplexShortEdge = true;
    public boolean supportsColor = true;
    public boolean supportsBorderless = true;

    public List<String> supportedMedia = new ArrayList<>();
    public List<String> supportedMediaTypes = new ArrayList<>();
    public List<String> supportedMediaSources = new ArrayList<>();
    public List<Integer> supportedQualities = new ArrayList<>();
    public List<String> supportedFormats = new ArrayList<>();
    public List<Integer> supportedOperations = new ArrayList<>();
    public List<String> supportedColorModes = new ArrayList<>();
    public String pwgSheetBack = "";

    public String findBorderlessMediaKeyword(String baseKeyword) {
        if (baseKeyword == null || baseKeyword.trim().isEmpty()) return baseKeyword;
        String lower = baseKeyword.trim().toLowerCase();
        for (String m : supportedMedia) {
            if (m == null) continue;
            String ml = m.trim().toLowerCase();
            if (ml.contains("borderless") && ml.startsWith(lower)) {
                return m.trim();
            }
        }
        return baseKeyword;
    }

    public boolean supportsCreateJobAndSendDocument() {
        return supportedOperations.contains(0x0005) && supportedOperations.contains(0x0006);
    }

    public boolean supportsAnyDuplex() {
        return supportsDuplexLongEdge || supportsDuplexShortEdge;
    }

    /**
     * Safely downgrades any PrintSettings option that this printer does not support.
     * Mutates {@code s} in place and returns it.
     */
    public LocalPrefs.PrintSettings clamp(LocalPrefs.PrintSettings s) {
        if (s == null) return null;

        // Duplex (0 = Off, 1 = Long edge, 2 = Short edge)
        if (!supportsAnyDuplex()) {
            s.duplexIdx = 0;
        } else if (s.duplexIdx == 1 && !supportsDuplexLongEdge) {
            s.duplexIdx = supportsDuplexShortEdge ? 2 : 0;
        } else if (s.duplexIdx == 2 && !supportsDuplexShortEdge) {
            s.duplexIdx = supportsDuplexLongEdge ? 1 : 0;
        }

        // Color
        if (!supportsColor) {
            s.grayscale = true;
        }

        // Borderless
        if (!supportsBorderless) {
            s.borderless = false;
        }

        // Paper Source (0 = auto, 1 = main/tray-1/cassette, 2 = rear/bypass)
        if (fromPrinter && !supportedMediaSources.isEmpty()) {
            if (supportedMediaSources.size() <= 1) {
                s.paperSourceIdx = 0;
            } else if (!supportsPaperSourceIndex(s.paperSourceIdx)) {
                if (supportsPaperSourceIndex(0)) s.paperSourceIdx = 0;
                else if (supportsPaperSourceIndex(1)) s.paperSourceIdx = 1;
                else if (supportsPaperSourceIndex(2)) s.paperSourceIdx = 2;
                else s.paperSourceIdx = 0;
            }
        }

        // Print Quality (0 = Draft/3, 1 = Standard/4, 2 = High/5)
        if (fromPrinter && !supportedQualities.isEmpty()) {
            int qVal = s.qualityIdx == 0 ? 3 : (s.qualityIdx == 2 ? 5 : 4);
            if (!supportedQualities.contains(qVal)) {
                if (supportedQualities.contains(4)) s.qualityIdx = 1;
                else if (supportedQualities.contains(3)) s.qualityIdx = 0;
                else if (supportedQualities.contains(5)) s.qualityIdx = 2;
            }
        }

        // Unconditionally clamp indices so callers never hit ArrayIndexOutOfBoundsException
        s.mediaTypeIdx = Math.max(0, Math.min(2, s.mediaTypeIdx));
        s.paperSourceIdx = Math.max(0, Math.min(2, s.paperSourceIdx));
        s.qualityIdx = Math.max(0, Math.min(2, s.qualityIdx));
        s.duplexIdx = Math.max(0, Math.min(2, s.duplexIdx));

        // Paper Size (prefer dynamic mediaKeyword from printer's supportedMedia)
        if (fromPrinter && !supportedMedia.isEmpty()) {
            List<me.print.print.PaperSizeMapper.PaperOption> options =
                    me.print.print.PaperSizeMapper.fromSupportedMedia(supportedMedia);
            if (s.mediaKeyword != null && !s.mediaKeyword.trim().isEmpty()) {
                int idx = me.print.print.PaperSizeMapper.indexForKeyword(options, s.mediaKeyword);
                s.mediaKeyword = options.get(idx).keyword;
                s.paper = me.print.print.PaperSizeMapper.legacyPaperIndex(s.mediaKeyword);
            } else if (!supportsPaperIndex(s.paper)) {
                s.mediaKeyword = options.get(0).keyword;
                s.paper = me.print.print.PaperSizeMapper.legacyPaperIndex(s.mediaKeyword);
            }
        }

        // Media Type (0 = Plain, 1 = Glossy, 2 = Matte/Coated)
        if (fromPrinter && !supportedMediaTypes.isEmpty()) {
            if (!supportsMediaTypeIndex(s.mediaTypeIdx)) {
                if (supportsMediaTypeIndex(0)) s.mediaTypeIdx = 0;
                else if (supportsMediaTypeIndex(1)) s.mediaTypeIdx = 1;
                else if (supportsMediaTypeIndex(2)) s.mediaTypeIdx = 2;
            }
        }

        return s;
    }

    public boolean supportsPaperIndex(int paperIdx) {
        if (!fromPrinter || supportedMedia.isEmpty()) return true;
        String needle = paperIdx == 1 ? "_letter_" : (paperIdx == 2 ? "4x6" : "_a4_");
        for (String m : supportedMedia) {
            if (m != null && m.toLowerCase().contains(needle)) return true;
        }
        return false;
    }

    public boolean supportsMediaTypeIndex(int typeIdx) {
        if (!fromPrinter || supportedMediaTypes.isEmpty()) return true;
        for (String t : supportedMediaTypes) {
            if (t == null) continue;
            String l = t.toLowerCase(java.util.Locale.US);
            if (typeIdx == 0 && (l.equals("stationery") || l.contains("plain") || l.contains("inkjet"))) return true;
            if (typeIdx == 1 && (l.contains("glossy") || l.contains("photographic") || l.contains("semi-gloss") || l.contains("luster"))) return true;
            if (typeIdx == 2 && (l.contains("coated") || l.contains("matte"))) return true;
        }
        return false;
    }

    public boolean supportsQualityIndex(int qualityIdx) {
        if (!fromPrinter || supportedQualities.isEmpty()) return true;
        int val = qualityIdx == 0 ? 3 : (qualityIdx == 2 ? 5 : 4);
        return supportedQualities.contains(val);
    }

    public boolean supportsPaperSourceIndex(int sourceIdx) {
        if (!fromPrinter || supportedMediaSources.isEmpty()) return true;
        for (String s : supportedMediaSources) {
            if (s == null) continue;
            String l = s.toLowerCase(java.util.Locale.US);
            if (sourceIdx == 0 && (l.equals("auto") || l.equals("auto-select"))) return true;
            if (sourceIdx == 1 && (l.equals("main") || l.contains("tray-1") || l.contains("cassette"))) return true;
            if (sourceIdx == 2 && (l.contains("rear") || l.contains("by-pass") || l.contains("bypass") || l.contains("manual"))) return true;
        }
        return false;
    }

    public static boolean containsIgnoreCase(List<String> list, String target) {
        if (list == null || target == null) return false;
        for (String s : list) {
            if (s != null && s.equalsIgnoreCase(target)) return true;
        }
        return false;
    }
}
