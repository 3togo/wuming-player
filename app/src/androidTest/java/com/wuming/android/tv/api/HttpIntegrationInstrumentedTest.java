package com.wuming.android.tv.api;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.github.catvod.net.OkHttp;
import com.wuming.android.tv.bean.Result;
import com.wuming.android.tv.bean.Site;
import com.wuming.tv.core.catalog.SiteAccess;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.Response;

@RunWith(AndroidJUnit4.class)
public class HttpIntegrationInstrumentedTest {

    private FixtureServer server;
    private String baseUrl;

    @Before
    public void startServer() throws IOException {
        server = new FixtureServer();
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
        baseUrl = "http://127.0.0.1:" + server.getListeningPort();
    }

    @After
    public void stopServer() {
        server.stop();
    }

    @Test
    public void decoderLoadsConfigAndResolvesRelativeResourcePaths() throws Exception {
        String json = Decoder.getJson(baseUrl + "/config/config.json", "config-test");

        JsonObject config = JsonParser.parseString(json).getAsJsonObject();
        JsonObject site = config.getAsJsonArray("sites").get(0).getAsJsonObject();
        assertEquals(baseUrl + "/config/sites.json", site.get("api").getAsString());
        assertEquals(baseUrl + "/scripts/spider.js?v=1", config.get("spider").getAsString());
        assertEquals("../Provider name", site.get("name").getAsString());
    }

    @Test
    public void sharedHttpClientFollowsRedirects() throws Exception {
        try (Response response = OkHttp.newCall(baseUrl + "/redirect").execute()) {
            assertEquals(200, response.code());
            assertEquals("redirected", response.body().string());
        }
    }

    @Test
    public void requestHeadersReachProviderEndpoints() throws Exception {
        try (Response response = OkHttp.newCall(baseUrl + "/headers",
                Map.of("User-Agent", "TVBox-Test", "Referer", "https://origin.test/")).execute()) {
            assertEquals("TVBox-Test|https://origin.test/", response.body().string());
        }
    }

    @Test
    public void configuredTimeoutStopsSlowProviderRequests() {
        assertThrows(IOException.class,
                () -> OkHttp.newCall(OkHttp.client(50), baseUrl + "/slow").execute());
    }

    private Site collection(String path, int type) {
        JsonObject site = new JsonObject();
        site.addProperty("key", "test-collection");
        site.addProperty("api", baseUrl + path);
        site.addProperty("type", type);
        Site value = Site.objectFrom(site, "");
        value.setCategories(List.of("Movies", "Series"));
        return value;
    }

    @Test
    public void xmlHomeLoadsPosterAndPlaybackLine() throws Exception {
        Result home = SiteApi.homeContent(collection("/xml", 0));
        assertEquals("poster.jpg", home.getVod().getPic());
        assertEquals("hls", home.getVod().getFlags().get(0).getFlag());
        assertEquals(List.of("one"), server.detailIds);
    }

    @Test
    public void optionalDetailsCannotEraseHomeOrSearchMatches() throws Exception {
        for (String path : List.of("/invalid", "/unavailable", "/empty")) {
            Site site = collection(path, 0);
            assertEquals("one", SiteApi.homeContent(site).getVod().getId());
            assertEquals("one", SiteApi.searchContent(site, "Example", false, "1").getVod().getId());
        }
        assertEquals(6, server.detailIds.size());
    }

    @Test
    public void onlyHomeTriesConfiguredPagesInOrder() throws Exception {
        Site site = collection("/json", 1);
        assertEquals(0, SiteApi.searchContent(site, "Example", false, "1").getList().size());
        assertEquals(List.of(), server.pages);
        Result home = SiteApi.homeContent(site);
        assertEquals(List.of("detail/1/1", "detail/2/1"), server.pages);
        assertEquals("two", home.getVod().getId());
        assertEquals("Movies", home.getTypes().get(0).getTypeName());
    }

    @Test
    public void siteRowFollowsActualHomeOutcomesAndClearsOnRetry() throws Exception {
        Site site = collection("/status", 1);
        site.setCategories(List.of());
        server.statusBody = "{\"list\":[]}";
        new HomeRequest(site).prefetch();
        assertEquals(SiteAccess.EMPTY, HomeRequest.status(site));

        server.statusBody = "broken";
        new HomeRequest(site).prefetch();
        assertEquals(SiteAccess.FAILED, HomeRequest.status(site));

        server.statusBody = null;
        assertThrows(IOException.class, () -> new HomeRequest(site).prefetch());
        assertEquals(SiteAccess.MISSING, HomeRequest.status(site));
        assertEquals(SiteAccess.NORMAL, HomeRequest.status(collection("/different", 1)));

        HomeRequest timeout = new HomeRequest(site);
        timeout.finish(null, new java.util.concurrent.TimeoutException());
        assertEquals(SiteAccess.TIMEOUT, HomeRequest.status(site));
        server.statusBody = "{\"class\":[{\"type_id\":\"1\",\"type_name\":\"Movies\"}]}";
        new HomeRequest(site).prefetch();
        assertEquals(SiteAccess.NORMAL, HomeRequest.status(site));
    }

    private static final class FixtureServer extends NanoHTTPD {
        volatile String statusBody;
        final List<String> detailIds = new CopyOnWriteArrayList<>();
        final List<String> pages = new CopyOnWriteArrayList<>();

        FixtureServer() { super("127.0.0.1", 0); }

        private Response collectionResponse(IHTTPSession session) {
            Map<String, String> params = session.getParms();
            if (params.containsKey("t")) {
                pages.add(params.get("ac") + "/" + params.get("t") + "/" + params.get("pg"));
                return newFixedLengthResponse("2".equals(params.get("t"))
                        ? "{\"list\":[{\"vod_id\":\"two\",\"vod_name\":\"Second\",\"vod_pic\":\"a.jpg\"}]}"
                        : "{\"list\":[]}");
            }
            if (session.getUri().equals("/json")) {
                return newFixedLengthResponse("{\"class\":[{\"type_id\":\"2\",\"type_name\":\"Series\"},"
                        + "{\"type_id\":\"1\",\"type_name\":\"Movies\"}],"
                        + "\"list\":[{\"vod_id\":\"other\",\"vod_name\":\"Other\",\"type_name\":\"News\"}]}");
            }
            String extra = "";
            if (params.containsKey("ids")) {
                detailIds.add(params.get("ids"));
                if (session.getUri().equals("/invalid")) return newFixedLengthResponse("<rss><broken>");
                if (session.getUri().equals("/empty")) return newFixedLengthResponse("<rss><list/></rss>");
                if (session.getUri().equals("/unavailable")) {
                    return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "error");
                }
                extra = "<pic>poster.jpg</pic><dl><dd flag=\"hls\">One$https://example.test/1</dd></dl>";
            }
            return newFixedLengthResponse("<rss><list><video><id>one</id><name>Example</name>"
                    + "<type>Movies</type>" + extra + "</video></list></rss>");
        }

        @Override
        public Response serve(IHTTPSession session) {
            return switch (session.getUri()) {
                case "/config/config.json" -> newFixedLengthResponse(Response.Status.OK,
                        "application/json",
                        "{\"sites\":[{\"key\":\"fixture\",\"name\":\"../Provider name\","
                                + "\"api\":\"./sites.json\"}],\"spider\":\"../scripts/spider.js?v=1\"}");
                case "/xml", "/json", "/invalid", "/unavailable", "/empty" -> collectionResponse(session);
                case "/status" -> statusBody == null
                        ? newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "missing")
                        : newFixedLengthResponse(Response.Status.OK, "application/json", statusBody);
                case "/redirect" -> redirect(session);
                case "/target" -> newFixedLengthResponse("redirected");
                case "/headers" -> newFixedLengthResponse(
                        session.getHeaders().get("user-agent") + "|" + session.getHeaders().get("referer"));
                case "/slow" -> slowResponse();
                default -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "missing");
            };
        }

        private Response redirect(IHTTPSession session) {
            Response response = newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "");
            response.addHeader("Location", "http://127.0.0.1:" + getListeningPort() + "/target");
            return response;
        }

        private Response slowResponse() {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return newFixedLengthResponse("slow");
        }
    }
}
