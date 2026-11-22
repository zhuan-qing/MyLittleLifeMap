package com.hc.lifemap.media.job;

import com.hc.lifemap.media.service.PhotoMidBackfillService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 存量照片补 1200px 中间档（V4）。
 *
 * <p>每 10 分钟补一批，不做"一次补齐所有"：编码图片是 CPU 活，连着跑几十张会把
 * 详情接口的响应拖慢，而这个任务是背景优化、没有任何人在等它。批大小走配置
 * （{@code lifemap.backfill.mid.batch}，默认 20），补完了每轮查一次空表就返回。</p>
 *
 * <p>与 {@link PhotoReconcileJob} 分开调度是刻意的：对账是每天一次的清理，回填是
 * 尽快清空积压的补图；两者的频率和失败语义都不一样，塞进同一个 cron 只会互相牵制。</p>
 *
 * <p>异常在这里兜住并记 error：{@code @Scheduled} 抛出的异常只会在日志里留一行堆栈，
 * 下一轮照常调度，但"这一轮一张都没补"不会体现在任何地方。</p>
 */
@Component
public class PhotoMidBackfillJob {

    private static final Logger log = LoggerFactory.getLogger(PhotoMidBackfillJob.class);

    private final PhotoMidBackfillService backfillService;
    private final int batch;

    public PhotoMidBackfillJob(PhotoMidBackfillService backfillService,
                               @Value("${lifemap.backfill.mid.batch:20}") int batch) {
        this.backfillService = backfillService;
        this.batch = batch;
    }

    @Scheduled(cron = "${lifemap.backfill.mid.cron:0 */10 * * * *}")
    public void run() {
        try {
            PhotoMidBackfillService.BackfillReport report = backfillService.backfill(batch);
            // 没有积压时不打日志：每 10 分钟一行"取 0 张"只会把真正的回填记录淹掉
            if (report.scanned() > 0) {
                log.info("中间档回填完成: 取={} 成功={} 失败={}",
                        report.scanned(), report.done(), report.failed());
            }
        } catch (RuntimeException e) {
            log.error("中间档回填中断，下一轮重试: {}", e.toString(), e);
        }
    }
}
