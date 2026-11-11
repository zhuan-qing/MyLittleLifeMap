package com.hc.lifemap.stats.client;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.stats.dto.CodesResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * place-service 的内部 adcode 接口（对应 P1-T12 的 {@code GET /internal/places/codes}）。
 *
 * <p>为什么要绕这一圈：adcode 存在 place_db 里，而 stats 按数据归属规约不能直连别人的库，
 * 只能问 place 要原料；聚合本身（省市计数）留在 stats 做。</p>
 *
 * <p><b>服务名必须与 Nacos 注册名一致</b>（place 的 {@code spring.application.name} 就是
 * {@code place-service}）。写错不会启动失败——要等第一次调用才 503，日志里是
 * 「Load balancer does not contain an instance for the service」。</p>
 *
 * <p><b>故意不写 fallback</b>：拿不到 adcode 时返回空列表，首页会显示「一个地方都没去过」，
 * 比直接报错更误导用户。失败就让异常往上抛，由 T02 的出口统一翻译。</p>
 */
@FeignClient(name = PlaceClient.SERVICE_NAME, path = "/internal/places")
public interface PlaceClient {

    /** 与 place 的 {@code spring.application.name} 逐字一致，改任一边都得同步改另一边。 */
    String SERVICE_NAME = "place-service";

    /**
     * 去重后的有效 adcode 分页（软删记录与 adcode 为 null 的记录已在 place 侧排除）。
     *
     * @param page 页码，从 1 开始；place 侧对 page &lt; 1 直接返回 10400
     * @param size 每页条数，place 侧会把超过 5000 的压到 5000
     */
    @GetMapping("/codes")
    ApiResponse<CodesResponse> codes(@RequestParam("page") int page, @RequestParam("size") int size);
}
