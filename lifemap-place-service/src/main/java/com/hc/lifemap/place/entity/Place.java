package com.hc.lifemap.place.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * place 表映射：一条到访记录。
 *
 * <p>三个类型选择定死不再改（dev_doc §5.4）：{@code NUMERIC(10,6)} → {@link BigDecimal}
 * （double 会丢末位），{@code DATE} → {@link LocalDate}，{@code TIMESTAMPTZ} →
 * {@link OffsetDateTime}（用 {@code LocalDateTime} 会被 JDBC 按时区转一次，漂 8 小时）。</p>
 *
 * <p>{@code created_at/updated_at} 标 {@code insertStrategy = NEVER}：插入时不带这两列，
 * 让 PG 的 {@code DEFAULT now()} 生效；不标的话 MP 会把 Java 侧的 null 写进去，直接违反 NOT NULL。</p>
 */
@Data
@TableName("place")
public class Place {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    /** 经度；{@code lng/lat} 同为 GCJ-02，高德底图直接使用。 */
    private BigDecimal lng;

    private BigDecimal lat;

    /** 经度；{@code lngWgs/latWgs} 同为 WGS-84 原始值（EXIF / 点击取点），换底图时才用。 */
    private BigDecimal lngWgs;

    private BigDecimal latWgs;

    /** 6 位行政区划代码，省市点亮完全由它推导。 */
    private String adcode;

    private String province;

    private String city;

    private LocalDate visitedOn;

    private Integer rating;

    private String note;

    @TableField(insertStrategy = FieldStrategy.NEVER)
    private OffsetDateTime createdAt;

    @TableField(insertStrategy = FieldStrategy.NEVER)
    private OffsetDateTime updatedAt;

    /**
     * 0 草稿 / 1 正式（V2-C）。
     *
     * <p>草稿是"已经落库但不对外可见"：不进时间轴、不进统计、不进导出，等用户补齐
     * 名称与评分后再确认。它和软删不同——草稿还要在"待补清单"里出现，软删的不该出现。</p>
     *
     * <p>为什么不用 adcode 为空来代表草稿：统计侧遇到无 adcode 只是跳过点亮，
     * 仍然会把它算进总数，数字就对不上了。</p>
     */
    private Integer status;

    /** 软删时间，null 表示有效。查询显式带 is null 条件，不用 {@code @TableLogic}。 */
    private OffsetDateTime deletedAt;

    /** 草稿：已落库但对外不可见 */
    public static final int DRAFT = 0;
    /** 正式：正常记录 */
    public static final int CONFIRMED = 1;
}
