package com.github.tvbox.osc.finder;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AutoSourceLivePolicyTest {
    @Test
    public void emptyFallbackAndPointFallbackCanBeReplaced() {
        assertTrue(AutoSourceManager.shouldAutoApplyLiveSource("", "https://point"));
        assertTrue(AutoSourceManager.shouldAutoApplyLiveSource(
                "assets://live_fallback.m3u", "https://point"));
        assertTrue(AutoSourceManager.shouldAutoApplyLiveSource(
                "https://point", "https://point"));
    }

    @Test
    public void manualLiveSourceIsNotOverwritten() {
        assertFalse(AutoSourceManager.shouldAutoApplyLiveSource(
                "live://abc.m3u", "https://point"));
        assertFalse(AutoSourceManager.shouldAutoApplyLiveSource(
                "https://manual.example/live.m3u", "https://point"));
    }
}
