package com.github.tvbox.osc.util;

import com.github.tvbox.osc.bean.ConfigBean;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertFalse;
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
}
