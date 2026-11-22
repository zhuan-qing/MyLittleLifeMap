package com.hc.lifemap.media.dto;

/**
 * 批次里的一张照片（V2-B / T14）。
 *
 * <p>{@code takenAt} 是 ISO-8601 字符串，与 {@code PhotoMetaVO} 同一口径：前端取日期直接
 * {@code slice(0, 10)}，不要经过 {@code Date}——那是 UTC，凌晨会差一天。</p>
 *
 * <p>坐标只给 WGS-84 原值。前端分组用相对距离，同一批同一坐标系就够了；
 * 真要落库时由 place-service 的 {@code resolveCoordinates} 换算，媒体服务不碰坐标系。</p>
 *
 * <p>{@code takenAtSource} 说明 {@code takenAt} 是怎么来的：{@code exif} 是相机写的、
 * 可以信；{@code filename}（微信文件名里的毫秒）、{@code filetime}（文件修改时间）、
 * {@code upload}（上传时刻）都是推定值，导入界面必须标出来让用户能改。
 * V5 之前入库的照片为 null。</p>
 */
public record ImportPhotoVO(
        Long id,
        Integer seq,
        String takenAt,
        Double lngWgs,
        Double latWgs,
        String thumbUrl,
        String takenAtSource) {
}
