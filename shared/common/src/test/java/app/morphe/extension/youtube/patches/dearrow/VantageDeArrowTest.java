package app.morphe.extension.youtube.patches.dearrow;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.junit.Test;

public class VantageDeArrowTest {

    private static boolean keepsOriginal(String json) throws Exception {
        return VantageDeArrow.keepsOriginal(json == null ? null : new JSONArray(json));
    }

    @Test
    public void keepsOriginalIsTheFirstSubmissionThatIsUsedBeingTheOriginal() throws Exception {
        assertTrue(keepsOriginal("[{\"title\":\"x\",\"original\":true,\"votes\":2}]"));
        assertTrue(keepsOriginal("[{\"title\":\"y\",\"votes\":-3},{\"title\":\"x\",\"original\":true,\"votes\":0}]"));
        // A locked submission is used even with negative votes.
        assertFalse(keepsOriginal("[{\"title\":\"y\",\"locked\":true,\"votes\":-3},{\"title\":\"x\",\"original\":true}]"));
        assertFalse(keepsOriginal("[{\"title\":\"y\",\"votes\":1},{\"title\":\"x\",\"original\":true,\"votes\":0}]"));
    }

    @Test
    public void noTitleAndNoSubmissionIsNotKeepingTheOriginal() throws Exception {
        // Nobody submitted a title, or every submission is downvoted: DeArrow has no answer for the video.
        assertFalse(keepsOriginal("[]"));
        assertFalse(keepsOriginal("[{\"title\":\"y\",\"votes\":-1}]"));
        assertFalse(keepsOriginal(null));
    }

    @Test
    public void aVideoIsAnsweredOnlyWhenDeArrowGaveAnAnswerForIt() throws Exception {
        assertFalse(VantageDeArrow.wasAnswered("neverAsked1"));
        // The branding was parsed, or DeArrow has none (a 404 or a video that is not in the answer).
        VantageDeArrow.noteSubmissions("answered001", new JSONArray("[]"));
        VantageDeArrow.noteSubmissions("answered002", null);
        assertTrue(VantageDeArrow.wasAnswered("answered001"));
        assertTrue(VantageDeArrow.wasAnswered("answered002"));
        assertFalse(VantageDeArrow.wasAnswered("neverAsked1"));
        // The 404 of a video that kept its original title before clears that.
        VantageDeArrow.noteSubmissions("answered003", new JSONArray("[{\"title\":\"x\",\"original\":true}]"));
        assertTrue(VantageDeArrow.keepsOriginal("answered003"));
        VantageDeArrow.noteSubmissions("answered003", null);
        assertFalse(VantageDeArrow.keepsOriginal("answered003"));
        assertTrue(VantageDeArrow.wasAnswered("answered003"));
    }

    @Test
    public void keptOriginalIsRememberedByVideoUntilTheNextAnswer() throws Exception {
        VantageDeArrow.noteSubmissions("keptVideo1", new JSONArray("[{\"title\":\"x\",\"original\":true,\"votes\":2}]"));
        assertTrue(VantageDeArrow.keepsOriginal("keptVideo1"));
        assertFalse(VantageDeArrow.keepsOriginal("otherVideo"));
        // After a vote, or when the video has no branding any more.
        VantageDeArrow.noteSubmissions("keptVideo1", new JSONArray("[{\"title\":\"y\",\"votes\":3}]"));
        assertFalse(VantageDeArrow.keepsOriginal("keptVideo1"));
        VantageDeArrow.noteSubmissions("keptVideo1", new JSONArray("[{\"title\":\"x\",\"original\":true}]"));
        VantageDeArrow.noteSubmissions("keptVideo1", null);
        assertFalse(VantageDeArrow.keepsOriginal("keptVideo1"));
    }
}
