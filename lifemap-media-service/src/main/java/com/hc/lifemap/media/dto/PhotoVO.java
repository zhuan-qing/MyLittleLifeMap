package com.hc.lifemap.media.dto;

/**
 * 上传结果 / 详情页的一张照片。
 *
 * <p>三档地址各服务一类画框（V4 起）：{@code thumbUrl} 480 缩略、{@code midUrl} 1200 中等、
 * {@code webpUrl} 2048 大图。前端按容器宽 × DPR 选档，别再让 240px 的格子去下 2048。</p>
 *
 * <p>{@code midUrl} 可能为 null：V4 之前入库的老照片还没补中间档（{@code PhotoMidBackfillJob}
 * 会补）。前端拿到 null 直接回落 {@code webpUrl}，显示不受影响。</p>
 */
public record PhotoVO(Long id, String thumbUrl, String midUrl, String webpUrl,
                      Integer width, Integer height) {
}
