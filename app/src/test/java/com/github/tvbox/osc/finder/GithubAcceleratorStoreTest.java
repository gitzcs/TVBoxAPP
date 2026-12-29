package com.github.tvbox.osc.finder;

import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;

public class GithubAcceleratorStoreTest {
    @After
    public void resetStore() {
        GithubAcceleratorStore.reset(null);
    }

    @Test
    public void normalizesPrefixAndRemovesDuplicates() {
        List<String> items = GithubAcceleratorStore.normalize(Arrays.asList(
                "gh-proxy.org", " https://gh-proxy.org/ ",
                "https://ghfast.top", "", null));
        assertEquals(Arrays.asList(
                "https://gh-proxy.org/", "https://ghfast.top/"), items);
    }

    @Test
    public void rejectsNonHttpsAndHostlessEntries() {
        assertTrue(GithubAcceleratorStore.normalize(Arrays.asList(
                "http://gh-proxy.org/", "not a url", "https://")).isEmpty());
    }

    @Test
    public void rejectsCredentialsQueryFragmentAndInvalidPort() {
        for (String value : Arrays.asList(
                "https://user:password@proxy.example/",
                "https://proxy.example/?url=", "https://proxy.example/#url",
                "https://proxy.example:70000/", "https://proxy.example:0/")) {
            assertNull(value, GithubAcceleratorStore.normalizeOne(value));
        }
        assertEquals("https://proxy.example:443/path/",
                GithubAcceleratorStore.normalizeOne("HTTPS://PROXY.EXAMPLE:443/path"));
    }

    @Test
    public void savedOrderAppliesImmediatelyAndReturnedListCannotChangeStore() {
        GithubAcceleratorStore.save(null, Arrays.asList(
                "b.example", "a.example", "b.example/"));
        List<String> loaded = GithubAcceleratorStore.load(null);
        assertEquals(Arrays.asList("https://b.example/", "https://a.example/"), loaded);
        loaded.clear();
        assertEquals(2, GithubAcceleratorStore.load(null).size());
    }

    @Test
    public void clearingUsesOfficialOnlyAndResetRestoresDefaults() {
        GithubAcceleratorStore.save(null, java.util.Collections.<String>emptyList());
        assertTrue(GithubAcceleratorStore.load(null).isEmpty());
        GithubAcceleratorStore.reset(null);
        assertEquals(GithubAcceleratorStore.DEFAULTS, GithubAcceleratorStore.load(null));
    }
}
