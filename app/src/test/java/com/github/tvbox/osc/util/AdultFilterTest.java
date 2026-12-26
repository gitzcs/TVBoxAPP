package com.github.tvbox.osc.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 18+ 过滤的纯函数测试。类目夹具取自真实采集接口返回的类目列表（2026-12 抓取）。
 * 依赖 Hawk 开关的入口（apply / filterVideos / withoutAdultSources）不在这里测。
 */
public class AdultFilterTest {

    private static MovieSort.SortData sort(String name) {
        return new MovieSort.SortData(name, name);
    }

    private static List<MovieSort.SortData> sorts(String... names) {
        List<MovieSort.SortData> list = new ArrayList<>();
        for (String name : names) {
            list.add(sort(name));
        }
        return list;
    }

    private static List<String> keptNames(List<MovieSort.SortData> list) {
        List<String> names = new ArrayList<>();
        for (MovieSort.SortData sort : list) {
            names.add(sort.name);
        }
        return names;
    }

    private static Movie.Video video(String type, String name) {
        Movie.Video video = new Movie.Video();
        video.type = type;
        video.name = name;
        return video;
    }

    // ---------- 类目关键词 ----------

    @Test
    public void adultCategoriesFromRealSourcesAreRecognized() {
        for (String name : new String[]{
                "伦理片", "倫理片", "理论片", "理伦片", "里番动漫", "写真热舞", "三级伦理", "麻豆传媒", "福利视频",
                "日本无码", "中字有码", "萝莉少女", "SM调教", "SM重味", "国产SM", "AV解说", "日本AV", "东南亚AV",
                "水果派解说", "糖心Vlog", "精东影业", "台湾swag", "91制片厂", "皇家华人", "葫芦影业", "星空传媒",
                "强奸乱伦", "国产乱伦", "多人群交", "群交淫乱", "欧美性爱", "欧美激情", "激情动漫", "两性课堂",
                "丝袜美腿", "制服丝袜", "黑丝诱惑", "制服诱惑", "网红主播", "口交颜射", "口爆颜射", "自慰系列",
                "自拍偷拍", "国产盗摄", "国产裸聊", "女优明星", "性感人妻", "童颜巨乳", "DGC套图", "爱尤物",
                "爱蜜社", "画语界", "头条女神"}) {
            assertTrue("应为成人类目：" + name, AdultFilter.isAdultCategory(name));
        }
    }

    @Test
    public void normalCategoriesAreNotAdult() {
        for (String name : new String[]{
                "电影", "电影片", "连续剧", "电视剧", "剧集", "综艺", "综艺片", "动漫", "动漫片", "动画片", "动漫电影",
                "动作片", "喜剧片", "爱情片", "科幻片", "恐怖片", "剧情片", "战争片", "犯罪片", "古装片",
                "国产剧", "香港剧", "韩国剧", "欧美剧", "记录片", "纪录片", "大陆综艺", "国产动漫", "日韩动漫",
                "短剧", "电影解说", "影视解说", "体育赛事", "足球", "篮球", "预告片", "AI漫剧", "擦边短剧",
                "女频恋爱", "古装仙侠", "邵氏电影", "Netflix电影", "网络电影", "明星", "直播", "央视", "卫视",
                "儿童儿歌", "今日说法", "动物世界", "教程", "AV1", "Cosplay", "斯诺克", "4K电影", "有声动漫"}) {
            assertFalse("不应判为成人类目：" + name, AdultFilter.isAdultCategory(name));
        }
    }

    /** 整站成人源里的通用类目名不能靠关键词认，否则正常影视站的同名类目会被误伤；它们靠整站判定兜住 */
    @Test
    public void genericNamesInsideAdultSourcesAreNotAdultByKeyword() {
        for (String name : new String[]{"中文字幕", "卡通动漫", "欧美系列", "美女主播", "采集教程", "AI换脸", "剧情介绍", "精品推荐"}) {
            assertFalse(name, AdultFilter.isAdultCategory(name));
        }
    }

    // ---------- 整站成人的判定 ----------

    @Test
    public void source155IsWholeAdult() {
        List<MovieSort.SortData> list = sorts(SOURCE_155);
        assertTrue(AdultFilter.judgeAdultSource(list));
        assertTrue(AdultFilter.filterCategories(list, true).isEmpty());
    }

    @Test
    public void sourceDidiIsWholeAdult() {
        List<MovieSort.SortData> list = sorts(SOURCE_DIDI);
        assertTrue(AdultFilter.judgeAdultSource(list));
        assertTrue(AdultFilter.filterCategories(list, true).isEmpty());
    }

    @Test
    public void smallAllAdultSourceIsWholeAdult() {
        assertTrue(AdultFilter.judgeAdultSource(sorts(SOURCE_HUOSU)));
    }

    @Test
    public void regularSourceIsNotWholeAdult() {
        List<MovieSort.SortData> list = sorts(SOURCE_LIANGZI);
        assertFalse(AdultFilter.judgeAdultSource(list));
        // 只去掉「伦理片」一个页签，其余原样
        List<MovieSort.SortData> kept = AdultFilter.filterCategories(list, false);
        assertEquals(SOURCE_LIANGZI.length - 1, kept.size());
        assertFalse(keptNames(kept).contains("伦理片"));
        assertTrue(keptNames(kept).containsAll(Arrays.asList("电影片", "国产剧", "电影解说", "体育", "AI漫剧")));
    }

    @Test
    public void sourceWithAFewAdultTabsOnlyLosesThoseTabs() {
        List<MovieSort.SortData> list = sorts(SOURCE_WUJIN);
        assertFalse(AdultFilter.judgeAdultSource(list));
        List<String> kept = keptNames(AdultFilter.filterCategories(list, false));
        assertEquals(SOURCE_WUJIN.length - 7, kept.size());
        assertFalse(kept.containsAll(Arrays.asList("伦理片", "港台三级", "韩国伦理", "西方伦理", "日本伦理", "两性课堂", "写真热舞")));
        for (String name : kept) {
            assertFalse(name, Arrays.asList("伦理片", "港台三级", "韩国伦理", "西方伦理", "日本伦理", "两性课堂", "写真热舞").contains(name));
        }
        assertTrue(kept.containsAll(Arrays.asList("电影", "短剧", "擦边短剧", "儿童儿歌", "Netflix电影")));
    }

    /** 正片为主、带一大块写真图集类目的影视站：不能整站过滤，只逐个去掉成人类目 */
    @Test
    public void mixedSourceWithLargePhotoSectionIsNotWholeAdult() {
        List<MovieSort.SortData> list = sorts(SOURCE_AIDAN);
        assertFalse(AdultFilter.judgeAdultSource(list));
        List<String> kept = keptNames(AdultFilter.filterCategories(list, false));
        assertEquals(37, kept.size());
        assertTrue(kept.containsAll(Arrays.asList("电影", "电视剧", "综艺", "动漫", "国产剧", "直播", "央视", "卫视", "短剧")));
        assertFalse(kept.containsAll(Arrays.asList("福利视频", "福利图片", "三级伦理", "网红主播", "爱蜜社", "画语界", "港台三级")));
    }

    @Test
    public void sourceWithTooFewAdultTabsIsNotWholeAdult() {
        assertFalse(AdultFilter.judgeAdultSource(sorts("电影", "电视剧", "动漫", "伦理片", "福利", "写真热舞")));
    }

    /** 成人类目再多，只要还带着一批正常影视类目，就不整站过滤 */
    @Test
    public void normalCategoriesPreventWholeAdultJudgement() {
        List<MovieSort.SortData> list = sorts(SOURCE_155);
        list.addAll(sorts("电影", "电视剧", "动漫"));
        assertFalse(AdultFilter.judgeAdultSource(list));
    }

    @Test
    public void emptyAndNullSortsAreNotWholeAdult() {
        assertFalse(AdultFilter.judgeAdultSource(null));
        assertFalse(AdultFilter.judgeAdultSource(new ArrayList<MovieSort.SortData>()));
        assertSame(null, AdultFilter.filterCategories(null, false));
        assertTrue(AdultFilter.filterCategories(new ArrayList<MovieSort.SortData>(), true).isEmpty());
    }

    // ---------- 视频过滤 ----------

    @Test
    public void videosAreFilteredByCategoryOrTitle() {
        List<Movie.Video> videos = new ArrayList<>(Arrays.asList(
                video("伦理片", "某片"),
                video("国产剧", "流浪地球"),
                video("国产剧", "SSIS-001 某片"),
                video("动作片", "某片 HD-1080P"),
                video("韩剧", "麻豆传媒作品"),
                video(null, null),
                video("国产剧", "AV1 编码测试片")));
        assertEquals(3, AdultFilter.filterVideosInPlace(videos, false));
        assertEquals(4, videos.size());
        assertEquals("流浪地球", videos.get(0).name);
        assertEquals("某片 HD-1080P", videos.get(1).name);
    }

    @Test
    public void allVideosAreRemovedForWholeAdultSource() {
        List<Movie.Video> videos = new ArrayList<Movie.Video>(Arrays.asList(
                video("国产自拍", "某片"), video("中文字幕", "另一个片"), video("卡通动漫", "第三片")));
        assertEquals(3, AdultFilter.filterVideosInPlace(videos, true));
        assertTrue(videos.isEmpty());
        assertEquals(0, AdultFilter.filterVideosInPlace(null, true));
        assertEquals(0, AdultFilter.filterVideosInPlace(new ArrayList<Movie.Video>(), true));
    }

    // ---------- 源名称 ----------

    @Test
    public void obviousAdultSourceNamesAreRecognized() {
        for (String name : new String[]{
                "色猫 | 采集", "麻豆 | 采集", "AV | 采集", "番号 | 采集", "淫水机资源站", "大奶子 | 采集",
                "香奶儿资源站", "黄AV资源站", "*抖阴 | 采集", "四虎影视", "成人影院"}) {
            assertTrue("应为成人源：" + name, AdultFilter.isAdultSourceName(name));
        }
    }

    @Test
    public void normalSourceNamesAreNotAdult() {
        for (String name : new String[]{
                "影视 • 量子[直连]", "155 | 采集", "滴滴 | 采集", "红牛 | 采集", "华谊传媒", "开心传媒", "激情影院",
                "ACFun", "ITalkBB • 外", "茉莉 • 4K", "新闪雷 • MP4", "本地 • 视频", "少儿 • 教育", null, ""}) {
            assertFalse("不应判为成人源：" + name, AdultFilter.isAdultSourceName(name));
        }
    }

    // ---------- 片名 ----------

    @Test
    public void adultTitlesAreRecognized() {
        for (String name : new String[]{
                "SSIS-001 某片", "ABP_123 某片", "FC2-PPV-1234567 某片", "某片 伦理片", "中文字幕 无码", "人妻物语",
                // 番号里正好带着 EP / SP / ED 字母的，不能被分集标记的排除规则放行
                "SPRD-1234 某片", "MIDE-001 某片", "START-001 某片"}) {
            assertTrue("应为成人片名：" + name, AdultFilter.isAdultTitle(name));
        }
    }

    @Test
    public void normalTitlesAreNotAdult() {
        for (String name : new String[]{
                "某片 HD-1080P", "某片 4K-2160P", "AV1 编码测试片", "流浪地球2 2024", "素人特工",
                "我的少女时代", "动作片：某片 2023", "名侦探柯南 SP-001", "某剧 EP-01", "某动漫 OVA-02",
                "某片 PART-02", "某番 TV-01", null, ""}) {
            assertFalse("不应判为成人片名：" + name, AdultFilter.isAdultTitle(name));
        }
    }

    // ---------- 夹具：真实接口返回的类目 ----------

    private static final String[] SOURCE_155 = {
            "无码专区", "麻豆传媒", "制服诱惑", "三级伦理", "AI换脸", "中文字幕", "卡通动漫", "欧美系列", "美女主播", "国产自拍", "熟女人妻", "萝莉少女",
            "女同性爱", "多人群交", "美乳巨乳", "强奸乱伦", "抖音视频", "韩国主播", "网红头条", "网爆黑料", "欧美无码", "女优明星", "SM调教", "AV解说",
            "AI视频",
    };
    private static final String[] SOURCE_DIDI = {
            "国产专区", "国产厂商", "主播视讯", "日本无码", "日本有码", "中文字幕", "中字无码", "中字有码", "水果派解说", "麻豆传媒", "91制片厂",
            "蜜桃影像传媒", "天美传媒", "精东影业", "星空无限传媒", "台湾swag", "其他传媒", "三级伦理", "美女写真", "卡通动漫", "采集教程", "葫芦影业",
            "糖心Vlog", "欧美性爱", "黑料事件", "SM调教", "女同系列", "男同系列",
    };
    private static final String[] SOURCE_HUOSU = {
            "国产伦理", "香港伦理", "台湾伦理", "韩国伦理", "日本伦理", "西方伦理",
    };
    private static final String[] SOURCE_LIANGZI = {
            "电影片", "连续剧", "综艺片", "动漫片", "动作片", "喜剧片", "爱情片", "科幻片", "恐怖片", "剧情片", "战争片", "国产剧", "香港剧", "韩国剧",
            "欧美剧", "记录片", "台湾剧", "日本剧", "海外剧", "泰国剧", "大陆综艺", "港台综艺", "日韩综艺", "欧美综艺", "国产动漫", "日韩动漫", "欧美动漫",
            "港台动漫", "海外动漫", "伦理片", "电影解说", "体育", "足球", "篮球", "网球", "斯诺克", "预告片", "短剧", "动画片", "AI漫剧",
    };
    private static final String[] SOURCE_WUJIN = {
            "电影", "连续剧", "综艺", "动漫", "资讯", "动作片", "喜剧片", "爱情片", "科幻片", "恐怖片", "剧情片", "战争片", "国产剧", "香港剧",
            "台湾剧", "美国剧", "公告", "头条", "伦理片", "纪录片", "韩国剧", "日本剧", "海外剧", "大陆综艺", "日韩综艺", "港台综艺", "欧美综艺",
            "国产动漫", "日韩动漫", "欧美动漫", "悬疑片", "动画片", "犯罪片", "奇幻片", "邵氏电影", "泰剧", "体育赛事", "篮球", "影视解说", "短剧",
            "港台动漫", "海外动漫", "演唱会", "足球", "预告片", "港台三级", "韩国伦理", "西方伦理", "日本伦理", "两性课堂", "写真热舞", "有声动漫",
            "女频恋爱", "反转爽剧", "脑洞悬疑", "年代穿越", "古装仙侠", "现代都市", "Netflix电影", "Netflix自制剧", "擦边短剧", "漫剧", "儿童儿歌",
    };
    private static final String[] SOURCE_AIDAN = {
            "电影", "电视剧", "综艺", "动漫", "福利视频", "动作片", "喜剧片", "爱情片", "科幻片", "恐怖片", "犯罪片", "战争片", "国产剧", "港台剧",
            "日韩剧", "欧美剧", "三级伦理", "网红主播", "动画电影", "剧情片", "纪录片", "日韩综艺", "港台综艺", "欧美综艺", "国产动漫", "日韩动漫",
            "欧美动漫", "海外动漫", "海外剧", "大陆综艺", "明星", "福利图片", "爱蜜社", "头条女神", "美媛馆", "海外抖音", "嗲囡囡", "波萝社", "魅妍社",
            "爱尤物", "秀人网", "尤果网", "推女神", "DGC套图", "尤蜜荟", "模范学院", "尤物馆", "优星馆", "蜜桃社", "影私荟", "顽味生活", "星乐园",
            "花の颜", "御女郎", "糖果画报", "花漾", "星颜社", "画语界", "直播", "央视", "卫视", "短剧", "影视解说", "港台三级", "韩国伦理", "西方伦理",
            "日本伦理", "预告片", "网络电影", "其他综艺",
    };
}
