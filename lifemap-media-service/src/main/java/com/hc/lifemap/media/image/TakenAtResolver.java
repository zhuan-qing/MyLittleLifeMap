package com.hc.lifemap.media.image;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 决定"这张照片是什么时候拍的"，并把结论的出处一起带出来。
 *
 * <p><b>为什么需要它</b>：以前只有一条判断——EXIF 里有 {@code DateTimeOriginal} 就用它，
 * 没有就写 {@code now()}。于是所有"EXIF 被剥掉"的图（微信转发、微信自带相机、截图）
 * 都被记成了"上传那一刻"，而且记完不吭声：列表里那个日期看起来跟真的一模一样。
 * 这批图恰好是最需要日期的那批——它们往往就是随手拍的。</p>
 *
 * <p><b>四级回落，先信谁</b>：</p>
 * <ol>
 *   <li>{@code exif} —— 相机写的 {@code DateTimeOriginal}，最权威；</li>
 *   <li>{@code filename} —— 微信自带相机的 {@code wx_camera_<13位毫秒>.jpg}。
 *       毫秒时间戳是快门那一刻，且**绝对时间戳**：复制、转存、重装系统都不会改；</li>
 *   <li>{@code filetime} —— 客户端给的 {@code File.lastModified}（文件的修改时间）。</li>
 *       EXIF 被剥之后，这是唯一还带着"过去"的本地信息；</li>
 *   <li>{@code upload} —— 都没有才用上传时刻，并且由调用方把这个来源存下来，
 *       好在界面上标一句"这是推定时间，可以改"。</li>
 * </ol>
 *
 * <p><b>为什么文件名排在修改时间前面</b>：微信那批图从手机拷到电脑、再另存一次，
 * 修改时间就变成了"拷过来那一刻"；文件名里的毫秒不会变。前者最多精确到"你操作的那天"，
 * 后者精确到毫秒。</p>
 *
 * <p><b>为什么要做合理性校验</b>：文件名和文件时间都是"外部给的数字"，一个改名、
 * 一次分区表错乱就能造出 1970 或 2200 年。低于 {@link #FLOOR}、或晚于此刻一天以上的，
 * 一律当成"不可信"往下一级走——宁可退回上传时间，也不要把一条脏时间写进库。</p>
 */
@Component
public class TakenAtResolver {

    /** EXIF 拍摄时间 */
    public static final String SOURCE_EXIF = "exif";
    /** 微信相机文件名里的毫秒时间戳 */
    public static final String SOURCE_FILENAME = "filename";
    /** 客户端给的文件修改时间 */
    public static final String SOURCE_FILETIME = "filetime";
    /** 都没有，退回上传时刻 */
    public static final String SOURCE_UPLOAD = "upload";

    /** 微信自带相机的命名：{@code wx_camera_1794754918861.jpg}。只认 13 位毫秒。 */
    private static final Pattern WX_CAMERA =
            Pattern.compile("^wx_camera_(\\d{13})$", Pattern.CASE_INSENSITIVE);

    /** 早于这条线的时间一律不信：0、1970、以及解析错位出来的天文数字都落在外面。 */
    private static final Instant FLOOR = LocalDate.of(2015, 1, 1).atStartOfDay().toInstant(ZoneOffset.UTC);

    /** 允许的"未来"余量：手机与服务器差半小时很常见，差一天就不是时区问题了。 */
    private static final Duration FUTURE_SLACK = Duration.ofDays(1);

    /**
     * @param at     最终采用的时间（带本机偏移，与库里其它时间同一口径）
     * @param source 它从哪来，取值见本类的四个常量
     */
    public record Resolved(OffsetDateTime at, String source) {
    }

    public Resolved resolve(OffsetDateTime exifTakenAt, String originalFilename, Long clientModifiedMillis) {
        return resolve(exifTakenAt, originalFilename, clientModifiedMillis, Instant.now());
    }

    /**
     * @param exifTakenAt          EXIF 的 {@code DateTimeOriginal}，没有就 null
     * @param originalFilename     multipart 原名，可能带路径、可能为 null
     * @param clientModifiedMillis 客户端的 {@code File.lastModified}（epoch 毫秒），可能为 null
     * @param now                  当前时刻，单独传是为了能测
     */
    public Resolved resolve(OffsetDateTime exifTakenAt, String originalFilename,
                            Long clientModifiedMillis, Instant now) {
        if (exifTakenAt != null) {
            return new Resolved(exifTakenAt, SOURCE_EXIF);
        }
        OffsetDateTime fromName = fromWxCamera(originalFilename, now);
        if (fromName != null) {
            return new Resolved(fromName, SOURCE_FILENAME);
        }
        OffsetDateTime fromFile = plausible(clientModifiedMillis, now);
        if (fromFile != null) {
            return new Resolved(fromFile, SOURCE_FILETIME);
        }
        return new Resolved(OffsetDateTime.ofInstant(now, ZoneId.systemDefault()), SOURCE_UPLOAD);
    }

    /** 从 {@code wx_camera_<毫秒>} 里取快门时刻；不是微信相机、或数字不可信，返回 null。 */
    private OffsetDateTime fromWxCamera(String originalFilename, Instant now) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return null;
        }
        Matcher matcher = WX_CAMERA.matcher(stemOf(originalFilename));
        if (!matcher.matches()) {
            return null;
        }
        try {
            return plausible(Long.parseLong(matcher.group(1)), now);
        } catch (NumberFormatException e) {
            // 13 位一定在 long 范围内，这里只是不让脏输入把整次上传打断
            return null;
        }
    }

    /** 去掉目录与扩展名：不同浏览器给的原名有时是裸文件名，有时是整条路径。 */
    private String stemOf(String originalFilename) {
        String name = originalFilename.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        return (dot > 0 ? name.substring(0, dot) : name).toLowerCase(Locale.ROOT);
    }

    /** 毫秒时间戳是否落在那段"可信区间"里；可信就转成本机偏移的时间。 */
    private OffsetDateTime plausible(Long millis, Instant now) {
        if (millis == null || millis <= 0) {
            return null;
        }
        Instant instant = Instant.ofEpochMilli(millis);
        if (instant.isBefore(FLOOR) || instant.isAfter(now.plus(FUTURE_SLACK))) {
            return null;
        }
        return OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }
}
