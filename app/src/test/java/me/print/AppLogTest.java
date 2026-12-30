package me.print;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import me.print.net.AppLog;
import org.junit.Test;

public class AppLogTest {

    @Test
    public void ringBufferCapsAt60AndHandlesNulls() {
        AppLog.clear();
        assertEquals(0, AppLog.size());

        AppLog.log(null, null);
        assertEquals(1, AppLog.size());
        assertTrue(AppLog.getEntries().get(0).contains("[APP]"));

        for (int i = 0; i < 80; i++) {
            AppLog.log("TAG", "msg-" + i);
        }
        assertEquals(AppLog.MAX_ENTRIES, AppLog.size());
        List<String> entries = AppLog.getEntries();
        assertEquals(60, entries.size());
        // Oldest retained entry should be msg-20, newest should be msg-79
        assertFalse(entries.get(0).contains("msg-0"));
        assertTrue(entries.get(0).contains("msg-20"));
        assertTrue(entries.get(59).contains("msg-79"));

        String dumped = AppLog.dump();
        assertTrue(dumped.contains("msg-79"));

        AppLog.clear();
        assertEquals(0, AppLog.size());
    }
}
