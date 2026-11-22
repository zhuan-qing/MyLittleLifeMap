package com.hc.lifemap.media.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * photo 表映射：一张照片的元数据，物理文件在对象存储。
 *
 * <p>四列各管一件事：{@code object_key} 原图（永不修改）、{@code webp_key} 2048px 详情大图、
 * {@code mid_key} 1200px 中等图、{@code thumb_key} 480px 缩略图；四个对象同桶不同前缀、
 * 共用同一个 uuid 基名。</p>
 *
 * <p>{@code mid_key} 是 V4 加的，存量照片可能为 NULL —— 那时前端回落 2048 档，
 * 后台 {@code PhotoMidBackfillJob} 会补上。</p>
 *
 * <p>{@code bytes} 存的是**原图**大小，不是派生图——它要回答"这条记录占了多少磁盘"。
 * 时间统一用 {@link OffsetDateTime}：{@code LocalDateTime} 会被 JDBC 按本地时区转一次，漂 8 小时。</p>
 *
 * <p>{@code created_at} 标 {@code insertStrategy = NEVER}，插入时不带该列，让 PG 的
 * {@code DEFAULT now()} 生效——否则 MP 会把 Java 侧的 null 写进去，撞 NOT NULL。</p>
 */
@Data
@TableName("photo")
public class Photo {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 跨库引用 place 的地点 ID，不建外键（数据归属原则）。暂存期间为空，确认后回填。 */
    private Long placeId;

    /**
     * 所属导入批次（V2-B）。识别阶段照片还没有地点，先挂在批次上；确认后置空。
     *
     * <p>{@code placeId} 与它是"二选一非空"，由表上的 {@code ck_photo_owner} 保证——
     * 两边都为空的照片谁也不会去清理，会成为永久孤儿。</p>
     */
    private Long batchId;

    /** 批内顺序。撤销或恢复时按它还原原始排列，不依赖上传完成顺序。 */
    private Integer batchSeq;

    private String objectKey;

    private String webpKey;

    /** 1200px 中等图；V4 之前入库的老照片为 null，由回填任务补齐。 */
    private String midKey;

    private String thumbKey;

    private Integer width;

    private Integer height;

    /** 原图字节数。 */
    private Long bytes;

    /** 拍摄时间。四级回落见 {@code TakenAtResolver}：EXIF → 微信文件名毫秒 → 文件时间 → 上传时刻。 */
    private OffsetDateTime takenAt;

    /**
     * {@code taken_at} 是从哪来的：exif / filename / filetime / upload。
     *
     * <p>存下来的理由只有一条：**错的时间要能被认出来**。以前没有这一列，EXIF 缺失的图被
     * 悄悄记成上传时刻，界面上和真时间长得一模一样。有了它，导入页就能在那条记录上标一句
     * "按文件时间推定，可以改"。V5 之前入库的老照片为 null（当时只有 EXIF 与 now() 两种，
     * 已经无从分辨）。</p>
     */
    private String takenAtSource;

    /**
     * EXIF 里的 WGS-84 经度原值；没有 GPS 时为 null。
     *
     * <p>**不在这里换算 GCJ**：坐标系转换只属于 place-service 的 {@code resolveCoordinates}，
     * 媒体服务一碰，同一个地点就会出现两个换算结果。</p>
     */
    private BigDecimal lngWgs;

    /** EXIF 里的 WGS-84 纬度原值 */
    private BigDecimal latWgs;

    @TableField(insertStrategy = FieldStrategy.NEVER)
    private OffsetDateTime createdAt;

    /** 软删标记，非空即不可见；对象由对账任务清理。 */
    private OffsetDateTime deletedAt;
}
