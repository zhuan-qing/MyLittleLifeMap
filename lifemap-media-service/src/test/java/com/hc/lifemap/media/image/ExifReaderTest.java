package com.hc.lifemap.media.image;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * EXIF 读取的兜底语义。
 *
 * <p>这里刻意不测"能读出 GPS"——那需要一张带 EXIF 的真实照片，而把用户的照片塞进仓库
 * 是不合适的。GPS 的正向能力由 T01 探针在真实样本上验过（同一套库、同一个
 * {@code getGeoLocation()} 调用），结果记在
 * {@code .workbuddy/design/photo-import-v1-exif-probe.md}。本类只守"读不出来时会怎样"，
 * 那才是最容易出线上问题的部分。</p>
 */
class ExifReaderTest {

    private final ExifReader reader = new ExifReader();

    @Test
    @DisplayName("无 EXIF 的 PNG：不抛异常，坐标与时间都是空，方向按正常处理")
    void pngWithoutExifFallsBackToEmpty() throws Exception {
        PhotoMeta meta = reader.readPhotoMeta(tinyPng());

        assertFalse(meta.hasGps(), "PNG 没有 GPS 段");
        assertFalse(meta.hasTakenAt(), "PNG 没有 EXIF 时间");
        assertNull(meta.lngWgs());
        assertNull(meta.latWgs());
        assertNull(meta.hint(), "没有时间就不该给时区提示");
        assertEquals(ExifMeta.NORMAL, meta.exif().orientation());
    }

    @Test
    @DisplayName("read() 与 readPhotoMeta() 对同一份字节给出同一份 ExifMeta")
    void readDelegatesToPhotoMeta() throws Exception {
        byte[] png = tinyPng();

        assertEquals(reader.readPhotoMeta(png).exif(), reader.read(png),
                "两个入口必须是一份实现，否则派生图与导入会读到不同的值");
    }

    @Test
    @DisplayName("不是图片的字节：退化成空结果，不让上传链路挂掉")
    void garbageBytesDoNotThrow() {
        PhotoMeta meta = reader.readPhotoMeta("这不是图片，只是改了后缀的文本".getBytes(StandardCharsets.UTF_8));

        assertFalse(meta.hasGps());
        assertFalse(meta.hasTakenAt());
        assertEquals(ExifMeta.NORMAL, meta.exif().orientation());
    }

    @Test
    @DisplayName("空数组：同样走兜底，不抛异常")
    void emptyBytesDoNotThrow() {
        PhotoMeta meta = reader.readPhotoMeta(new byte[0]);

        assertTrue(!meta.hasGps() && !meta.hasTakenAt());
    }

    /** 2×2 的纯色 PNG：体积小、无任何 EXIF 段。 */
    private static byte[] tinyPng() throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    @Nested
    @DisplayName("时间字段打架的判定")
    class ZoneShift {

        @Test
        @DisplayName("差正好一个时区偏移：判为时区错位（vivo 视频截图那种）")
        void exactlyOneShift() {
            assertTrue(ExifReader.looksLikeZoneShift(8 * 60, 8));
        }

        @Test
        @DisplayName("差两个时区偏移：判为加了两次")
        void doubleShift() {
            assertTrue(ExifReader.looksLikeZoneShift(16 * 60, 8));
        }

        @Test
        @DisplayName("差几分钟不是时区问题——那多半是编辑后另存")
        void smallGapIsNotZoneShift() {
            assertFalse(ExifReader.looksLikeZoneShift(5, 8));
            assertFalse(ExifReader.looksLikeZoneShift(42, 8));
        }

        @Test
        @DisplayName("差 8 小时但本机在 UTC+9：不是本机偏移，不判")
        void onlyMatchesLocalOffset() {
            assertFalse(ExifReader.looksLikeZoneShift(8 * 60, 9));
        }

        @Test
        @DisplayName("本机在 UTC：任何小时差都不可能是时区换算")
        void utcHostNeverMatches() {
            assertFalse(ExifReader.looksLikeZoneShift(8 * 60, 0));
        }
    }
}
