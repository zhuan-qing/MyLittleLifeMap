package com.hc.lifemap.stats.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDate;
import java.util.List;

/**
 * {@code GET /internal/places/regions} 的 data 部分。
 *
 * <p>一行 = 一条有效地点，**不去重**：同城三个区就是三行，点亮计数要的就是这个口径
 * （用户看到「杭州 3」指去了 3 个地方）。</p>
 *
 * @param regions 本页逐条行政区信息
 * @param total   全部有效地点数（含没有 adcode 的），与 {@code GET /api/places} 的 total 同口径
 */
public record RegionPageResponse(List<Region> regions, long total) {

    /**
     * @param adcode    6 位行政区划代码，可能为 null（手填地点没补 adcode）
     * @param province  省名，可能为 null
     * @param city      市名，可能为 null
     * @param visitedOn 到访日期（B3 加的），聚合"最近一次到访"用；旧版 place 不返回时为 null
     */
    public record Region(
            String adcode,
            String province,
            String city,
            @JsonFormat(pattern = "yyyy-MM-dd") LocalDate visitedOn) {
    }

    /** 空页判定：翻页循环的终止条件，越界页与空库都靠它收尾。 */
    public boolean isEmpty() {
        return regions == null || regions.isEmpty();
    }
}
