package com.hc.lifemap.place.dto;

import com.hc.lifemap.place.client.MediaPhotoVO;

/**
 * 详情页的一张照片（B2）。字段与 media 的 {@code PhotoVO} 一致。
 *
 * <p>为什么不直接把 {@code client.MediaPhotoVO} 当响应体返回：那一份是"media 给什么我收什么"
 * 的反序列化目标，media 改字段时它跟着改；而这一份是对前端的公开契约，改之前要先想清楚
 * 前端怎么办。两者分开，跨服务的形状变化不会直接漏到 API 上。</p>
 *
 * <p>{@code thumbUrl} / {@code midUrl} / {@code webpUrl} 都是**预签名地址**，默认 1 小时过期：
 * 前端不要把它存进 localStorage 或写进导出的 JSON。</p>
 *
 * <p>{@code midUrl} 可能为 null（V4 之前的存量照片还没补 1200 档），前端回落 {@code webpUrl}。</p>
 */
public record PlacePhotoVO(Long id, String thumbUrl, String midUrl, String webpUrl,
                           Integer width, Integer height) {

    public static PlacePhotoVO from(MediaPhotoVO photo) {
        return new PlacePhotoVO(photo.id(), photo.thumbUrl(), photo.midUrl(), photo.webpUrl(),
                photo.width(), photo.height());
    }
}
