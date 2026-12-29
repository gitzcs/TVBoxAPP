package com.github.tvbox.osc.util;

import com.github.tvbox.osc.bean.SourceBean;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

public class SourceVisibilityStoreTest {
    private static final class Memory implements SourceVisibilityStore.Storage {
        String json = "";
        boolean fail;
        public String read() { return json; }
        public boolean write(String json) {
            if (fail) return false;
            this.json = json;
            return true;
        }
    }

    private static SourceBean source(String key, String name, int type, String api) {
        SourceBean source = new SourceBean();
        source.setKey(key);
        source.setName(name);
        source.setType(type);
        source.setApi(api);
        return source;
    }

    private static SourceBean direct(String key) {
        return source(key, "影视" + key, 1, "https://example.com/" + key + "/api.php/provide/vod");
    }

    @Test public void manualHideSurvivesRestartRenameRekeyAndXmlVariant() {
        Memory memory = new Memory();
        SourceVisibilityStore store = new SourceVisibilityStore(memory);
        SourceBean original = source("a", "旧名称", 1, "https://EXAMPLE.com/api.php/provide/vod/");
        store.hide(original);
        SourceBean rediscovered = source("a_39", "改名且重新合并", 0, "http://example.com/api.php/provide/vod/at/xml/");
        store = new SourceVisibilityStore(memory);
        store.observe(Collections.singletonList(rediscovered));
        assertFalse(store.isVisible(rediscovered, true));
        assertFalse(store.isVisible(rediscovered, false));
        assertEquals(1, store.rules().size());
        assertEquals(rediscovered.getName(), store.rules().get(0).name);
    }

    @Test public void sameNameOrReusedKeyDoesNotHideDifferentBackend() {
        SourceVisibilityStore store = new SourceVisibilityStore(new Memory());
        SourceBean a = direct("a");
        SourceBean b = direct("b");
        b.setKey(a.getKey());
        b.setName(a.getName());
        store.hide(a);
        assertTrue(store.isVisible(b, true));
    }

    @Test public void allHiddenReturnsEmptyWithEitherAdultSettingAndNeverMutatesInput() {
        SourceVisibilityStore store = new SourceVisibilityStore(new Memory());
        SourceBean a = direct("a"), b = direct("b");
        store.hide(a);
        store.hide(b);
        assertTrue(store.visible(Arrays.asList(a, b), true).isEmpty());
        assertTrue(store.visible(Arrays.asList(a, b), false).isEmpty());
        assertEquals("https://example.com/a/api.php/provide/vod", a.getApi());
        store.setManual(SourceIdentity.of(b), false);
        assertEquals(Collections.singletonList(b), store.visible(Arrays.asList(a, b), true));
    }

    @Test public void categoryDetectionAndCorrectionPersistAcrossRestartAndRefresh() {
        Memory memory = new Memory();
        SourceVisibilityStore store = new SourceVisibilityStore(memory);
        SourceBean a = direct("a");
        store.rememberAutomatic(a, SourceVisibilityStore.CATEGORY_REASON);
        store = new SourceVisibilityStore(memory);
        store.observe(Collections.singletonList(a));
        assertFalse(store.isVisible(a, true));
        assertTrue(store.isVisible(a, false));
        store.setAllowed(SourceIdentity.of(a), true);
        store = new SourceVisibilityStore(memory);
        store.rememberAutomatic(a, SourceVisibilityStore.CATEGORY_REASON);
        assertTrue(store.isVisible(a, true));
        store.setAllowed(SourceIdentity.of(a), false);
        assertFalse(store.isVisible(a, true));
    }

    @Test public void manualHideTakesPriorityOverCorrectionAndAdultSwitch() {
        SourceVisibilityStore store = new SourceVisibilityStore(new Memory());
        SourceBean a = source("adult", "成人站点", 1, "https://example.com/adult");
        store.observe(Collections.singletonList(a));
        assertEquals(SourceVisibilityStore.NAME_REASON, store.rule(a).reason);
        store.setAllowed(SourceIdentity.of(a), true);
        assertTrue(store.isVisible(a, true));
        store.hide(a);
        assertFalse(store.isVisible(a, false));
        assertFalse(store.isVisible(a, true));
        store.setManual(SourceIdentity.of(a), false);
        assertTrue(store.isVisible(a, true));
    }

    @Test public void removingManualRuleDoesNotCancelIndependentAutomaticRule() {
        SourceVisibilityStore store = new SourceVisibilityStore(new Memory());
        SourceBean a = direct("a");
        store.rememberAutomatic(a, SourceVisibilityStore.CATEGORY_REASON);
        store.hide(a);
        store.setManual(SourceIdentity.of(a), false);
        assertFalse(store.isVisible(a, true));
        assertTrue(store.isVisible(a, false));
    }

    @Test public void rulesForAbsentSourcesRemainRecoverable() {
        Memory memory = new Memory();
        SourceVisibilityStore store = new SourceVisibilityStore(memory);
        SourceBean a = direct("a");
        store.hide(a);
        store.observe(Collections.singletonList(direct("b")));
        store.observe(Collections.emptyList());
        store = new SourceVisibilityStore(memory);
        assertEquals(1, store.rules().size());
        assertFalse(store.isVisible(a, true));
        store.setManual(SourceIdentity.of(a), false);
        assertTrue(store.rules().isEmpty());
        assertTrue(new SourceVisibilityStore(memory).isVisible(a, true));
    }

    @Test public void failedSaveDoesNotChangeMemoryOrStoredRules() {
        Memory memory = new Memory();
        SourceVisibilityStore store = new SourceVisibilityStore(memory);
        SourceBean a = direct("a"), b = direct("b");
        store.hide(a);
        String original = memory.json;
        memory.fail = true;
        try { store.hide(b); fail("must report save failure"); } catch (IllegalStateException expected) {}
        assertEquals(original, memory.json);
        assertFalse(store.isVisible(a, false));
        assertTrue(store.isVisible(b, false));
    }

    @Test public void crawlerIdentityUsesCanonicalExtAndEffectiveJarInsteadOfKeys() {
        SourceBean a = source("a", "爬虫", 3, "csp_App");
        SourceBean b = source("renamed", "爬虫改名", 3, "csp_App");
        a.setExt("{\"host\":\"https://EXAMPLE.com/\",\"options\":{\"a\":1,\"b\":2}}");
        b.setExt("{\"options\":{\"b\":2,\"a\":1},\"host\":\"http://example.com\"}");
        b.setJar("https://cdn.example.com/spider.jar;md5;new");
        assertEquals(SourceIdentity.of(a, "https://cdn.example.com/spider.jar;md5;old"), SourceIdentity.of(b));
        b.setExt("https://another.example.com");
        assertNotEquals(SourceIdentity.of(a), SourceIdentity.of(b));
    }

    @Test public void identityDistinguishesPathCaseQueryExtAndJar() {
        SourceBean a = source("a", "同名", 1, "https://example.com/API?token=A");
        SourceBean b = source("a", "同名", 1, "https://example.com/api?token=A");
        assertNotEquals(SourceIdentity.of(a), SourceIdentity.of(b));
        b.setApi("https://example.com/API?token=B");
        assertNotEquals(SourceIdentity.of(a), SourceIdentity.of(b));
        a = source("a", "同名", 3, "csp_App");
        b = source("b", "同名", 3, "csp_App");
        a.setJar("https://a.example.com/spider.jar");
        b.setJar("https://b.example.com/spider.jar");
        assertNotEquals(SourceIdentity.of(a), SourceIdentity.of(b));
    }
}
