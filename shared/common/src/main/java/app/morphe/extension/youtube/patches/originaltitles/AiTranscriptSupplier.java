package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.shared.utils.Logger;
import app.morphe.extension.shared.utils.Utils;

/**
 * Reads a video from YouTube on this phone, when the retitle server answered that it cannot, and
 * supplies what it read: the details of the video and its captions. The server does everything else.
 * <p>
 * Only for the videos the server asked for. One video is read at a time, at most one every 3 seconds
 * and a number of them a day, never on the main thread, and not at all for a while after YouTube took
 * the app for a bot, see {@link AiSupplyLimits}. YouTube is read signed out: neither the player request nor
 * the one of the captions carries an account, a cookie or a token. Whatever goes wrong, the video is looked
 * up again later, and what is shown does not change.
 */
final class AiTranscriptSupplier {

    private static final int CONNECT_TIMEOUT_MILLISECONDS = 10_000;
    private static final int READ_TIMEOUT_MILLISECONDS = 15_000;
    private static final int MAX_PLAYER_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CAPTION_BYTES = 8 * 1024 * 1024;

    /** Videos that wait to be read before the oldest of them is dropped. */
    private static final int MAX_QUEUED = 24;

    private static final String PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36";

    private static final AiSupplyLimits limits = new AiSupplyLimits(System::currentTimeMillis,
            ZoneId.systemDefault(), AiSupplyLimits.DEFAULT_DAILY_CAP);

    private static final Object lock = new Object();
    private static final ArrayDeque<String> queued = new ArrayDeque<>();
    /** Video id -> Unix time in seconds the video is looked up again at, if it is not supplied. */
    private static final Map<String, Long> retryAt = new HashMap<>();
    private static boolean running;

    private AiTranscriptSupplier() {
    }

    /**
     * Time a video is left alone when YouTube refuses it for a reason that says nothing about the video,
     * or the server cannot be given what it needs of it.
     */
    private static final long LEAVE_ALONE_SECONDS = 3 * 60 * 60;

    /** What reading a video came to. */
    private sealed interface Read permits Supply, BotCheck, LeaveAlone, Failed {
    }

    private record Supply(byte[] body) implements Read {
    }

    private record BotCheck() implements Read {
    }

    private record LeaveAlone() implements Read {
    }

    private record Failed() implements Read {
    }

    /**
     * Queues a video the server cannot read, unless the limits say it would not be read soon.
     *
     * @param retryAtSeconds When the video is looked up again if it is not supplied.
     * @return If the video is queued. If not, the caller looks the video up again later.
     */
    static boolean offer(String videoId, long retryAtSeconds) {
        AiSupplyLimits.Verdict verdict = limits.check();
        if (verdict == AiSupplyLimits.Verdict.BOT_PAUSED || verdict == AiSupplyLimits.Verdict.DAILY_CAP) {
            return false;
        }
        String dropped = null;
        synchronized (lock) {
            if (!retryAt.containsKey(videoId)) {
                if (queued.size() >= MAX_QUEUED) {
                    dropped = queued.pollFirst();
                }
                queued.addLast(videoId);
            }
            retryAt.put(videoId, retryAtSeconds);
        }
        if (dropped != null) {
            Logger.printDebug(() -> "AI title: dropped the captions of " + videoId + " from the full queue");
            drop(dropped);
        }
        startWorker();
        return true;
    }

    private static void startWorker() {
        synchronized (lock) {
            if (running || queued.isEmpty()) {
                return;
            }
            running = true;
        }
        try {
            Utils.runOnBackgroundThread(AiTranscriptSupplier::work);
        } catch (RuntimeException ex) {
            synchronized (lock) {
                running = false;
            }
            dropAll();
        }
    }

    private static void work() {
        try {
            String next;
            while ((next = next()) != null) {
                final String videoId = next;
                try {
                    supplyOne(videoId);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    drop(videoId);
                    dropAll();
                    return;
                } catch (Exception ex) {
                    Logger.printDebug(() -> "AI title: the captions of " + videoId + " were not supplied", ex);
                    drop(videoId);
                }
            }
        } finally {
            synchronized (lock) {
                running = false;
            }
            // A video that was queued while the worker was ending.
            startWorker();
        }
    }

    @Nullable
    private static String next() {
        synchronized (lock) {
            return queued.pollFirst();
        }
    }

    private static long retryAtOf(String videoId) {
        synchronized (lock) {
            Long at = retryAt.get(videoId);
            return at == null ? System.currentTimeMillis() / 1000 + AiTitleProtocol.DEFAULT_PAUSE_SECONDS : at;
        }
    }

    /** The video is looked up again after the time the server gave, and nothing shown changes. */
    private static void drop(String videoId) {
        final long at = retryAtOf(videoId);
        synchronized (lock) {
            retryAt.remove(videoId);
        }
        VantageAiTitles.supplyDropped(videoId, at);
    }

    /** The video is not supplied, and is looked up again after a few hours at the earliest. */
    private static void leaveAlone(String videoId) {
        final long at = Math.max(retryAtOf(videoId), System.currentTimeMillis() / 1000 + LEAVE_ALONE_SECONDS);
        synchronized (lock) {
            retryAt.remove(videoId);
        }
        VantageAiTitles.supplyDropped(videoId, at);
    }

    private static void dropAll() {
        List<String> videoIds;
        synchronized (lock) {
            videoIds = List.copyOf(queued);
            queued.clear();
        }
        for (String videoId : videoIds) {
            drop(videoId);
        }
    }

    private static void supplyOne(String videoId) throws InterruptedException {
        VantageAiTitles.Settings settings = VantageAiTitles.currentSettings();
        if (settings == null || !VantageAiTitles.supplyAllowed(settings)) {
            drop(videoId);
            return;
        }
        while (true) {
            AiSupplyLimits.Verdict verdict = limits.check();
            if (verdict == AiSupplyLimits.Verdict.GO) {
                break;
            }
            if (verdict == AiSupplyLimits.Verdict.WAIT) {
                Thread.sleep(Math.max(1, limits.waitMillis()));
                continue;
            }
            // Nothing is read until the pause or the day has passed, so the videos that wait are not read.
            drop(videoId);
            dropAll();
            return;
        }
        limits.recordRead();
        Logger.printInfo(() -> "AI title: reading the captions of " + videoId + " for the server");
        Read read;
        try {
            read = read(videoId);
        } catch (IOException | org.json.JSONException ex) {
            Logger.printDebug(() -> "AI title: could not read " + videoId + " from YouTube", ex);
            read = new Failed();
        }
        if (read instanceof BotCheck) {
            limits.botCheck();
            Logger.printInfo(() -> "AI title: YouTube asked for a bot check, no captions are read for "
                    + limits.botPauseRemainingMillis() / 60_000 + " minutes");
            leaveAlone(videoId);
            dropAll();
            return;
        }
        if (read instanceof LeaveAlone) {
            leaveAlone(videoId);
            return;
        }
        if (!(read instanceof Supply supply)) {
            drop(videoId);
            return;
        }
        limits.readSucceeded();
        // The settings may have changed while the video was read.
        VantageAiTitles.Settings now = VantageAiTitles.currentSettings();
        if (now == null || !now.fingerprint().equals(settings.fingerprint()) || !VantageAiTitles.supplyAllowed(now)) {
            drop(videoId);
            return;
        }
        AiTitleProtocol.Outcome outcome;
        try {
            outcome = AiTitleRequest.supply(now.baseUrl(), now.token(), supply.body());
        } catch (IOException ex) {
            VantageAiTitles.supplyNetworkError(videoId, retryAtOf(videoId), ex);
            synchronized (lock) {
                retryAt.remove(videoId);
            }
            dropAll();
            return;
        }
        synchronized (lock) {
            retryAt.remove(videoId);
        }
        VantageAiTitles.supplyAnswered(videoId, now, outcome);
    }

    private static Read read(String videoId) throws IOException, org.json.JSONException {
        Utils.verifyOffMainThread();
        HttpURLConnection connection = Requester.openHttpConnection(PLAYER_URL);
        String response;
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLISECONDS);
            connection.setReadTimeout(READ_TIMEOUT_MILLISECONDS);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("User-Agent", "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip");
            connection.setRequestProperty("X-YouTube-Client-Name", "3");
            connection.setRequestProperty("X-YouTube-Client-Version", "20.10.38");
            connection.setDoOutput(true);
            byte[] request = new JSONObject()
                    .put("context", new JSONObject().put("client", new JSONObject()
                            .put("clientName", "ANDROID").put("clientVersion", "20.10.38")))
                    .put("videoId", videoId).toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(request);
            }
            final int status = connection.getResponseCode();
            if (status == 429) {
                return new BotCheck();
            }
            if (status != 200) {
                throw new IOException("Unexpected response status: " + status);
            }
            response = readCapped(connection.getInputStream(), MAX_PLAYER_BYTES);
        } finally {
            connection.disconnect();
        }

        JSONObject player = new JSONObject(response);
        JSONObject playability = player.optJSONObject("playabilityStatus");
        if (playability == null) {
            throw new IOException("The answer of the player has no playability");
        }
        if (!"OK".equals(playability.optString("status"))) {
            if (AiTranscript.isBotCheck(playability)) {
                return new BotCheck();
            }
            // Only a video that is gone or private is told as unavailable. Any other refusal says nothing about it.
            return AiTranscript.isGoneOrPrivate(playability)
                    ? new Supply(AiTranscript.unavailableBody(videoId)) : new LeaveAlone();
        }
        JSONObject details = player.optJSONObject("videoDetails");
        if (details == null) {
            throw new IOException("The answer of the player has no details of the video");
        }
        if (!AiTranscript.canBeSupplied(details)) {
            // The server takes a video only with the field that tells if it is public.
            return new LeaveAlone();
        }
        AiTranscript.Track track = AiTranscript.chooseTrack(AiTranscript.parseTracks(player));
        List<AiTranscript.Segment> segments = List.of();
        if (track != null) {
            String url = AiTranscript.captionUrl(track.baseUrl());
            if (!AiTranscript.isYouTubeUrl(url)) {
                throw new IOException("The captions are not on YouTube");
            }
            segments = AiTranscript.parseJson3(fetchCaptions(url));
            if (segments.isEmpty()) {
                // An empty answer is not a video without captions, and is not told to the server as one.
                throw new IOException("The captions are empty");
            }
        }
        byte[] body = AiTranscript.supplyBody(videoId, details, track, segments);
        if (body == null) {
            throw new IOException("The captions are too large");
        }
        return new Supply(body);
    }

    private static String fetchCaptions(String url) throws IOException {
        HttpURLConnection connection = Requester.openHttpConnection(new URL(url));
        try {
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLISECONDS);
            connection.setReadTimeout(READ_TIMEOUT_MILLISECONDS);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            final int status = connection.getResponseCode();
            if (status != 200) {
                throw new IOException("Unexpected response status: " + status);
            }
            return readCapped(connection.getInputStream(), MAX_CAPTION_BYTES);
        } finally {
            connection.disconnect();
        }
    }

    private static String readCapped(InputStream stream, int max) throws IOException {
        try (InputStream input = stream) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (output.size() + read > max) {
                    throw new IOException("The answer is too large");
                }
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }
}
