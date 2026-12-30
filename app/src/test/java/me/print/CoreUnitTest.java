package me.print;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import me.print.model.PrinterInfo;
import me.print.net.IppClient;
import me.print.net.LanHttp;
import me.print.print.PrintHelper;
import org.junit.Test;

public class CoreUnitTest {

    @Test
    public void parsePageRange_allAndEmpty() {
        List<Integer> all = PrintHelper.parsePageRange("All", 4);
        assertEquals(Arrays.asList(0, 1, 2, 3), all);

        List<Integer> empty = PrintHelper.parsePageRange("", 3);
        assertEquals(Arrays.asList(0, 1, 2), empty);
    }

    @Test
    public void parsePageRange_singlePageOneOnly() {
        List<Integer> p1 = PrintHelper.parsePageRange("1-1", 7);
        assertEquals(Arrays.asList(0), p1);

        List<Integer> p3 = PrintHelper.parsePageRange("3", 7);
        assertEquals(Arrays.asList(2), p3);
    }

    @Test
    public void parsePageRange_reversedAndCommasAndClamped() {
        List<Integer> rev = PrintHelper.parsePageRange("5-3", 7);
        assertEquals(Arrays.asList(2, 3, 4), rev);

        List<Integer> mix = PrintHelper.parsePageRange("1-2, 4, 99", 5);
        assertEquals(Arrays.asList(0, 1, 3), mix);
    }

    @Test
    public void printerUniqueKey_supportsDualWifiDirectSameIp() {
        PrinterInfo l6390 = new PrinterInfo("EPSON L6390 Series", "192.168.223.1");
        l6390.wifiSsid = "DIRECT-AA-EPSON-L6390";

        PrinterInfo l6460 = new PrinterInfo("EPSON L6460 Series", "192.168.223.1");
        l6460.wifiSsid = "DIRECT-BB-EPSON-L6460";

        assertNotEquals(l6390.getUniqueKey(), l6460.getUniqueKey());
    }

    @Test
    public void lanHttp_blocksCrossHostRedirects() {
        assertTrue(LanHttp.isSameHostRedirect(
                "http://192.168.1.50:631/ipp/print",
                "https://192.168.1.50:443/ipp/print"));
        assertTrue(LanHttp.isSameHostRedirect(
                "http://192.168.1.50:80/eSCL/ScanJobs",
                "/eSCL/ScanJobs/1234"));
        assertFalse(LanHttp.isSameHostRedirect(
                "http://192.168.1.50:631/ipp/print",
                "https://evil.example.com/ipp/print"));
    }

    @Test
    public void lanHttp_detectsPrivateLanHosts() {
        assertTrue(LanHttp.isPrivateLanHost("192.168.223.1"));
        assertTrue(LanHttp.isPrivateLanHost("192.168.1.50"));
        assertTrue(LanHttp.isPrivateLanHost("10.0.0.5"));
        assertTrue(LanHttp.isPrivateLanHost("epson-l6460.local"));
        assertFalse(LanHttp.isPrivateLanHost("8.8.8.8"));
        assertFalse(LanHttp.isPrivateLanHost("example.com"));
    }

    @Test
    public void ippConstants_matchRfc8011() {
        assertEquals(0x040A, IppClient.IPP_FORMAT_NOT_SUPPORTED);
        assertEquals(0x0507, IppClient.IPP_SERVER_BUSY);
        assertEquals(9, IppClient.JOB_STATE_COMPLETED);
    }

    @Test
    public void printerInfo_ippUriMatchesTlsFlag() {
        PrinterInfo p = new PrinterInfo("EPSON L6460 Series", "192.168.223.1");
        p.ippUseTls = false;
        assertEquals("ipp://192.168.223.1:631/ipp/print", p.getIppUri());
        p.ippUseTls = true;
        assertEquals("ipps://192.168.223.1:631/ipp/print", p.getIppUri());
    }

    @Test
    public void epsonDirectSsid_detectionAndModelName() {
        assertTrue(me.print.net.PrinterWifiHelper.isEpsonDirectSsid("DIRECT-RF-EPSON-L6460 Series"));
        assertTrue(me.print.net.PrinterWifiHelper.isEpsonDirectSsid("DIRECT-AB-EPSON-L6390 Series"));
        assertFalse(me.print.net.PrinterWifiHelper.isEpsonDirectSsid("HomeWiFi-5G"));
        assertEquals("EPSON L6460 Series",
                me.print.net.PrinterWifiHelper.extractModelFromDirectSsid("DIRECT-RF-EPSON-L6460 Series"));
    }

    @Test
    public void esclCapabilitySelection_picksAdvertisedOptionsAndNearestDpi() {
        List<String> formats = Arrays.asList("image/jpeg", "application/octet-stream");
        assertEquals("image/jpeg", me.print.net.EsclClient.chooseBestOption("application/pdf", formats, "image/jpeg"));
        assertEquals("image/jpeg", me.print.net.EsclClient.chooseBestOption("image/jpeg", formats, "application/pdf"));

        List<String> colors = Arrays.asList("RGB24", "Grayscale8");
        assertEquals("RGB24", me.print.net.EsclClient.chooseBestOption("BlackAndWhite1", colors, "RGB24"));
        assertEquals("Grayscale8", me.print.net.EsclClient.chooseBestOption("grayscale8", colors, "RGB24"));

        List<Integer> dpis = Arrays.asList(100, 200, 300, 600);
        assertEquals(200, me.print.net.EsclClient.chooseNearestDpi(150, dpis));
        assertEquals(300, me.print.net.EsclClient.chooseNearestDpi(300, dpis));
        assertEquals(600, me.print.net.EsclClient.chooseNearestDpi(1200, dpis));
    }

    @Test
    public void friendlyError_hidesRawCodesFromTitle() {
        me.print.ui.FriendlyError.Described busy = me.print.ui.FriendlyError.describe("Scanner returned HTTP 409");
        assertEquals("Printer Is Busy", busy.title);
        assertFalse(busy.message.contains("409"));

        me.print.ui.FriendlyError.Described fmt = me.print.ui.FriendlyError.describe("IPP error 0x40a");
        assertEquals("Cannot Print Directly", fmt.title);
        assertFalse(fmt.message.contains("0x40a"));

        me.print.ui.FriendlyError.Described cert = me.print.ui.FriendlyError.describe("Certificate mismatch for 192.168.223.1");
        assertEquals("Printer Security Update Needed", cert.title);
        assertTrue(cert.rawDetails.contains("Certificate mismatch"));
    }

    @Test
    public void pdfPasswordHelper_detectsPasswordErrors() {
        assertTrue(me.print.print.PdfPasswordHelper.isPasswordException(new SecurityException("password required")));
        assertTrue(me.print.print.PdfPasswordHelper.isPasswordException(new RuntimeException("Incorrect Password")));
        assertFalse(me.print.print.PdfPasswordHelper.isPasswordException(new RuntimeException("File not found")));
        assertFalse(me.print.print.PdfPasswordHelper.isPasswordException(null));
    }

    @Test
    public void printerDeduplicate_prefersRouterOverWifiDirectForSameModel() {
        PrinterInfo directL6460 = new PrinterInfo("EPSON L6460 Series", "192.168.223.1");
        directL6460.wifiSsid = "DIRECT-RF-EPSON-L6460 Series";

        PrinterInfo routerL6460 = new PrinterInfo("L6460 Series", "192.168.1.55");
        routerL6460.wifiSsid = "";

        PrinterInfo directL6390 = new PrinterInfo("EPSON L6390 Series", "192.168.223.1");
        directL6390.wifiSsid = "DIRECT-AA-EPSON-L6390 Series";

        List<PrinterInfo> deduped = PrinterInfo.deduplicatePreferRouter(
                Arrays.asList(directL6460, routerL6460, directL6390));
        assertEquals(2, deduped.size());
        assertEquals("192.168.1.55", deduped.get(0).host);
        assertEquals("192.168.223.1", deduped.get(1).host);
    }

    @Test
    public void snmpClient_encodesOidAndGetRequest() {
        byte[] oid = me.print.net.SnmpClient.encodeOid(new int[]{1, 3, 6, 1, 2, 1, 43});
        assertEquals(0x2B, oid[0] & 0xFF); // 1*40 + 3 = 43 = 0x2B
        byte[] req = me.print.net.SnmpClient.buildGetRequest("public",
                new int[]{1, 3, 6, 1, 2, 1, 43, 11, 1, 1, 6, 1, 1}, 42);
        assertEquals(0x30, req[0] & 0xFF); // ASN.1 SEQUENCE
        assertTrue(req.length > 20);
    }

    @Test
    public void ippCancelResult_andJobStates() {
        IppClient.CancelResult cr = new IppClient.CancelResult();
        assertFalse(cr.accepted);
        assertEquals(-1, cr.ippStatus);
        assertEquals(7, IppClient.JOB_STATE_CANCELED);
        assertEquals(8, IppClient.JOB_STATE_ABORTED);
        assertEquals(9, IppClient.JOB_STATE_COMPLETED);
    }

    @Test
    public void printProgressMath_isMonotonicAcrossAllModes() {
        // Single-page PDF / photo
        int prev = 0;
        for (int p = 0; p <= 100; p += 20) {
            int cur = me.print.print.PrintProgressMath.singleUploadTotal(p);
            assertTrue("single upload decreased: " + cur + " < " + prev, cur >= prev);
            prev = cur;
        }
        assertEquals(85, prev);
        for (int a = 0; a < 30; a++) {
            int cur = me.print.print.PrintProgressMath.pollTotal(85, a, 30);
            assertTrue("single poll decreased: " + cur + " < " + prev, cur >= prev);
            assertTrue(cur <= 98);
            prev = cur;
        }
        assertEquals(98, prev);

        // Multi-page (4 pages)
        prev = 0;
        for (int i = 0; i < 4; i++) {
            int r = me.print.print.PrintProgressMath.multiJobRenderTotal(i, 4);
            assertTrue("multi render decreased: " + r + " < " + prev, r >= prev);
            prev = r;
            for (int p = 0; p <= 100; p += 25) {
                int u = me.print.print.PrintProgressMath.multiJobUploadTotal(i, 4, p);
                assertTrue("multi upload decreased: " + u + " < " + prev, u >= prev);
                prev = u;
            }
        }
        assertEquals(90, prev);
        assertTrue(me.print.print.PrintProgressMath.pollTotal(90, 59, 60) >= 90);
        assertEquals(98, me.print.print.PrintProgressMath.pollTotal(90, 59, 60));

        // PWG duplex encode (0..35) -> upload (35..85) -> poll (85..98)
        prev = 0;
        for (int c = 1; c <= 5; c++) {
            int e = me.print.print.PrintProgressMath.pwgEncodeTotal(c, 5);
            assertTrue("pwg encode decreased: " + e + " < " + prev, e >= prev);
            prev = e;
        }
        assertEquals(35, prev);
        for (int p = 0; p <= 100; p += 20) {
            int u = me.print.print.PrintProgressMath.pwgUploadTotal(p);
            assertTrue("pwg upload decreased: " + u + " < " + prev, u >= prev);
            prev = u;
        }
        assertEquals(85, prev);
        assertEquals(98, me.print.print.PrintProgressMath.pollTotal(85, 74, 75));
        assertTrue(me.print.print.PrintProgressMath.maxPollAttempts(10) > 30);
    }
}
