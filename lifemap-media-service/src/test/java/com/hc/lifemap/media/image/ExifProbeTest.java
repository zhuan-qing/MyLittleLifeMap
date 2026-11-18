package com.hc.lifemap.media.image;

import com.drew.imaging.ImageMetadataReader;
import com.drew.lang.GeoLocation;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifDirectoryBase;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import com.drew.metadata.exif.GpsDirectory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * EXIF 覆盖率探针（V1-T01）。
 *
 * <p>不改任何生产代码、不写数据库、不碰对象存储——它只回答一个问题：<b>一批真实照片里，
 * 有多少张带拍摄时间、有多少张带 GPS</b>。这个比例决定「照片导入与自动识别」值不值得做
 * （方案文档的关键假设 A1/A2 与决策门 G1），也决定 HEIC 的取舍。</p>
 *
 * <p><b>为什么放在测试目录：</b>复用 media 模块已有的 {@code metadata-extractor} 依赖与
 * JUnit 运行器，零 pom 改动、零新增模块。默认 {@code mvn test} 会因为没传目录而跳过，
 * 不会拖慢日常构建。</p>
 *
 * <p><b>为什么不按「iPhone / 安卓 / 微信 / 截图」四类分组：</b>来源无法从文件可靠判断，
 * 硬按文件名猜会让报告失真。这里改用两个可观测维度——<b>扩展名</b>与<b>设备型号</b>
 * （Make + Model），再单列「完全无 EXIF」这一档（截图与转存图都落在里面）。设备型号能
 * 反推出拍摄来源，比猜文件名可信。</p>
 *
 * <p>用法（在 MyLittleLifeMap-backend 目录）：</p>
 * <pre>
 * mvn -o -pl lifemap-media-service test -Dtest=ExifProbeTest \
 *     -DexifProbe.dir="C:/Users/USER/Pictures" \
 *     -Dsurefire.failIfNoSpecifiedTests=false
 * </pre>
 * 报告默认写到 {@code target/exif-probe-report.md}，可用 {@code -DexifProbe.out} 改路径。
 * 加 {@code -DexifProbe.limit=200} 可抽样（固定种子，结果可复现）。
 */
class ExifProbeTest {

    /** 只认这几种：HEIC 单独统计，因为它是 B 方案要决定的那个格式。 */
    private static final Map<String, String> EXT_GROUPS = Map.of(
            "jpg", "jpg", "jpeg", "jpg", "png", "png", "heic", "heic", "heif", "heic");

    @Test
    void probe() throws Exception {
        String dir = System.getProperty("exifProbe.dir");
        Assumptions.assumeTrue(dir != null && !dir.isBlank(),
                "未指定 -DexifProbe.dir，跳过探针（这是报告工具，不该拖慢 mvn test）");

        Path root = Paths.get(dir);
        Assumptions.assumeTrue(Files.isDirectory(root), "目录不存在：" + root);

        List<Path> files = collect(root);
        Assumptions.assumeFalse(files.isEmpty(), "目录下没有 jpg/png/heic：" + root);

        int limit = intProp("exifProbe.limit", 0);
        if (limit > 0 && files.size() > limit) {
            // 固定种子抽样：同一批样本重复跑结果一致，便于两次对比
            java.util.Collections.shuffle(files, new java.util.Random(20261118L));
            files = new ArrayList<>(files.subList(0, limit));
        }

        Map<String, Stat> byExt = new TreeMap<>();
        Map<String, Stat> byDevice = new TreeMap<>();
        Stat total = new Stat("全部");

        for (Path p : files) {
            Probe one = read(p);
            total.add(one);

            String ext = extGroup(p);
            byExt.computeIfAbsent(ext, Stat::new).add(one);

            String device = one.device == null ? "无设备信息" : one.device;
            byDevice.computeIfAbsent(device, Stat::new).add(one);
        }

        String report = render(root, files.size(), total, byExt, byDevice);
        System.out.println(report);

        Path out = Paths.get(System.getProperty("exifProbe.out", "target/exif-probe-report.md"));
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.writeString(out, report, StandardCharsets.UTF_8);
        System.out.println("[探针] 报告已写入 " + out.toAbsolutePath());
    }

    /* ---------- 读一张 ---------- */

    private record Probe(boolean readable, boolean hasTime, boolean hasGps, String device) {
    }

    private static final Probe NONE = new Probe(false, false, false, null);

    private Probe read(Path file) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(file.toFile());
            ExifIFD0Directory ifd0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            ExifSubIFDDirectory sub = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
            GpsDirectory gps = metadata.getFirstDirectoryOfType(GpsDirectory.class);

            // 与 ExifReader 同口径：DateTimeOriginal 不带时区，按本机时区解释
            Date taken = sub == null ? null : sub.getDateOriginal(TimeZone.getDefault());
            GeoLocation location = gps == null ? null : gps.getGeoLocation();

            String make = ifd0 == null ? null : trim(ifd0.getString(ExifDirectoryBase.TAG_MAKE));
            String model = ifd0 == null ? null : trim(ifd0.getString(ExifDirectoryBase.TAG_MODEL));
            String device = (make == null && model == null) ? null
                    : ((make == null ? "" : make) + " " + (model == null ? "" : model)).trim();

            return new Probe(true, taken != null, location != null, device);
        } catch (Exception e) {
            // 容器打不开、字段类型不对、不是图片——都算"读不出"
            return NONE;
        }
    }

    private static String trim(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /* ---------- 统计 ---------- */

    private static final class Stat {
        final String key;
        int count;
        int readable;
        int time;
        int gps;
        int both;
        int device;

        Stat(String key) {
            this.key = key;
        }

        void add(Probe p) {
            count++;
            if (p.readable) readable++;
            if (p.hasTime) time++;
            if (p.hasGps) gps++;
            if (p.hasTime && p.hasGps) both++;
            if (p.device != null) device++;
        }
    }

    /* ---------- 渲染 ---------- */

    private String render(Path root, int scanned, Stat total, Map<String, Stat> byExt,
                          Map<String, Stat> byDevice) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("# EXIF 覆盖率探针报告\n\n");
        sb.append("样本目录：`").append(root.toAbsolutePath().toString().replace('\\', '/')).append("`\n\n");
        sb.append("扫描图片：").append(scanned).append(" 张（只读，未修改任何文件）\n\n");

        sb.append("## 总计\n\n");
        sb.append("| 指标 | 张数 | 占比 |\n| --- | --- | --- |\n");
        row(sb, "有拍摄时间", total.time, total.count);
        row(sb, "有 GPS 坐标", total.gps, total.count);
        row(sb, "两者都有", total.both, total.count);
        row(sb, "有设备型号", total.device, total.count);

        sb.append("\n## 按扩展名\n\n");
        sb.append("| 扩展名 | 张数 | 可读元数据 | 有拍摄时间 | 有 GPS | 两者都有 | 有设备型号 |\n");
        sb.append("| --- | --- | --- | --- | --- | --- | --- |\n");
        for (Stat s : byExt.values()) {
            sb.append("| ").append(s.key).append(" | ").append(s.count)
                    .append(" | ").append(cell(s.readable, s.count))
                    .append(" | ").append(cell(s.time, s.count))
                    .append(" | ").append(cell(s.gps, s.count))
                    .append(" | ").append(cell(s.both, s.count))
                    .append(" | ").append(cell(s.device, s.count))
                    .append(" |\n");
        }

        sb.append("\n## 按设备型号（Top 15，按张数）\n\n");
        sb.append("| 设备 | 张数 | 有拍摄时间 | 有 GPS |\n| --- | --- | --- | --- |\n");
        byDevice.values().stream()
                .sorted(Comparator.comparingInt((Stat s) -> s.count).reversed())
                .limit(15)
                .forEach(s -> sb.append("| ").append(s.key).append(" | ").append(s.count)
                        .append(" | ").append(cell(s.time, s.count))
                        .append(" | ").append(cell(s.gps, s.count))
                        .append(" |\n"));

        // 结论行：直接对着决策门 G1 说话，避免"有数据没判断"
        double gpsRate = total.count == 0 ? 0 : total.gps * 100.0 / total.count;

        sb.append("\n## 样本有效性（先看这段）\n\n");
        double deviceRate = total.count == 0 ? 0 : total.device * 100.0 / total.count;
        boolean weak = total.count < 50 || deviceRate < 20;
        if (weak) {
            sb.append("**这批样本不能代表真实相册，下面的结论不可用于 G1 判定。**\n\n");
            sb.append(String.format(Locale.ROOT,
                    "带设备型号的只有 %d 张（%.1f%%），说明绝大多数是截图、下载图或导出图，"
                            + "而不是手机直出的照片。手机原图会写入 Make/Model，一眼能认出来。\n",
                    total.device, deviceRate));
            sb.append("请改指向手机导出的相册目录（或 SD 卡 DCIM 目录）重跑，再按下面的数看。\n");
        } else {
            sb.append("样本由手机/相机直出图构成（带设备型号的比例 ")
                    .append(pct(total.device, total.count)).append("），可用于 G1 判定。\n");
        }

        sb.append("\n## 结论\n\n");
        String gpsVerdict = weak ? "**待验**（样本不具代表性，重跑后再判）"
                : (gpsRate >= 40 ? "**通过**" : "**不通过，应停止后续卡**");
        sb.append(String.format(Locale.ROOT, "- GPS 覆盖率 **%.1f%%**（G1 判据：≥40%% 才继续 V1）→ %s%n",
                gpsRate, gpsVerdict));
        double timeRate = total.count == 0 ? 0 : total.time * 100.0 / total.count;
        String timeVerdict = weak ? "**待验**（同上）"
                : (timeRate >= 70 ? "通过" : "偏低，按日期分组会退化");
        sb.append(String.format(Locale.ROOT, "- 拍摄时间覆盖率 **%.1f%%**（A2 判据：≥70%%）→ %s%n",
                timeRate, timeVerdict));

        Stat heic = byExt.get("heic");
        if (heic != null) {
            sb.append(String.format(Locale.ROOT, "- HEIC 占样本 **%.1f%%**（%d 张）%n",
                    heic.count * 100.0 / total.count, heic.count));
        } else {
            sb.append("- HEIC：样本里没有\n");
        }
        Stat png = byExt.get("png");
        if (png != null) {
            sb.append(String.format(Locale.ROOT, "- PNG（多为截图）占 **%.1f%%**，其中有坐标的 %d 张%n",
                    png.count * 100.0 / total.count, png.gps));
        }
        return sb.toString();
    }

    private static void row(StringBuilder sb, String label, int n, int total) {
        sb.append("| ").append(label).append(" | ").append(n).append(" | ")
                .append(pct(n, total)).append(" |\n");
    }

    private static String cell(int n, int total) {
        return n + "（" + pct(n, total) + "）";
    }

    private static String pct(int n, int total) {
        if (total == 0) {
            return "0%";
        }
        double rate = n * 100.0 / total;
        // 不足 1% 时不能四舍五入成 0%——否则"确实有 3 张带 GPS"看起来会像"一张都没有"
        if (rate > 0 && rate < 1) {
            return String.format(Locale.ROOT, "%.1f%%", rate);
        }
        return String.format(Locale.ROOT, "%.0f%%", rate);
    }

    /* ---------- 扫描 ---------- */

    private List<Path> collect(Path root) throws Exception {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root, 6)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> EXT_GROUPS.containsKey(ext(p)))
                    .forEach(out::add);
        }
        out.sort(Comparator.comparing(Path::toString));
        return out;
    }

    private static String ext(Path p) {
        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1);
    }

    private static String extGroup(Path p) {
        return EXT_GROUPS.getOrDefault(ext(p), "其他");
    }

    private static int intProp(String key, int fallback) {
        try {
            return Integer.parseInt(System.getProperty(key, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
