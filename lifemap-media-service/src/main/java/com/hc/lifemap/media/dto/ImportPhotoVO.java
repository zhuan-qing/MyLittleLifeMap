package com.hc.lifemap.media.dto;

/**
 * 批次里的一张照片（V2-B / T14）。
 *
 * <p>{@code takenAt} 是 ISO-8601 字符串，与 {@code PhotoMetaVO} 同一口径：前端取日期直接
 * {@code slice(0, 10)}，不要经过 {@code Date}——那是 UTC，凌晨会差一天。</p>
 *
 * <p>坐标只给 WGS-84 原值。前端分组用相对距离，同一批同一坐标系就够了；
 * 真要落库时由 place-service 的 {@code resolveCoordinates} 换算，媒体服务不碰坐标系。</p>
 */
public record ImportPhotoVO(
        Long id,
        Integer seq,
        String takenAt,
        Double lngWgs,
        Double latWgs,
        String thumbUrl) {
}
