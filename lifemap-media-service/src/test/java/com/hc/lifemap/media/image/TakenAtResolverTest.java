package com.hc.lifemap.media.image;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 时间出处判定：EXIF → 微信文件名毫秒 → 文件修改时间 → 上传时刻。
 *
 * <p>断言一律比 {@code toInstant()}，不比带偏移的字符串——这台机器在 +08，
 * 换个时区跑的 CI 上字符串不一样，但"同一时刻"这件事不变。</p>
 */
class TakenAtResolverTest {

    private final TakenAtResolver resolver = new TakenAtResolver();

    /** 2026-11-21 10:30 +08：上传那一刻 */
    private static final Instant NOW = Instant.parse("2026-11-21T02:30:00Z");

    /** 微信那条真实的文件名，解析出来是 2026-11-15 23:01:58.861 +08 */
    private static final String WX = "wx_camera_1794754918861.jpg";
    private static final Instant WX_AT = Instant.ofEpochMilli(1_794_754_918_861L);

    /** 文件修改时间：2026-11-19 11:44:53 +08 */
    private static final long FILE_TIME = 1_795_059_893_000L;

    @Test
    @DisplayName("有 EXIF 就用 EXIF，文件名和文件时间都不参与")
    void exifWins() {
        OffsetDateTime exif = OffsetDateTime.parse("2026-10-11T18:11:44+08:00");

        TakenAtResolver.Resolved r = resolver.resolve(exif, WX, FILE_TIME, NOW);

        assertEquals(exif, r.at());
        assertEquals(TakenAtResolver.SOURCE_EXIF, r.source());
    }

    @Test
    @DisplayName("微信文件名里的 13 位毫秒就是快门时刻")
    void wxCameraFilename() {
        TakenAtResolver.Resolved r = resolver.resolve(null, WX, FILE_TIME, NOW);

        assertEquals(WX_AT, r.at().toInstant());
        assertEquals(TakenAtResolver.SOURCE_FILENAME, r.source());
    }

    @Test
    @DisplayName("文件名带路径、大写扩展名、无扩展名，都能认出来")
    void wxCameraFilenameVariants() {
        for (String name : new String[]{
                "C:\\Users\\me\\Pictures\\wx_camera_1794754918861.jpg",
                "/storage/emulated/0/DCIM/wx_camera_1794754918861.JPEG",
                "WX_CAMERA_1794754918861",
        }) {
            TakenAtResolver.Resolved r = resolver.resolve(null, name, null, NOW);
            assertEquals(WX_AT, r.at().toInstant(), "认不出：" + name);
            assertEquals(TakenAtResolver.SOURCE_FILENAME, r.source(), "认不出：" + name);
        }
    }

    @Test
    @DisplayName("不是 13 位毫秒的同前缀文件不认，免得把改名后的图配上错时间")
    void wxCameraWrongDigitsRejected() {
        for (String name : new String[]{
                "wx_camera_1794754918.jpg",      // 10 位（秒），不是毫秒口径
                "wx_camera_17947549188610.jpg",  // 14 位
                "wx_camera_.jpg",
                "IMG_1794754918861.jpg",
                "wx_video_1794754918861.jpg",
        }) {
            assertUploadFallback(resolver.resolve(null, name, null, NOW));
        }
    }

    /** 这些文件名都不该被当时间源，必须退回 upload */
    private void assertUploadFallback(TakenAtResolver.Resolved r) {
        assertEquals(TakenAtResolver.SOURCE_UPLOAD, r.source());
        assertEquals(NOW, r.at().toInstant());
    }

    @Test
    @DisplayName("文件名里的毫秒落在不可信区间（1970 / 未来）时，退回下一级")
    void wxCameraUnplausibleFallsThrough() {
        TakenAtResolver.Resolved epoch = resolver.resolve(null, "wx_camera_0000000000001.jpg", null, NOW);
        assertEquals(TakenAtResolver.SOURCE_UPLOAD, epoch.source());
        assertEquals(NOW, epoch.at().toInstant());

        // 2027-01-01 之后，比"此刻 + 1 天"还晚
        TakenAtResolver.Resolved future = resolver.resolve(null, "wx_camera_1798761600000.jpg", null, NOW);
        assertEquals(TakenAtResolver.SOURCE_UPLOAD, future.source());
    }

    @Test
    @DisplayName("没有 EXIF、也不是微信文件名：用客户端给的修改时间")
    void fallsBackToFileTime() {
        TakenAtResolver.Resolved r = resolver.resolve(null, "IMG_0042.jpg", FILE_TIME, NOW);

        assertEquals(Instant.ofEpochMilli(FILE_TIME), r.at().toInstant());
        assertEquals(TakenAtResolver.SOURCE_FILETIME, r.source());
    }

    @Test
    @DisplayName("文件修改时间晚于此刻一天以上就当脏值，退回上传时刻")
    void futureFileTimeRejected() {
        long tomorrow = NOW.plusSeconds(86_400 * 2).toEpochMilli();

        TakenAtResolver.Resolved r = resolver.resolve(null, "IMG_0042.jpg", tomorrow, NOW);

        assertEquals(TakenAtResolver.SOURCE_UPLOAD, r.source());
        assertEquals(NOW, r.at().toInstant());
    }

    @Test
    @DisplayName("什么都不给：上传时刻，并且明确标成 upload")
    void everythingMissing() {
        TakenAtResolver.Resolved r = resolver.resolve(null, null, null, NOW);

        assertEquals(NOW, r.at().toInstant());
        assertEquals(TakenAtResolver.SOURCE_UPLOAD, r.source());
        assertNotNull(r.at().getOffset(), "带偏移的时间：库里是 TIMESTAMPTZ，前端按字符串取日期");
    }

    @Test
    @DisplayName("文件时间为 0 或负数（浏览器拿不到时会给 0）：不能当成 1970 存进去")
    void zeroFileTimeRejected() {
        assertEquals(TakenAtResolver.SOURCE_UPLOAD, resolver.resolve(null, null, 0L, NOW).source());
        assertEquals(TakenAtResolver.SOURCE_UPLOAD, resolver.resolve(null, null, -1L, NOW).source());
    }
}
