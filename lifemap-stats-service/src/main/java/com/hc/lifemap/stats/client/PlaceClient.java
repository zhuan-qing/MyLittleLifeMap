package com.hc.lifemap.stats.client;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.stats.dto.RegionPageResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * place-service 的内部行政区接口（{@code GET /internal/places/regions}）。
 *
 * <p>为什么要绕这一圈：adcode 与省市名都存在 place_db 里，而 stats 按数据归属规约
 * 不能直连别人的库，只能问 place 要原料；聚合本身（省市计数）留在 stats 做。</p>
 *
 * <p>为什么不用同一个服务的 {@code /codes}：那条是 {@code DISTINCT adcode}，只能回答
 * 「去过哪些区」，拿不到省市名，也算不出「去了几个地方」。点亮面板要的是后者。</p>
 *
 * <p><b>服务名必须与 Nacos 注册名一致</b>（place 的 {@code spring.application.name} 就是
 * {@code place-service}）。写错不会启动失败——要等第一次调用才 503，日志里是
 * 「Load balancer does not contain an instance for the service」。</p>
 *
 * <p><b>故意不写 fallback</b>：拿不到数据时返回空列表，首页会显示「一个地方都没去过」，
 * 比直接报错更误导用户。失败就让异常往上抛，由 {@code StatsExceptionHandler} 统一翻译。</p>
 */
@FeignClient(name = PlaceClient.SERVICE_NAME, path = "/internal/places")
public interface PlaceClient {

    /** 与 place 的 {@code spring.application.name} 逐字一致，改任一边都得同步改另一边。 */
    String SERVICE_NAME = "place-service";

    /**
     * 逐条有效地点的行政区信息，按 id 分页（不是按 adcode 去重）。
     *
     * @param page 页码，从 1 开始；place 侧对 page &lt; 1 返回 10400
     * @param size 每页条数，place 侧会把超过 5000 的压到 5000
     */
    @GetMapping("/regions")
    ApiResponse<RegionPageResponse> regions(@RequestParam("page") int page, @RequestParam("size") int size);
}
