package com.hc.lifemap.stats.dto;

/**
 * {@code GET /api/stats/summary} 的响应体：首页三张统计卡（dev_doc §6.4）。
 *
 * <p>三个数来自同一份 {@link StatsSnapshot}，所以恒有
 * {@code provinceCount ≤ cityCount}（每个省至少含一个市）且
 * {@code placeCount} 与地点列表的 total 一致——这不是靠两次查询对齐出来的，
 * 是同一份数据算出来的必然结果。</p>
 *
 * @param provinceCount 去过的省数，= 省级点亮列表长度
 * @param cityCount     去过的市数，= 市级点亮列表长度
 * @param placeCount    地点总条数（含没有 adcode 的）
 */
public record StatsSummary(int provinceCount, int cityCount, int placeCount) {

    public static StatsSummary from(StatsSnapshot snapshot) {
        return new StatsSummary(snapshot.provinces().size(), snapshot.cities().size(), snapshot.placeCount());
    }
}
