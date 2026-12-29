package com.github.tvbox.osc.vip;

import com.github.tvbox.osc.vip.VipParseClient.ParseLineItem;
import com.github.tvbox.osc.vip.VipParseClient.ParseResult;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import fi.iki.elonen.NanoHTTPD;

import static org.junit.Assert.*;

/** 只访问本地模拟 JSON 接口，验证保存后的顺序真正用于请求。 */
public class VipParseSiteOrderTest {
    private NanoHTTPD server;
    private String base;
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<String> receivedPages = Collections.synchronizedList(new ArrayList<>());
    private final String page = "https://video.example/watch?id=123&episode=2";

    @Before
    public void startServer() throws Exception {
        server = new NanoHTTPD("127.0.0.1", 0) {
            @Override
            public Response serve(IHTTPSession session) {
                String path = session.getUri();
                requests.add(path);
                receivedPages.add(session.getParms().get("url"));
                String body = path.equals("/fail")
                        ? "{\"code\":500,\"msg\":\"unavailable\"}"
                        : "{\"code\":200,\"url\":\"https://cdn.example/test.m3u8\"}";
                return newFixedLengthResponse(Response.Status.OK, "application/json", body);
            }
        };
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true);
        base = "http://127.0.0.1:" + server.getListeningPort();
    }

    @After
    public void stopServer() {
        if (server != null) server.stop();
    }

    private ParseLineItem site(String id, String path, boolean enabled) {
        return new ParseLineItem(id, "接口 " + id, base + path + "?url={url}", enabled);
    }

    @Test
    public void savedOrderSkipsDisabledTriesNextOnFailureAndStopsOnSuccess() {
        List<ParseLineItem> saved = Arrays.asList(site("disabled", "/disabled", false),
                site("first", "/fail", true), site("second", "/success", true),
                site("last", "/unreached", true));
        List<ParseLineItem> loaded = VipParseSiteStore.decode(VipParseSiteStore.encode(saved),
                Collections.emptyList());
        ParseResult result = new VipParseClient().resolveWithSites(page, "", loaded);
        assertTrue(result.message, result.ok);
        assertEquals("接口 second", result.lineLabel);
        assertEquals(Arrays.asList("/fail", "/success"), requests);
        assertEquals(Arrays.asList(page, page), receivedPages);

        requests.clear();
        VipParseSiteStore.move(loaded, 2, 0);
        loaded = VipParseSiteStore.decode(VipParseSiteStore.encode(loaded), Collections.emptyList());
        assertTrue(new VipParseClient().resolveWithSites(page, "", loaded).ok);
        assertEquals(Collections.singletonList("/success"), requests);
    }

    @Test
    public void editingFormerSpecialSiteKeyUsesItsNewUrl() {
        ParseLineItem edited = site(VipParseClient.LINE_AIBOX, "/custom", true);
        ParseResult result = new VipParseClient().resolveWithSites(page, "",
                Collections.singletonList(edited));
        assertTrue(result.message, result.ok);
        assertEquals(edited.label, result.lineLabel);
        assertEquals(Collections.singletonList("/custom"), requests);
    }

    @Test
    public void noEnabledSitesExplainsConfigurationAndDirectStreamStillWorks() {
        VipParseClient client = new VipParseClient();
        List<ParseLineItem> disabled = Collections.singletonList(site("disabled", "/unused", false));
        ParseResult result = client.resolveWithSites(page, "", disabled);
        assertFalse(result.ok);
        assertTrue(result.message.contains("接口站管理"));
        assertTrue(client.resolveWithSites("https://cdn.example/test.m3u8", "", disabled).ok);
        assertTrue(requests.isEmpty());
    }
}
