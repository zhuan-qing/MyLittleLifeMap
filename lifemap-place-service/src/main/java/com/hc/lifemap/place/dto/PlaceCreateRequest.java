package com.hc.lifemap.place.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 新增地点的入参（dev_doc §6.3 的 POST 契约）。
 *
 * <p>坐标用 {@link BigDecimal} 而不是 double：{@code NUMERIC(10,6)} 的末位在 double
 * 序列化/反序列化里会抖，抖一次就是地图上偏出几十米。</p>
 *
 * <p><b>坐标二选一即可</b>：传 lngWgs/latWgs 就以它为 WGS-84 真值、正算 GCJ；只传 lng/lat
 * 就当它是 GCJ 真值、反解 WGS。照片导入只带 WGS（EXIF 原值），地图选点只带 GCJ，两条路
 * 都合法。字段级这里只管范围校验，"成对出现"由 {@code resolveCoordinates} 兜——它也服务
 * 内部接口，比注解更难绕过。</p>
 *
 * <p><b>评分从 v3.4 起必填</b>：{@code rating} 加了 {@code @NotNull}。空评分会让"先存下来
 * 回头再补"永远不补，而筛选与统计里的"无评分"档位只为历史数据保留——库层仍允许 NULL，
 * 不回头清洗既有记录，只在新增入口收紧。编辑走的是 PUT 的局部更新，不受这条影响。</p>
 *
 * @param adcode 允许空串（表单没选行政区时传 {@code ""}）；正则写成 {@code ^$|\d{6}}
 *               就是为了让空串先过校验，别在库里撞 CHECK 约束
 */
public record PlaceCreateRequest(
        @NotBlank(message = "地点名称不能为空")
        @Size(max = 200, message = "地点名称不能超过 200 字")
        String name,

        @DecimalMin(value = "-180", message = "经度必须在 -180 到 180 之间")
        @DecimalMax(value = "180", message = "经度必须在 -180 到 180 之间")
        BigDecimal lng,

        @DecimalMin(value = "-90", message = "纬度必须在 -90 到 90 之间")
        @DecimalMax(value = "90", message = "纬度必须在 -90 到 90 之间")
        BigDecimal lat,

        @DecimalMin(value = "-180", message = "WGS 经度必须在 -180 到 180 之间")
        @DecimalMax(value = "180", message = "WGS 经度必须在 -180 到 180 之间")
        BigDecimal lngWgs,

        @DecimalMin(value = "-90", message = "WGS 纬度必须在 -90 到 90 之间")
        @DecimalMax(value = "90", message = "WGS 纬度必须在 -90 到 90 之间")
        BigDecimal latWgs,

        @Pattern(regexp = "^$|\\d{6}", message = "行政区划代码必须是 6 位数字")
        String adcode,

        @Size(max = 64, message = "省份名过长")
        String province,

        @Size(max = 64, message = "城市名过长")
        String city,

        @NotNull(message = "到访日期不能为空")
        @PastOrPresent(message = "到访日期不能晚于今天")
        @JsonFormat(pattern = "yyyy-MM-dd")
        LocalDate visitedOn,

        @NotNull(message = "评分不能为空")
        @Min(value = 1, message = "评分只能是 1 到 5")
        @Max(value = 5, message = "评分只能是 1 到 5")
        Integer rating,

        @Size(max = 500, message = "笔记不能超过 500 字")
        String note) {
}
