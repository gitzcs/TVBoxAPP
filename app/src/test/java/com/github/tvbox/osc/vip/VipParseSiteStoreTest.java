package com.github.tvbox.osc.vip;

import com.github.tvbox.osc.vip.VipParseClient.ParseLineItem;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class VipParseSiteStoreTest {
    private static ParseLineItem site(String id, boolean enabled) {
        return new ParseLineItem(id, "接口 " + id, "https://" + id + ".example/?url={url}", enabled);
    }

    @Test
    public void defaultsPreferBothWumingSitesAndImportLegacyCustomUrl() {
        List<ParseLineItem> sites = VipParseClient.listParseSites("https://legacy.example/?url=");
        assertEquals(VipParseClient.LINE_WMXZ, sites.get(0).key);
        assertEquals(VipParseClient.LINE_PIANKU, sites.get(1).key);
        assertEquals(VipParseClient.LINE_937, sites.get(2).key);
        assertEquals(VipParseClient.LINE_AIBOX, sites.get(3).key);
        assertEquals(VipParseClient.LINE_CUSTOM, sites.get(4).key);
        assertEquals("https://legacy.example/?url=", sites.get(4).url);
    }

    @Test
    public void roundTripKeepsOrderIdentityNamesAndEnabledState() {
        List<ParseLineItem> saved = Arrays.asList(site("b", false), site("a", true));
        List<ParseLineItem> loaded = VipParseSiteStore.decode(
                VipParseSiteStore.encode(saved), Collections.singletonList(site("default", true)));
        assertEquals(2, loaded.size());
        for (int i = 0; i < saved.size(); i++) {
            assertEquals(saved.get(i).key, loaded.get(i).key);
            assertEquals(saved.get(i).label, loaded.get(i).label);
            assertEquals(saved.get(i).url, loaded.get(i).url);
            assertEquals(saved.get(i).enabled, loaded.get(i).enabled);
        }
        assertEquals("a", VipParseSiteStore.enabled(loaded).get(0).key);
    }

    @Test
    public void emptyDisabledAndDeletedSitesDoNotReappear() {
        List<ParseLineItem> defaults = Arrays.asList(site("a", true), site("b", true));
        assertTrue(VipParseSiteStore.decode("[]", defaults).isEmpty());
        List<ParseLineItem> loaded = VipParseSiteStore.decode(
                VipParseSiteStore.encode(Collections.singletonList(site("b", false))), defaults);
        assertEquals(1, loaded.size());
        assertEquals("b", loaded.get(0).key);
        assertTrue(VipParseSiteStore.enabled(loaded).isEmpty());
    }

    @Test
    public void corruptDocumentFallsBackButBadItemDoesNotDiscardGoodItems() {
        List<ParseLineItem> defaults = Collections.singletonList(site("default", true));
        for (String invalid : Arrays.asList(null, "broken-json", "{}", "null")) {
            assertEquals("default", VipParseSiteStore.decode(invalid, defaults).get(0).key);
        }
        String valid = VipParseSiteStore.encode(Collections.singletonList(site("a", false)));
        List<ParseLineItem> loaded = VipParseSiteStore.decode("[null,{}," + valid.substring(1), defaults);
        assertEquals(1, loaded.size());
        assertEquals("a", loaded.get(0).key);
        assertFalse(loaded.get(0).enabled);
    }

    @Test
    public void olderEntriesWithoutEnabledRemainEnabled() {
        List<ParseLineItem> loaded = VipParseSiteStore.decode(
                "[{\"id\":\"old\",\"name\":\"旧接口\",\"url\":\"https://old.example/?url=\"}]",
                Collections.emptyList());
        assertEquals(1, loaded.size());
        assertTrue(loaded.get(0).enabled);
    }

    @Test
    public void sanitizationDeduplicatesNormalizedUrlsAndIdsKeepingFirstEntry() {
        List<ParseLineItem> sites = VipParseSiteStore.sanitize(Arrays.asList(
                new ParseLineItem(" a ", "  ", "HTTPS://A.EXAMPLE:443/?url={url}", false),
                site("a", true), new ParseLineItem("duplicate", "重复", "https://a.example/?url={url}"),
                new ParseLineItem("a", "同 ID", "https://other.example/"),
                new ParseLineItem("", "无 ID", "https://other.example/"),
                null, site("b", true)));
        assertEquals(2, sites.size());
        assertEquals("a", sites.get(0).key);
        assertEquals("a.example", sites.get(0).label);
        assertFalse(sites.get(0).enabled);
        assertEquals("b", sites.get(1).key);
    }

    @Test
    public void urlValidationPreservesTemplatesAndLiteralMarker() {
        assertEquals("https://example.com/?url={url}",
                VipParseSiteStore.normalizeUrl(" HTTPS://EXAMPLE.COM:443/?url={url} "));
        assertEquals("http://127.0.0.1:8080/parse?url=",
                VipParseSiteStore.normalizeUrl("http://127.0.0.1:8080/parse?url="));
        String markerUrl = "https://example.com/tvapp-video-url-placeholder?url={url}";
        assertEquals(markerUrl, VipParseSiteStore.normalizeUrl(markerUrl));
        assertEquals("https://example.com/parse/{url}",
                VipParseSiteStore.normalizeUrl("https://example.com/parse/{url}"));
        for (String invalid : Arrays.asList(null, "", "example.com", "file:///etc/hosts",
                "https://example.com/a b", "https://example.com/\n?url=",
                "https://example.com/?url={url}&other={url}", "https://example.com/{unknown}",
                "https://example.com/#url={url}", "https://user@example.com/?url=",
                "https://{url}/parse")) {
            assertNull(invalid, VipParseSiteStore.normalizeUrl(invalid));
        }
    }

    @Test
    public void movingUpDownAndToTopPreservesObjectsAndChecksBoundaries() {
        ParseLineItem a = site("a", true), b = site("b", false), c = site("c", true);
        List<ParseLineItem> sites = new ArrayList<>(Arrays.asList(a, b, c));
        assertTrue(VipParseSiteStore.move(sites, 0, 1));
        assertEquals(Arrays.asList(b, a, c), sites);
        assertTrue(VipParseSiteStore.move(sites, 2, 0));
        assertEquals(Arrays.asList(c, b, a), sites);
        assertTrue(VipParseSiteStore.move(sites, 1, 0));
        assertEquals(Arrays.asList(b, c, a), sites);
        assertFalse(VipParseSiteStore.move(sites, 0, -1));
        assertFalse(VipParseSiteStore.move(sites, 2, 3));
        assertFalse(VipParseSiteStore.move(sites, 1, 1));
        assertEquals(Arrays.asList(b, c, a), sites);
    }

    @Test
    public void specialEndpointRoutingUsesActualAddress() {
        assertTrue(VipParseSiteStore.isAiboxEndpoint("https://aibox.eu.org/"));
        assertTrue(VipParseSiteStore.isAiboxEndpoint("https://aibox.eu.org/?url="));
        assertTrue(VipParseSiteStore.isAiboxEndpoint("https://aibox.eu.org/?url={url}"));
        assertFalse(VipParseSiteStore.isAiboxEndpoint("https://custom.example/?url="));
        assertFalse(VipParseSiteStore.isAiboxEndpoint("https://aibox.eu.org/other?url="));
        assertFalse(VipParseSiteStore.isAiboxEndpoint("https://aibox.eu.org/?token=custom&url="));
        assertFalse(VipParseSiteStore.isAiboxEndpoint("http://aibox.eu.org/?url="));
    }
}
