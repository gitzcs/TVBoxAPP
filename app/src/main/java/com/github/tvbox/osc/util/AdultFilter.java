package com.github.tvbox.osc.util;

import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 18+ 内容过滤。
 *
 * 设置里的「显示18+内容」默认关闭：关闭时把成人类目（页签）和成人视频从接口返回里剔除。
 * 采集接口没有统一的成人标记，分三层判断：
 * <ol>
 * <li>类目名、片名里的关键词——类目名短且固定，命中率高；片名只收强相关词，宁可漏掉也不误伤正常影片。</li>
 * <li>整站成人的判定——155、滴滴这类整站都是成人内容的采集站，类目里还有大量「中文字幕」「卡通动漫」
 * 「国产专区」这种通用名，单靠关键词只能命中一小半。成人类目在一个源里占到足够的数量和比例，
 * 而又几乎没有正常影视类目时，判定整个源是成人源，类目和视频全部剔除。这些通用名不能进关键词表，
 * 否则正常影视站的同名类目也会被误伤。</li>
 * <li>源名称——有些成人源（尤其 XML 接口）不返回类目，第 2 条无从判断，只能靠名字认。</li>
 * </ol>
 * 过滤统一做在数据出口（SourceViewModel），首页、类目页、搜索结果都会经过；
 * 详情结果不过滤，避免从历史记录点开时播放页为空。
 * 调整关键词直接改下面几个数组即可。
 */
public final class AdultFilter {
    private AdultFilter() {
    }

    /** 过滤是否生效（开关关闭时生效） */
    public static boolean needFilter() {
        return !Hawk.get(HawkConfig.ADULT_CONTENT, HawkConfig.DEFAULT_ADULT_CONTENT);
    }

    /**
     * 类目关键词：类目名包含其一即视为成人类目（「理论片」「理伦」是站点常用的规避写法）。
     * 只收正常影视站不会拿来当类目名的词。
     */
    private static final String[] CATEGORY_KEYWORDS = {
            // 片种
            "伦理", "倫理", "理论片", "理伦", "里番", "裏番", "写真", "寫真", "情色", "成人",
            "三级", "三級", "福利", "色情", "传媒", "傳媒", "18禁", "18+", "R级", "限制级", "限制級",
            "激情", "性爱", "性愛", "两性", "兩性", "套图", "套圖", "尤物",
            // 题材
            "有码", "有碼", "无码", "無碼", "素人", "人妻", "巨乳", "美乳", "熟女", "工口",
            "乱伦", "亂倫", "强奸", "強姦", "群交", "淫", "自慰", "口交", "颜射", "顏射", "口爆",
            "调教", "調教", "偷拍", "盗摄", "盜攝", "裸聊", "探花", "嫖娼", "换妻", "換妻", "网黄", "網黃",
            "丝袜", "絲襪", "黑丝", "黑絲", "制服诱惑", "制服誘惑", "萝莉少女", "少女萝莉",
            "女优", "女優", "网红主播", "網紅主播", "美尻", "翘臀", "翹臀", "贫乳", "貧乳",
            // 片商 / 平台
            "麻豆", "精东", "精東", "糖心", "水果派", "SWAG", "皇家华人", "皇家華人", "红斯灯", "紅斯燈",
            "91制片", "葫芦影业", "葫蘆影業",
            // 写真图集机构
            "爱蜜社", "愛蜜社", "头条女神", "頭條女神", "美媛馆", "美媛館", "嗲囡囡", "波萝社", "波蘿社",
            "魅妍社", "爱尤物", "愛尤物", "秀人网", "秀人網", "尤果网", "尤果網", "推女神", "尤蜜荟", "尤蜜薈",
            "模范学院", "模範學院", "优星馆", "優星館", "蜜桃社", "影私荟", "影私薈", "顽味生活", "頑味生活",
            "星乐园", "星樂園", "花の颜", "花の顏", "御女郎", "糖果画报", "糖果畫報", "花漾", "星颜社", "星顏社", "画语界", "畫語界",
    };

    /** 片名关键词：片名包含其一即视为成人视频（只收强相关词） */
    private static final String[] TITLE_KEYWORDS = {
            // 片种
            "伦理片", "倫理片", "理伦片", "里番", "裏番", "情色", "三级片", "三級片", "写真集",
            // AV 常用词
            "人妻", "巨乳", "熟女", "乱伦", "亂倫", "无码", "無碼", "有码", "有碼", "无修正",
            "女优", "女優", "中出", "口交", "颜射", "顏射", "自慰", "做爱", "淫",
            // 常见的国产 AV 厂商（只收全称，单说「传媒」会误伤正常影片）
            "麻豆传媒", "麻豆傳媒", "蜜桃传媒", "蜜桃傳媒", "天美传媒", "天美傳媒",
            "乐播传媒", "乐播傳媒", "乌鸦传媒", "烏鴉傳媒", "果冻传媒", "果凍傳媒",
    };

    /**
     * 视频源名称关键词：名称包含其一即把整个源当作成人源。
     * 比类目关键词收得紧——名字里带上这些词的站没有正常的；「传媒」「激情」这类类目词不在这里，
     * 否则名字里带「传媒」的正常站会被整站误杀。
     */
    private static final String[] SOURCE_KEYWORDS = {
            "四虎", "撸", "擼", "黄色", "黃色", "色猫", "色貓", "麻豆", "番号", "番號", "淫",
            "大奶子", "香奶", "奶香", "湿妹", "濕妹", "抖阴", "抖陰",
            "伦理", "倫理", "情色", "色情", "写真", "寫真", "成人", "18禁", "三级", "三級",
            "素人", "人妻", "女优", "女優", "无码", "無碼", "有码", "有碼", "偷拍", "乱伦", "亂倫",
    };

    /**
     * 正常影视类目的特征词。带着几个这类类目的源是正片为主的影视站，不判成整站成人：
     * 有的影视站带了一大块写真图集类目，成人占比也过半，但正片才是它的主体，只逐个剔除成人类目。
     * 整站成人的采集站里这类类目至多一两个（「卡通动漫」「动漫精品」之类）。
     */
    private static final String[] NORMAL_CATEGORY_KEYWORDS = {
            "电影", "電影", "电视剧", "電視劇", "连续剧", "連續劇", "剧集", "劇集", "综艺", "綜藝",
            "动漫", "動漫", "动画", "動畫", "纪录", "紀錄", "预告", "預告", "短剧", "短劇",
            "动作片", "動作片", "喜剧片", "喜劇片", "爱情片", "愛情片", "科幻片", "恐怖片", "剧情片", "劇情片",
            "战争片", "戰爭片", "悬疑片", "懸疑片", "惊悚片", "驚悚片", "犯罪片", "奇幻片", "冒险片", "冒險片",
            "灾难片", "災難片", "古装片", "古裝片", "武侠片", "武俠片",
            "国产剧", "國產劇", "港剧", "港劇", "韩剧", "韓劇", "日剧", "日劇", "美剧", "美劇", "台剧", "台劇",
            "泰剧", "泰劇", "内地剧", "內地劇", "欧美剧", "歐美劇", "海外剧", "海外劇",
            "体育", "體育", "足球", "篮球", "籃球",
    };

    /** 独立成词的 AV / SM（排除 AV1 这类编码名） */
    private static final Pattern AV_WORD = Pattern.compile("(?<![A-Z0-9])AV(?![A-Z0-9])");
    private static final Pattern SM_WORD = Pattern.compile("(?<![A-Z])SM(?![A-Z])");

    /** 番号样式的片名，如 SSIS-001、ABP_123、FC2-PPV-1234567 */
    private static final Pattern TITLE_CODE = Pattern.compile("(?<![A-Z0-9])([A-Z]{2,6})[-_](\\d{2,7})(?![0-9])");

    /**
     * 长得像番号的分集 / 版本标记（EP-01、OVA-01、PART-02），不是番号。
     * 必须整词相等才算：SSIS、SPRD、MIDE 这些真番号里正好含有 SS、SP、ED。
     */
    private static final List<String> CODE_PREFIX_NOT_ADULT = Arrays.asList(
            "PART", "EP", "OVA", "SP", "TV", "HD", "SD", "BD", "DVD", "CD", "MV", "PV", "OP", "ED", "VOL");

    /** 番号只会出现在片名开头；片尾的 HD-1080P 之类是画质标记 */
    private static final int TITLE_CODE_MAX_START = 12;

    /** 年份和常见分辨率数字不算番号 */
    private static boolean looksLikeYearOrResolution(int number) {
        return (number >= 1900 && number <= 2035) || number == 480 || number == 720
                || number == 1080 || number == 1440 || number == 2160 || number == 4320;
    }

    /** 整站成人的判定门槛：成人类目至少命中这么多，且占比不低于这个值 */
    private static final int ADULT_SOURCE_MIN_HITS = 5;
    private static final float ADULT_SOURCE_MIN_RATIO = 0.3f;
    /** 正常影视类目到了这个数，就不判成整站成人 */
    private static final int ADULT_SOURCE_MAX_NORMAL = 3;

    /** 加载过类目并判定为整站成人的源（sourceKey），运行期内有效 */
    private static final Set<String> adultSourceKeys = Collections.synchronizedSet(new HashSet<String>());

    private static boolean isEmpty(String text) {
        return text == null || text.length() == 0;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.toUpperCase(Locale.US);
    }

    private static boolean containsAny(String text, String[] keywords) {
        if (isEmpty(text)) {
            return false;
        }
        String s = normalize(text);
        for (String keyword : keywords) {
            if (s.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isAdultCategory(String name) {
        if (isEmpty(name)) {
            return false;
        }
        String s = normalize(name);
        return containsAny(s, CATEGORY_KEYWORDS) || AV_WORD.matcher(s).find() || SM_WORD.matcher(s).find();
    }

    public static boolean isAdultTitle(String name) {
        if (isEmpty(name)) {
            return false;
        }
        String s = normalize(name);
        if (containsAny(s, TITLE_KEYWORDS) || AV_WORD.matcher(s).find()) {
            return true;
        }
        Matcher matcher = TITLE_CODE.matcher(s);
        while (matcher.find()) {
            if (matcher.start() > TITLE_CODE_MAX_START) {
                break;
            }
            if (CODE_PREFIX_NOT_ADULT.contains(matcher.group(1))) {
                continue;
            }
            try {
                if (!looksLikeYearOrResolution(Integer.parseInt(matcher.group(2)))) {
                    return true;
                }
            } catch (NumberFormatException e) {
                // 超出 int 范围的不可能是年份，按番号处理
                return true;
            }
        }
        return false;
    }

    /** 视频所属类目或片名命中任一即视为成人视频 */
    public static boolean isAdultVideo(Movie.Video video) {
        if (video == null) {
            return false;
        }
        return isAdultCategory(video.type) || isAdultTitle(video.name);
    }

    /** 视频源名称是否明显指向成人内容（是则整个源都按成人源处理） */
    public static boolean isAdultSourceName(String name) {
        String s = normalize(name);
        return containsAny(s, SOURCE_KEYWORDS) || AV_WORD.matcher(s).find() || SM_WORD.matcher(s).find();
    }

    /** 按类目列表判断一个源是否整站成人 */
    static boolean judgeAdultSource(List<MovieSort.SortData> sorts) {
        if (sorts == null) {
            return false;
        }
        int hits = 0;
        int total = 0;
        int normal = 0;
        for (MovieSort.SortData sort : sorts) {
            if (sort == null) {
                continue;
            }
            total++;
            if (isAdultCategory(sort.name)) {
                hits++;
            } else if (containsAny(sort.name, NORMAL_CATEGORY_KEYWORDS)) {
                normal++;
            }
        }
        return hits >= ADULT_SOURCE_MIN_HITS && hits >= total * ADULT_SOURCE_MIN_RATIO
                && normal < ADULT_SOURCE_MAX_NORMAL;
    }

    /** 这个源是否已判定为整站成人 */
    public static boolean isAdultSource(String sourceKey) {
        return !isEmpty(sourceKey) && adultSourceKeys.contains(sourceKey);
    }

    private static void rememberSource(String sourceKey, boolean adult) {
        if (isEmpty(sourceKey)) {
            return;
        }
        if (adult) {
            adultSourceKeys.add(sourceKey);
        } else {
            adultSourceKeys.remove(sourceKey);
        }
    }

    /**
     * 剔除成人类目。有需要剔除的项时返回新列表，否则原样返回入参。
     *
     * @param wholeSourceAdult 该源已判定为整站成人（此时全部剔除）
     */
    static List<MovieSort.SortData> filterCategories(List<MovieSort.SortData> list, boolean wholeSourceAdult) {
        if (list == null || list.isEmpty()) {
            return list;
        }
        List<MovieSort.SortData> kept = new ArrayList<>();
        for (MovieSort.SortData sort : list) {
            if (sort != null && !wholeSourceAdult && !isAdultCategory(sort.name)) {
                kept.add(sort);
            }
        }
        return kept.size() == list.size() ? list : kept;
    }

    /**
     * 原地剔除成人视频，返回被剔除的条数。
     *
     * @param wholeSourceAdult 该源已判定为整站成人（此时全部剔除）
     */
    static int filterVideosInPlace(List<Movie.Video> videos, boolean wholeSourceAdult) {
        if (videos == null || videos.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (int i = videos.size() - 1; i >= 0; i--) {
            if (wholeSourceAdult || isAdultVideo(videos.get(i))) {
                videos.remove(i);
                removed++;
            }
        }
        return removed;
    }

    /** 过滤生效时原地剔除成人视频（该源已判定为整站成人则全部剔除），返回被剔除的条数 */
    public static int filterVideos(String sourceKey, List<Movie.Video> videos) {
        if (videos == null || videos.isEmpty() || !needFilter()) {
            return 0;
        }
        return filterVideosInPlace(videos, isAdultSource(sourceKey));
    }

    /**
     * 过滤生效时，从列表里去掉成人源（名字明显的，或加载过类目后判定为整站成人的）；
     * 去掉后为空则原样返回，保证有源可切。
     */
    public static List<SourceBean> withoutAdultSources(List<SourceBean> sources) {
        if (sources == null || sources.isEmpty() || !needFilter()) {
            return sources;
        }
        List<SourceBean> kept = new ArrayList<>();
        for (SourceBean bean : sources) {
            if (bean != null && !isAdultSource(bean.getKey()) && !isAdultSourceName(bean.getName())) {
                kept.add(bean);
            }
        }
        return kept.isEmpty() ? sources : kept;
    }

    /**
     * 首页数据（类目 + 推荐）过滤后的结果，并据此判定该源是否整站成人：名字明显的直接算，
     * 否则看类目列表的成人占比。
     * 缓存里存的是未过滤的原始对象，所以这里不改动入参：需要剔除时返回一份浅拷贝，
     * 开关变化后不用清缓存。返回对象的 adultFiltered 记录被剔除的条数。
     */
    public static AbsSortXml apply(String sourceKey, String sourceName, AbsSortXml source) {
        if (source == null || !needFilter()) {
            return source;
        }
        List<MovieSort.SortData> originSorts = source.classes == null ? null : source.classes.sortList;
        boolean hasSorts = originSorts != null && !originSorts.isEmpty();
        boolean adult = isAdultSourceName(sourceName);
        if (!adult && hasSorts) {
            adult = judgeAdultSource(originSorts);
        }
        // 类目列表为空多半是接口没返回，单凭这个不下「不是成人源」的结论；名字明显的照常记下
        if (adult || hasSorts) {
            rememberSource(sourceKey, adult);
        }
        boolean wholeSourceAdult = isAdultSource(sourceKey);
        List<MovieSort.SortData> sorts = filterCategories(originSorts, wholeSourceAdult);
        List<Movie.Video> originRecs = source.videoList;
        List<Movie.Video> recs = copyList(originRecs);
        int removedRecs = filterVideosInPlace(recs, wholeSourceAdult);
        List<Movie.Video> originList = source.list == null ? null : source.list.videoList;
        List<Movie.Video> list = copyList(originList);
        int removedList = filterVideosInPlace(list, wholeSourceAdult);
        int removedSorts = originSorts == null ? 0 : originSorts.size() - sorts.size();
        int removed = removedSorts + removedRecs + removedList;
        if (removed == 0) {
            return source;
        }
        AbsSortXml out = new AbsSortXml();
        out.sourceKey = sourceKey;
        out.adultFiltered = removed;
        if (sorts == originSorts) {
            out.classes = source.classes;
        } else {
            out.classes = new MovieSort();
            out.classes.sortList = new ArrayList<>(sorts);
        }
        out.videoList = recs;
        out.list = copyMovie(source.list);
        if (out.list != null) {
            out.list.videoList = list;
        }
        return out;
    }

    private static List<Movie.Video> copyList(List<Movie.Video> origin) {
        return origin == null ? null : new ArrayList<>(origin);
    }

    private static Movie copyMovie(Movie origin) {
        if (origin == null) {
            return null;
        }
        Movie movie = new Movie();
        movie.page = origin.page;
        movie.pagecount = origin.pagecount;
        movie.pagesize = origin.pagesize;
        movie.recordcount = origin.recordcount;
        movie.videoList = origin.videoList;
        return movie;
    }
}
