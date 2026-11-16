package com.hc.lifemap.media.client;

import com.hc.lifemap.common.api.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * place-service 的事件内部接口（{@code /internal/place-events/**}），仅供每日对账使用（P6-T03）。
 *
 * <p>方向与 {@code place → media} 的 {@code MediaPhotoClient} 相反，但理由是同一条数据归属：
 * {@code place_event} 在 place 库里，照片与对象在 media 这一侧，对账必须两头都看，于是它问 place、
 * 自己查库删对象。</p>
 *
 * <p><b>返回 {@code ApiResponse} 而不是裸对象</b>：place 的内部接口沿用了它自己那套统一响应体
 * （{@code /internal/places/codes} 也是这样），这里照它的契约解码，别指望对方改成裸的。</p>
 *
 * <p><b>失败不吞</b>：这个方法没有 fallback。拉不到事件就说明这一轮没法对账，
 * 调用方（{@code PhotoReconcileService}）记日志并把事件那半截留到明天——静默返回空列表
 * 会让"任务每天跑、但什么都没做"看起来像一切正常。</p>
 */
@FeignClient(name = PlaceEventClient.SERVICE_NAME, path = "/internal/place-events")
public interface PlaceEventClient {

    /** 必须与 place 的 {@code spring.application.name} 逐字一致，改一边就得改另一边。 */
    String SERVICE_NAME = "place-service";

    /**
     * 取一批待处理（{@code status=0}）的删除事件，按 id 升序。
     *
     * @param limit 本批最多几条；超出 place 侧上限会被压到 1000
     */
    @GetMapping("/pending")
    ApiResponse<List<PendingEvent>> pending(@RequestParam("limit") int limit);

    /**
     * 回执：把处理完的事件置为已处理。
     *
     * @param ids 已处理完的事件 id；重复提交是幂等的（place 侧按 {@code status=0} 条件更新）
     * @return {@code data} 是实际标记的行数，少于提交数说明这批已经被消费过
     */
    @PostMapping("/ack")
    ApiResponse<Integer> ack(@RequestBody List<Long> ids);

    /**
     * 一条待处理事件。
     *
     * @param id           事件 id，回执时原样带回
     * @param placeId      关联地点
     * @param eventType    当前只有 {@code PLACE_DELETED}
     * @param placeDeleted 地点此刻是否已删。false 时不该清照片——事件与现状不符，
     *                     按"已删"处理等于把还活着的记录的照片删了
     */
    record PendingEvent(Long id, Long placeId, String eventType, boolean placeDeleted) {
    }
}
