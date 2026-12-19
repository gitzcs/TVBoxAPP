package com.github.tvbox.osc.ui.activity;

import com.github.tvbox.osc.bean.SourceBean;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 首页启动懒加载 JAR 判定测试：直连站与 JS/Py 站不应被远程 JAR 阻塞。
 */
public class HomeActivityLazyJarTest {

    @Test
    public void directCmsHomeDoesNotBlockOnRemoteJar() {
        SourceBean jsonSite = new SourceBean();
        jsonSite.setKey("量子");
        jsonSite.setType(1);
        jsonSite.setApi("https://cj.lziapi.com/api.php/provide/vod/");
        assertFalse(HomeActivity.needsJarForHome("https://example.com/spider.jar", jsonSite));

        SourceBean xmlSite = new SourceBean();
        xmlSite.setKey("xml");
        xmlSite.setType(0);
        xmlSite.setApi("https://example.com/api.php/provide/vod/at/xml/");
        assertFalse(HomeActivity.needsJarForHome("https://example.com/spider.jar", xmlSite));

        SourceBean type4 = new SourceBean();
        type4.setKey("t4");
        type4.setType(4);
        type4.setApi("https://example.com/t4");
        assertFalse(HomeActivity.needsJarForHome("https://example.com/spider.jar", type4));
    }

    @Test
    public void jarSpiderHomeRequiresLoadingJar() {
        SourceBean spiderSite = new SourceBean();
        spiderSite.setKey("csp_AppYs");
        spiderSite.setType(3);
        spiderSite.setApi("csp_AppYs");
        assertTrue(HomeActivity.needsJarForHome("https://example.com/spider.jar", spiderSite));
    }

    @Test
    public void jsOrPyHomeOrEmptySpiderDoesNotRequireJar() {
        SourceBean jsSite = new SourceBean();
        jsSite.setKey("drpy");
        jsSite.setType(3);
        jsSite.setApi("https://example.com/drpy.js");
        assertFalse(HomeActivity.needsJarForHome("https://example.com/spider.jar", jsSite));

        assertFalse(HomeActivity.needsJarForHome("", null));
    }
}
