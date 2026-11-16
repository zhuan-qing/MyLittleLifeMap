package com.hc.lifemap.place.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * media-service 的内部照片接口（{@code GET /internal/photos/by-place-ids}）。
 *
 * <p>B1 要解决的是：列表里每条记录都该显示"几张照片"和一张封面，而照片在 media_db，
 * place 按数据归属原则不直连别人的库，只能问 media 要。</p>
 *
 * <p><b>返回体不套 {@code ApiResponse}</b>：那是内部数据契约，不是给前端的响应，
 * 所以这里的返回类型就是裸 map，别照着对外接口的样子包一层。</p>
 *
 * <p><b>故意不写 fallback</b>：列表页照片信息属于"锦上添花"，拿不到时应该继续把列表给出去；
 * 但降级逻辑放在 {@code PlaceQueryService} 里用 try/catch 做，而不是 Feign 的 fallback ——
 * Feign 的 fallback 要引入 circuit breaker（额外依赖 + 额外状态机），对一个"失败就留空"的
 * 场景太重了。</p>
 */
@FeignClient(name = MediaPhotoClient.SERVICE_NAME, path = "/internal/photos")
public interface MediaPhotoClient {

    /** 必须与 media 的 {@code spring.application.name} 逐字一致，改一边就得改另一边。 */
    String SERVICE_NAME = "media-service";

    /** 与 media 侧 {@code MAX_IDS} 一致：超过会 400，调用方要自己分片。 */
    int MAX_IDS = 200;

    /**
     * 按地点批量取照片，一次 IN 查询，调用方不要按地点循环。
     *
     * <p>返回的顺序由 media 固定为 {@code place_id ASC, id ASC}，所以每个地点列表的第一张
     * 就是 id 最小的那张 —— B1 用它当封面，不额外引入"哪张是封面"的概念。</p>
     *
     * <p>{@code ids} 为空时 media 直接返回空 map、不发 SQL，这里不必提前判空。</p>
     *
     * @param ids 地点 id 集合，长度不得超过 {@link #MAX_IDS}
     * @return {@code placeId → 该地点的照片列表}；没有照片的地点不会出现在 map 里
     */
    @GetMapping("/by-place-ids")
    Map<Long, List<MediaPhotoVO>> byPlaceIds(@RequestParam("ids") Collection<Long> ids);
}
