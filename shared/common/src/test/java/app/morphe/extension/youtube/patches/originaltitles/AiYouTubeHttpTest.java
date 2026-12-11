package app.morphe.extension.youtube.patches.originaltitles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.HttpServer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import okhttp3.ConnectionSpec;
import okhttp3.OkHttpClient;
import okhttp3.Request;

/**
 * The reads of YouTube of the supply, against a local server, with the cookie handler of the app set the way
 * the app sets it. The client is the one of the app but for the https only, which a local server cannot be.
 */
public class AiYouTubeHttpTest {

    private HttpServer server;
    private HttpServer other;
    private final List<Map<String, List<String>>> seenHeaders = new CopyOnWriteArrayList<>();
    private final List<String> otherHits = new CopyOnWriteArrayList<>();
    private CookieHandler previousHandler;
    private CookieManager handler;

    private static HttpServer start() throws IOException {
        HttpServer started = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        started.start();
        return started;
    }

    private String url(HttpServer of, String path) {
        return "http://" + of.getAddress().getHostString() + ":" + of.getAddress().getPort() + path;
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, status == 204 || bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
        exchange.close();
    }

    @Before
    public void setUp() throws Exception {
        server = start();
        other = start();
        other.createContext("/", exchange -> {
            otherHits.add(exchange.getRequestURI().toString());
            reply(exchange, 200, "other");
        });
        server.createContext("/ok", exchange -> {
            seenHeaders.add(exchange.getRequestHeaders());
            exchange.getResponseHeaders().add("Set-Cookie", "SID=from-youtube; Path=/");
            reply(exchange, 200, "{\"ok\":true}");
        });
        server.createContext("/redirect", exchange -> {
            seenHeaders.add(exchange.getRequestHeaders());
            exchange.getResponseHeaders().add("Location", url(other, "/elsewhere"));
            reply(exchange, 302, "");
        });
        server.createContext("/limited", exchange -> reply(exchange, 429, "slow down"));
        server.createContext("/big", exchange -> reply(exchange, 200, "x".repeat(5_000)));

        // The app has a cookie handler with the cookies of the account for this address.
        previousHandler = CookieHandler.getDefault();
        handler = new CookieManager();
        for (HttpServer of : Arrays.asList(server, other)) {
            HttpCookie cookie = new HttpCookie("SID", "account-cookie");
            cookie.setPath("/");
            handler.getCookieStore().add(URI.create(url(of, "/")), cookie);
        }
        CookieHandler.setDefault(handler);
    }

    @After
    public void tearDown() {
        CookieHandler.setDefault(previousHandler);
        server.stop(0);
        other.stop(0);
    }

    /** The client of the app, that can also speak to a local server. */
    private static OkHttpClient.Builder local() {
        return AiYouTubeHttp.baseBuilder().connectionSpecs(Arrays.asList(ConnectionSpec.MODERN_TLS, ConnectionSpec.CLEARTEXT));
    }

    private static OkHttpClient guarded() {
        return local().addNetworkInterceptor(AiYouTubeHttp.CREDENTIAL_GUARD).build();
    }

    private Request get(String path) {
        return new Request.Builder().url(url(server, path)).header("User-Agent", "test").build();
    }

    @Test
    public void theCookiesOfTheAppAreNotSentAndTheOnesReceivedAreNotKept() throws Exception {
        // The cookies are there for the connection of the app, which would send them to this address.
        assertTrue(handler.get(URI.create(url(server, "/ok")), java.util.Collections.emptyMap()).get("Cookie") != null);

        AiYouTubeHttp.Reply reply = AiYouTubeHttp.execute(guarded(), get("/ok"), 1024);
        assertEquals(200, reply.status());
        assertEquals("{\"ok\":true}", reply.body());
        assertEquals(1, seenHeaders.size());
        for (String name : seenHeaders.get(0).keySet()) {
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            assertTrue(name, !lower.equals("cookie") && !lower.equals("cookie2") && !lower.equals("authorization"));
        }
        // And the cookie it set was not given to the handler of the app.
        List<HttpCookie> cookies = handler.getCookieStore().get(URI.create(url(server, "/ok")));
        assertEquals(1, cookies.size());
        assertEquals("account-cookie", cookies.get(0).getValue());
    }

    @Test
    public void aRedirectIsNotFollowed() throws Exception {
        AiYouTubeHttp.Reply reply = AiYouTubeHttp.execute(guarded(), get("/redirect"), 1024);
        assertEquals(302, reply.status());
        assertNull(reply.body());
        assertTrue(otherHits.isEmpty());
    }

    @Test
    public void aRefusalHasItsStatusAndNoBody() throws Exception {
        AiYouTubeHttp.Reply reply = AiYouTubeHttp.execute(guarded(), get("/limited"), 1024);
        assertEquals(429, reply.status());
        assertNull(reply.body());
    }

    @Test
    public void anAnswerThatIsTooLargeIsNotRead() {
        assertThrows(IOException.class, () -> AiYouTubeHttp.execute(guarded(), get("/big"), 1024));
        assertEquals(200, assertDoesNotThrow(() -> AiYouTubeHttp.execute(guarded(), get("/big"), 10_000)).status());
    }

    private static <T> T assertDoesNotThrow(ThrowingSupplier<T> supplier) {
        try {
            return supplier.get();
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    @Test
    public void aRequestThatWouldCarryACredentialIsNotSentWhoeverAddedIt() {
        // Added after the client built the request, as the connection of the app adds the cookies.
        for (String header : new String[]{"Cookie", "Authorization", "X-Goog-Visitor-Id"}) {
            OkHttpClient client = local()
                    .addNetworkInterceptor(chain -> chain.proceed(chain.request().newBuilder().header(header, "secret").build()))
                    .addNetworkInterceptor(AiYouTubeHttp.CREDENTIAL_GUARD)
                    .build();
            assertThrows(header, AiYouTubeHttp.CredentialsException.class,
                    () -> AiYouTubeHttp.execute(client, get("/ok"), 1024));
        }
        assertTrue(seenHeaders.isEmpty());

        // Or by the caller.
        Request withCookie = new Request.Builder().url(url(server, "/ok")).header("Cookie", "SID=x").build();
        assertThrows(AiYouTubeHttp.CredentialsException.class, () -> AiYouTubeHttp.execute(guarded(), withCookie, 1024));
        assertTrue(seenHeaders.isEmpty());
        assertEquals(new ArrayList<String>(), otherHits);
    }

    @Test
    public void theClientOfTheAppSpeaksOnlyHttpsAndDoesNotRedirect() {
        OkHttpClient client = AiYouTubeHttp.baseBuilder().build();
        assertEquals(false, client.followRedirects());
        assertEquals(false, client.followSslRedirects());
        assertEquals(Arrays.asList(ConnectionSpec.MODERN_TLS), client.connectionSpecs());
        assertEquals(okhttp3.CookieJar.NO_COOKIES, client.cookieJar());
        // A local server is refused by it, as it is not https.
        assertThrows(IOException.class, () -> AiYouTubeHttp.execute(
                AiYouTubeHttp.baseBuilder().addNetworkInterceptor(AiYouTubeHttp.CREDENTIAL_GUARD).build(),
                get("/ok"), 1024));
        assertTrue(seenHeaders.isEmpty());
    }
}
