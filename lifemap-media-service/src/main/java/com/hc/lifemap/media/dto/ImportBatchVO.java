package com.hc.lifemap.media.dto;

import java.util.List;

/**
 * 批次详情与进度（V2-B / T14）。
 *
 * <p>{@code uploaded} 是**实际入库张数**，与 {@code total}（前端申领的容量）不是一回事：
 * 申领 60 张只传了 40 张时，进度必须按 {@code uploaded} 走，否则永远到不了 100%。</p>
 *
 * <p>照片列表按 {@code seq} 排（批内顺序），不是插入顺序——并发上传时 id 的先后取决于
 * 谁先提交，而用户看到的应该是他选照片的顺序。</p>
 */
public record ImportBatchVO(
        Long id,
        int status,
        int total,
        int uploaded,
        String expiresAt,
        List<ImportPhotoVO> photos) {
}
