package com.github.tvbox.osc.util;

import com.github.tvbox.osc.bean.ConfigBean;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 首次安装及多配置场景下「是否存在可用源配置」的判定测试。
 */
public class ConfigManagerTest {

    @Test
    public void emptyApiAndNoConfigsMeansNoAvailableConfig() {
        assertFalse(ConfigManager.hasAvailableConfig("", Collections.<ConfigBean>emptyList()));
        assertFalse(ConfigManager.hasAvailableConfig("   ", null));
        assertFalse(ConfigManager.hasAvailableConfig(null, Collections.<ConfigBean>emptyList()));
    }

    @Test
    public void disabledOrBlankConfigsMeanNoAvailableConfig() {
        ConfigBean disabled = new ConfigBean("测试源", "https://example.com/tv.json");
        disabled.enabled = false;
        ConfigBean blank = new ConfigBean("空地址", "   ");
        assertFalse(ConfigManager.hasAvailableConfig("", Arrays.asList(disabled, blank)));
    }

    @Test
    public void enabledConfigWithNonEmptyUrlCountsAsAvailable() {
        ConfigBean enabled = new ConfigBean("本地合并源", "local://merged_sources.json");
        assertTrue(ConfigManager.hasAvailableConfig("", Collections.singletonList(enabled)));
    }

    @Test
    public void nonEmptyLegacyApiUrlCountsAsAvailable() {
        assertTrue(ConfigManager.hasAvailableConfig("https://example.com/tv.json", Collections.<ConfigBean>emptyList()));
    }

    @Test
    public void hiddenSitesTryPreviousConfigThenWrapAround() {
        ConfigBean a = new ConfigBean("A", "https://example.com/a");
        ConfigBean b = new ConfigBean("B", "https://example.com/b");
        ConfigBean c = new ConfigBean("C", "https://example.com/c");
        List<ConfigBean> configs = Arrays.asList(a, b, c);
        assertEquals(Arrays.asList(a, c), ConfigManager.previousConfigCandidates(configs, b.id, null));
        assertEquals(Arrays.asList(c, b), ConfigManager.previousConfigCandidates(configs, a.id, null));
    }

    @Test
    public void hiddenSitesSkipDisabledBlankDuplicateAndAlreadyAttemptedConfigs() {
        ConfigBean a = new ConfigBean("A", "https://example.com/a");
        ConfigBean disabled = new ConfigBean("停用", "https://example.com/off");
        disabled.enabled = false;
        ConfigBean blank = new ConfigBean("空地址", " " );
        ConfigBean b = new ConfigBean("B", "https://example.com/b");
        ConfigBean c = new ConfigBean("C", "https://example.com/c");
        assertEquals(Collections.singletonList(b), ConfigManager.previousConfigCandidates(
                Arrays.asList(a, null, disabled, blank, b, b, c), c.id, Collections.singleton(a.id)));
    }

    @Test
    public void hiddenConfigFallbackStopsAfterEveryConfigWasAttempted() {
        ConfigBean a = new ConfigBean("A", "https://example.com/a");
        ConfigBean b = new ConfigBean("B", "https://example.com/b");
        ConfigBean c = new ConfigBean("C", "https://example.com/c");
        List<ConfigBean> configs = Arrays.asList(a, b, c);
        Set<String> attempted = new HashSet<>();
        ConfigBean current = c;
        for (ConfigBean expected : Arrays.asList(b, a)) {
            attempted.add(current.id);
            current = ConfigManager.previousConfigCandidates(configs, current.id, attempted).get(0);
            assertEquals(expected, current);
        }
        attempted.add(current.id);
        assertTrue(ConfigManager.previousConfigCandidates(configs, current.id, attempted).isEmpty());
        assertTrue(ConfigManager.previousConfigCandidates(Collections.singletonList(a), a.id, null).isEmpty());
        assertTrue(ConfigManager.previousConfigCandidates(null, null, null).isEmpty());
    }
}
