package com.hc.lifemap.place.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 导出包里的两份"给人看的东西"：{@code index.html} 与 {@code README.md}。
 *
 * <p>模板放在 {@code resources/export/} 下，不写成 Java 字符串：那两份东西里全是 HTML/CSS/JS，
 * 塞进 text block 之后每一处反斜杠都要转义，改一行样式得先数引号。模板文件还能直接用浏览器
 * 打开验货，不必先导出一个包。</p>
 *
 * <p>画廊的数据是**注入**进来的，不是去 fetch：{@code file://} 下 fetch 会被 CORS 拦掉，
 * 双击打开的档案必须做到零请求。</p>
 */
final class ExportDocs {

    private static final String GALLERY_PATH = "/export/gallery.html";
    private static final String README_PATH = "/export/README.md.tmpl";
    /** 画廊模板里唯一的数据占位符。 */
    private static final String DATA_MARKER = "__LIFEMAP_DATA__";

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Map<String, String> TEMPLATES = new ConcurrentHashMap<>();

    private ExportDocs() {
    }

    /**
     * 渲染离线画廊。
     *
     * <p>清单 JSON 里的 {@code </} 会先被改写成 {@code <\/}：{@code <script type="application/json">}
     * 遇到第一个 {@code </script} 就结束，地点名或笔记里只要出现这几个字符，整个画廊就白屏。
     * {@code \/} 是 JSON 合法的转义，写完再读出来仍然是一个斜杠。</p>
     */
    static String gallery(String manifestJson) {
        return template(GALLERY_PATH).replace(DATA_MARKER, manifestJson.replace("</", "<\\/"));
    }

    /** 渲染说明书：数字与包名都是这次导出的真实值，不写"若干"。 */
    static String readme(ExportService.Manifest manifest, long originalBytes) {
        ExportService.ManifestCounts counts = manifest.counts();
        String unassignedNote = counts.unassigned() > 0
                ? "；另有 " + number(counts.unassigned()) + " 张照片还没挂到任何地点（导入确认之前），这次没有打包"
                : "";
        Map<String, String> values = Map.of(
                "ROOT", manifest.root(),
                "EXPORTED_AT", manifest.exportedAt().format(STAMP),
                "PLACES", number(counts.places()),
                "PHOTOS", number(counts.photos()),
                "MISSING", number(counts.missingPhotos()),
                "SIZE", size(originalBytes),
                "UNASSIGNED_NOTE", unassignedNote);
        String text = template(README_PATH);
        for (Map.Entry<String, String> entry : values.entrySet()) {
            text = text.replace("{{" + entry.getKey() + "}}", entry.getValue());
        }
        return text;
    }

    private static String template(String path) {
        return TEMPLATES.computeIfAbsent(path, key -> {
            try (InputStream in = ExportDocs.class.getResourceAsStream(key)) {
                if (in == null) {
                    // 模板是打包的一部分，缺了就不该生成一个"打不开"的档案
                    throw new IllegalStateException("导出模板缺失: " + key);
                }
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw new IllegalStateException("读取导出模板失败: " + key, ex);
            }
        });
    }

    private static String number(long value) {
        return String.format("%,d", value);
    }

    private static String size(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return (unit == 0 || value >= 10 ? Math.round(value) : String.format("%.1f", value)) + " " + units[unit];
    }
}
