package app.vantage.extension.music;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.vantage.extension.music.ProtoWire.Writer;

/**
 * Repairs the two messages Music's servers send for a video Music refuses, so the app treats it like
 * any other video:
 * <ul>
 * <li>the list row (MusicResponsiveListItemRenderer), which comes greyed out, with a "Content is
 * unavailable" command for a tap, a "!" badge on the thumbnail, and without the menu every other row has
 * (the owner of a playlist gets a menu with only "Remove from playlist");</li>
 * <li>the queue item (PlaylistPanelVideoRenderer) the app fetches when such a video is added to the
 * queue, which has an "unplayable" text and no title. The app drops an item with that text.</li>
 * </ul>
 * Works on serialized messages only. {@link UnplayableOverride} does the part that touches the app.
 */
final class UnavailableVideo {
    // MusicResponsiveListItemRenderer.
    private static final int ROW_THUMBNAIL = 1;
    private static final int ROW_TITLE = 3;
    private static final int ROW_SUBTITLE = 4;
    private static final int ROW_NAVIGATION_ENDPOINT = 5;
    private static final int ROW_MENU = 9;
    private static final int ROW_THUMBNAIL_OVERLAY = 17;
    private static final int ROW_DISPLAY_POLICY = 20;
    // Swipe actions. A greyed-out row carries a stub with no background color, which the playable-row
    // path dereferences and crashes on, so it is dropped.
    private static final int ROW_SWIPE_ACTIONS = 25;
    private static final long DISPLAY_POLICY_GREY_OUT = 2;
    private static final int THUMBNAIL_RENDERER = 164480666;

    // The "!" badge: overlay renderer > content > icon renderer > icon > type.
    private static final int OVERLAY_RENDERER = 178386532;
    private static final int OVERLAY_ICON_RENDERER = 178831815;
    private static final long ICON_UNAVAILABLE = 522;

    // PlaylistPanelVideoRenderer.
    private static final int QUEUE_TITLE = 1;
    private static final int QUEUE_LONG_BYLINE = 2;
    private static final int QUEUE_THUMBNAIL = 3;
    private static final int QUEUE_LENGTH = 4;
    private static final int QUEUE_UNPLAYABLE_TEXT = 9;
    private static final int QUEUE_VIDEO_ID = 10;
    private static final int QUEUE_SHORT_BYLINE = 12;
    private static final int QUEUE_MENU = 19;

    // Menu renderer and its items.
    private static final int MENU_RENDERER = 66439850;
    private static final int MENU_ITEMS = 1;
    private static final int MENU_ACCESSIBILITY = 10;
    private static final int MENU_NAVIGATION_ITEM = 66441108;
    private static final int MENU_SERVICE_ITEM = 66441155;
    private static final int ITEM_TEXT = 1;
    private static final int ITEM_ICON = 2;
    private static final int ITEM_ENDPOINT = 3;
    private static final int ACCESSIBILITY_DATA = 75730170;
    // The title block on top of a menu is an item too: an element with this template name.
    private static final String MENU_HEADER_TEMPLATE = "panel_header";

    private static final int ICON_MIX = 17;
    private static final int ICON_ADD_TO_PLAYLIST = 46;
    private static final int ICON_SHARE = 48;
    private static final int ICON_PLAY_NEXT = 251;
    private static final int ICON_ADD_TO_QUEUE = 520;

    // NavigationEndpoint extensions.
    private static final int ENDPOINT_WATCH = 48687757;
    private static final int ENDPOINT_ADD_TO_PLAYLIST = 69487224;
    private static final int ENDPOINT_ADD_TO_TOAST = 76623563;
    private static final int ENDPOINT_SHARE_ENTITY = 90650344;
    private static final int ENDPOINT_QUEUE_ADD = 163162354;
    private static final int NOTIFICATION_TEXT_RENDERER = 73850394;
    private static final int QUEUE_POSITION_NEXT = 1;
    private static final int QUEUE_POSITION_END = 2;

    private static final Pattern THUMBNAIL_VIDEO_ID =
            Pattern.compile("/vi(?:_webp)?/([A-Za-z0-9_-]{11})/");
    private static final Pattern LENGTH = Pattern.compile("\\d+(?::\\d\\d)+");
    private static final String SEPARATOR = " \u2022 ";

    private UnavailableVideo() {
    }

    /** A repaired row, with what a queue item for the same video needs from it. */
    static final class Row {
        final String videoId;
        final byte[] bytes;
        private final byte[] title;
        private final byte[] thumbnails;
        private final String byline;
        private final String length;

        private Row(String videoId, byte[] bytes) {
            this.videoId = videoId;
            this.bytes = bytes;
            title = ProtoWire.firstField(bytes, ROW_TITLE);
            thumbnails = ProtoWire.path(bytes, ROW_THUMBNAIL, THUMBNAIL_RENDERER, 1);

            // "<channel> (bullet) <length>"; the length is missing from some rows.
            String subtitle = plainText(ProtoWire.firstField(bytes, ROW_SUBTITLE));
            int cut = subtitle.lastIndexOf(SEPARATOR);
            String last = subtitle.substring(cut < 0 ? 0 : cut + SEPARATOR.length()).trim();
            boolean hasLength = LENGTH.matcher(last).matches();
            length = hasLength ? last : "";
            byline = hasLength ? subtitle.substring(0, Math.max(cut, 0)) : subtitle;
        }
    }

    /** @return the repaired row, or null when Music does not refuse this row's video (or it has no video). */
    static Row repairRow(byte[] row) {
        if (ProtoWire.firstVarint(row, ROW_DISPLAY_POLICY, 0) != DISPLAY_POLICY_GREY_OUT) return null;
        Matcher thumbnail = THUMBNAIL_VIDEO_ID.matcher(new String(row, StandardCharsets.ISO_8859_1));
        if (!thumbnail.find()) return null;
        String videoId = thumbnail.group(1);

        Writer added = new Writer()
                .message(ROW_NAVIGATION_ENDPOINT, watch(videoId))
                .bytes(ROW_MENU, menu(videoId, ProtoWire.firstField(row, ROW_MENU)));
        byte[] overlay = ProtoWire.firstField(row, ROW_THUMBNAIL_OVERLAY);
        if (overlay != null && !isUnavailableBadge(overlay)) added.bytes(ROW_THUMBNAIL_OVERLAY, overlay);

        return new Row(videoId, ProtoWire.replaceFields(row, added.toByteArray(),
                ROW_NAVIGATION_ENDPOINT, ROW_MENU, ROW_THUMBNAIL_OVERLAY, ROW_DISPLAY_POLICY, ROW_SWIPE_ACTIONS));
    }

    private static boolean isUnavailableBadge(byte[] overlay) {
        byte[] icon = ProtoWire.path(overlay, OVERLAY_RENDERER, 2, OVERLAY_ICON_RENDERER, 3);
        return icon != null && ProtoWire.firstVarint(icon, 1, 0) == ICON_UNAVAILABLE;
    }

    /** @return the video of a queue item the app would drop, or null for any other item. */
    static String refusedQueueVideo(byte[] item) {
        if (ProtoWire.firstField(item, QUEUE_UNPLAYABLE_TEXT) == null) return null;
        byte[] videoId = ProtoWire.firstField(item, QUEUE_VIDEO_ID);
        return videoId == null || videoId.length == 0 ? null : new String(videoId, StandardCharsets.UTF_8);
    }

    /**
     * @param row the repaired row of the same video, or null when none was shown. The item then uses the
     *            server's reason as its title; the player shows the real one once the video plays.
     * @return the repaired queue item, or null when the app does not need one.
     */
    static byte[] repairQueueItem(byte[] item, Row row) {
        String videoId = refusedQueueVideo(item);
        if (videoId == null) return null;

        byte[] title = row != null && row.title != null
                ? row.title : ProtoWire.firstField(item, QUEUE_UNPLAYABLE_TEXT);
        byte[] thumbnails = row != null && row.thumbnails != null ? row.thumbnails
                : new Writer().message(1, new Writer()
                        .string(1, "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg")
                        .varint(2, 480).varint(3, 360)).toByteArray();
        Writer added = new Writer()
                .bytes(QUEUE_TITLE, title)
                .bytes(QUEUE_THUMBNAIL, thumbnails)
                .bytes(QUEUE_MENU, menu(videoId, ProtoWire.firstField(item, QUEUE_MENU)));
        if (row != null && !row.byline.isEmpty()) {
            added.message(QUEUE_LONG_BYLINE, text(row.byline)).message(QUEUE_SHORT_BYLINE, text(row.byline));
        }
        if (row != null && !row.length.isEmpty()) added.message(QUEUE_LENGTH, text(row.length));

        return ProtoWire.replaceFields(item, added.toByteArray(), QUEUE_TITLE, QUEUE_LONG_BYLINE,
                QUEUE_THUMBNAIL, QUEUE_LENGTH, QUEUE_UNPLAYABLE_TEXT, QUEUE_SHORT_BYLINE, QUEUE_MENU);
    }

    /** The menu of a playable video: its items go above those the server did send, but below a title block. */
    private static byte[] menu(String videoId, byte[] existing) {
        byte[] renderer = existing == null ? null : ProtoWire.firstField(existing, MENU_RENDERER);
        if (renderer != null && ProtoWire.mentionsField(renderer, ENDPOINT_QUEUE_ADD)) return existing;

        List<byte[]> sent = renderer == null ? new ArrayList<>() : ProtoWire.all(renderer, MENU_ITEMS);
        Writer items = new Writer();
        if (!sent.isEmpty() && isMenuHeader(sent.get(0))) items.bytes(MENU_ITEMS, sent.remove(0));
        items.message(MENU_ITEMS, item(MENU_SERVICE_ITEM, "Play next", ICON_PLAY_NEXT,
                        queueAdd(videoId, QUEUE_POSITION_NEXT, "Song will play next")))
                .message(MENU_ITEMS, item(MENU_SERVICE_ITEM, "Add to queue", ICON_ADD_TO_QUEUE,
                        queueAdd(videoId, QUEUE_POSITION_END, "Song added to queue")))
                .message(MENU_ITEMS, item(MENU_NAVIGATION_ITEM, "Save to playlist", ICON_ADD_TO_PLAYLIST,
                        new Writer().message(ENDPOINT_ADD_TO_PLAYLIST, new Writer().string(1, videoId))))
                .message(MENU_ITEMS, item(MENU_NAVIGATION_ITEM, "Start mix", ICON_MIX,
                        new Writer().message(ENDPOINT_WATCH, new Writer()
                                .string(1, videoId).string(2, "RDAMVM" + videoId).string(5, "wAEB"))))
                .message(MENU_ITEMS, item(MENU_NAVIGATION_ITEM, "Share", ICON_SHARE,
                        new Writer().message(ENDPOINT_SHARE_ENTITY, new Writer()
                                .string(1, shareEntity(videoId)).varint(6, 1))));
        for (byte[] item : sent) items.bytes(MENU_ITEMS, item);
        if (renderer != null) {
            items.raw(ProtoWire.replaceFields(renderer, new byte[0], MENU_ITEMS));
        } else {
            items.message(MENU_ACCESSIBILITY, new Writer()
                    .message(ACCESSIBILITY_DATA, new Writer().string(2, "Action menu")));
        }
        return new Writer().message(MENU_RENDERER, items).toByteArray();
    }

    private static boolean isMenuHeader(byte[] item) {
        return new String(item, StandardCharsets.ISO_8859_1).contains(MENU_HEADER_TEMPLATE);
    }

    private static Writer item(int type, String label, int icon, Writer endpoint) {
        return new Writer().message(type, new Writer()
                .message(ITEM_TEXT, text(label))
                .message(ITEM_ICON, new Writer().varint(1, icon))
                .message(ITEM_ENDPOINT, endpoint));
    }

    private static Writer queueAdd(String videoId, int position, String toast) {
        return new Writer().message(ENDPOINT_QUEUE_ADD, new Writer()
                // The second half is what runs when nothing is playing yet.
                .message(1, new Writer().string(1, videoId).message(4, watch(videoId)))
                .varint(2, position)
                .message(3, new Writer().message(ENDPOINT_ADD_TO_TOAST, new Writer()
                        .message(1, new Writer().message(NOTIFICATION_TEXT_RENDERER,
                                new Writer().message(1, text(toast)))))));
    }

    private static Writer watch(String videoId) {
        return new Writer().message(ENDPOINT_WATCH, new Writer().string(1, videoId));
    }

    static String shareEntity(String videoId) {
        byte[] entity = new Writer().string(1, videoId).toByteArray();
        return Base64.getUrlEncoder().encodeToString(entity).replace("=", "%3D");
    }

    private static Writer text(String value) {
        return new Writer().message(1, new Writer().string(1, value));
    }

    private static String plainText(byte[] text) {
        StringBuilder out = new StringBuilder();
        if (text == null) return "";
        List<byte[]> runs = ProtoWire.all(text, 1);
        for (byte[] run : runs) {
            byte[] value = ProtoWire.firstField(run, 1);
            if (value != null) out.append(new String(value, StandardCharsets.UTF_8));
        }
        return out.toString();
    }
}
