package app.vantage.extension.music;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.morphe.extension.music.settings.MiscellaneousSettings;
import app.morphe.extension.shared.settings.SettingValues;
import app.morphe.extension.shared.spoof.ClientType;
import app.morphe.extension.shared.spoof.SpoofVideoStreamsPatch;
import app.morphe.extension.shared.spoof.requests.StreamOrDetailsDataRequest;
import app.reseam.runtime.Export;

/**
 * Lets YouTube Music play a video that its own player API refuses with
 * UNPLAYABLE ("This video is not available") when the same video is playable
 * through the non-Music client that the "Spoof video streams" patch already
 * fetched streams from.
 *
 * Music's /player response for such a video has playabilityStatus UNPLAYABLE
 * and no streamingData, so the app never builds its streaming-data model and
 * the spoof patch's stream override never runs. The injected call lands just
 * before each place that checks "does this response carry streaming data", and
 * swaps in the spoofed client's playabilityStatus (OK) and streamingData. Every
 * later reader then sees a playable response.
 *
 * The response proto is handled at the wire-format level (field numbers from
 * the public InnerTube schema), not through obfuscated field names, so an app
 * update does not move anything this class depends on.
 */
@SuppressWarnings("unused")
public final class UnplayableOverride {
    private static final String TAG = "VantageUnplayable";

    // InnerTube PlayerResponse field numbers.
    private static final int FIELD_PLAYABILITY_STATUS = 2;
    private static final int FIELD_STREAMING_DATA = 4;
    private static final int FIELD_VIDEO_DETAILS = 11;
    // PlayabilityStatus.status / VideoDetails.videoId.
    private static final int FIELD_STATUS = 1;
    private static final int FIELD_VIDEO_ID = 1;

    private static final int STATUS_OK = 0;
    private static final int STATUS_UNPLAYABLE = 2;

    /**
     * Whether "Spoof video streams" is in this build: null until first asked.
     * The spoof classes ship in the same extension as this class, so they are
     * always loadable; what tells whether the spoof patch was applied is
     * SpoofVideoStreamsPatch.isPatchIncluded(), whose body that patch rewrites
     * to return true.
     */
    private static volatile Boolean spoofIncluded;

    private UnplayableOverride() {
    }

    /**
     * Injection point. Called with the app's PlayerResponse proto right before
     * it checks whether the response has streaming data.
     */
    @Export
    public static void onPlayerResponse(Object playerResponse) {
        if (playerResponse == null) return;
        try {
            byte[] original = toByteArray(playerResponse);
            if (original == null) return;

            byte[] status = ProtoWire.firstField(original, FIELD_PLAYABILITY_STATUS);
            if (status == null) return;
            long statusCode = ProtoWire.firstVarint(status, FIELD_STATUS, STATUS_OK);
            if (statusCode != STATUS_UNPLAYABLE) return;

            byte[] details = ProtoWire.firstField(original, FIELD_VIDEO_DETAILS);
            byte[] idBytes = details == null ? null : ProtoWire.firstField(details, FIELD_VIDEO_ID);
            if (idBytes == null || idBytes.length == 0) {
                Log.w(TAG, "UNPLAYABLE response without a video id, leaving it");
                return;
            }
            String videoId = new String(idBytes, "UTF-8");

            byte[] spoofed = spoofedResponse(videoId);
            if (spoofed == null) {
                Log.i(TAG, videoId + ": UNPLAYABLE and no spoofed stream available ("
                        + spoofDiagnosis(videoId) + "), leaving it");
                return;
            }
            byte[] spoofedStatus = ProtoWire.firstField(spoofed, FIELD_PLAYABILITY_STATUS);
            long spoofedCode = spoofedStatus == null
                    ? STATUS_OK : ProtoWire.firstVarint(spoofedStatus, FIELD_STATUS, STATUS_OK);
            if (spoofedCode != STATUS_OK || ProtoWire.firstField(spoofed, FIELD_STREAMING_DATA) == null) {
                Log.i(TAG, videoId + ": spoofed response is not playable either, leaving it");
                return;
            }

            byte[] merged = ProtoWire.replaceFields(original, spoofed,
                    FIELD_PLAYABILITY_STATUS, FIELD_STREAMING_DATA);
            Object replacement = parseLike(playerResponse, merged);
            copyInstanceFields(replacement, playerResponse);
            Log.i(TAG, videoId + ": Music said UNPLAYABLE, using the spoofed client's playable response");
        } catch (Throwable t) {
            Log.e(TAG, "onPlayerResponse failed, leaving the response unchanged", t);
        }
    }

    // How many frames of the origin to log for a playback exception.
    private static final int ORIGIN_FRAMES = 8;

    /**
     * Injection point (diagnostic only). Called at the top of the constructor of
     * the app's playback exception, which is what turns into the "Song
     * unavailable" player overlay. The app's own log line names the category
     * but not where it was raised or why, and some of these are built on the
     * device without any /player answer, so {@link #onPlayerResponse} never
     * sees them. This logs the category code and the frames that built it.
     */
    @Export
    public static void onPlaybackException(int code) {
        try {
            StackTraceElement[] stack = new Throwable().getStackTrace();
            StringBuilder origin = new StringBuilder();
            // Frame 0 is this method, frames 1.. are the exception's own constructors.
            int logged = 0;
            for (int i = 1; i < stack.length && logged < ORIGIN_FRAMES; i++) {
                if ("<init>".equals(stack[i].getMethodName())) continue;
                if (logged++ > 0) origin.append(" < ");
                origin.append(stack[i].getClassName()).append('.').append(stack[i].getMethodName())
                        .append(':').append(stack[i].getLineNumber());
            }
            Log.w(TAG, "playback exception code=" + code + " origin=" + origin);
        } catch (Throwable t) {
            Log.e(TAG, "onPlaybackException failed", t);
        }
    }

    /** Injection point (diagnostic only). The message the player overlay will show. */
    @Export
    public static void onPlaybackExceptionMessage(String message) {
        Log.w(TAG, "playback exception message=" + message);
    }

    // Rows repaired in this process, by video id: a queue item for one of them takes its title from here.
    private static final int MAX_ROWS = 500;
    private static final Map<String, UnavailableVideo.Row> ROWS =
            Collections.synchronizedMap(new LinkedHashMap<String, UnavailableVideo.Row>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, UnavailableVideo.Row> eldest) {
                    return size() > MAX_ROWS;
                }
            });

    /**
     * Injection point. Called with a list row (MusicResponsiveListItemRenderer) as its presenter binds it.
     * A row for a video Music refuses comes greyed out, with a badge, without a menu, and with an
     * "unavailable" command instead of a watch endpoint. {@link UnavailableVideo#repairRow} turns it into
     * an ordinary row; a tap then reaches /player, where {@link #onPlayerResponse} takes over.
     */
    @Export
    public static void onListItem(Object row) {
        if (row == null) return;
        try {
            byte[] original = toByteArray(row);
            UnavailableVideo.Row repaired = original == null ? null : UnavailableVideo.repairRow(original);
            if (repaired == null) return;
            copyInstanceFields(parseLike(row, repaired.bytes), row);
            ROWS.put(repaired.videoId, repaired);
            Log.i(TAG, repaired.videoId + ": un-greyed a list row Music marked unavailable and gave it a menu");
        } catch (Throwable t) {
            Log.e(TAG, "onListItem failed, leaving the row unchanged", t);
        }
    }

    /**
     * Injection point. Called with a queue item (PlaylistPanelVideoRenderer) right before the app checks
     * whether it can go into the queue. "Play next" and "Add to queue" fetch the item by video id, and for
     * a video Music refuses the server answers with a stub the app drops without a word.
     */
    @Export
    public static void onQueueItem(Object item) {
        if (item == null) return;
        try {
            byte[] original = toByteArray(item);
            String videoId = original == null ? null : UnavailableVideo.refusedQueueVideo(original);
            if (videoId == null) return;
            UnavailableVideo.Row row = ROWS.get(videoId);
            copyInstanceFields(parseLike(item, UnavailableVideo.repairQueueItem(original, row)), item);
            Log.i(TAG, videoId + ": kept a queue item Music marked unplayable"
                    + (row == null ? " (no row seen, so no title)" : ""));
        } catch (Throwable t) {
            Log.e(TAG, "onQueueItem failed, leaving the item unchanged", t);
        }
    }

    /** Injection point (diagnostic only). Called when a video starts without a playback stats client. */
    @Export
    public static void onStatsClientSkipped() {
        Log.i(TAG, "no playback tracking addresses in the response, playing without a stats client");
    }

    private static boolean isSpoofInBuild() {
        Boolean included = spoofIncluded;
        if (included == null) {
            try {
                included = SpoofVideoStreamsPatch.isPatchIncluded();
            } catch (Throwable t) {
                // A LinkageError here would mean the spoof classes were left out
                // of the build; treat it like the patch not being applied.
                Log.w(TAG, "could not ask whether Spoof video streams is in this build", t);
                included = false;
            }
            spoofIncluded = included;
            if (!included) {
                Log.w(TAG, "Spoof video streams is not in this build; nothing to fall back to");
            }
        }
        return included;
    }

    private static byte[] spoofedResponse(String videoId) {
        if (!isSpoofInBuild()) return null;
        // With spoofing on, the spoof patch already started fetching this video
        // when the app sent its /player request. This returns that serialized
        // PlayerResponse (blocking until the fetch completes), or null.
        byte[] cached = SpoofVideoStreamsPatch.getStreamingData(videoId);
        if (cached != null) return cached;

        // With spoofing off (the default whenever the PoToken provider patch is
        // in the build), nothing was fetched. Resolve this one video the way
        // the Music download feature does: through the spoof clients, without
        // touching the playback cache or turning spoofing on for anything else.
        return fetchLikeDownload(videoId);
    }

    private static byte[] fetchLikeDownload(String videoId) {
        List<ClientType> clients =
                app.morphe.extension.music.patches.spoof.SpoofVideoStreamsPatch.getAvailableClients();
        if (clients == null || clients.isEmpty()) return null;

        ClientType preferred = null;
        try {
            preferred = SettingValues.enumValue(MiscellaneousSettings.spoofVideoStreamsClientType, ClientType.class);
        } catch (Throwable t) {
            Log.w(TAG, "could not read the preferred spoof client, using the first one", t);
        }
        if (preferred == null || !clients.contains(preferred)) preferred = clients.get(0);

        StreamOrDetailsDataRequest request =
                StreamOrDetailsDataRequest.fetchRequestForDownload(videoId, clients, preferred);
        if (request == null) return null;
        // StreamData is a record; streamingData() is the serialized PlayerResponse.
        StreamOrDetailsDataRequest.StreamData stream = request.getStream();
        return stream == null ? null : stream.streamingData();
    }

    /** Why the spoof had nothing, for the log: spoofing off, no request queued, or every client failed. */
    private static String spoofDiagnosis(String videoId) {
        try {
            if (!isSpoofInBuild()) return "Spoof video streams is not in this build";
            if (!SpoofVideoStreamsPatch.isSpoofingEnabled()) return "spoofing is off";
            StreamOrDetailsDataRequest request = StreamOrDetailsDataRequest.getStreamRequestForVideoId(videoId);
            return request == null ? "no spoof request was queued for it" : "every spoof client failed";
        } catch (Throwable t) {
            return "diagnosis failed: " + t;
        }
    }

    // ---- app proto object plumbing (reflection over the public MessageLite API) ----

    private static byte[] toByteArray(Object message) throws Exception {
        Method m = message.getClass().getMethod("toByteArray");
        return (byte[]) m.invoke(message);
    }

    private static volatile Method parseMethod;
    private static volatile Object extensionRegistry;

    /**
     * Parses bytes into a new message of the same type with
     * GeneratedMessageLite.parseFrom(T, byte[], ExtensionRegistryLite) and the
     * generated registry. The two-argument parseFrom uses an empty registry,
     * which turns every extension field (watchEndpoint, thumbnail renderers,
     * and most other InnerTube renderers are extensions) into unknown fields.
     */
    private static Object parseLike(Object prototype, byte[] bytes) throws Exception {
        Method m = parseMethod;
        if (m == null || !m.getParameterTypes()[0].isInstance(prototype)) {
            m = findParseMethod(prototype.getClass());
            extensionRegistry = m.getParameterTypes()[2].getMethod("getGeneratedRegistry").invoke(null);
            parseMethod = m;
        }
        return m.invoke(null, prototype, bytes, extensionRegistry);
    }

    private static Method findParseMethod(Class<?> type) throws NoSuchMethodException {
        Method fallback = null;
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 3 || p[1] != byte[].class || !p[0].isAssignableFrom(type)) continue;
                if (!p[2].getName().endsWith("ExtensionRegistryLite")) continue;
                if (!p[0].isAssignableFrom(m.getReturnType())) continue;
                m.setAccessible(true);
                if (m.getName().equals("parseFrom")) return m;
                if (fallback == null) fallback = m;
            }
        }
        if (fallback != null) return fallback;
        throw new NoSuchMethodException("no static (T, byte[], ExtensionRegistryLite) parser above " + type.getName());
    }

    /**
     * Turns {@code target} into a copy of {@code source} in place. The call
     * sites already hold a reference to the original object (some have stored
     * it in a model before the check), so swapping the reference is not enough.
     */
    private static void copyInstanceFields(Object source, Object target) throws IllegalAccessException {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                f.set(target, f.get(source));
            }
        }
    }
}
