package com.hc.lifemap.place.service;

import com.hc.lifemap.place.client.MediaExportPhoto;
import com.hc.lifemap.place.entity.Place;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 导出包的**路径与命名规则**（B1）：一个 zip 里每个文件叫什么、放在哪、按什么排。
 *
 * <p>这一层单独拆出来，是因为路径规则同时被三处消费——清单里的 {@code folder}、
 * 画廊 {@code index.html} 里的相对链接、{@code photos.csv} 的第一列。三处各写一遍，
 * 迟早出现"清单说在 A、文件在 B"的包，而这种包只有解压后才会发现问题。</p>
 *
 * <p><b>分层与命名口径</b>：</p>
 * <ul>
 *   <li>目录用中文（{@code photos/2026/2026-10/2026-10-03_01_清水寺/}）——它是给人扫的，
 *       值得为它承担 UTF-8 条目名的兼容成本；</li>
 *   <li>文件名用 ASCII（{@code 2026-10-03_0940-001.jpg}）——它会被手机、NAS、网盘搬运，
 *       日期打头能保证任何语言环境的排序都与时间一致；</li>
 *   <li>同一天多个地点用 {@code 01/02} 定序，不靠地名：中文排序在 GBK/UTF-8/不同 locale 下
 *       结果不一致，"那天第二站"就排不到第二。</li>
 * </ul>
 *
 * <p><b>为什么照片按地点（{@code visit}）分组，而不按拍摄日期</b>：一次夜游会跨零点。
 * 按拍摄日期分，23:50 与 00:10 的两张会落进两个文件夹，而它们属于同一次到访。
 * 时间只用来排文件夹**内部**的顺序。</p>
 */
final class ExportLayout {

    /** 没给包名时的兜底（测试与 {@code writeArchive} 用）；线上由 controller 传真实文件名。 */
    static final String DEFAULT_ROOT = "lifemap-export";

    /**
     * 清单结构版本。v2 只**新增**字段（{@code root}、{@code folder}、{@code thumb}、
     * {@code takenAtSource}、{@code csvRow}、{@code counts.unassigned}），
     * 老读者按 v1 的字段照样能读——加字段不改语义，版本号才敢往前走。
     */
    static final int SCHEMA_VERSION = 2;

    /** 离线画廊：双击即可打开，不需要服务、不需要联网。 */
    static final String GALLERY_ENTRY = "index.html";
    /** 给人看的说明书：字段含义、命名规则、坐标系口径。 */
    static final String README_ENTRY = "README.md";
    /** 结构化清单。名字沿用老包的 {@code place.json}，只换了目录。 */
    static final String MANIFEST_ENTRY = "data/place.json";
    /** 一行一张照片的表格，Excel/Numbers 直接打开。 */
    static final String CSV_ENTRY = "data/photos.csv";
    /** 本次导出的基线记录，供日后比对新增。 */
    static final String STATE_ENTRY = "data/export-state.json";

    static final String PHOTOS_PREFIX = "photos/";
    static final String THUMBS_PREFIX = "thumbs/";
    /** 每个地点文件夹里的局部清单：单个文件夹被拷走时也能自解释。 */
    static final String PLACE_INFO_FILE = "_place.json";

    /** 缺日期的地点归到这一层，并且永远排在最后（"未"字在后，字符串序天然靠后）。 */
    static final String UNKNOWN_DATE = "未标注日期";
    static final String UNKNOWN_NAME = "未命名地点";
    /** 缺拍摄时间：排在当日靠后（字母 > 数字），不假装成 00:00。 */
    static final String NO_TIME = "no-time";
    static final String NO_DATE = "no-date";

    /** 目录里地名的最大字数：再长会顶到 Windows 260 字符路径上限。 */
    private static final int MAX_NAME_CHARS = 20;

    /** 文件名里不允许出现的字符（Windows 口径）+ 所有控制字符。 */
    private static final Pattern ILLEGAL = Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]");
    private static final Pattern BLANKS = Pattern.compile("\\s+");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final DateTimeFormatter HOUR_MINUTE = DateTimeFormatter.ofPattern("HHmm");

    private ExportLayout() {
    }

    /**
     * 目录名清洗：去掉非法字符、压掉连续空白、砍到 20 字。
     *
     * <p>Windows 还有两条不写在文档里的规则：名字不能以空格或点结尾，不能是 {@code .}/{@code ..}。
     * 前者会让资源管理器拒绝创建目录，后者会直接跳出当前层级。都在这里挡掉。</p>
     */
    static String safeName(String raw) {
        if (raw == null) {
            return UNKNOWN_NAME;
        }
        String name = ILLEGAL.matcher(raw).replaceAll(" ");
        name = BLANKS.matcher(name).replaceAll(" ").trim();
        while (!name.isEmpty() && (name.endsWith(".") || name.endsWith(" "))) {
            name = name.substring(0, name.length() - 1);
        }
        while (name.startsWith(".")) {
            name = name.substring(1);
        }
        if (name.isEmpty()) {
            return UNKNOWN_NAME;
        }
        if (name.codePointCount(0, name.length()) > MAX_NAME_CHARS) {
            name = name.substring(0, name.offsetByCodePoints(0, MAX_NAME_CHARS)).trim();
        }
        return name.isEmpty() ? UNKNOWN_NAME : name;
    }

    /**
     * 地点文件夹（相对包根，不带尾部斜杠）。
     *
     * <p>有日期：{@code photos/年/年-月/日期_当日序号_地点}；无日期：{@code photos/未标注日期/未标注日期_地点}。
     * 无日期那张少一层，是因为它本来就没有"哪个月"可言，硬编一个年月会误导人。</p>
     *
     * @param daySeq 当日第几站，从 1 起；没有日期时忽略
     */
    static String placeFolder(Place place, int daySeq) {
        LocalDate visited = place.getVisitedOn();
        String name = safeName(place.getName());
        if (visited == null) {
            return PHOTOS_PREFIX + UNKNOWN_DATE + "/" + UNKNOWN_DATE + "_" + name;
        }
        return PHOTOS_PREFIX + visited.getYear() + "/" + visited.format(MONTH) + "/"
                + visited + "_" + String.format("%02d", daySeq) + "_" + name;
    }

    /** {@code thumbs/} 与 {@code photos/} 逐层同构：换前缀即可，不再重复一遍日期规则。 */
    static String thumbsFolderOf(String photosFolder) {
        return THUMBS_PREFIX + photosFolder.substring(PHOTOS_PREFIX.length());
    }

    /** 文件基名：{@code 日期_时分-序号}。序号三位，超过 999 张也不会乱序。 */
    static String fileBase(LocalDate visited, OffsetDateTime takenAt, int index) {
        String date = visited == null ? NO_DATE : visited.toString();
        String time = takenAt == null ? NO_TIME : takenAt.format(HOUR_MINUTE);
        return date + "_" + time + "-" + String.format("%03d", index);
    }

    /** 原图文件名：基名 + 原 key 的扩展名（扩展名不像样就不带）。 */
    static String photoFile(MediaExportPhoto photo, LocalDate visited, int index) {
        return fileBase(visited, photo.takenAt(), index) + extension(photo.objectKey());
    }

    /**
     * 缩略图文件名；没有缩略图时返回 {@code null}（老照片在回填前 {@code thumb_key} 为空）。
     *
     * <p>缩略图统一是 webp；只有 key 的扩展名缺失时才回落到 {@code .webp}。</p>
     */
    static String thumbFile(MediaExportPhoto photo, LocalDate visited, int index) {
        if (photo.thumbKey() == null || photo.thumbKey().isBlank()) {
            return null;
        }
        String ext = extension(photo.thumbKey());
        return fileBase(visited, photo.takenAt(), index) + (ext.isEmpty() ? ".webp" : ext);
    }

    /** 只保留最后一个点后面的小写扩展名，且必须像扩展名；其余情况返回空串（不带后缀也能打开）。 */
    static String extension(String objectKey) {
        if (objectKey == null) {
            return "";
        }
        int dot = objectKey.lastIndexOf('.');
        if (dot < 0 || dot == objectKey.length() - 1) {
            return "";
        }
        String ext = objectKey.substring(dot).toLowerCase(java.util.Locale.ROOT);
        return ext.matches("\\.[a-z0-9]{1,5}") ? ext : "";
    }

    /**
     * 每个地点的"当日第几站"。
     *
     * <p>入参必须是 id 升序（{@code ExportService.loadPlaces()} 保证）：同一天多条时，
     * 序号跟着记录创建先后走，同一次导出里稳定，换一次导出也稳定。这不只是排序好看——
     * 序号进了目录名，不稳定就意味着同一个地点每次导出的路径都不一样。</p>
     */
    static Map<Long, Integer> daySequences(List<Place> places) {
        Map<LocalDate, Integer> counter = new HashMap<>();
        Map<Long, Integer> seq = new HashMap<>(places.size() * 2);
        for (Place place : places) {
            LocalDate date = place.getVisitedOn();
            if (date == null) {
                seq.put(place.getId(), 1);
                continue;
            }
            seq.put(place.getId(), counter.merge(date, 1, Integer::sum));
        }
        return seq;
    }
}
