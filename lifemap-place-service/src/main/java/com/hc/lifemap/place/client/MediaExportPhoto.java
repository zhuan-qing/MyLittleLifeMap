package com.hc.lifemap.place.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.OffsetDateTime;

/**
 * media 内部导出清单的一行（{@code GET /internal/photos/all}）。
 *
 * <p>与 {@link MediaPhotoVO} 的分工：那个面向"详情页要显示"，字段是两档签名地址；这个面向
 * "打包要下载原图"，字段是对象 key 与字节数。同一个媒体资源、两种用途，故意分开写——
 * 合成一个类的话，详情页会莫名其妙多出 {@code objectKey}（半公开的内部路径）与 {@code bytes}。</p>
 *
 * <p>字段名与 media 侧 {@code InternalPhotoController.ExportPhoto} 逐字对齐；{@code ignoreUnknown}
 * 让 media 以后加字段时这里不至于整体反序列化失败。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MediaExportPhoto(Long id, Long placeId, String objectKey, String thumbKey,
                               Integer width, Integer height, Long bytes, OffsetDateTime takenAt,
                               String takenAtSource) {
}
