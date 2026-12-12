package app.vantage.extension.music;

import org.junit.Test;

import static org.junit.Assert.*;

/** Which stored lengths are trusted, and which downloads are removed. */
public class CutOffDownloadTest {
    private static final long UNKNOWN = -1;
    /** A download that ended at 48,931,168 of 59,300,219 bytes, and the two segments after that. */
    private static final long STORED = 48_931_168, TOTAL = 59_300_219;
    private static final long NEXT = 48_931_168, NEXT_LENGTH = 150_728;
    private static final long AFTER_NEXT = 49_081_896, AFTER_NEXT_LENGTH = 167_742;

    @Test
    public void segmentRightAfterTheEndIsNotReadAsTheEndOfTheSong() {
        assertEquals(UNKNOWN, CutOffDownload.usableLength(STORED, NEXT, NEXT_LENGTH));
    }

    @Test
    public void segmentPastTheEndIsNotAnError() {
        assertEquals(UNKNOWN, CutOffDownload.usableLength(STORED, AFTER_NEXT, AFTER_NEXT_LENGTH));
    }

    @Test
    public void segmentAcrossTheEndIsReadWhole() {
        assertEquals(UNKNOWN, CutOffDownload.usableLength(STORED, STORED - 10, 100));
    }

    @Test
    public void savingAgainGoesOnPastTheOldEnd() {
        assertEquals(UNKNOWN, CutOffDownload.usableLength(STORED, 0, TOTAL));
    }

    @Test
    public void completeDownloadKeepsItsLength() {
        assertEquals(TOTAL, CutOffDownload.usableLength(TOTAL, 0, 2_179_436));
        assertEquals(TOTAL, CutOffDownload.usableLength(TOTAL, TOTAL - 100, 100));
        assertEquals(TOTAL, CutOffDownload.usableLength(TOTAL, 0, TOTAL));
    }

    @Test
    public void requestsAndEntriesWithoutALengthAreLeftAlone() {
        assertEquals(UNKNOWN, CutOffDownload.usableLength(UNKNOWN, 0, 100));
        assertEquals(STORED, CutOffDownload.usableLength(STORED, AFTER_NEXT, UNKNOWN));
    }

    /** Music fills in a missing request length with the stored one, whatever the position is. */
    @Test
    public void storedLengthUsedAsRequestLengthIsLeftAlone() {
        assertEquals(TOTAL, CutOffDownload.usableLength(TOTAL, 1_000_000, TOTAL));
    }

    @Test
    public void removesOnlyACutOffDownloadThatIsBeingPlayed() {
        // stored length, position, reads downloads, is saving, has the bytes
        assertTrue(CutOffDownload.shouldRemove(STORED, NEXT, true, false, false));
        assertTrue(CutOffDownload.shouldRemove(STORED, AFTER_NEXT, true, false, false));
        assertFalse("the streaming cache", CutOffDownload.shouldRemove(STORED, NEXT, false, false, false));
        assertFalse("a running download", CutOffDownload.shouldRemove(STORED, NEXT, true, true, false));
        assertFalse("bytes saved later", CutOffDownload.shouldRemove(STORED, NEXT, true, false, true));
        assertFalse("the part before the end comes first", CutOffDownload.shouldRemove(STORED, STORED - 10, true, false, false));
    }

    @Test
    public void readsTheVideoIdOfACacheKey() {
        assertEquals("AAAAAAAAAAA", CutOffDownload.videoId("AAAAAAAAAAA.251.1797023737536869"));
        assertEquals("AA-AAAA_AAA", CutOffDownload.videoId("AA-AAAA_AAA.140.1.1"));
        assertNull(CutOffDownload.videoId("https://example.com/a.webm"));
        assertNull(CutOffDownload.videoId("AAAAAAAAAAA"));
        assertNull(CutOffDownload.videoId(null));
    }
}
