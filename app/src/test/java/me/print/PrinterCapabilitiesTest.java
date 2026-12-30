package me.print;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import me.print.model.PrinterCapabilities;
import me.print.net.LocalPrefs;
import org.junit.Test;

public class PrinterCapabilitiesTest {

    @Test
    public void duplexColor_l6460AndL6390_preservesAllSupportedOptions() {
        PrinterCapabilities caps = new PrinterCapabilities();
        caps.fromPrinter = true;
        caps.supportsDuplexLongEdge = true;
        caps.supportsDuplexShortEdge = true;
        caps.supportsColor = true;
        caps.supportsBorderless = true;
        caps.supportedMedia = Arrays.asList("iso_a4_210x297mm", "na_letter_8.5x11in", "na_index-4x6_4x6in");
        caps.supportedMediaTypes = Arrays.asList("stationery", "photographic-glossy");
        caps.supportedMediaSources = Arrays.asList("auto", "main");
        caps.supportedQualities = Arrays.asList(3, 4, 5);

        LocalPrefs.PrintSettings s = new LocalPrefs.PrintSettings();
        s.duplexIdx = 1; // Long edge
        s.grayscale = false;
        s.borderless = true;
        s.paper = 0; // A4
        s.mediaTypeIdx = 1; // Glossy
        s.paperSourceIdx = 1; // Main
        s.qualityIdx = 2; // High

        caps.clamp(s);
        assertEquals(1, s.duplexIdx);
        assertFalse(s.grayscale);
        assertTrue(s.borderless);
        assertEquals(0, s.paper);
        assertEquals(1, s.mediaTypeIdx);
        assertEquals(1, s.paperSourceIdx);
        assertEquals(2, s.qualityIdx);
    }

    @Test
    public void simplexColor_clampsDuplexAndBorderless() {
        PrinterCapabilities caps = new PrinterCapabilities();
        caps.fromPrinter = true;
        caps.supportsDuplexLongEdge = false;
        caps.supportsDuplexShortEdge = false;
        caps.supportsColor = true;
        caps.supportsBorderless = false;
        caps.supportedMediaSources = Collections.singletonList("main");
        caps.supportedQualities = Arrays.asList(3, 4);

        LocalPrefs.PrintSettings s = new LocalPrefs.PrintSettings();
        s.duplexIdx = 2; // Short edge -> must clamp to 0 (Off)
        s.grayscale = false;
        s.borderless = true; // must clamp to false
        s.paperSourceIdx = 2; // Rear -> must clamp to 0
        s.qualityIdx = 2; // High (5) -> must clamp to Standard (4 => idx 1)

        caps.clamp(s);
        assertEquals(0, s.duplexIdx);
        assertFalse(s.grayscale);
        assertFalse(s.borderless);
        assertEquals(0, s.paperSourceIdx);
        assertEquals(1, s.qualityIdx);
    }

    @Test
    public void simplexMono_forcesGrayscaleAndOneSided() {
        PrinterCapabilities caps = new PrinterCapabilities();
        caps.fromPrinter = true;
        caps.supportsDuplexLongEdge = false;
        caps.supportsDuplexShortEdge = false;
        caps.supportsColor = false;
        caps.supportsBorderless = false;

        LocalPrefs.PrintSettings s = new LocalPrefs.PrintSettings();
        s.duplexIdx = 1;
        s.grayscale = false;
        s.borderless = true;

        caps.clamp(s);
        assertEquals(0, s.duplexIdx);
        assertTrue(s.grayscale);
        assertFalse(s.borderless);
    }

    @Test
    public void findBorderlessMediaKeyword_matchesAdvertisedSuffixOrFallsBack() {
        PrinterCapabilities caps = new PrinterCapabilities();
        caps.supportedMedia = Arrays.asList(
                "iso_a4_210x297mm",
                "na_index-4x6_4x6in",
                "na_index-4x6_4x6in_borderless"
        );
        assertEquals("na_index-4x6_4x6in_borderless",
                caps.findBorderlessMediaKeyword("na_index-4x6_4x6in"));
        assertEquals("iso_a4_210x297mm",
                caps.findBorderlessMediaKeyword("iso_a4_210x297mm"));
    }

    @Test
    public void matchesAlternatePaperSourceAndMediaTypeKeywords() {
        PrinterCapabilities caps = new PrinterCapabilities();
        caps.fromPrinter = true;
        caps.supportedMediaSources = Arrays.asList("auto-select", "tray-1", "by-pass-tray");
        caps.supportedMediaTypes = Arrays.asList("stationery-inkjet", "photographic-semi-gloss", "stationery-coated");

        assertTrue(caps.supportsPaperSourceIndex(0));
        assertTrue(caps.supportsPaperSourceIndex(1));
        assertTrue(caps.supportsPaperSourceIndex(2));
        assertTrue(caps.supportsMediaTypeIndex(0));
        assertTrue(caps.supportsMediaTypeIndex(1));
        assertTrue(caps.supportsMediaTypeIndex(2));
    }
}
