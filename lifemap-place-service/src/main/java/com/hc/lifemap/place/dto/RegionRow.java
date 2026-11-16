package com.hc.lifemap.place.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDate;

/**
 * 内部接口 {@code /internal/places/regions} 的一行：一条有效地点落在哪个行政区。
 *
 * <p>用 record 而不是实体：统计侧只要这三列，把 {@code Place} 整个带出去会让调用方
 * 以为可以拿到备注、坐标，接口的边界就糊了。</p>
 *
 * <p>三个字段都可能为 null：用户手填地点时可以不补 adcode，省/市名同理。
 * 约定是「有 adcode 才参与点亮，没有的仍计入地点总数」——统计卡的 placeCount
 * 必须与 {@code GET /api/places} 的 total 对得上，不能因为缺 adcode 就把人删掉。</p>
 *
 * <p>{@code visitedOn} 是 B3 加的：stats 要用它算每个省/市的"最近一次到访"，
 * 而那件事只有拿到逐条日期才做得了 —— 在 place 这边预先按省聚合会把接口变成两套口径。</p>
 *
 * @param adcode  6 位行政区划代码
 * @param province 省名（高德返回的标准名，如「浙江省」）
 * @param city     市名（如「杭州市」）
 * @param visitedOn 到访日期，yyyy-MM-dd；库里的列 NOT NULL，但跨服务仍按可空处理
 */
public record RegionRow(
        String adcode,
        String province,
        String city,
        @JsonFormat(pattern = "yyyy-MM-dd") LocalDate visitedOn) {
}
