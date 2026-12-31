package me.print;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import me.print.model.PhotoItem;
import me.print.model.PrinterAlertMapper;
import me.print.model.PrinterCapabilities;
import me.print.net.EsclClient;
import me.print.print.OfficeConverter;
import me.print.print.PrintProgressMath;
import org.junit.Test;

public class FeatureGapsUnitTest {

    @Test
    public void printerAlertMapper_mapsBlockingAndWarningReasons() {
        assertNull(PrinterAlertMapper.mostSevere(Collections.singletonList("none")));

        PrinterAlertMapper.Alert paperOut = PrinterAlertMapper.mapSingle("media-empty-error");
        assertNotNull(paperOut);
        assertEquals("Paper Out", paperOut.title);
        assertTrue(paperOut.blocking);

        PrinterAlertMapper.Alert jam = PrinterAlertMapper.mapSingle("media-jam-warning");
        assertNotNull(jam);
        assertEquals("Paper Jam", jam.title);
        assertTrue(jam.blocking);

        PrinterAlertMapper.Alert cover = PrinterAlertMapper.mapSingle("cover-open");
        assertNotNull(cover);
        assertEquals("Cover Open", cover.title);
        assertTrue(cover.blocking);

        PrinterAlertMapper.Alert mismatch = PrinterAlertMapper.mapSingle("media-size-mismatch");
        assertNotNull(mismatch);
        assertEquals("Paper Size Mismatch", mismatch.title);
        assertTrue(mismatch.blocking);

        PrinterAlertMapper.Alert inkLow = PrinterAlertMapper.mapSingle("marker-supply-low-warning");
        assertNotNull(inkLow);
        assertEquals("Ink Low", inkLow.title);
        assertFalse(inkLow.blocking);

        PrinterAlertMapper.Alert wasteAlmost = PrinterAlertMapper.mapSingle("marker-waste-almost-full-warning");
        assertNotNull(wasteAlmost);
        assertEquals("Maintenance Box Nearly Full", wasteAlmost.title);
        assertFalse(wasteAlmost.blocking);

        PrinterAlertMapper.Alert wasteFull = PrinterAlertMapper.mapSingle("marker-waste-full");
        assertNotNull(wasteFull);
        assertEquals("Maintenance Box Full", wasteFull.title);
        assertTrue(wasteFull.blocking);

        PrinterAlertMapper.Alert interlock = PrinterAlertMapper.mapSingle("interlock-open-error");
        assertNotNull(interlock);
        assertEquals("Cover Open", interlock.title);
        assertTrue(interlock.blocking);

        PrinterAlertMapper.Alert cleaning = PrinterAlertMapper.mapSingle("cleaning-page-requested-warning");
        assertNotNull(cleaning);
        assertEquals("Head Cleaning in Progress", cleaning.title);
        assertFalse(cleaning.blocking);

        PrinterAlertMapper.Alert paused = PrinterAlertMapper.mapSingle("paused");
        assertNotNull(paused);
        assertEquals("Printer Paused / Error", paused.title);
        assertTrue(paused.blocking);

        PrinterAlertMapper.Alert otherErr = PrinterAlertMapper.mapSingle("other-error");
        assertNotNull(otherErr);
        assertEquals("Printer Paused / Error", otherErr.title);
        assertTrue(otherErr.blocking);

        // Blocking must win over warning in mostSevere()
        PrinterAlertMapper.Alert top = PrinterAlertMapper.mostSevere(
                Arrays.asList("marker-supply-low-warning", "media-jam", "marker-waste-almost-full"));
        assertNotNull(top);
        assertEquals("Paper Jam", top.title);
    }

    @Test
    public void printProgressMath_usesImpressionsCompletedMonotonically() {
        int p0 = PrintProgressMath.pollTotalWithImpressions(85, 0, 5, 0, 50);
        int p2 = PrintProgressMath.pollTotalWithImpressions(85, 2, 5, 1, 50);
        int p4 = PrintProgressMath.pollTotalWithImpressions(85, 4, 5, 2, 50);
        int p5 = PrintProgressMath.pollTotalWithImpressions(85, 5, 5, 3, 50);
        assertTrue(p2 > p0);
        assertTrue(p4 > p2);
        assertTrue(p5 >= p4);
        assertEquals(98, p5);

        assertEquals(6, PrintProgressMath.totalPhotoCopies(new int[]{1, 2, 3}));
        assertEquals(2, PrintProgressMath.totalPhotoCopies(new int[]{0, -1}));
    }

    @Test
    public void printerCapabilities_detectsCreateJobAndSendDocument() {
        PrinterCapabilities caps = new PrinterCapabilities();
        assertFalse(caps.supportsCreateJobAndSendDocument());
        caps.supportedOperations = Arrays.asList(0x0002, 0x0005, 0x0006, 0x0008);
        assertTrue(caps.supportsCreateJobAndSendDocument());
    }

    @Test
    public void photoItem_orderingRotationAndCopyMath() {
        PhotoItem a = new PhotoItem("content://a", 0, 2);
        PhotoItem b = new PhotoItem("content://b", 270, 3);
        PhotoItem c = new PhotoItem("content://c", 90, 150);
        assertEquals(99, c.copies); // clamped to 99
        b.rotate90();
        assertEquals(0, b.rotationDeg);

        List<PhotoItem> list = new ArrayList<>(Arrays.asList(a, b, c));
        assertEquals(2 + 3 + 99, PhotoItem.totalCopies(list));

        assertEquals(1, PhotoItem.move(list, 0, 1));
        assertEquals("content://b", list.get(0).uriString);
        assertEquals("content://a", list.get(1).uriString);

        // Out-of-bounds move is a safe no-op
        assertEquals(0, PhotoItem.move(list, 0, -1));
        assertEquals(2, PhotoItem.move(list, 2, 1));

        // Paper orientation defaults to portrait and toggles independently per photo
        assertFalse(a.landscapePage);
        assertFalse(b.landscapePage);
        a.landscapePage = true;
        assertTrue(a.landscapePage);
        assertFalse(b.landscapePage);
    }

    @Test
    public void officeConverter_parsesDocxXlsxPptxAndDetectsLegacy() {
        assertTrue(OfficeConverter.isOfficeMimeOrName(OfficeConverter.MIME_DOCX, "report.docx"));
        assertTrue(OfficeConverter.isLegacyBinaryOffice(OfficeConverter.MIME_DOC, "old.doc"));
        assertFalse(OfficeConverter.isLegacyBinaryOffice(OfficeConverter.MIME_DOCX, "modern.docx"));

        Map<String, String> docxMap = new HashMap<>();
        docxMap.put("word/document.xml",
                "<w:document><w:body>"
                        + "<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t>Hello &amp; Welcome</w:t></w:r></w:p>"
                        + "<w:p><w:r><w:t>Body text line.</w:t></w:r></w:p>"
                        + "</w:body></w:document>");
        List<OfficeConverter.TextBlock> docxBlocks = OfficeConverter.extractBlocks(docxMap);
        assertEquals(2, docxBlocks.size());
        assertTrue(docxBlocks.get(0).heading);
        assertEquals("Hello & Welcome", docxBlocks.get(0).text);
        assertEquals("Body text line.", docxBlocks.get(1).text);

        Map<String, String> xlsxMap = new HashMap<>();
        xlsxMap.put("xl/sharedStrings.xml", "<sst><si><t>Item</t></si><si><t>Price</t></si></sst>");
        xlsxMap.put("xl/worksheets/sheet1.xml",
                "<worksheet><sheetData><row><c t=\"s\"><v>0</v></c><c t=\"s\"><v>1</v></c></row></sheetData></worksheet>");
        List<OfficeConverter.TextBlock> xlsxBlocks = OfficeConverter.extractBlocks(xlsxMap);
        assertEquals(2, xlsxBlocks.size());
        assertTrue(xlsxBlocks.get(1).text.contains("Item"));
        assertTrue(xlsxBlocks.get(1).text.contains("Price"));

        Map<String, String> pptxMap = new HashMap<>();
        pptxMap.put("ppt/slides/slide1.xml", "<p:sld><a:p><a:r><a:t>Slide Title</a:t></a:r></a:p></p:sld>");
        List<OfficeConverter.TextBlock> pptxBlocks = OfficeConverter.extractBlocks(pptxMap);
        assertEquals(2, pptxBlocks.size());
        assertEquals("Slide 1", pptxBlocks.get(0).text);
        assertEquals("Slide Title", pptxBlocks.get(1).text);
    }

    @Test
    public void esclClient_parsesAdfDuplexCapabilityAndEmitsXml() {
        String xmlWithDuplex = "<scan:ScannerCapabilities>"
                + "<scan:Adf><scan:AdfSimplexInputCaps/><scan:AdfDuplexInputCaps/></scan:Adf>"
                + "</scan:ScannerCapabilities>";
        EsclClient.ScanCapabilities caps = new EsclClient.ScanCapabilities();
        EsclClient.parseCapabilitiesXml(xmlWithDuplex, caps);
        assertTrue(caps.hasAdf);
        assertTrue(caps.supportsAdfDuplex);

        String xmlNoDuplex = "<scan:ScannerCapabilities><scan:Platen/></scan:ScannerCapabilities>";
        EsclClient.ScanCapabilities caps2 = new EsclClient.ScanCapabilities();
        EsclClient.parseCapabilitiesXml(xmlNoDuplex, caps2);
        assertFalse(caps2.supportsAdfDuplex);

        String adfXml = EsclClient.buildScanXml("2.63", true, false, 2480, 3507,
                "Feeder", "RGB24", 300, "application/pdf", true);
        assertTrue(adfXml.contains("<scan:Duplex>true</scan:Duplex>"));

        String platenXml = EsclClient.buildScanXml("2.63", true, false, 2480, 3507,
                "Platen", "RGB24", 300, "image/jpeg", true);
        assertFalse(platenXml.contains("<scan:Duplex>true</scan:Duplex>"));
    }

    @Test
    public void lanHttp_blocksHttpsDowngradeAndNonHttpRedirects() {
        assertTrue(me.print.net.LanHttp.isSameHostRedirect(
                "http://192.168.223.1:631/ipp/print", "https://192.168.223.1:443/ipp/print"));
        assertFalse(me.print.net.LanHttp.isSameHostRedirect(
                "https://192.168.223.1:443/ipp/print", "http://192.168.223.1:631/ipp/print"));
        assertFalse(me.print.net.LanHttp.isSameHostRedirect(
                "http://192.168.223.1:80/a", "ftp://192.168.223.1/b"));
        assertFalse(me.print.net.LanHttp.isPrivateLanHost(null));
        assertTrue(me.print.net.LanHttp.isPrivateLanHost("fd00::1"));
    }

    @Test
    public void officeConverter_handlesSelfClosingCellsAndInlineStr() {
        List<String> shared = Arrays.asList("First", "Second");
        String sheetXml = "<worksheet><sheetData><row>"
                + "<c r=\"A1\" s=\"1\"/>"
                + "<c r=\"B1\" t=\"s\"><v>1</v></c>"
                + "<c r=\"C1\" t=\"inlineStr\"><is><t>Inline Text</t></is></c>"
                + "</row></sheetData></worksheet>";
        List<OfficeConverter.TextBlock> blocks = OfficeConverter.parseXlsxSheetBlocks(sheetXml, shared);
        assertEquals(1, blocks.size());
        assertTrue(blocks.get(0).text.contains("Second"));
        assertTrue(blocks.get(0).text.contains("Inline Text"));
    }

    @Test
    public void snmpClient_parsesRequestId() {
        byte[] req = me.print.net.SnmpClient.buildGetRequest("public",
                new int[]{1, 3, 6, 1, 2, 1, 43, 11, 1, 1, 6, 1, 1}, 123);
        // Flip GetRequest (0xA0) to GetResponse (0xA2) to verify request-id extraction
        for (int i = 0; i < req.length; i++) {
            if ((req[i] & 0xFF) == 0xA0) { req[i] = (byte) 0xA2; break; }
        }
        assertEquals(Integer.valueOf(123), me.print.net.SnmpClient.parseRequestId(req, req.length));
    }

    @Test
    public void paperSizeMapper_govtLetterIsNotStandardLetter() {
        assertEquals(1, me.print.print.PaperSizeMapper.legacyPaperIndex("na_letter_8.5x11in"));
        assertEquals(0, me.print.print.PaperSizeMapper.legacyPaperIndex("na_govt-letter_8x10in"));
        assertEquals(2, me.print.print.PaperSizeMapper.legacyPaperIndex("na_index-4x6_4x6in"));
    }

    @Test
    public void officeConverter_handlesBreaksTabsAndBooleans() {
        String docxXml = "<w:document><w:body><w:p>"
                + "<w:r><w:t>Line A</w:t><w:br/><w:t>Col1</w:t><w:tab/><w:t>Col2</w:t></w:r>"
                + "</w:p></w:body></w:document>";
        List<OfficeConverter.TextBlock> blocks = OfficeConverter.parseDocxBlocks(docxXml);
        assertEquals(2, blocks.size());
        assertEquals("Line A", blocks.get(0).text);
        assertEquals("Col1    Col2", blocks.get(1).text);

        String sheetXml = "<worksheet><sheetData><row>"
                + "<c r=\"A1\" t=\"b\"><v>1</v></c>"
                + "<c r=\"B1\" t=\"b\"><v>0</v></c>"
                + "</row></sheetData></worksheet>";
        List<OfficeConverter.TextBlock> sb = OfficeConverter.parseXlsxSheetBlocks(sheetXml, null);
        assertEquals(1, sb.size());
        assertEquals("TRUE  |  FALSE", sb.get(0).text);
    }

    @Test
    public void printProgressMath_resolveLiveProgress_prefersImpressionsThenSheetsThenKOctets() {
        // Real impressions: page 14 of 21 during 30..98% printing phase
        me.print.print.PrintProgressMath.LiveSnapshot imp =
                me.print.print.PrintProgressMath.resolveLiveProgress(30, 14, 21, -1, -1, -1, -1, 21, false, 1, 100);
        assertTrue(imp.hasRealCount);
        assertEquals(14, imp.pageCompleted);
        assertEquals(21, imp.pageTotal);
        assertEquals(66, imp.pageBarPct);
        assertTrue(imp.totalPct >= 70 && imp.totalPct <= 80);

        // Duplex fallback to physical sheets when impressions is 0
        me.print.print.PrintProgressMath.LiveSnapshot sh =
                me.print.print.PrintProgressMath.resolveLiveProgress(30, 0, 21, 7, 11, -1, -1, 21, true, 1, 100);
        assertTrue(sh.hasRealCount);
        assertEquals(7, sh.pageCompleted);
        assertEquals(11, sh.pageTotal);
        assertEquals(63, sh.pageBarPct);

        // Buffer consumption fallback: k-octets processed
        me.print.print.PrintProgressMath.LiveSnapshot ko =
                me.print.print.PrintProgressMath.resolveLiveProgress(30, -1, -1, -1, -1, 500, 1000, 10, false, 1, 100);
        assertFalse(ko.hasRealCount);
        assertEquals(50, ko.pageBarPct);
        assertTrue(ko.totalPct >= 60 && ko.totalPct <= 70);
    }

    @Test
    public void printerWifiHelper_stickyBindingAndAutoDiscoveryRules() {
        // Same SSID + alive -> keep existing bind
        assertTrue(me.print.net.PrinterWifiHelper.shouldKeepExistingBinding(
                "DIRECT-AA-EPSON-L6460", true, "direct-aa-epson-l6460"));
        // Same SSID + dead -> re-bind
        assertFalse(me.print.net.PrinterWifiHelper.shouldKeepExistingBinding(
                "DIRECT-AA-EPSON-L6460", false, "DIRECT-AA-EPSON-L6460"));
        // Different SSID -> re-bind
        assertFalse(me.print.net.PrinterWifiHelper.shouldKeepExistingBinding(
                "DIRECT-AA-EPSON-L6460", true, "DIRECT-BB-EPSON-L6390"));

        // Blank SSID with 192.168.223.1 must NOT drop the Wi-Fi Direct bind
        assertFalse(me.print.net.PrinterWifiHelper.shouldReleaseForTarget(
                "DIRECT-AA-EPSON-L6460", "", "192.168.223.1"));
        // Explicit Router IP SHOULD release Wi-Fi Direct bind
        assertTrue(me.print.net.PrinterWifiHelper.shouldReleaseForTarget(
                "DIRECT-AA-EPSON-L6460", "", "192.168.1.50"));
        // Switching to a different SSID SHOULD release
        assertTrue(me.print.net.PrinterWifiHelper.shouldReleaseForTarget(
                "DIRECT-AA-EPSON-L6460", "DIRECT-BB-EPSON-L6390", "192.168.223.1"));

        // Auto-discovery must stay quiet when bound & live printers exist (unless forced/modeChanged)
        assertFalse(me.print.net.PrinterWifiHelper.shouldTriggerAutoDiscovery(
                false, true, false, true, true, 60_000L, 30_000L));
        // Forced refresh always runs
        assertTrue(me.print.net.PrinterWifiHelper.shouldTriggerAutoDiscovery(
                true, true, false, true, true, 1_000L, 30_000L));
        // Mode change always runs
        assertTrue(me.print.net.PrinterWifiHelper.shouldTriggerAutoDiscovery(
                false, true, true, true, true, 1_000L, 30_000L));
        // Unbound Router mode respects cooldown
        assertFalse(me.print.net.PrinterWifiHelper.shouldTriggerAutoDiscovery(
                false, true, false, true, false, 5_000L, 30_000L));
        assertTrue(me.print.net.PrinterWifiHelper.shouldTriggerAutoDiscovery(
                false, true, false, true, false, 35_000L, 30_000L));
    }

    @Test
    public void dynamicPrinterCards_orderStableToggle_keepsL6460LeftAndL6390Right() {
        me.print.model.PrinterInfo p6390 = new me.print.model.PrinterInfo("EPSON L6390 Series", "192.168.223.1");
        p6390.wifiSsid = "DIRECT-AA-EPSON-L6390 Series";
        me.print.model.PrinterInfo p6460 = new me.print.model.PrinterInfo("EPSON L6460 Series", "192.168.223.1");
        p6460.wifiSsid = "DIRECT-BB-EPSON-L6460 Series";

        java.util.List<me.print.model.PrinterInfo> input = java.util.Arrays.asList(p6390, p6460);
        java.util.List<me.print.model.PrinterInfo> sorted = me.print.ui.DynamicPrinterCardsHelper.orderStableToggle(input);
        assertEquals("EPSON L6460 Series", sorted.get(0).name);
        assertEquals("EPSON L6390 Series", sorted.get(1).name);

        // Even if already in right order, remains L6460 left / L6390 right
        java.util.List<me.print.model.PrinterInfo> sorted2 = me.print.ui.DynamicPrinterCardsHelper.orderStableToggle(sorted);
        assertEquals("EPSON L6460 Series", sorted2.get(0).name);
        assertEquals("EPSON L6390 Series", sorted2.get(1).name);
    }

    @Test
    public void printDensityHelper_clampLabelsAndLutBehavior() {
        assertEquals(-4, me.print.print.PrintDensityHelper.clamp(-9));
        assertEquals(4, me.print.print.PrintDensityHelper.clamp(9));
        assertEquals("±0", me.print.print.PrintDensityHelper.formatValue(0));
        assertEquals("+3", me.print.print.PrintDensityHelper.formatValue(3));
        assertEquals("-2", me.print.print.PrintDensityHelper.formatValue(-2));

        assertEquals("Low (-2)", me.print.print.PrintDensityHelper.formatRowSummary(-2));
        assertEquals("Standard (±0)", me.print.print.PrintDensityHelper.formatRowSummary(0));
        assertEquals("High (+2)", me.print.print.PrintDensityHelper.formatRowSummary(2));
        assertEquals("Manual (+4)", me.print.print.PrintDensityHelper.formatRowSummary(4));
        assertEquals("Manual (-1)", me.print.print.PrintDensityHelper.formatRowSummary(-1));

        int[] id = me.print.print.PrintDensityHelper.buildLut(0);
        int[] light = me.print.print.PrintDensityHelper.buildLut(-3);
        int[] dark = me.print.print.PrintDensityHelper.buildLut(3);
        assertEquals(0, id[0]);
        assertEquals(255, id[255]);
        assertEquals(128, id[128]);
        assertEquals(0, light[0]);
        assertEquals(255, light[255]);
        assertEquals(0, dark[0]);
        assertEquals(255, dark[255]);
        // Lighter raises midtone brightness; darker lowers midtone value (heavier ink)
        assertTrue(light[128] > id[128]);
        assertTrue(dark[128] < id[128]);
    }

    @Test
    public void pwgRasterEncoder_packBitsRoundTrip_matchesPwg51024Spec() throws Exception {
        // Strict PWG 5102.4 Section 4.3.2 decoder:
        //   0x00..0x7F -> repeat next pixel (cmd + 1) times
        //   0x81..0xFF -> copy next (257 - cmd) literal pixels
        //   0x80       -> forbidden/no-op (must never be emitted)
        int[][] cases = new int[][]{
                {1, 1},      // 1-pixel gray
                {1, 3},      // 1-pixel RGB
                {2, 3},      // 2 literal RGB pixels
                {128, 3},    // exact max literal chunk
                {129, 3},    // literal chunk boundary + 1 isolated pixel
                {300, 3},    // multi-chunk mixed literals & runs
                {1240, 1},   // typical A4 150 DPI gray row
                {1240, 3}    // typical A4 150 DPI RGB row
        };
        for (int[] c : cases) {
            int w = c[0];
            int bpp = c[1];
            byte[] src = new byte[w * bpp];
            for (int x = 0; x < w; x++) {
                // Mix long runs (white margins), short runs, and alternating literals
                if (x < w / 6 || (x > w / 2 && x < (w / 2) + 150)) {
                    for (int k = 0; k < bpp; k++) src[x * bpp + k] = (byte) 0xFF;
                } else if (x == w - 1) {
                    for (int k = 0; k < bpp; k++) src[x * bpp + k] = (byte) (0x42 + k);
                } else {
                    for (int k = 0; k < bpp; k++) src[x * bpp + k] = (byte) ((x * 37 + k * 71) & 0xFF);
                }
            }

            java.io.ByteArrayOutputStream enc = new java.io.ByteArrayOutputStream();
            me.print.print.PwgRasterEncoder.encodePackBitsRow(enc, src, w, bpp);
            byte[] data = enc.toByteArray();

            java.io.ByteArrayOutputStream dec = new java.io.ByteArrayOutputStream();
            int idx = 0;
            while (idx < data.length) {
                int cmd = data[idx++] & 0xFF;
                assertTrue("0x80 must never be emitted", cmd != 0x80);
                if (cmd <= 127) {
                    int count = cmd + 1;
                    assertTrue("Truncated repeat pixel", idx + bpp <= data.length);
                    for (int r = 0; r < count; r++) {
                        dec.write(data, idx, bpp);
                    }
                    idx += bpp;
                } else {
                    int count = 257 - cmd;
                    assertTrue("Truncated literal run", idx + count * bpp <= data.length);
                    dec.write(data, idx, count * bpp);
                    idx += count * bpp;
                }
            }
            assertEquals("Round-trip length mismatch for w=" + w + " bpp=" + bpp, src.length, dec.size());
            org.junit.Assert.assertArrayEquals("Round-trip bytes mismatch for w=" + w + " bpp=" + bpp, src, dec.toByteArray());
        }
    }
}
