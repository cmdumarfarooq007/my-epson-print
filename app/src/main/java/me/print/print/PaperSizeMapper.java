package me.print.print;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java mapper converting PWG IPP media-supported keywords into clean
 * Epson iPrint-style display labels and exact PDF page sizes in points (1/72 in).
 */
public final class PaperSizeMapper {

    public static final class PaperOption {
        public final String keyword;
        public final String label;
        public final int widthPts;
        public final int heightPts;

        public PaperOption(String keyword, String label, int widthPts, int heightPts) {
            this.keyword = keyword;
            this.label = label;
            this.widthPts = widthPts;
            this.heightPts = heightPts;
        }
    }

    private static final Pattern GENERIC_SIZE_PATTERN =
            Pattern.compile("^[^_]+_([^_]+)_([0-9]+(?:\\.[0-9]+)?)x([0-9]+(?:\\.[0-9]+)?)(mm|in)(?:_borderless)?$",
                    Pattern.CASE_INSENSITIVE);

    private static final Map<String, PaperOption> KNOWN = new LinkedHashMap<>();

    static {
        addKnown("na_index-4x6_4x6in", "4 x 6 in / 10 x 15 cm", 288, 432);
        addKnown("na_5x7_5x7in", "5 x 7 in / 127 x 178 mm", 360, 504);
        addKnown("na_govt-letter_8x10in", "8 x 10 in / 20 x 25 cm", 576, 720);
        addKnown("om_wide-16x9_102x181mm", "16:9 wide size (102 x 181 mm)", 289, 513);
        addKnown("om_hivision_101.6x180.6mm", "16:9 wide size (102 x 181 mm)", 288, 512);
        addKnown("oe_photo-16x9_4x7.1in", "16:9 wide size (102 x 181 mm)", 288, 511);
        addKnown("iso_a4_210x297mm", "A4 210 x 297 mm", 595, 842);
        addKnown("iso_a5_148x210mm", "A5 148 x 210 mm", 420, 595);
        addKnown("iso_a6_105x148mm", "A6 105 x 148 mm", 298, 420);
        addKnown("na_legal_8.5x14in", "Legal 8 1/2 x 14 in", 612, 1008);
        addKnown("om_indian-legal_215x345mm", "Indian-Legal 215 x 345 mm", 609, 978);
        addKnown("na_foolscap_8.5x13in", "Foolscap 8.5 x 13 in", 612, 936);
        addKnown("na_letter_8.5x11in", "Letter 8 1/2 x 11 in", 612, 792);
        addKnown("jis_b5_182x257mm", "B5 182 x 257 mm", 516, 729);
        addKnown("iso_b5_176x250mm", "B5 (ISO) 176 x 250 mm", 499, 709);
        addKnown("jis_b6_128x182mm", "B6 128 x 182 mm", 363, 516);
        addKnown("oe_photo-l_3.5x5in", "3.5 x 5 in / 89 x 127 mm", 252, 360);
        addKnown("jpn_hagaki_100x148mm", "Post Card 100 x 148 mm", 283, 420);
        addKnown("na_number-10_4.125x9.5in", "Envelope #10 4 1/8 x 9 1/2 in", 297, 684);
        addKnown("iso_c6_114x162mm", "Envelope C6 114 x 162 mm", 323, 459);
        addKnown("iso_dl_110x220mm", "Envelope DL 110 x 220 mm", 312, 624);
    }

    private static void addKnown(String keyword, String label, int wPts, int hPts) {
        KNOWN.put(keyword.toLowerCase(Locale.US), new PaperOption(keyword, label, wPts, hPts));
    }

    private PaperSizeMapper() {}

    /**
     * Maps a single PWG IPP media keyword to a PaperOption, or null if it should be skipped
     * (e.g. custom_min_*, custom_max_*, empty, or unparseable).
     */
    public static PaperOption mapKeyword(String rawKeyword) {
        if (rawKeyword == null) return null;
        String kw = rawKeyword.trim();
        if (kw.isEmpty()) return null;
        String lower = kw.toLowerCase(Locale.US);
        if (lower.startsWith("custom_min") || lower.startsWith("custom_max")) {
            return null;
        }

        PaperOption exact = KNOWN.get(lower);
        if (exact != null) return exact;

        if (lower.startsWith("oe_photo-16x9_")) {
            return new PaperOption(kw, "16:9 wide size (102 x 181 mm)", 289, 513);
        }

        Matcher m = GENERIC_SIZE_PATTERN.matcher(kw);
        if (!m.matches()) return null;

        String rawName = m.group(1);
        double wVal = Double.parseDouble(m.group(2));
        double hVal = Double.parseDouble(m.group(3));
        String unit = m.group(4).toLowerCase(Locale.US);

        double wPts = "mm".equals(unit) ? (wVal * 72.0 / 25.4) : (wVal * 72.0);
        double hPts = "mm".equals(unit) ? (hVal * 72.0 / 25.4) : (hVal * 72.0);

        String niceName = prettifyName(rawName);
        String label = niceName + " (" + trimNumber(wVal) + " x " + trimNumber(hVal) + " " + unit + ")";
        return new PaperOption(kw, label, Math.max(1, (int) Math.round(wPts)), Math.max(1, (int) Math.round(hPts)));
    }

    /**
     * Builds the dynamic Paper Size picker list from a printer's advertised media-supported keywords.
     * Falls back to A4 / Letter / 4x6 when the list is empty or contains no usable entries.
     */
    public static List<PaperOption> fromSupportedMedia(List<String> supportedMedia) {
        List<PaperOption> result = new ArrayList<>();
        if (supportedMedia != null) {
            Map<String, PaperOption> byLabel = new LinkedHashMap<>();
            for (String kw : supportedMedia) {
                PaperOption opt = mapKeyword(kw);
                if (opt == null) continue;
                if (!byLabel.containsKey(opt.label)) {
                    byLabel.put(opt.label, opt);
                }
            }
            result.addAll(byLabel.values());
        }
        if (result.isEmpty()) {
            return defaultOptions();
        }
        return result;
    }

    public static List<PaperOption> defaultOptions() {
        return Arrays.asList(
                KNOWN.get("iso_a4_210x297mm"),
                KNOWN.get("na_letter_8.5x11in"),
                KNOWN.get("na_index-4x6_4x6in")
        );
    }

    public static int indexForKeyword(List<PaperOption> options, String keyword) {
        if (options == null || options.isEmpty() || keyword == null) return 0;
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).keyword.equalsIgnoreCase(keyword)) return i;
        }
        // Fallback to A4 if present
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).keyword.equalsIgnoreCase("iso_a4_210x297mm")) return i;
        }
        return 0;
    }

    public static PaperOption resolveOption(String mediaKeyword, int fallbackPaperIdx) {
        if (mediaKeyword != null && !mediaKeyword.trim().isEmpty()) {
            PaperOption mapped = mapKeyword(mediaKeyword);
            if (mapped != null) return mapped;
        }
        if (fallbackPaperIdx == 1) return KNOWN.get("na_letter_8.5x11in");
        if (fallbackPaperIdx == 2) return KNOWN.get("na_index-4x6_4x6in");
        return KNOWN.get("iso_a4_210x297mm");
    }

    public static int legacyPaperIndex(String mediaKeyword) {
        if (mediaKeyword == null) return 0;
        String l = mediaKeyword.toLowerCase(Locale.US);
        if (l.startsWith("na_letter") || l.contains("_letter_")) return 1;
        if (l.contains("4x6")) return 2;
        return 0;
    }

    private static String prettifyName(String raw) {
        if (raw == null || raw.isEmpty()) return "Paper";
        String s = raw.replace('-', ' ').trim();
        StringBuilder sb = new StringBuilder();
        for (String part : s.split("\\s+")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            if (part.length() <= 3 && part.matches(".*[0-9].*")) {
                sb.append(part.toUpperCase(Locale.US));
            } else {
                sb.append(Character.toUpperCase(part.charAt(0)));
                if (part.length() > 1) sb.append(part.substring(1).toLowerCase(Locale.US));
            }
        }
        return sb.toString();
    }

    private static String trimNumber(double val) {
        if (Math.abs(val - Math.rint(val)) < 0.001) {
            return String.valueOf((int) Math.rint(val));
        }
        return String.format(Locale.US, "%.2f", val).replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
