package app.morphe.extension.youtube.patches.originaltitles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

import app.morphe.extension.youtube.patches.originaltitles.AiTitleProtocol.Outcome;
import app.morphe.extension.youtube.patches.originaltitles.AiTitleProtocol.Outcome.Kind;

public class AiTitleProtocolTest {

    private static final long NOW = 1_765_000_000L;

    private static final String ID = "dQw4w9WgXcQ";
    private static final String KEY = "5f6b0b4e201f2a7e66927abb5cadeec8";

    private static String entries(String entry) {
        return "{\"v\":1,\"entries\":{\"" + KEY + "\":" + entry + ",\"" + "0".repeat(32)
                + "\":{\"title\":\"Another video\"}}}";
    }

    @Test
    public void hashesNameTheVideoWithoutSendingItsId() {
        assertEquals("5f6b", AiTitleProtocol.prefix("dQw4w9WgXcQ"));
        assertEquals("5f6b0b4e201f2a7e66927abb5cadeec8", AiTitleProtocol.entryKey("dQw4w9WgXcQ"));
        assertEquals("6745", AiTitleProtocol.prefix("jNQXAC9IVRw"));
        assertEquals("67454704342df24de2d91fae262fc75b", AiTitleProtocol.entryKey("jNQXAC9IVRw"));
        // Ids with '-' and '_'.
        assertEquals("0985", AiTitleProtocol.prefix("a-_b-_c-_d-"));
        assertEquals("098522bd1d0889c47074647546c0b9a0", AiTitleProtocol.entryKey("a-_b-_c-_d-"));
        assertEquals(64, AiTitleProtocol.sha256Hex(ID).length());
    }

    @Test
    public void prefixIsTheOneDeArrowSends() throws Exception {
        // DeArrowBrandingRequest formats the first two bytes of the hash.
        for (String id : new String[]{"dQw4w9WgXcQ", "jNQXAC9IVRw", "a-_b-_c-_d-", "00000000000"}) {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            assertEquals(String.format(Locale.US, "%02x%02x", hash[0], hash[1]), AiTitleProtocol.prefix(id));
        }
    }

    @Test
    public void videoIds() {
        assertTrue(AiTitleProtocol.isVideoId("dQw4w9WgXcQ"));
        assertTrue(AiTitleProtocol.isVideoId("a-_b-_c-_d-"));
        assertFalse(AiTitleProtocol.isVideoId(null));
        assertFalse(AiTitleProtocol.isVideoId(""));
        assertFalse(AiTitleProtocol.isVideoId("dQw4w9WgXc"));
        assertFalse(AiTitleProtocol.isVideoId("dQw4w9WgXcQQ"));
        assertFalse(AiTitleProtocol.isVideoId("dQw4w9WgXc/"));
    }

    @Test
    public void lookUpFindsTheEntryOfTheVideoAndIgnoresTheOthers() {
        Outcome outcome = AiTitleProtocol.parseLookup(200,
                entries("{\"title\":\"How a neural network recognises digits\"}"), ID, null, NOW);
        assertEquals(Kind.TITLE, outcome.kind);
        assertEquals("How a neural network recognises digits", outcome.title);
    }

    @Test
    public void lookUpWithoutAnEntryOfTheVideoIsNotFound() {
        String body = "{\"v\":1,\"entries\":{\"" + "0".repeat(32) + "\":{\"title\":\"Another video\"}}}";
        assertEquals(Kind.NOT_FOUND, AiTitleProtocol.parseLookup(200, body, ID, null, NOW).kind);
        assertEquals(Kind.NOT_FOUND, AiTitleProtocol.parseLookup(200, "{\"v\":1,\"entries\":{}}", ID, null, NOW).kind);
        assertEquals(Kind.NOT_FOUND, AiTitleProtocol.parseLookup(200, "{\"v\":1}", ID, null, NOW).kind);
    }

    @Test
    public void lookUpThatIsNotFoundIsNotAServerThatHoldsNothing() {
        // The server answers a prefix it holds nothing for with 200, so a 404 is an address that
        // is not the server, and it is not sent a video id.
        assertEquals(Kind.FAILED, AiTitleProtocol.parseLookup(404, "{\"error\":\"not_found\"}", ID, null, NOW).kind);
    }

    @Test
    public void noneEntryIsNotAskedAgainBeforeItsTime() {
        long later = NOW + 600;
        Outcome outcome = AiTitleProtocol.parseLookup(200,
                entries("{\"none\":true,\"retryAfter\":" + later + "}"), ID, null, NOW);
        assertEquals(Kind.NONE, outcome.kind);
        assertEquals(later, outcome.retryAtSeconds);
    }

    @Test
    public void noneEntryWhoseTimePassedCanBeAskedAgain() {
        Outcome outcome = AiTitleProtocol.parseLookup(200,
                entries("{\"none\":true,\"retryAfter\":" + (NOW - 1) + "}"), ID, null, NOW);
        assertEquals(Kind.NOT_FOUND, outcome.kind);
    }

    @Test
    public void noneEntryWithoutATimeWaitsTheDefaultTime() {
        Outcome outcome = AiTitleProtocol.parseLookup(200, entries("{\"none\":true}"), ID, null, NOW);
        assertEquals(Kind.NONE, outcome.kind);
        assertEquals(NOW + AiTitleProtocol.DEFAULT_PAUSE_SECONDS, outcome.retryAtSeconds);
    }

    @Test
    public void entryThatIsNeitherATitleNorNoneIsLeftAlone() {
        assertEquals(Kind.NONE, AiTitleProtocol.parseLookup(200, entries("{}"), ID, null, NOW).kind);
        assertEquals(Kind.NONE, AiTitleProtocol.parseLookup(200, entries("{\"title\":\"  \"}"), ID, null, NOW).kind);
        assertEquals(Kind.NONE, AiTitleProtocol.parseLookup(200, entries("{\"title\":null}"), ID, null, NOW).kind);
    }

    @Test
    public void lookUpErrors() {
        assertEquals(Kind.UNAUTHORIZED, AiTitleProtocol.parseLookup(401, "{\"error\":\"unauthorized\"}", ID, null, NOW).kind);
        Outcome limited = AiTitleProtocol.parseLookup(429, "{\"error\":\"rate_limited\"}", ID, "90", NOW);
        assertEquals(Kind.BACK_OFF, limited.kind);
        assertEquals(90, limited.pauseSeconds);
        Outcome unavailable = AiTitleProtocol.parseLookup(503, "", ID, null, NOW);
        assertEquals(Kind.BACK_OFF, unavailable.kind);
        assertEquals(AiTitleProtocol.DEFAULT_PAUSE_SECONDS, unavailable.pauseSeconds);
        assertEquals(Kind.BACK_OFF, AiTitleProtocol.parseLookup(502, "", ID, null, NOW).kind);
        assertEquals(Kind.FAILED, AiTitleProtocol.parseLookup(400, "", ID, null, NOW).kind);
        assertEquals(Kind.FAILED, AiTitleProtocol.parseLookup(302, "", ID, null, NOW).kind);
    }

    @Test
    public void lookUpThatIsNotJsonFails() {
        assertEquals(Kind.FAILED, AiTitleProtocol.parseLookup(200, "<html>", ID, null, NOW).kind);
        assertEquals(Kind.FAILED, AiTitleProtocol.parseLookup(200, null, ID, null, NOW).kind);
        assertEquals(Kind.FAILED, AiTitleProtocol.parseLookup(200, "", ID, null, NOW).kind);
    }

    @Test
    public void generateAnswers() {
        Outcome ok = AiTitleProtocol.parseGenerate(200, "{\"status\":\"ok\",\"title\":\"A new title\"}", null, NOW);
        assertEquals(Kind.TITLE, ok.kind);
        assertEquals("A new title", ok.title);

        long later = NOW + 3600;
        Outcome none = AiTitleProtocol.parseGenerate(200,
                "{\"status\":\"none\",\"reason\":\"no_transcript\",\"retryAfter\":" + later + "}", null, NOW);
        assertEquals(Kind.NONE, none.kind);
        assertEquals(later, none.retryAtSeconds);

        Outcome pending = AiTitleProtocol.parseGenerate(202, "{\"status\":\"pending\",\"retryAfter\":" + later + "}", null, NOW);
        assertEquals(Kind.LOOK_UP_LATER, pending.kind);
        assertEquals(later, pending.retryAtSeconds);

        assertEquals(Kind.NONE, AiTitleProtocol.parseGenerate(200, "{\"status\":\"ok\",\"title\":\"\"}", null, NOW).kind);
        assertEquals(Kind.FAILED, AiTitleProtocol.parseGenerate(200, "{\"status\":\"other\"}", null, NOW).kind);
        assertEquals(Kind.FAILED, AiTitleProtocol.parseGenerate(200, "nope", null, NOW).kind);
    }

    @Test
    public void generateErrors() {
        assertEquals(Kind.FAILED, AiTitleProtocol.parseGenerate(400, "{\"error\":\"bad_video_id\"}", null, NOW).kind);
        assertEquals(Kind.UNAUTHORIZED, AiTitleProtocol.parseGenerate(401, "", null, NOW).kind);
        Outcome limited = AiTitleProtocol.parseGenerate(429, "", "30", NOW);
        assertEquals(Kind.BACK_OFF, limited.kind);
        assertEquals(30, limited.pauseSeconds);
        Outcome paused = AiTitleProtocol.parseGenerate(503, "{\"error\":\"paused\"}", "120", NOW);
        assertEquals(Kind.BACK_OFF, paused.kind);
        assertEquals(120, paused.pauseSeconds);
    }

    @Test
    public void pauseSeconds() {
        assertEquals(AiTitleProtocol.DEFAULT_PAUSE_SECONDS, AiTitleProtocol.parsePauseSeconds(null));
        assertEquals(AiTitleProtocol.DEFAULT_PAUSE_SECONDS, AiTitleProtocol.parsePauseSeconds("soon"));
        assertEquals(AiTitleProtocol.DEFAULT_PAUSE_SECONDS, AiTitleProtocol.parsePauseSeconds("0"));
        assertEquals(AiTitleProtocol.DEFAULT_PAUSE_SECONDS, AiTitleProtocol.parsePauseSeconds("-5"));
        assertEquals(1, AiTitleProtocol.parsePauseSeconds("1"));
        assertEquals(45, AiTitleProtocol.parsePauseSeconds(" 45 "));
        assertEquals(AiTitleProtocol.MAX_PAUSE_SECONDS, AiTitleProtocol.parsePauseSeconds("999999999"));
    }

    @Test
    public void titlesAreCleaned() {
        assertEquals("A title", AiTitleProtocol.cleanTitle("  A   title \n"));
        assertEquals("A title", AiTitleProtocol.cleanTitle("A\u0000 ti\u0007tle"));
        assertEquals("evil title", AiTitleProtocol.cleanTitle("\u202eevil title\u202c"));
        assertEquals("Caf\u00e9 \ud83d\ude00", AiTitleProtocol.cleanTitle("Caf\u00e9 \ud83d\ude00"));
        assertNull(AiTitleProtocol.cleanTitle(null));
        assertNull(AiTitleProtocol.cleanTitle(""));
        assertNull(AiTitleProtocol.cleanTitle(" \n\t "));
        assertNull(AiTitleProtocol.cleanTitle("x".repeat(AiTitleProtocol.MAX_TITLE_LENGTH + 1)));
        assertEquals(AiTitleProtocol.MAX_TITLE_LENGTH,
                AiTitleProtocol.cleanTitle("x".repeat(AiTitleProtocol.MAX_TITLE_LENGTH)).length());
    }

    @Test
    public void serverAddresses() {
        assertEquals("https://retitle.example.com", AiTitleProtocol.normalizeBaseUrl("https://retitle.example.com"));
        assertEquals("https://retitle.example.com", AiTitleProtocol.normalizeBaseUrl("  https://retitle.example.com/ "));
        assertEquals("https://retitle.example.com:8443/api",
                AiTitleProtocol.normalizeBaseUrl("https://retitle.example.com:8443/api//"));
        assertNull(AiTitleProtocol.normalizeBaseUrl(null));
        assertNull(AiTitleProtocol.normalizeBaseUrl(""));
        assertNull(AiTitleProtocol.normalizeBaseUrl("   "));
        // The token is only sent over https.
        assertNull(AiTitleProtocol.normalizeBaseUrl("http://retitle.example.com"));
        assertNull(AiTitleProtocol.normalizeBaseUrl("retitle.example.com"));
        assertNull(AiTitleProtocol.normalizeBaseUrl("https://"));
        assertNull(AiTitleProtocol.normalizeBaseUrl("https://user:pass@retitle.example.com"));
        assertNull(AiTitleProtocol.normalizeBaseUrl("https://retitle.example.com?x=1"));
        assertNull(AiTitleProtocol.normalizeBaseUrl("https://retitle.example.com/#top"));
        assertNull(AiTitleProtocol.normalizeBaseUrl("https://retitle .example.com"));
        assertNull(AiTitleProtocol.normalizeBaseUrl("ftp://retitle.example.com"));
    }

    @Test
    public void tokens() {
        assertEquals("", AiTitleProtocol.normalizeToken(null));
        assertEquals("", AiTitleProtocol.normalizeToken("   "));
        assertEquals("abc.DEF-123_xyz", AiTitleProtocol.normalizeToken(" abc.DEF-123_xyz\n"));
        // A value that cannot be a header value is not sent.
        assertNull(AiTitleProtocol.normalizeToken("abc\r\nX-Evil: 1"));
        assertNull(AiTitleProtocol.normalizeToken("abc def"));
        assertNull(AiTitleProtocol.normalizeToken("t\u00f6ken"));
    }

    @Test
    public void needMeansTheServerCannotReadTheVideo() {
        final long later = NOW + 600;
        Outcome need = AiTitleProtocol.parseGenerate(200, "{\"status\":\"need\",\"retryAfter\":" + later + "}", null, NOW);
        assertEquals(Kind.NEED, need.kind);
        assertEquals(later, need.retryAtSeconds);
        // A time that has passed, or none, is a default time from now.
        assertEquals(NOW + AiTitleProtocol.DEFAULT_PAUSE_SECONDS,
                AiTitleProtocol.parseGenerate(200, "{\"status\":\"need\"}", null, NOW).retryAtSeconds);
    }

    @Test
    public void supplyAnswersAreThoseOfGenerateAndAnAnswerOfTheTokenThatMaySupply() {
        assertEquals(Kind.TITLE, AiTitleProtocol.parseSupply(200, "{\"status\":\"ok\",\"title\":\"A new title\"}", null, NOW).kind);
        assertEquals(Kind.NONE, AiTitleProtocol.parseSupply(200,
                "{\"status\":\"none\",\"reason\":\"community\",\"retryAfter\":" + (NOW + 60) + "}", null, NOW).kind);
        assertEquals(Kind.NEED, AiTitleProtocol.parseSupply(200, "{\"status\":\"need\"}", null, NOW).kind);
        assertEquals(Kind.SUPPLY_NOT_ALLOWED, AiTitleProtocol.parseSupply(403, "{\"error\":\"supply_not_allowed\"}", null, NOW).kind);
        // A 403 of anything else is not that.
        assertEquals(Kind.FAILED, AiTitleProtocol.parseSupply(403, "<html>forbidden</html>", null, NOW).kind);
        assertEquals(Kind.FAILED, AiTitleProtocol.parseSupply(413, "{\"error\":\"too_large\"}", null, NOW).kind);
        assertEquals(Kind.FAILED, AiTitleProtocol.parseSupply(400, "{\"error\":\"bad_video_id\"}", null, NOW).kind);
        assertEquals(Kind.UNAUTHORIZED, AiTitleProtocol.parseSupply(401, "{\"error\":\"unauthorized\"}", null, NOW).kind);
        Outcome limited = AiTitleProtocol.parseSupply(429, "{\"error\":\"rate_limited\"}", "90", NOW);
        assertEquals(Kind.BACK_OFF, limited.kind);
        assertEquals(90, limited.pauseSeconds);
        assertEquals(Kind.BACK_OFF, AiTitleProtocol.parseSupply(503, "{\"error\":\"paused\"}", null, NOW).kind);
        // A 403 of a generate is not a refusal to supply.
        assertEquals(Kind.FAILED, AiTitleProtocol.parseGenerate(403, "{\"error\":\"supply_not_allowed\"}", null, NOW).kind);
    }
}
