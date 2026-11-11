package com.hc.lifemap.stats.dto;

import java.util.List;

/**
 * 一次聚合的完整结果，也是 Redis 里缓存的那个对象（dev_doc §6.4 的 lightup 只是它的前半截）。
 *
 * <p>为什么把 {@code placeCount} 也放进来：统计卡的三个数必须与点亮视图自洽，
 * 而自洽最省事的做法是**只算一次**。若 summary 单独再拉一遍 place，
 * 两次请求之间用户新增了地点，就会出现「点亮 6 个、总数 7 个」的对不上。</p>
 *
 * @param provinces  省级点亮，按 adcode 升序（输出稳定，便于对账与测试）
 * @param cities     市级点亮，按 adcode 升序
 * @param placeCount 有效地点总数，与 {@code GET /api/places} 的 total 同口径
 */
public record StatsSnapshot(List<RegionLightup> provinces, List<RegionLightup> cities, int placeCount) {
}
