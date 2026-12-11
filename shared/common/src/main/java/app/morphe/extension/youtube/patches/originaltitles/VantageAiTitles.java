package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import java.io.IOException;

import app.morphe.extension.shared.patches.LithoRelayoutPatch;
import app.morphe.extension.shared.utils.Logger;
import app.morphe.extension.shared.utils.Utils;
import app.morphe.extension.youtube.patches.dearrow.DeArrowBrandingRequest;
import app.morphe.extension.youtube.patches.dearrow.DeArrowBrandingRequest.DeArrowTitle;
import app.morphe.extension.youtube.patches.dearrow.VantageDeArrow;
import app.reseam.runtime.Export;
import app.vantage.extension.youtube.settings.VantageAiTitleSettings;
import app.vantage.extension.youtube.settings.VantageYouTubeSettingsStrings;

/**
 * Vantage-only. An optional fallback for the videos that DeArrow has no title for: a retitle server
 * (one you run or were invited to) is asked for a title made from the transcript of the video, and the
 * title replaces the one shown when the answer arrives. Kept out of the files of the original and DeArrow
 * titles, so the delta over upstream is a few lines that call this class.
 * <p>
 * Off unless the setting is on and a server address is set, and then the only requests are the ones
 * that follow an answer of DeArrow that had no title for the video. The first paint never waits for
 * the server, and nothing the server does, including not answering, changes what is shown.
 * <p>
 * An AI title is not a DeArrow title and not the original title. It is only stored in {@link AiTitleStore}:
 * it is never added to the DeArrow bookkeeping, never passed to the cache of the original titles,
 * and the vote dialog neither shows it nor sends it, see {@link #isAiTitle(String, String)}.
 */
public final class VantageAiTitles {

    /** Requests that run at the same time. */
    private static final int MAX_IN_FLIGHT = 2;

    /** Videos that wait for a request before the oldest of them is dropped. */
    private static final int MAX_QUEUED = 24;

    /** Time a video is left alone after its request failed in a way that is not the fault of the network. */
    private static final long FAILED_RETRY_MILLISECONDS = 5 * 60 * 1000;

    /** Time a video is left alone when the server refused its supply of captions, as the same body would be refused again. */
    private static final long SUPPLY_REFUSED_RETRY_MILLISECONDS = 6 * 60 * 60 * 1000;

    /**
     * @param supplied If the answer is to a supply of captions.
     * @return The time a video is left alone after an answer that is not usable. A supply that is refused is
     *         not read from YouTube and sent again for every layout of the title, so it waits much longer.
     */
    static long failedRetryMilliseconds(boolean supplied) {
        return supplied ? SUPPLY_REFUSED_RETRY_MILLISECONDS : FAILED_RETRY_MILLISECONDS;
    }

    /** Times a video is looked up again by a timer, after the server said it is not ready. */
    private static final int MAX_LOOK_UPS_AGAIN = 3;

    /** Videos that wait for a timer at the same time. The others are looked up again when their titles are next laid out. */
    private static final int MAX_WAITING_VIDEOS = 20;

    /** A timer is not set for a time further away than this. */
    private static final long MAX_TIMER_MILLISECONDS = 10 * 60 * 1000;

    private static final AiLookUpLimits lookUpLimits = new AiLookUpLimits(
            MAX_LOOK_UPS_AGAIN, MAX_WAITING_VIDEOS, MAX_TIMER_MILLISECONDS, 1000);

    private static final AiTitleStore store = new AiTitleStore(System::currentTimeMillis, 1000);
    private static final AiTitleBackoff backoff = new AiTitleBackoff(System::currentTimeMillis);
    private static final AiTitleQueue queue = new AiTitleQueue(MAX_IN_FLIGHT, MAX_QUEUED);

    private VantageAiTitles() {
    }

    /** The settings as typed, and checked, for one request. */
    record Settings(String baseUrl, String token, boolean supply) {
        /** Compared with the settings the token was refused with. Never logged. */
        String fingerprint() {
            return baseUrl + '\n' + token;
        }
    }

    /**
     * Set if the settings cannot be read, such as when this class is in an app that was patched without
     * the patch of the settings. The fallback is then off, and nothing else changes.
     */
    private static volatile boolean settingsUnavailable;

    private static boolean isEnabled() {
        if (settingsUnavailable) {
            return false;
        }
        try {
            return VantageAiTitleSettings.aiTitles.getValue();
        } catch (LinkageError | RuntimeException ex) {
            settingsUnavailable = true;
            Logger.printInfo(() -> "AI title: the settings are not available, the fallback is off");
            return false;
        }
    }

    @Nullable
    private static Settings readSettings() {
        if (!isEnabled()) {
            return null;
        }
        String baseUrl = AiTitleProtocol.normalizeBaseUrl(VantageAiTitleSettings.aiTitlesServerUrl.getValue());
        String token = AiTitleProtocol.normalizeToken(VantageAiTitleSettings.aiTitlesToken.getValue());
        return baseUrl == null || token == null ? null
                : new Settings(baseUrl, token, VantageAiTitleSettings.aiTitlesSupply.getValue());
    }

    /** The settings the server refused to be supplied with, or null. */
    @Nullable
    private static volatile String supplyRefusedFor;

    /**
     * @return The settings as they are now, or null if the fallback is off or has no usable address.
     */
    @Nullable
    static Settings currentSettings() {
        try {
            return readSettings();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /**
     * @return If captions can be read on this phone for the server now: the setting is on, the server did not
     *         refuse it for these settings, and the requests to the server are not paused.
     */
    static boolean supplyAllowed(Settings settings) {
        if (!settings.supply()) {
            // Turning the setting off and on again is a change of the settings.
            supplyRefusedFor = null;
            return false;
        }
        return !settings.fingerprint().equals(supplyRefusedFor) && backoff.canRequest(settings.fingerprint());
    }

    /**
     * @return If a title is asked for: the setting is on and has a usable address, the video id is one,
     *         and DeArrow answered without a title for the video and without deciding to keep its original title.
     *         A request to DeArrow that failed, or an answer that was not understood, is not an answer.
     */
    static boolean shouldAsk(boolean enabled, @Nullable String baseUrl, @Nullable String token,
                             @Nullable String videoId, boolean deArrowAnswered, boolean deArrowHasTitle,
                             boolean deArrowKeepsOriginal) {
        return enabled && baseUrl != null && token != null && AiTitleProtocol.isVideoId(videoId)
                && deArrowAnswered && !deArrowHasTitle && !deArrowKeepsOriginal;
    }

    /**
     * Called when DeArrow answered, and only then, without waiting for the server.
     * Never throws, and does nothing if the setting is off or has no address.
     */
    static void start(String videoId, DeArrowTitle deArrow) {
        try {
            Settings settings = readSettings();
            if (!shouldAsk(settings != null, settings == null ? null : settings.baseUrl(),
                    settings == null ? null : settings.token(), videoId, VantageDeArrow.wasAnswered(videoId),
                    deArrow.title() != null, VantageDeArrow.keepsOriginal(videoId))) {
                return;
            }
            store.markEligible(videoId);
            request(videoId, settings);
        } catch (Exception ex) {
            Logger.printInfo(() -> "AI title: start failed", ex);
        }
    }

    /**
     * Asks for the title of a video that DeArrow has no title for, unless it is already known,
     * the requests are paused, or the setting is off.
     */
    private static void request(String videoId, @Nullable Settings settings) {
        if (settings == null || !backoff.canRequest(settings.fingerprint()) || !store.tryBeginRequest(videoId)) {
            return;
        }
        String dropped = queue.offer(videoId);
        if (dropped != null) {
            // Asked about again when its title is next laid out.
            store.release(dropped);
            Logger.printDebug(() -> "AI title: dropped " + dropped + " from the full queue");
        }
        pump();
    }

    private static void pump() {
        String videoId;
        while ((videoId = queue.next()) != null) {
            final String id = videoId;
            try {
                Utils.runOnBackgroundThread(() -> run(id));
            } catch (RuntimeException ex) {
                queue.finished();
                store.release(id);
                throw ex;
            }
        }
    }

    private static void run(String videoId) {
        try {
            Settings settings = readSettings();
            if (settings == null || !backoff.canRequest(settings.fingerprint())) {
                store.release(videoId);
                return;
            }
            Logger.printInfo(() -> "AI title: asking for " + videoId);
            AiTitleProtocol.Outcome outcome = AiTitleRequest.lookUp(settings.baseUrl(), settings.token(), videoId);
            if (outcome.kind == AiTitleProtocol.Outcome.Kind.NOT_FOUND) {
                if (!backoff.canRequest(settings.fingerprint())) {
                    store.release(videoId);
                    return;
                }
                outcome = AiTitleRequest.generate(settings.baseUrl(), settings.token(), videoId);
            }
            apply(videoId, settings, outcome);
        } catch (IOException ex) {
            // A timeout or a network error stops all the requests for a while, and changes nothing shown.
            backoff.networkError();
            store.release(videoId);
            dropQueued();
            Logger.printInfo(() -> "AI title: requests paused for "
                    + AiTitleProtocol.DEFAULT_PAUSE_SECONDS + " seconds after " + ex.getClass().getSimpleName());
        } catch (Exception ex) {
            store.none(videoId, System.currentTimeMillis() + FAILED_RETRY_MILLISECONDS);
            Logger.printInfo(() -> "AI title: failed for " + videoId, ex);
        } finally {
            queue.finished();
            pump();
            // The texts that were laid out while the title was pending are laid out again.
            LithoRelayoutPatch.relayoutOutdatedTexts();
        }
    }

    private static void apply(String videoId, Settings settings, AiTitleProtocol.Outcome outcome) {
        apply(videoId, settings, outcome, false);
    }

    /**
     * @param supplied If the answer is to a supply of captions, which is not answered by asking for them again.
     */
    private static void apply(String videoId, Settings settings, AiTitleProtocol.Outcome outcome, boolean supplied) {
        switch (outcome.kind) {
            case NEED -> {
                // The video stays pending while its captions are read on this phone.
                if (!supplied && supplyAllowed(settings)
                        && AiTranscriptSupplier.offer(videoId, outcome.retryAtSeconds)) {
                    Logger.printInfo(() -> "AI title: the server needs the captions of " + videoId);
                } else if (supplied) {
                    store.none(videoId, outcome.retryAtSeconds * 1000);
                    Logger.printInfo(() -> "AI title: the server still cannot read " + videoId
                            + " with its captions, not asked again before " + outcome.retryAtSeconds);
                } else {
                    lookUpLater(videoId, outcome.retryAtSeconds);
                }
            }
            case SUPPLY_NOT_ALLOWED -> {
                supplyRefusedFor = settings.fingerprint();
                store.none(videoId, System.currentTimeMillis() + FAILED_RETRY_MILLISECONDS);
                Logger.printInfo(() -> "AI title: the server does not take captions from this app, "
                        + "stopped until the settings change");
            }
            case TITLE -> {
                store.ready(videoId, outcome.title);
                Logger.printInfo(() -> "AI title ready for " + videoId);
            }
            case NONE -> {
                store.none(videoId, outcome.retryAtSeconds * 1000);
                Logger.printInfo(() -> "AI title: none for " + videoId + ", not asked again before "
                        + outcome.retryAtSeconds);
            }
            case LOOK_UP_LATER -> lookUpLater(videoId, outcome.retryAtSeconds);
            case UNAUTHORIZED -> {
                backoff.unauthorized(settings.fingerprint());
                store.release(videoId);
                dropQueued();
                Logger.printInfo(() -> "AI title: the server refused the token, stopped until the settings change");
            }
            case BACK_OFF -> {
                backoff.pauseFor(outcome.pauseSeconds);
                store.release(videoId);
                dropQueued();
                Logger.printInfo(() -> "AI title: requests paused for " + outcome.pauseSeconds + " seconds");
            }
            default -> {
                store.none(videoId, System.currentTimeMillis() + failedRetryMilliseconds(supplied));
                Logger.printInfo(() -> "AI title: no usable answer for " + videoId);
            }
        }
    }

    /**
     * The video is looked up again when the server said it will be ready, by a timer, instead of at the next
     * time its title is laid out. The texts of the video that are laid out meanwhile are laid out again
     * when that is done. A timer is set at most {@link #MAX_LOOK_UPS_AGAIN} times for a video, for at most
     * {@link #MAX_WAITING_VIDEOS} videos, and not for a time that is far away. Otherwise, or if the timer is lost,
     * such as when the app is closed, the video is looked up again at the next layout of its title after that time.
     */
    private static void lookUpLater(String videoId, long retryAtSeconds) {
        final long retryAtMillis = retryAtSeconds * 1000;
        final long delay = retryAtMillis - System.currentTimeMillis();
        if (!lookUpLimits.tryReserve(videoId, delay)) {
            store.none(videoId, retryAtMillis);
            Logger.printInfo(() -> "AI title: no title yet for " + videoId + ", looked up again at the next layout "
                    + "after " + retryAtSeconds);
            return;
        }
        store.waitUntil(videoId, retryAtMillis);
        Logger.printInfo(() -> "AI title: no title yet for " + videoId + ", looking it up again in "
                + Math.max(0, delay) / 1000 + " seconds");
        try {
            Utils.runOnMainThreadDelayed(() -> lookUpAgain(videoId), Math.max(0, delay) + 500);
        } catch (RuntimeException ex) {
            lookUpLimits.fired();
            store.none(videoId, retryAtMillis);
        }
    }

    private static void lookUpAgain(String videoId) {
        lookUpLimits.fired();
        try {
            request(videoId, readSettings());
        } catch (Exception ex) {
            Logger.printInfo(() -> "AI title: look up again failed", ex);
        } finally {
            if (!store.isPending(videoId)) {
                // Not asked, such as when the setting is off or the requests are paused.
                LithoRelayoutPatch.relayoutOutdatedTexts();
            }
        }
    }

    /** The server answered a supply of captions. */
    static void supplyAnswered(String videoId, Settings settings, AiTitleProtocol.Outcome outcome) {
        try {
            apply(videoId, settings, outcome, true);
        } catch (Exception ex) {
            store.none(videoId, System.currentTimeMillis() + FAILED_RETRY_MILLISECONDS);
            Logger.printInfo(() -> "AI title: failed for " + videoId, ex);
        } finally {
            LithoRelayoutPatch.relayoutOutdatedTexts();
        }
    }

    /** The captions of the video were not supplied, so it is looked up again after the time the server gave. */
    static void supplyDropped(String videoId, long retryAtSeconds) {
        try {
            lookUpLater(videoId, retryAtSeconds);
        } finally {
            LithoRelayoutPatch.relayoutOutdatedTexts();
        }
    }

    /** The server could not be reached with the captions: all its requests stop for a while. */
    static void supplyNetworkError(String videoId, long retryAtSeconds, IOException ex) {
        backoff.networkError();
        Logger.printInfo(() -> "AI title: requests paused for "
                + AiTitleProtocol.DEFAULT_PAUSE_SECONDS + " seconds after " + ex.getClass().getSimpleName());
        supplyDropped(videoId, retryAtSeconds);
    }

    /** The videos that waited are asked about when their titles are next laid out. */
    private static void dropQueued() {
        for (String videoId : queue.clear()) {
            store.release(videoId);
        }
    }

    /**
     * Check of the server address row of the settings.
     *
     * @return The problem with the address, or null if it is empty (nothing is then sent) or usable.
     */
    @Export
    @Nullable
    public static String serverAddressProblem(String address) {
        return address == null || address.isBlank() || AiTitleProtocol.normalizeBaseUrl(address) != null
                ? null : VantageYouTubeSettingsStrings.INSTANCE.getAiTitlesServerUrlInvalid();
    }

    /**
     * @return If the AI title of the video is being asked for, so the texts of the video are laid out again
     *         when the answer arrives.
     */
    static boolean isPending(String videoId) {
        try {
            return isEnabled() && store.isPending(videoId);
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Starts asking again for a video that was left unasked, such as when the requests were paused, if it
     * can be asked for now. Never waits for the server.
     *
     * @param currentTitle The title that is shown without the AI title, or null.
     * @return The AI title of the video, or null if there is none yet, the setting is off,
     *         or the title shown is a DeArrow title, such as after a vote, which always comes first.
     */
    @Nullable
    static String getIfReady(String videoId, @Nullable String currentTitle) {
        try {
            Settings settings = readSettings();
            if (settings == null) {
                return null;
            }
            // A community title always comes first, such as after a vote, and then nothing is asked for.
            if (currentTitle != null && DeArrowBrandingRequest.isDeArrowTitle(currentTitle.trim())) {
                return null;
            }
            String title = store.getReady(videoId);
            if (title == null && store.canRequest(videoId)) {
                request(videoId, settings);
            }
            return title;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * @return If the text is an AI title that is shown, which gets the AI marker. A DeArrow title is never one.
     */
    static boolean isAiText(@Nullable String title) {
        try {
            return title != null && isEnabled() && store.isAiText(title) && !DeArrowBrandingRequest.isDeArrowTitle(title.trim());
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Called by the vote request of DeArrow. An AI title is not the original title of a video,
     * so it is never submitted as one.
     *
     * @return If the title is the AI title of the video.
     */
    public static boolean isAiTitle(@Nullable String videoId, @Nullable String title) {
        return store.isAiTitle(videoId, title);
    }
}
