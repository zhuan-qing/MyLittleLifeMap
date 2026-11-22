package com.hc.lifemap.place.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * media 内部接口返回的照片，字段与 {@code media.dto.PhotoVO} 逐字对齐。
 *
 * <p>为什么不复用 media 的类：两个服务各自独立打包部署，互相引 jar 会把"能不能单独上线"
 * 这件事绑死。跨服务只共享 JSON 形状，代码各写一份——多十来行，换来的是谁都能单独改。</p>
 *
 * <p>{@code ignoreUnknown = true}：media 以后加字段（比如 {@code blurHash}）时，place 的列表
 * 不该因为不认识那个字段就整体反序列化失败。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MediaPhotoVO(Long id, String thumbUrl, String midUrl, String webpUrl,
                           Integer width, Integer height) {
}
