package com.hc.lifemap.media.controller;

import com.hc.lifemap.media.service.PhotoReconcileService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 手动触发对账：{@code POST /internal/reconcile/run}（P6-T03 的验证入口）。
 *
 * <p>为什么要有它：卡上的验收要求"删一个地点后<b>手动</b>触发任务"，等到 03:00 显然不行；
 * 线上真出了问题也不必重启服务。定时任务与这个入口调的是同一个方法，不存在"手工跑的和
 * 每天跑的不是一套逻辑"。</p>
 *
 * <p>返回体不套 {@code ApiResponse}：这是 {@code /internal/**} 的既定口径（见
 * {@code InternalPhotoController}），调用方是运维脚本或人，不是前端。网关不路由这个前缀。</p>
 *
 * <p>用 POST 而不是 GET：它会删对象、改事件状态，是个有副作用的操作，不该被浏览器预取、
 * 被任何"点一下试试"的东西顺手触发。</p>
 */
@RestController
public class InternalReconcileController {

    private final PhotoReconcileService reconcileService;

    public InternalReconcileController(PhotoReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    /** 同步跑完一轮再返回：本地单机几百张照片是毫秒到秒级，异步返回个"已提交"反而没法核对结果。 */
    @PostMapping("/internal/reconcile/run")
    public PhotoReconcileService.ReconcileReport run() {
        return reconcileService.reconcile();
    }
}
