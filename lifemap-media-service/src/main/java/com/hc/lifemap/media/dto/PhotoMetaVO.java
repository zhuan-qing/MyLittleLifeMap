package com.hc.lifemap.media.dto;

import com.hc.lifemap.media.image.PhotoMeta;

/**
 * 解析接口的返回值：一张照片能被业务用上的元数据。
 *
 * <p>每个字段独立可空——"有时间没坐标"和"有坐标没时间"都是正常结果，不是错误。
 * {@code hasGps} / {@code hasTakenAt} 单独给出来，是为了前端不必靠"字段是否为 null"去猜
 * 语义（JSON 里 null 与"没这个键"在前端看起来一样）。</p>
 *
 * <p>{@code takenAt} 是 ISO-8601 字符串，带偏移（如 {@code 2026-10-02T14:32+08:00}）；
 * 前端只取日期部分填到访日期，不要经过 {@code toISOString()}——那是 UTC，凌晨会差一天。</p>
 *
 * @param hint 给用户看的一句话，只在值可能是猜的时给出（如"原片未写时区"）；正常为 null
 */
public record PhotoMetaVO(
        String takenAt,
        Double lngWgs,
        Double latWgs,
        boolean hasGps,
        boolean hasTakenAt,
        Integer orientation,
        Integer width,
        Integer height,
        String hint) {

    public static PhotoMetaVO from(PhotoMeta meta) {
        return new PhotoMetaVO(
                meta.exif().takenAt() == null ? null : meta.exif().takenAt().toString(),
                meta.lngWgs(),
                meta.latWgs(),
                meta.hasGps(),
                meta.hasTakenAt(),
                meta.exif().orientation(),
                meta.exif().width(),
                meta.exif().height(),
                meta.hint());
    }
}
