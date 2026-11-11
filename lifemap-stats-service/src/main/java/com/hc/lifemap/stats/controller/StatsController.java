package com.hc.lifemap.stats.controller;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.stats.dto.LightupResponse;
import com.hc.lifemap.stats.dto.StatsSummary;
import com.hc.lifemap.stats.service.StatsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统计接口。网关按 {@code /api/stats/**} 路由过来，用户身份已在网关校验过，
 * 这里不再重复鉴权（服务之间内网直连）。
 *
 * <p>路径带 {@code /api} 前缀是既定契约（dev_doc §6.1），不是笔误：网关只剥不补，
 * 下游服务自己也按完整路径暴露，直连 8083 与经网关 8080 打的是同一串 URL。</p>
 */
@RestController
@RequestMapping("/api/stats")
public class StatsController {

    private final StatsService statsService;

    public StatsController(StatsService statsService) {
        this.statsService = statsService;
    }

    /** 省市两级点亮列表与计数（dev_doc §6.4）。 */
    @GetMapping("/lightup")
    public ApiResponse<LightupResponse> lightup() {
        return ApiResponse.ok(LightupResponse.from(statsService.snapshot()));
    }

    /**
     * 首页三张统计卡：去过几个省、几个市、几条记录（dev_doc §6.4）。
     *
     * <p>与 {@link #lightup} 读的是同一份快照（同一份 Redis 缓存），所以左边列表、
     * 中间地图、右边统计卡的数永远对得上。</p>
     */
    @GetMapping("/summary")
    public ApiResponse<StatsSummary> summary() {
        return ApiResponse.ok(statsService.summary());
    }
}
