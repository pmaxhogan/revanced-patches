package app.morphe.extension.youtube.patches.originaltitles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.youtube.patches.dearrow.DeArrowBrandingRequest;

/**
 * An AI title is never a DeArrow title and never the original title, and nothing is asked for
 * unless DeArrow answered without a title. Some of these are checks of the source, so a merge
 * of upstream that moves a call into the wrong place fails here and not on a phone.
 */
public class AiTitleGuardsTest {

    private static final String PATCHES = "src/main/java/app/morphe/extension/youtube/patches/";

    private static String source(String relativePath) throws Exception {
        File file = new File(PATCHES + relativePath);
        assertTrue("Run from the shared/common project: " + file.getAbsolutePath(), file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    /** @return The text of the method, from its signature to its closing brace. */
    private static String method(String source, String name) {
        Matcher matcher = Pattern.compile("\\b(static|public|private)[^;{=]*\\b" + name + "\\(").matcher(source);
        assertTrue("No method " + name, matcher.find());
        int open = source.indexOf('{', matcher.end());
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            if (c == '}' && --depth == 0) {
                return source.substring(matcher.start(), i + 1);
            }
        }
        throw new AssertionError("Unclosed method " + name);
    }

    private static int count(String source, String text) {
        int count = 0;
        for (int i = source.indexOf(text); i >= 0; i = source.indexOf(text, i + 1)) {
            count++;
        }
        return count;
    }

    // region when a title is asked for

    @Test
    public void asksOnlyWhenDeArrowAnsweredWithoutATitle() {
        final String url = "https://retitle.example.com";
        assertTrue(VantageAiTitles.shouldAsk(true, url, "", "dQw4w9WgXcQ", true, false, false));
        assertTrue(VantageAiTitles.shouldAsk(true, url, "token", "dQw4w9WgXcQ", true, false, false));
        // A community title exists, or the community decided to keep the original title.
        assertFalse(VantageAiTitles.shouldAsk(true, url, "token", "dQw4w9WgXcQ", true, true, false));
        assertFalse(VantageAiTitles.shouldAsk(true, url, "token", "dQw4w9WgXcQ", true, false, true));
        assertFalse(VantageAiTitles.shouldAsk(true, url, "token", "dQw4w9WgXcQ", true, true, true));
    }

    @Test
    public void aFailureOfDeArrowIsNotAnAnswerThatItHasNoTitle() throws Exception {
        final String url = "https://retitle.example.com";
        assertFalse(VantageAiTitles.shouldAsk(true, url, "token", "dQw4w9WgXcQ", false, false, false));
        // Only an answer is noted: the one that has branding, and the 404 that has none, and nothing else.
        String request = source("dearrow/DeArrowBrandingRequest.java");
        assertEquals(2, count(request, "VantageDeArrow."));
        String fetch = method(request, "fetchBranding");
        String notFound = fetch.substring(fetch.indexOf("responseCode == 404"), fetch.indexOf("responseCode != Requester"));
        assertEquals(1, count(notFound, "VantageDeArrow.noteSubmissions(videoId, null)"));
        assertTrue(fetch.indexOf("Requester.parseJSONObject(connection)") < fetch.indexOf("VantageDeArrow.noteSubmissions(videoId, branding"));
        // And the AI request asks the answer, before anything else of DeArrow is looked at.
        assertEquals(1, count(method(source("originaltitles/VantageAiTitles.java"), "start"), "VantageDeArrow.wasAnswered(videoId)"));
    }

    @Test
    public void aSupplyThatTheServerRefusedWaitsHoursAndANormalFailureMinutes() {
        assertEquals(6 * 60 * 60 * 1000L, VantageAiTitles.failedRetryMilliseconds(true));
        assertEquals(5 * 60 * 1000L, VantageAiTitles.failedRetryMilliseconds(false));
    }

    @Test
    public void asksNothingWhileOffOrWithoutAUsableAddress() {
        assertFalse(VantageAiTitles.shouldAsk(false, "https://retitle.example.com", "", "dQw4w9WgXcQ", true, false, false));
        assertFalse(VantageAiTitles.shouldAsk(true, null, "", "dQw4w9WgXcQ", true, false, false));
        assertFalse(VantageAiTitles.shouldAsk(true, "https://retitle.example.com", null, "dQw4w9WgXcQ", true, false, false));
        assertFalse(VantageAiTitles.shouldAsk(true, "https://retitle.example.com", "", "not a video id", true, false, false));
        assertFalse(VantageAiTitles.shouldAsk(true, "https://retitle.example.com", "", null, true, false, false));
        // The settings checks are what produce a null address.
        assertEquals(null, AiTitleProtocol.normalizeBaseUrl(""));
    }

    // endregion

    // region never a DeArrow title

    @Test
    public void aiTitleIsNotADeArrowTitle() {
        AiTitleStore store = new AiTitleStore(new AtomicLong()::get, 10);
        store.markEligible("dQw4w9WgXcQ");
        store.tryBeginRequest("dQw4w9WgXcQ");
        store.ready("dQw4w9WgXcQ", "A title made by a model");

        assertTrue(store.isAiText("A title made by a model"));
        assertFalse(DeArrowBrandingRequest.isDeArrowTitle("A title made by a model"));
        assertEquals(null, DeArrowBrandingRequest.getVideoIdOfTitle("A title made by a model"));
    }

    @Test
    public void deArrowBookkeepingNeverSeesAiTitles() throws Exception {
        assertEquals(0, count(source("dearrow/DeArrowBrandingRequest.java"), "AiTitle"));
        assertEquals(2, count(source("dearrow/DeArrowBrandingRequest.java"), "VantageDeArrow."));
        assertEquals(0, count(source("dearrow/VantageDeArrow.java"), "AiTitle"));
        assertEquals(0, count(source("dearrow/DeArrowTitleIcon.java"), "AiTitle"));
        assertEquals(0, count(source("dearrow/DeArrowVoteDialog.java"), "AiTitle"));
        // The new class only asks whether a text is a DeArrow title, and never records one.
        String titles = source("originaltitles/VantageAiTitles.java").replaceAll("(?m)^import .*$", "");
        assertEquals(count(titles, "DeArrowBrandingRequest."), count(titles, "DeArrowBrandingRequest.isDeArrowTitle("));
        for (String name : new String[]{"fetchedTitles", "titleVideoIds", "titleFor(", "fetchTitle(", "removeFromCache("}) {
            assertEquals(name, 0, count(titles, name));
        }
        for (String file : new String[]{"AiTitleStore", "AiTitleProtocol", "AiTitleBackoff", "AiTitleQueue",
                "AiTitleRequest", "AiTitleMarker"}) {
            assertEquals(file, 0, count(source("originaltitles/" + file + ".java"), "DeArrowBrandingRequest"));
        }
    }

    // endregion

    // region never the original title

    @Test
    public void originalTitlesNeverSeeAiTitles() throws Exception {
        String request = source("originaltitles/OriginalTitleRequest.java");
        // The two places that read or write the original titles, and the cache that holds the other ones.
        for (String name : new String[]{"originalTitleFetched", "fetchOriginalTitleIfNeeded", "fetchOriginalTitle",
                "fetchPlayerTitle", "getOriginalIfFetched"}) {
            assertEquals(name, 0, count(method(request, name), "AiTitle"));
        }
        // Only the two hooks after an answer of DeArrow (the first one, and the one after it failed and was
        // fetched again), and the read of the title to show.
        assertEquals(2, count(request, "VantageAiTitles.start("));
        assertEquals(1, count(request, "VantageAiTitles.getIfReady("));
        assertEquals(3, count(request, "VantageAiTitles."));
        // The one of the fetch again is after the DeArrow answer, and not in the handler of its failure.
        String fetch = method(request, "fetch");
        assertTrue(fetch.indexOf("DeArrowBrandingRequest.fetchTitle(videoId)") < fetch.indexOf("VantageAiTitles.start(videoId, deArrow)"));
        assertTrue(fetch.indexOf("VantageAiTitles.start(videoId, deArrow)") < fetch.indexOf("catch (DeArrowBrandingRequest.DeArrowException"));
        // After DeArrow answered and did not give a title, and not when its request failed.
        String fetchTitle = method(request, "fetchTitle");
        assertTrue(fetchTitle.indexOf("return deArrowTitle;") < fetchTitle.indexOf("VantageAiTitles.start(videoId, deArrow)"));
        assertTrue(fetchTitle.indexOf("VantageAiTitles.start(videoId, deArrow)")
                < fetchTitle.indexOf("catch (DeArrowBrandingRequest.DeArrowException"));
        assertTrue(fetchTitle.indexOf("DeArrowBrandingRequest.fetchTitle(videoId)")
                < fetchTitle.indexOf("VantageAiTitles.start(videoId, deArrow)"));
        assertTrue(method(request, "getIfAvailable").contains("VantageAiTitles.getIfReady("));
        assertEquals(0, count(source("originaltitles/TitleLayouts.java"), "AiTitle"));

        String patch = source("originaltitles/RestoreOriginalTitlesPatch.java");
        assertEquals(0, count(method(patch, "fetchOriginalTitle"), "AiTitle"));
        assertEquals(0, count(method(patch, "fetchTitlesAgain"), "AiTitle"));

        String store = source("originaltitles/AiTitleStore.java");
        String titles = source("originaltitles/VantageAiTitles.java");
        for (String name : new String[]{"originalTitleFetched", "originalVideos", "OriginalTitleRequest", "TitleLayouts",
                "RestoreOriginalTitlesPatch"}) {
            assertEquals(name, 0, count(store, name));
            assertEquals(name, 0, count(titles, name));
        }
    }

    @Test
    public void aiTitleIsNeverSubmittedAsTheOriginalTitle() throws Exception {
        String vote = source("dearrow/DeArrowVoteRequest.java");
        assertEquals(1, count(vote, "VantageAiTitles."));
        String voteTitle = method(vote, "voteTitle");
        assertTrue(voteTitle.contains("original && VantageAiTitles.isAiTitle(videoId, title)"));
        // The check is before the request is made.
        assertTrue(voteTitle.indexOf("isAiTitle") < voteTitle.indexOf("postBranding"));
    }

    @Test
    public void aiTitleIsRecognisedByTheVoteGuardOnlyForItsOwnVideo() {
        AiTitleStore store = new AiTitleStore(new AtomicLong()::get, 10);
        store.markEligible("dQw4w9WgXcQ");
        store.tryBeginRequest("dQw4w9WgXcQ");
        store.ready("dQw4w9WgXcQ", "A title made by a model");
        assertTrue(store.isAiTitle("dQw4w9WgXcQ", "A title made by a model"));
        assertFalse(store.isAiTitle("jNQXAC9IVRw", "A title made by a model"));
        assertFalse(store.isAiTitle("dQw4w9WgXcQ", "Rick Astley - Never Gonna Give You Up"));
    }

    // endregion

    @Test
    public void markerIsNotTheDeArrowIcon() {
        assertTrue(AiTitleMarker.hasMarker(AiTitleMarker.addMarker("A title")));
        assertFalse(AiTitleMarker.hasMarker("A title"));
        assertFalse(AiTitleMarker.hasMarker(null));
        assertFalse(AiTitleMarker.hasMarker(""));
        assertEquals("\u2726 A title", AiTitleMarker.addMarker("A title"));
    }

    @Test
    public void youTubeIsReadSignedOutAndTheTokenOfTheServerIsNeverSentToIt() throws Exception {
        String supplier = source("originaltitles/AiTranscriptSupplier.java");
        // No account, cookie or token goes to YouTube.
        assertEquals(0, count(supplier, "AuthUtils"));
        // The two reads do not go through the connection of the app, which sends the cookies of the
        // cookie handler of the app to every address, but through a client that has no way to.
        for (String forbidden : new String[]{"Requester", "HttpURLConnection", "openConnection", "CookieHandler",
                "OkHttpURLConnection", "URLConnection"}) {
            assertEquals(forbidden, 0, count(supplier, forbidden));
        }
        // The limits are kept, by the preferences of the app, without a setting.
        assertEquals(1, count(supplier, "new AiSupplyLimitsStore()"));
        assertEquals(1, count(source("originaltitles/AiSupplyLimitsStore.java"), "getSharedPreferences("));
        assertEquals(1, count(supplier, "AiYouTubeHttp.post("));
        assertEquals(1, count(supplier, "AiYouTubeHttp.get("));
        String http = source("originaltitles/AiYouTubeHttp.java");
        assertEquals(1, count(http, "CookieJar.NO_COOKIES"));
        assertEquals(1, count(http, "followRedirects(false)"));
        assertEquals(1, count(http, "followSslRedirects(false)"));
        assertEquals(1, count(http, ".addNetworkInterceptor(CREDENTIAL_GUARD).build()"));
        for (String forbidden : new String[]{"Requester", "CookieHandler", "OkHttpURLConnection", "AuthUtils",
                "SYSTEM_COOKIES", "CLEARTEXT", "cookieJar(new", "JavaNetCookieJar"}) {
            assertEquals(forbidden, 0, count(http, forbidden));
        }
        assertEquals(0, count(supplier, "\"Cookie\""));
        assertEquals(0, count(supplier, "\"Authorization\""));
        assertEquals(0, count(supplier, "Bearer"));
        // And the supply is only ever sent to the server of the settings, by the request class of the server.
        assertEquals(1, count(supplier, ".token()"));
        assertEquals(1, count(supplier, "AiTitleRequest.supply("));
        // Nothing here reaches the DeArrow bookkeeping.
        assertEquals(0, count(supplier, "DeArrow"));
    }
}
