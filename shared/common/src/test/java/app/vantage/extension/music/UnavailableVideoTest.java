package app.vantage.extension.music;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Wire-level repair of the rows and queue items Music sends for a video it refuses. */
public class UnavailableVideoTest {
    private static final String ID = "AAAAAAAAAAA";
    private static final int MENU = 9, OVERLAY = 17, MENU_RENDERER = 66439850;

    private static byte[] text(String... runs) {
        ProtoWire.Writer out = new ProtoWire.Writer();
        for (String run : runs) out.message(1, new ProtoWire.Writer().string(1, run));
        return out.toByteArray();
    }

    private static byte[] overlay(int icon) {
        return new ProtoWire.Writer().message(178386532, new ProtoWire.Writer()
                .message(2, new ProtoWire.Writer().message(178831815, new ProtoWire.Writer()
                        .message(3, new ProtoWire.Writer().varint(1, icon))))).toByteArray();
    }

    private static ProtoWire.Writer row(boolean greyed) {
        byte[] thumbnails = new ProtoWire.Writer().message(1, new ProtoWire.Writer()
                .string(1, "https://i.ytimg.com/vi/" + ID + "/hqdefault.jpg").varint(2, 400)).toByteArray();
        ProtoWire.Writer row = new ProtoWire.Writer()
                .message(1, new ProtoWire.Writer().message(164480666, new ProtoWire.Writer().bytes(1, thumbnails)))
                .bytes(3, text("A long set"))
                .bytes(4, text("Some channel", " \u2022 ", "1:01:42"))
                .message(5, new ProtoWire.Writer().string(76623563, "Content is unavailable"))
                .message(12, new ProtoWire.Writer().string(1, "SETVIDEOID"))
                .bytes(OVERLAY, overlay(522));
        return greyed ? row.varint(20, 2).message(25, new ProtoWire.Writer().varint(4, 1)) : row;
    }

    private static List<byte[]> menuItems(byte[] row) {
        byte[] renderer = ProtoWire.path(row, MENU, MENU_RENDERER);
        assertNotNull("the row has a menu", renderer);
        return ProtoWire.all(renderer, 1);
    }

    private static List<String> labels(List<byte[]> items) {
        List<String> labels = new ArrayList<>();
        for (byte[] item : items) {
            ProtoWire.Span renderer = ProtoWire.next(item, new int[]{0});
            byte[] body = ProtoWire.firstField(item, renderer.number);
            labels.add(new String(ProtoWire.path(body, 1, 1, 1)));
        }
        return labels;
    }

    @Test
    public void playableRowIsLeftAlone() {
        assertNull(UnavailableVideo.repairRow(row(false).toByteArray()));
    }

    @Test
    public void rowWithoutAVideoThumbnailIsLeftAlone() {
        assertNull(UnavailableVideo.repairRow(new ProtoWire.Writer()
                .bytes(3, text("[Deleted video]")).varint(20, 2).toByteArray()));
    }

    @Test
    public void greyedRowBecomesTappableAndLosesTheBadge() {
        UnavailableVideo.Row repaired = UnavailableVideo.repairRow(row(true).toByteArray());
        assertEquals(ID, repaired.videoId);
        assertEquals(ID, new String(ProtoWire.path(repaired.bytes, 5, 48687757, 1)));
        assertNull("badge", ProtoWire.firstField(repaired.bytes, OVERLAY));
        assertNull("stub swipe actions", ProtoWire.firstField(repaired.bytes, 25));
        assertEquals(0, ProtoWire.firstVarint(repaired.bytes, 20, 0));
        assertArrayEquals("title is untouched", text("A long set"), ProtoWire.firstField(repaired.bytes, 3));
    }

    @Test
    public void anOverlayThatIsNotTheBadgeStays() {
        byte[] row = ProtoWire.replaceFields(row(true).toByteArray(),
                new ProtoWire.Writer().bytes(OVERLAY, overlay(7)).toByteArray(), OVERLAY);
        assertArrayEquals(overlay(7), ProtoWire.firstField(UnavailableVideo.repairRow(row).bytes, OVERLAY));
    }

    @Test
    public void rowWithoutAMenuGetsAWholeOne() {
        byte[] repaired = UnavailableVideo.repairRow(row(true).toByteArray()).bytes;
        List<byte[]> items = menuItems(repaired);
        assertEquals(List.of("Play next", "Add to queue", "Save to playlist", "Start mix", "Share"), labels(items));
        byte[] renderer = ProtoWire.path(repaired, MENU, MENU_RENDERER);
        assertEquals("Action menu", new String(ProtoWire.path(renderer, 10, 75730170, 2)));
        assertEquals("plays next", 1, queuePosition(items.get(0)));
        assertEquals("goes to the end", 2, queuePosition(items.get(1)));
    }

    private static long queuePosition(byte[] item) {
        ProtoWire.Span renderer = ProtoWire.next(item, new int[]{0});
        byte[] queueAdd = ProtoWire.path(ProtoWire.firstField(item, renderer.number), 3, 163162354);
        assertEquals(ID, new String(ProtoWire.path(queueAdd, 1, 1)));
        return ProtoWire.firstVarint(queueAdd, 2, 0);
    }

    /** The owner of a playlist gets a menu holding only "Remove from playlist": it has to survive. */
    @Test
    public void ownersMenuKeepsItsItemsAfterTheNewOnes() {
        byte[] remove = new ProtoWire.Writer().message(66441155, new ProtoWire.Writer()
                .bytes(1, text("Remove from playlist"))).toByteArray();
        byte[] menu = new ProtoWire.Writer().message(MENU, new ProtoWire.Writer().message(MENU_RENDERER,
                new ProtoWire.Writer().bytes(1, remove).string(4, "tracking"))).toByteArray();
        byte[] repaired = UnavailableVideo.repairRow(
                ProtoWire.replaceFields(row(true).toByteArray(), menu, MENU)).bytes;

        List<byte[]> items = menuItems(repaired);
        assertEquals(List.of("Play next", "Add to queue", "Save to playlist", "Start mix", "Share",
                "Remove from playlist"), labels(items));
        assertArrayEquals(remove, items.get(5));
        assertEquals("tracking", new String(
                ProtoWire.firstField(ProtoWire.path(repaired, MENU, MENU_RENDERER), 4)));
        assertEquals("one menu", 1, ProtoWire.all(repaired, MENU).size());
    }

    /** The menu's title block is its first item; nothing may go above it. */
    @Test
    public void newItemsGoBelowTheMenusHeader() {
        byte[] header = new ProtoWire.Writer().message(153515154, new ProtoWire.Writer()
                .string(1, "panel_header.eml-fe|0123456789abcdef")).toByteArray();
        byte[] remove = new ProtoWire.Writer().message(66441155, new ProtoWire.Writer()
                .bytes(1, text("Remove from playlist"))).toByteArray();
        byte[] menu = new ProtoWire.Writer().message(MENU, new ProtoWire.Writer().message(MENU_RENDERER,
                new ProtoWire.Writer().bytes(1, header).bytes(1, remove))).toByteArray();
        List<byte[]> items = menuItems(UnavailableVideo.repairRow(
                ProtoWire.replaceFields(row(true).toByteArray(), menu, MENU)).bytes);
        assertEquals(7, items.size());
        assertArrayEquals(header, items.get(0));
        assertEquals("Play next", labels(items.subList(1, 2)).get(0));
        assertArrayEquals(remove, items.get(6));
    }

    @Test
    public void aMenuThatCanAlreadyQueueIsLeftAlone() {
        byte[] menu = new ProtoWire.Writer().message(MENU, new ProtoWire.Writer().message(MENU_RENDERER,
                new ProtoWire.Writer().message(1, new ProtoWire.Writer().message(77258115,
                        new ProtoWire.Writer().message(3, new ProtoWire.Writer()
                                .message(163162354, new ProtoWire.Writer().varint(2, 2)))))))
                .toByteArray();
        byte[] repaired = UnavailableVideo.repairRow(
                ProtoWire.replaceFields(row(true).toByteArray(), menu, MENU)).bytes;
        assertEquals(1, menuItems(repaired).size());
    }

    private static byte[] queueStub() {
        return new ProtoWire.Writer()
                .message(3, new ProtoWire.Writer().message(1, new ProtoWire.Writer().string(1, "https://x.test/meh.png")))
                .varint(6, 0)
                .message(7, new ProtoWire.Writer().message(48687757, new ProtoWire.Writer().string(1, ID)))
                .bytes(9, text("[Video blocked in country]"))
                .string(10, ID)
                .toByteArray();
    }

    @Test
    public void queueStubTakesItsTextFromTheRow() {
        UnavailableVideo.Row row = UnavailableVideo.repairRow(row(true).toByteArray());
        byte[] item = UnavailableVideo.repairQueueItem(queueStub(), row);
        assertNull("unplayable text makes the app drop the item", ProtoWire.firstField(item, 9));
        assertArrayEquals(text("A long set"), ProtoWire.firstField(item, 1));
        assertArrayEquals(text("Some channel"), ProtoWire.firstField(item, 2));
        assertArrayEquals(text("Some channel"), ProtoWire.firstField(item, 12));
        assertArrayEquals(text("1:01:42"), ProtoWire.firstField(item, 4));
        assertTrue(new String(ProtoWire.path(item, 3, 1, 1)).contains("/vi/" + ID + "/"));
        assertEquals("still the same video", ID, new String(ProtoWire.path(item, 7, 48687757, 1)));
        assertEquals(5, ProtoWire.all(ProtoWire.path(item, 19, MENU_RENDERER), 1).size());
    }

    @Test
    public void queueStubOfAnUnseenRowStillShowsSomething() {
        byte[] item = UnavailableVideo.repairQueueItem(queueStub(), null);
        assertNull(ProtoWire.firstField(item, 9));
        assertArrayEquals(text("[Video blocked in country]"), ProtoWire.firstField(item, 1));
        assertTrue(new String(ProtoWire.path(item, 3, 1, 1)).contains("/vi/" + ID + "/"));
    }

    @Test
    public void normalQueueItemIsLeftAlone() {
        assertNull(UnavailableVideo.repairQueueItem(new ProtoWire.Writer()
                .bytes(1, text("Title")).string(10, ID).toByteArray(), null));
    }

    @Test
    public void subtitleWithoutALengthKeepsTheWholeByline() {
        byte[] noLength = ProtoWire.replaceFields(row(true).toByteArray(), new ProtoWire.Writer()
                .bytes(4, text("Some channel", " \u2022 ", "97 views")).toByteArray(), 4);
        byte[] item = UnavailableVideo.repairQueueItem(queueStub(), UnavailableVideo.repairRow(noLength));
        assertArrayEquals(text("Some channel \u2022 97 views"), ProtoWire.firstField(item, 2));
        assertNull(ProtoWire.firstField(item, 4));
    }

    @Test
    public void shareEntityIsTheUrlEncodedIdMessage() {
        // The server's form: base64 of {1: id}, with '=' percent-encoded.
        assertEquals("CgtBQUFBQUFBQUFBQQ%3D%3D", UnavailableVideo.shareEntity(ID));
    }
}
