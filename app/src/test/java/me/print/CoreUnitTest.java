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
}
