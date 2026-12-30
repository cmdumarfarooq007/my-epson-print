package me.print;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.List;
import me.print.print.PaperSizeMapper;
import org.junit.Test;

public class PaperSizeMapperTest {

    @Test
    public void mapsStandardPwgKeywordsToEpsonLabelsAndPoints() {
        PaperSizeMapper.PaperOption a4 = PaperSizeMapper.mapKeyword("iso_a4_210x297mm");
        assertNotNull(a4);
        assertEquals("A4 210 x 297 mm", a4.label);
        assertEquals(595, a4.widthPts);
        assertEquals(842, a4.heightPts);

        PaperSizeMapper.PaperOption p4x6 = PaperSizeMapper.mapKeyword("na_index-4x6_4x6in");
        assertNotNull(p4x6);
        assertEquals("4 x 6 in / 10 x 15 cm", p4x6.label);
        assertEquals(288, p4x6.widthPts);
        assertEquals(432, p4x6.heightPts);

        PaperSizeMapper.PaperOption letter = PaperSizeMapper.mapKeyword("na_letter_8.5x11in");
        assertNotNull(letter);
        assertEquals("Letter 8 1/2 x 11 in", letter.label);
        assertEquals(612, letter.widthPts);
        assertEquals(792, letter.heightPts);

        PaperSizeMapper.PaperOption wide = PaperSizeMapper.mapKeyword("om_wide-16x9_102x181mm");
        assertNotNull(wide);
        assertEquals("16:9 wide size (102 x 181 mm)", wide.label);

        PaperSizeMapper.PaperOption legal = PaperSizeMapper.mapKeyword("na_legal_8.5x14in");
        assertNotNull(legal);
        assertEquals("Legal 8 1/2 x 14 in", legal.label);

        PaperSizeMapper.PaperOption b5 = PaperSizeMapper.mapKeyword("jis_b5_182x257mm");
        assertNotNull(b5);
        assertEquals("B5 182 x 257 mm", b5.label);

        PaperSizeMapper.PaperOption hagaki = PaperSizeMapper.mapKeyword("jpn_hagaki_100x148mm");
        assertNotNull(hagaki);
        assertEquals("Post Card 100 x 148 mm", hagaki.label);

        PaperSizeMapper.PaperOption env10 = PaperSizeMapper.mapKeyword("na_number-10_4.125x9.5in");
        assertNotNull(env10);
        assertEquals("Envelope #10 4 1/8 x 9 1/2 in", env10.label);
    }

    @Test
    public void skipsCustomMinAndMaxAndParsesGenericFallback() {
        assertNull(PaperSizeMapper.mapKeyword("custom_min_55x91mm"));
        assertNull(PaperSizeMapper.mapKeyword("custom_max_215.9x1200mm"));

        PaperSizeMapper.PaperOption custom = PaperSizeMapper.mapKeyword("om_photo-square_127x127mm");
        assertNotNull(custom);
        assertEquals("Photo Square (127 x 127 mm)", custom.label);
        assertEquals(360, custom.widthPts);
        assertEquals(360, custom.heightPts);
    }

    @Test
    public void fromSupportedMedia_deduplicatesAndFallsBackToDefaults() {
        List<PaperSizeMapper.PaperOption> list = PaperSizeMapper.fromSupportedMedia(Arrays.asList(
                "custom_min_55x91mm",
                "iso_a4_210x297mm",
                "jis_b5_182x257mm",
                "iso_b5_176x250mm",
                "custom_max_215.9x1200mm"
        ));
        assertEquals(3, list.size());
        assertEquals("A4 210 x 297 mm", list.get(0).label);
        assertEquals("B5 182 x 257 mm", list.get(1).label);
        assertEquals("B5 (ISO) 176 x 250 mm", list.get(2).label);

        List<PaperSizeMapper.PaperOption> fallback = PaperSizeMapper.fromSupportedMedia(Arrays.asList("custom_min_1x1mm"));
        assertEquals(3, fallback.size());
        assertEquals("iso_a4_210x297mm", fallback.get(0).keyword);
    }

    @Test
    public void mapsBorderlessSuffixKeyword() {
        PaperSizeMapper.PaperOption bl = PaperSizeMapper.mapKeyword("na_index-4x6_4x6in_borderless");
        assertNotNull(bl);
        assertEquals(288, bl.widthPts);
        assertEquals(432, bl.heightPts);
        assertEquals("na_index-4x6_4x6in_borderless", bl.keyword);
    }
}
