package com.hc.lifemap.stats.controller;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.stats.cache.LightupCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 只对内网的点亮缓存维护接口（B4）。
 *
 * <p><b>为什么需要它</b>：place 的写操作（新增/修改/软删）会改变省市点亮的口径，
 * 而 stats 的快照缓存有 5 分钟 TTL。没有失效入口时，"删掉最后一条记录"之后
 * 省份色块还会亮最多 5 分钟——用户会认为删除没生效。让 place 在写成功后调这里，
 * 把"写 → 可见"的窗口从 5 分钟压到一次请求往返。</p>
 *
 * <p><b>为什么是 place 调 stats，而不是 stats 监听写事件</b>：写路径只有 place 一处，
 * 直接同步调用最省事，失败也只是退化回 TTL；上消息队列换来的是两套投递语义、
 * 一份重试队列，为一个 5 分钟缓存不值得。</p>
 *
 * <p><b>网关不路由 {@code /internal/**}</b>：这个接口没有鉴权，暴露到公网等于给任何人
 * 一个"让所有统计缓存失效"的开关，可以被用来打穿缓存、把压力全压给 place。
 * 与 place 的 {@code /internal/places/**} 同一约定。</p>
 */
@RestController
@RequestMapping("/internal/stats")
public class InternalStatsController {

    private static final Logger log = LoggerFactory.getLogger(InternalStatsController.class);

    private final LightupCache cache;

    public InternalStatsController(LightupCache cache) {
        this.cache = cache;
    }

    /**
     * 丢弃当前点亮快照。
     *
     * <p>幂等：key 不存在时 DELETE 也是成功的，重复调用没有副作用。
     * 总是返回 code=0 —— 缓存没清掉不该让调用方的写操作感知失败，
     * 只在这里留一条日志（{@link LightupCache} 自己已按降级状态节流告警）。</p>
     */
    @DeleteMapping("/lightup")
    public ApiResponse<Void> evictLightup() {
        boolean evicted = cache.evict();
        log.info("收到点亮缓存失效请求: 已删除={}", evicted);
        return ApiResponse.ok();
    }
}
