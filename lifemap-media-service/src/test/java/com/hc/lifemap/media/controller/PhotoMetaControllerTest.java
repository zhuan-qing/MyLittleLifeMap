package com.hc.lifemap.media.controller;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.media.dto.PhotoMetaVO;
import com.hc.lifemap.media.image.ExifReader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 解析接口的门口规则：只收 JPG / PNG、空文件与缺参报 10400。
 *
 * <p>不起 Spring 上下文——这里验的是"进 controller 之后怎么判"，参数绑定与 multipart
 * 解析由框架负责，测它们等于测 Spring。{@code MockMultipartFile} 就够用。</p>
 *
 * <p><b>为什么专门有用例守 HEIC：</b>这是已拍板的 B 方案（识别入口不收 HEIC）。若哪天有人
 * 顺手把 heic 加回白名单，这条会红，提醒他先看
 * {@code .workbuddy/design/photo-import-v1-cards.md} §11.2 的决策与理由。</p>
 */
class PhotoMetaControllerTest {

    private final PhotoMetaController controller = new PhotoMetaController(new ExifReader());

    @Test
    @DisplayName("无 EXIF 的 PNG：返回成功但各字段为空，不是错误")
    void pngWithoutExifReturnsEmptyMeta() throws Exception {
        ApiResponse<PhotoMetaVO> resp = controller.metadata(png());

        assertEquals(ErrorCode.OK.code(), resp.code());
        assertFalse(resp.data().hasGps());
        assertFalse(resp.data().hasTakenAt());
    }

    @Test
    @DisplayName("改了后缀的文本：按不支持的文件类型拒掉")
    void textDisguisedAsImageIsRejected() {
        MockMultipartFile fake = new MockMultipartFile("file", "a.jpg", "image/jpeg",
                "这不是图片".getBytes());

        ApiResponse<PhotoMetaVO> resp = controller.metadata(fake);

        assertEquals(ErrorCode.UNSUPPORTED_MEDIA_TYPE.code(), resp.code());
        assertNull(resp.data());
        assertTrue(resp.message().contains("JPG / PNG"), "文案要告诉用户收哪些格式");
    }

    @Test
    @DisplayName("HEIC：明确说不支持识别，而不是含糊的解析失败")
    void heicIsRejectedWithExplicitMessage() {
        // HEIC 的容器头：长度 + 'ftyp' + brand
        byte[] heic = {0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c'};
        MockMultipartFile file = new MockMultipartFile("file", "IMG_0001.HEIC", "image/heic", heic);

        ApiResponse<PhotoMetaVO> resp = controller.metadata(file);

        assertEquals(ErrorCode.UNSUPPORTED_MEDIA_TYPE.code(), resp.code());
        assertTrue(resp.message().contains("HEIC"));
    }

    @Test
    @DisplayName("空文件：10400，不退化成没有元数据")
    void emptyFileIsRejected() {
        MockMultipartFile empty = new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[0]);

        assertEquals(ErrorCode.BAD_REQUEST.code(), controller.metadata(empty).code());
    }

    @Test
    @DisplayName("没传文件：10400")
    void missingFileIsRejected() {
        assertEquals(ErrorCode.BAD_REQUEST.code(), controller.metadata(null).code());
    }

    private static MockMultipartFile png() throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return new MockMultipartFile("file", "a.png", "image/png", out.toByteArray());
    }
}
