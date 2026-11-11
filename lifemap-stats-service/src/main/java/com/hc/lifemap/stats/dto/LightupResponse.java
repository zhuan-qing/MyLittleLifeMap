package com.hc.lifemap.stats.dto;

import java.util.List;

/**
 * {@code GET /api/stats/lightup} 的响应体（dev_doc §6.4）。
 *
 * <p>只有省、市两级列表，不含 placeCount：那个数归 {@code /api/stats/summary}，
 * 两个端点各管一件事，前端不用在一个响应里挑字段。</p>
 *
 * @param provinces 省级点亮列表
 * @param cities    市级点亮列表
 */
public record LightupResponse(List<RegionLightup> provinces, List<RegionLightup> cities) {

    public static LightupResponse from(StatsSnapshot snapshot) {
        return new LightupResponse(snapshot.provinces(), snapshot.cities());
    }
}
