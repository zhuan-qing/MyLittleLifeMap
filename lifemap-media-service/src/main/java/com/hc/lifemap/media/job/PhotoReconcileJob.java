package com.hc.lifemap.media.job;

import com.hc.lifemap.media.service.ImportBatchService;
import com.hc.lifemap.media.service.PhotoReconcileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 每日 03:00 的两件清理活（P6-T03 + V2-B / T15）：
 * 1) 孤儿照片对账：记录已删但对象还在；
 * 2) 过期导入批次：传完就忘的暂存照片，不清理会一直占着桶。
 *
 * <p>为什么合成一个任务：两件事都是"每天扫一遍、删掉不该留的东西"，共用同一个 cron
 * 比再加一个调度类省事。但它们**彼此独立**——一个失败不能拦住另一个，所以分成两段
 * 各自的 try。</p>
 *
 * <p>cron 走配置（{@code lifemap.reconcile.cron}）：本地验证时改成每分钟，或者临时改早一点，
 * 都不用重新打包。默认 03:00 与备份脚本同一时段——两边一个读库一个读桶，互不依赖，
 * 真撞上了也只会慢一点。</p>
 *
 * <p>异常必须在这里兜住：{@code @Scheduled} 方法抛出的异常只会被 Spring 记一条 error，
 * 下一轮照旧调度，但"这一轮什么都没做"不会体现在任何统计里。记成一条明确的日志，
 * 排错时能直接看出漏了哪一天。</p>
 */
@Component
public class PhotoReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(PhotoReconcileJob.class);

    private final PhotoReconcileService reconcileService;
    private final ImportBatchService batchService;

    public PhotoReconcileJob(PhotoReconcileService reconcileService, ImportBatchService batchService) {
        this.reconcileService = reconcileService;
        this.batchService = batchService;
    }

    @Scheduled(cron = "${lifemap.reconcile.cron:0 0 3 * * *}")
    public void run() {
        reconcileOrphans();
        revokeExpiredBatches();
    }

    private void reconcileOrphans() {
        log.info("孤儿照片对账开始（每日任务）");
        try {
            log.info("孤儿照片对账完成: {}", reconcileService.reconcile().summary());
        } catch (RuntimeException e) {
            // 数据库或对象存储整片不可用才会走到这里；事件接口的错误已在服务内部降级成 eventError
            log.error("孤儿照片对账中断，下一轮重试: {}", e.toString(), e);
        }
    }

    /**
     * 过期批次逐个撤销。
     *
     * <p>为什么在这里循环而不是让 service 一次办完：同类内部调用不走 Spring 代理，
     * {@code revoke} 上的 {@code @Transactional} 会静默失效。跨 bean 调用才接得上事务。</p>
     *
     * <p>单个批次失败不影响其余：一批要删几百个对象，偶发失败很常见，而下一轮还会扫到它
     * （状态仍是待确认、仍然过期）。</p>
     */
    private void revokeExpiredBatches() {
        List<Long> ids;
        try {
            ids = batchService.expiredBatchIds();
        } catch (RuntimeException e) {
            log.error("过期批次查询失败，下一轮重试: {}", e.toString(), e);
            return;
        }
        if (ids.isEmpty()) {
            return;
        }

        int revoked = 0;
        for (Long id : ids) {
            try {
                batchService.revoke(id);
                revoked++;
            } catch (RuntimeException e) {
                log.warn("过期批次撤销失败: id={} err={}", id, e.toString());
            }
        }
        log.info("过期批次清理完成: {}/{}", revoked, ids.size());
    }
}
