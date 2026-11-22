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

    private static String template(String path) {        return TEMPLATES.computeIfAbsent(path, key -> {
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

    /**
     * 照片表格：一行一张，Excel / Numbers 直接打开。
     *
     * <p>三个细节决定它"能不能用"：</p>
     * <ul>
     *   <li>开头写 UTF-8 BOM —— 没有它，Excel 在中文 Windows 上会按 GBK 解码，
     *       地名与笔记全是乱码，而用户的第一反应是"导出坏了"；</li>
     *   <li>含逗号、引号、换行的字段整体加引号，内部引号写成两个 —— CSV 唯一的转义规则；</li>
     *   <li>最后一列 {@code csv_row} 就是行号，与清单里的 {@code photos[].csvRow} 同源，
     *       画廊说"第 87 行"时用户能直接跳过去。</li>
     * </ul>
     */
    static String photosCsv(ExportService.Manifest manifest) {
        StringBuilder out = new StringBuilder(manifest.counts().photos() * 128 + 256);
        out.append('\uFEFF');
        csvRow(out, "file", "thumb", "place_id", "place_name", "province", "city", "visited_on",
                "taken_at", "taken_at_source", "width", "height", "bytes", "complete", "csv_row");
        for (ExportService.ManifestPlace place : manifest.places()) {
            for (ExportService.ManifestPhoto photo : place.photos()) {
                csvRow(out, photo.file(), photo.thumb(), place.id(), place.name(), place.province(),
                        place.city(), place.visitedOn(),
                        photo.takenAt() == null ? null : photo.takenAt().toString(),
                        photo.takenAtSource(), photo.width(), photo.height(), photo.bytes(),
                        photo.complete(), photo.csvRow());
            }
        }
        return out.toString();
    }

    /** 写一行 CSV：null 是空格子，需要时加引号，内部引号翻倍。 */
    private static void csvRow(StringBuilder out, Object... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                out.append(',');
            }
            if (cells[i] == null) {
                continue;
            }
            String text = String.valueOf(cells[i]);
            boolean quote = text.indexOf(',') >= 0 || text.indexOf('"') >= 0
                    || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0;
            if (quote) {
                out.append('"').append(text.replace("\"", "\"\"")).append('"');
            } else {
                out.append(text);
            }
        }
        out.append('\n');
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
