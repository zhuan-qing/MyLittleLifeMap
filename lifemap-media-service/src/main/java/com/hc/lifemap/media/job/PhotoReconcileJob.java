package com.hc.lifemap.media.job;

import com.hc.lifemap.media.service.PhotoReconcileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每日 03:00 触发孤儿照片对账（P6-T03）。
 *
 * <p>单独一个类而不是把 {@code @Scheduled} 挂在服务上：服务是"做什么"，这里是"什么时候做"。
 * 合在一起的话，写单测得先绕开调度注解，而想改触发时间又得进业务类。</p>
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

    public PhotoReconcileJob(PhotoReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @Scheduled(cron = "${lifemap.reconcile.cron:0 0 3 * * *}")
    public void run() {
        log.info("孤儿照片对账开始（每日任务）");
        try {
            log.info("孤儿照片对账完成: {}", reconcileService.reconcile().summary());
        } catch (RuntimeException e) {
            // 数据库或对象存储整片不可用才会走到这里；事件接口的错误已在服务内部降级成 eventError
            log.error("孤儿照片对账中断，下一轮重试: {}", e.toString(), e);
        }
    }
}
