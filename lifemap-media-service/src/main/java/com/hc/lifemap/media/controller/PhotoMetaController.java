package com.hc.lifemap.media.controller;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.media.dto.PhotoMetaVO;
import com.hc.lifemap.media.image.ExifReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 照片元数据解析：{@code POST /api/photos/metadata}，单文件，只读。
 *
 * <p><b>不落库、不写对象存储。</b>用户可能解析完就放弃，照片不该已经在桶里留一份孤儿；
 * 这也是"解析"和"上传"必须是两个接口的根本原因。</p>
 *
 * <p><b>为什么没有 service 层：</b>这里没有编排——校验三个条件、读一次字节、映射成 VO，
 * 全部在十几行里。抽一层只会多一个只有一处调用的转发类。等出现第二个调用方（比如批量导入
 * 要复用），再抽不迟。</p>
 *
 * <p><b>路径为什么是 /api/photos/metadata：</b>网关给 media 的路由谓词覆盖
 * {@code /api/places/{id}/photos} 与 {@code /api/photos/**}（仅 POST 与 DELETE 两种方法），
 * 这条路径天然命中，不需要改网关配置，也就不必同步 Nacos 里那份路由表。</p>
 *
 * <p><b>为什么只收 JPG / PNG：</b>HEIC 已决策不收（V1 不做转码），而 JDK 的 ImageIO 本来就
 * 解不了 HEIC。与其让用户看到"解析失败"，不如在门口说清"该格式不支持识别，请手动填写"。</p>
 */
@RestController
public class PhotoMetaController {

    private static final Logger log = LoggerFactory.getLogger(PhotoMetaController.class);

    /** 与上传同口径（PhotoUploadService 的 20MB）；改这里要同步那边。 */
    private static final long MAX_BYTES = 20L * 1024 * 1024;

    private final ExifReader exifReader;

    public PhotoMetaController(ExifReader exifReader) {
        this.exifReader = exifReader;
    }

    @PostMapping(path = "/api/photos/metadata", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<PhotoMetaVO> metadata(@RequestParam(name = "file", required = false) MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return ApiResponse.fail(ErrorCode.BAD_REQUEST, "没有收到文件，字段名应为 file");
        }
        if (file.getSize() > MAX_BYTES) {
            return ApiResponse.fail(ErrorCode.PAYLOAD_TOO_LARGE,
                    "单张不超过 20MB，当前 " + (file.getSize() / 1024 / 1024) + "MB");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            log.warn("元数据解析读不出文件内容: {}", e.toString());
            return ApiResponse.fail(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "文件读不出来");
        }

        // 用魔数而不是 ImageIO.read：后者会把整张图解成 BufferedImage，
        // 一张 20MB / 5000 万像素的图能吃掉几百 MB 堆，而我们只需要文件头。
        if (!isJpegOrPng(bytes)) {
            return ApiResponse.fail(ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                    "只识别 JPG / PNG；HEIC 与截图不支持自动识别，请手动填写");
        }

        return ApiResponse.ok(PhotoMetaVO.from(exifReader.readPhotoMeta(bytes)));
    }

    /** JPEG 以 FF D8 开头，PNG 以 89 50 4E 47 开头（\x89PNG）。 */
    private static boolean isJpegOrPng(byte[] bytes) {
        boolean jpeg = bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8;
        boolean png = bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G';
        return jpeg || png;
    }
}
