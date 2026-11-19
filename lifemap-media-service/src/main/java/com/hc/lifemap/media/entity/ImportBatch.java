package com.hc.lifemap.media.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 导入批次（V2-B / T13）：一次批量导入一个批次，照片先挂在批次上，确认后才绑定成记录。
 *
 * <p>为什么需要它：批量导入要"先传上来、断点续传、整批撤销"。没有批次这一层，
 * 服务端就分不清哪些照片是"还没被确认的暂存"、哪些是"某条记录的照片"，
 * 也就没法在用户传完就忘时统一清理。</p>
 *
 * <p>{@code total} 是前端申领的容量，**不是**实际张数：实际进度一律以 {@code photo}
 * 表按 {@code batch_id} 的计数为准——内存计数在刷新、多标签页之后必然分叉。</p>
 *
 * <p>{@code createdAt} 与 {@code photo.created_at} 同一策略：标 {@code NEVER}，
 * 让 PG 的 {@code DEFAULT now()} 生效，不在 Java 侧造时间。</p>
 */
@Data
@TableName("import_batch")
public class ImportBatch {

    /** 待确认：照片在桶里，还没绑定到任何记录 */
    public static final int PENDING = 0;
    /** 已确认：该批照片都已绑定 place_id，批次行保留仅作追溯 */
    public static final int CONFIRMED = 1;
    /** 已撤销：用户主动放弃，或过期被清理 */
    public static final int REVOKED = 2;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 取值见 {@link #PENDING} / {@link #CONFIRMED} / {@link #REVOKED} */
    private Integer status;

    /** 前端申领的容量，用于"第 n / m 张"的进度展示 */
    private Integer total;

    @TableField(insertStrategy = FieldStrategy.NEVER)
    private OffsetDateTime createdAt;

    private OffsetDateTime confirmedAt;

    /** 到点由对账任务清理（T15）：用户传完就忘，不能一直占着对象存储 */
    private OffsetDateTime expiresAt;
}
