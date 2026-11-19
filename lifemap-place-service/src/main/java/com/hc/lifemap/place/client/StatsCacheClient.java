package com.hc.lifemap.place.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.DeleteMapping;

/**
 * stats-service 的点亮缓存维护接口（B4）。
 *
 * <p>与 {@link MediaPhotoClient} 不同，这里没有返回体要解析：调用方只关心
 * "请求有没有到达"。因此方法声明成 {@code void}，Feign 读完状态码就丢弃 body。
 * 内部接口失败会抛 {@code FeignException}，由 {@code StatsCacheInvalidator} 统一吞掉。</p>
 *
 * <p>服务名必须与 stats 的 {@code spring.application.name} 逐字一致
 * （{@code stats-service}），改一边就得改另一边。</p>
 */
@FeignClient(name = StatsCacheClient.SERVICE_NAME, path = "/internal/stats")
public interface StatsCacheClient {

    String SERVICE_NAME = "stats-service";

    /**
     * 丢弃当前点亮快照，让下一次读重算。
     *
     * <p>幂等：重复调用、key 已过期都返回成功。它不保证"清完之后读到的一定是新数据"——
     * 并发写入仍可能把旧快照回填，那属于 5 分钟 TTL 的残留窗口，不是这条链路的职责。</p>
     */
    @DeleteMapping("/lightup")
    void evictLightup();
}
