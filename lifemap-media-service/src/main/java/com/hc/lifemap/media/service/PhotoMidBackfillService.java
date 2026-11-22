package com.hc.lifemap.media.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.hc.lifemap.media.config.S3Properties;
import com.hc.lifemap.media.entity.Photo;
import com.hc.lifemap.media.image.ExifReader;
import com.hc.lifemap.media.image.ImagePipeline;
import com.hc.lifemap.media.image.PhotoMeta;
import com.hc.lifemap.media.mapper.PhotoMapper;
import com.hc.lifemap.media.storage.S3Storage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * 存量照片补 1200px 中间档（V4）。
 *
 * <p>为什么要回填：V4 之前入库的照片只有 2048 / 480 两档，详情页的竖图（420 宽）
 * 仍然要下 2048 的长边。回填不迁移数据、不改原图，只是<strong>补一个对象 + 写一列</strong>，
 * 失败也不影响显示（前端回落 2048）。</p>
 *
 * <p>为什么按批跑而不是一次全量：一张图要解码 + 缩放 + 编码，几十张连着跑会占满 CPU、
 * 把正在用的详情接口拖慢。每轮 {@code batch} 张、跑完就停，下一轮由定时任务接上——
 * 个人相册的量级下几轮就清空了。</p>
 *
 * <p>为什么失败只记日志：原图可能已经不在桶里（手工删过）、可能解不开（早期 PNG 特例）。
 * 这类照片重试多少次都不会成功，但也不该让整轮中断；跳过它，让后面的照片继续补。</p>
 */
@Service
public class PhotoMidBackfillService {

    private static final Logger log = LoggerFactory.getLogger(PhotoMidBackfillService.class);

    private final PhotoMapper photoMapper;
    private final S3Storage storage;
    private final S3Properties properties;
    private final ExifReader exifReader;
    private final ImagePipeline pipeline;

    public PhotoMidBackfillService(PhotoMapper photoMapper, S3Storage storage, S3Properties properties,
                                   ExifReader exifReader, ImagePipeline pipeline) {
        this.photoMapper = photoMapper;
        this.storage = storage;
        this.properties = properties;
        this.exifReader = exifReader;
        this.pipeline = pipeline;
    }

    /** 跑一批：取 {@code limit} 张缺中间档的照片逐张补齐。 */
    public BackfillReport backfill(int limit) {
        List<Photo> missing = photoMapper.selectMissingMid(limit);
        if (missing.isEmpty()) {
            return new BackfillReport(0, 0, 0);
        }

        int done = 0;
        int failed = 0;
        for (Photo photo : missing) {
            try {
                if (backfillOne(photo)) {
                    done++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("中间档回填失败，跳过: photoId={} key={} err={}",
                        photo.getId(), photo.getObjectKey(), e.toString());
            }
        }

        log.info("中间档回填: 取={} 成功={} 失败={}", missing.size(), done, failed);
        return new BackfillReport(missing.size(), done, failed);
    }

    /**
     * 补一张。返回 false 表示这张在跑的过程中被别人补上了（条件更新影响 0 行）。
     *
     * @throws RuntimeException 原图读不到、解不开、编码失败、对象写不进——由调用方跳过
     */
    private boolean backfillOne(Photo photo) {
        byte[] original = readOriginal(photo.getObjectKey());
        PhotoMeta meta = exifReader.readPhotoMeta(original);
        ImagePipeline.Rendered mid = pipeline.deriveMid(original, meta.exif());

        String key = midKeyFor(photo.getObjectKey(), mid.extension());
        storage.put(key, new ByteArrayInputStream(mid.bytes()), mid.bytes().length, mid.contentType());

        // 条件里再判一次 isNull(midKey)：并发跑两轮时，后到的那个不该覆盖前一个的结果
        int affected = photoMapper.update(null, Wrappers.<Photo>lambdaUpdate()
                .eq(Photo::getId, photo.getId())
                .isNull(Photo::getMidKey)
                .set(Photo::getMidKey, key));
        if (affected == 0) {
            // 对象已经写进去了、库却没更新：可能是并发补的同一张，也可能是这条刚被删。
            // 两种情况都不需要回滚 —— 多出来的对象会被对账任务当孤儿清掉（它有 liveKeys 兜底）
            log.info("中间档已存在，跳过落库: photoId={} key={}", photo.getId(), key);
            return false;
        }
        return true;
    }

    private byte[] readOriginal(String objectKey) {
        try (InputStream in = storage.get(objectKey)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("读取原图失败: " + objectKey, e);
        }
    }

    /**
     * 由原图 key 推出中间档 key。
     *
     * <p>上传时四个对象共用同一个 uuid 基名、只换前缀与扩展名：
     * {@code originals/2026/11/<uuid>.jpg} → {@code mids/2026/11/<uuid>.webp}。
     * 不能拿 {@code webpKey} 替换前缀了事——它是 2048 档的扩展名，编码器降级时可能是 jpg。</p>
     */
    private String midKeyFor(String objectKey, String extension) {
        int slash = objectKey.indexOf('/');
        String rest = slash >= 0 ? objectKey.substring(slash + 1) : objectKey;
        int dot = rest.lastIndexOf('.');
        if (dot >= 0) {
            rest = rest.substring(0, dot);
        }
        return properties.midPrefix() + "/" + rest + "." + extension;
    }

    /**
     * 一轮回填的结果。
     *
     * @param scanned 本轮取到的待补张数
     * @param done    真正补齐的张数
     * @param failed  失败跳过的张数（下轮会再试，直到原图被清掉）
     */
    public record BackfillReport(int scanned, int done, int failed) {
    }
}
