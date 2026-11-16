package com.hc.lifemap.place.client;

import feign.Request;
import feign.Response;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * media-service 的内部照片接口（{@code /internal/photos/**}）。
 *
 * <p>B1 要解决的是：列表里每条记录都该显示"几张照片"和一张封面，而照片在 media_db，
 * place 按数据归属原则不直连别人的库，只能问 media 要。P6-T02 的导出又多两个诉求：
 * 一次拿到全库的原图 key（{@link #allForExport}），以及按 key 流式取字节
 * （{@link #streamOriginal}）。三个方法共用一个客户端，是因为它们指向同一个服务的
 * 同一组内部接口——拆成两个 {@code @FeignClient} 只会多一份配置。</p>
 *
 * <p><b>返回体不套 {@code ApiResponse}</b>：那是内部数据契约，不是给前端的响应，
 * 所以这里的返回类型就是裸 map / 裸 list，别照着对外接口的样子包一层。</p>
 *
 * <p><b>故意不写 fallback</b>：列表页照片信息属于"锦上添花"，拿不到时应该继续把列表给出去；
 * 但降级逻辑放在 {@code PlaceQueryService} 里用 try/catch 做，而不是 Feign 的 fallback ——
 * Feign 的 fallback 要引入 circuit breaker（额外依赖 + 额外状态机），对一个"失败就留空"的
 * 场景太重了。导出路径反过来：那里拿不到照片就是丢数据，不能降级（见各方法注释）。</p>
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

    /**
     * 全部有效照片的清单（P6-T02 导出用），一次拿完，不分片。
     *
     * <p>与 {@link #byPlaceIds} 的区别是"给 key 不给 URL"：导出要自己按 key 去
     * {@link #streamOriginal} 取字节，签名地址对它没用。顺序由 media 固定为
     * {@code place_id ASC, id ASC}。</p>
     *
     * <p>失败<b>不能</b>降级成空列表：导出里没有照片就是"丢数据"，比整包失败更糟。
     * 调用方（{@code ExportService}）必须让它抛出去。</p>
     */
    @GetMapping("/all")
    List<MediaExportPhoto> allForExport();

    /**
     * 按 key 取原图字节流（P2-T07 的 {@code /internal/photos/stream}）。
     *
     * <p>返回 {@link Response} 而不是 {@code byte[]}/{@code InputStream}：这是唯一能保证
     * "边收边写、不把整张图读进堆"的返回类型。60MB 的照片进了堆，几张大图就能把导出拖崩。</p>
     *
     * <p>{@code options} 是 feign 的特殊参数：它不参与拼 URL，而是**逐次覆盖**本方法的超时。
     * 全局 {@code FeignConfig} 给的是 2s/5s，那是"查一页元数据"的口径；单张原图可能是几十 MB，
     * 5s 读不完会被当成 media 故障。contract 会跳过 {@code Request.Options} 类型的参数，
     * 所以这里不用额外注解，也不会被判成第二个 body。</p>
     *
     * @param key 形如 {@code originals/2026/11/<uuid>.jpg}，必须落在 media 的白名单前缀内
     */
    @GetMapping("/stream")
    Response streamOriginal(@RequestParam("key") String key, Request.Options options);
}
