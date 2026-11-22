package com.hc.lifemap.media.service;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.media.client.PlaceEventClient;
import com.hc.lifemap.media.config.S3Properties;
import com.hc.lifemap.media.entity.Photo;
import com.hc.lifemap.media.mapper.PhotoMapper;
import com.hc.lifemap.media.storage.S3Storage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 孤儿照片对账（P6-T03）：把"地点删了、照片记录软删了、但桶里的文件还在"的那批对象清掉。
 *
 * <p>一件事拆成两半，因为它们的数据来源完全不同：</p>
 *
 * <ol>
 *   <li><b>事件驱动</b>：问 place 要待处理的 {@code PLACE_DELETED} 事件 → 逐个地点清对象 →
 *       回执把事件置 1。这一半处理的是"用户刚删了地点"的正路，删得越早越好，不设宽限期。</li>
 *   <li><b>全量扫描</b>：把桶里三个前缀列一遍，凡是没有任何有效记录引用的对象，写入超过
 *       {@code grace-days}（默认 7 天）才删。这一半兜的是事件到不了的地方：上传写完对象、
 *       写库前进程被杀，删对象失败只记了一条 warn，以及手工测试留下的散落文件。</li>
 * </ol>
 *
 * <p><b>为什么宽限期按对象写入时间算，而不是按记录的删除时间</b>：全量扫描面对的正是"库里
 * 根本没有这条记录"的对象，它没有 {@code deleted_at} 可看；而两种来源唯一共有的时间戳就是
 * 对象自己的 Last-Modified。统一按它算，规则只有一条，也解释得清：新写进来的文件不碰，
 * 谁也不知道它是不是正在上传的那一张。</p>
 *
 * <p><b>失败语义</b>：任何一个对象删失败，这一条事件就不回执（留在 {@code status=0}），
 * 明天再试；同时它也已经落在全量扫描的视野里，7 天后仍会被清掉。两条路互为兜底，
 * 不会出现"一条 warn 之后再也没人管这个文件"。</p>
 *
 * <p>不做 {@code @Transactional}：一轮对账可能涉及几百次对象删除，把数据库事务开这么久等于
 * 长时间持锁。每个地点一次 UPDATE 自带原子性，就够了。</p>
 */
@Service
public class PhotoReconcileService {

    private static final Logger log = LoggerFactory.getLogger(PhotoReconcileService.class);

    private final PhotoMapper photoMapper;
    private final S3Storage storage;
    private final S3Properties properties;
    private final PlaceEventClient placeEventClient;
    private final int graceDays;
    private final int batchSize;

    public PhotoReconcileService(PhotoMapper photoMapper, S3Storage storage, S3Properties properties,
                                 PlaceEventClient placeEventClient,
                                 @Value("${lifemap.reconcile.grace-days:7}") int graceDays,
                                 @Value("${lifemap.reconcile.batch-size:500}") int batchSize) {
        this.photoMapper = photoMapper;
        this.storage = storage;
        this.properties = properties;
        this.placeEventClient = placeEventClient;
        this.graceDays = graceDays;
        this.batchSize = batchSize;
    }

    /**
     * 跑一轮：先消费事件，再全量扫孤儿。
     *
     * <p>两半互不阻塞——place 挂了也必须把对象扫描跑完，那是纯本地活；反过来扫描失败
     * （对象存储故障）也不该让已经清掉的事件"回滚"，本来就没有回滚这回事。</p>
     *
     * <p>不抛异常的场景只有一种：拉事件失败。那是"这一轮做不了事件那半截"，
     * 记在 {@link ReconcileReport#eventError} 里交给调用方判断，别把整轮打成异常。</p>
     */
    public ReconcileReport reconcile() {
        long startedAt = System.currentTimeMillis();
        int fetched = 0;
        int acked = 0;
        int placesPurged = 0;
        int photosPurged = 0;
        int objectsRemoved = 0;
        int failures = 0;
        String eventError = null;

        try {
            List<PlaceEventClient.PendingEvent> events = pendingEvents();
            fetched = events.size();
            List<Long> handled = new ArrayList<>(fetched);

            for (PlaceEventClient.PendingEvent event : events) {
                try {
                    if (event.placeDeleted()) {
                        Purge purge = purgePlace(event.placeId());
                        if (purge.photos() > 0) {
                            placesPurged++;
                            photosPurged += purge.photos();
                            objectsRemoved += purge.objects();
                        }
                    } else {
                        // 事件说删了、现状说没删：不动照片，但仍然回执。留 status=0 只会让它每天
                        // 被捞出来一次，永远处理不掉，日志里多一行噪声而已
                        log.warn("事件与现状不符，跳过清理但仍回执: eventId={} placeId={}",
                                event.id(), event.placeId());
                    }
                    handled.add(event.id());
                } catch (RuntimeException e) {
                    failures++;
                    log.warn("照片清理失败，事件留到下一轮: eventId={} placeId={} err={}",
                            event.id(), event.placeId(), e.toString());
                }
            }
            acked = ack(handled);
        } catch (RuntimeException e) {
            eventError = e.toString();
            log.error("拉取待处理事件失败，本轮跳过事件对账（对象扫描照常跑）: {}", eventError);
        }

        Sweep sweep = sweepOrphans();
        return new ReconcileReport(fetched, acked, placesPurged, photosPurged, objectsRemoved,
                failures, sweep.scanned(), sweep.removed(), eventError,
                System.currentTimeMillis() - startedAt);
    }

    private List<PlaceEventClient.PendingEvent> pendingEvents() {
        ApiResponse<List<PlaceEventClient.PendingEvent>> response = placeEventClient.pending(batchSize);
        if (response == null || response.data() == null) {
            // 不该发生：place 侧对空集合也回 []。真回 null 说明契约变了，按"这轮没事件"处理
            log.warn("place 的待处理事件接口回了空 data");
            return List.of();
        }
        return response.data();
    }

    private int ack(List<Long> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        ApiResponse<Integer> response = placeEventClient.ack(ids);
        int acked = response == null || response.data() == null ? 0 : response.data();
        if (acked < ids.size()) {
            // 正常情况不会有：并发跑两轮时才会出现。记一笔，便于区分"任务没跑"和"跑了被别人抢先"
            log.info("回执少于提交数: 提交={} 标记={}（可能另一轮已处理）", ids.size(), acked);
        }
        return acked;
    }

    /**
     * 清掉一个地点的全部照片：先软删记录，再删三个对象。
     *
     * <p>顺序与 P2-T06 一致：记录先标记，对象后删。反过来的话，删完对象再改库时一旦中断，
     * 库里就留着一条指向空地址的活记录，详情页裂图——用户看到的是"图没了"，而问题其实在后台。</p>
     *
     * <p>记录集合取"含已软删"，因为 P2-T06 删对象失败时只记日志不回滚，那批残留只能靠这里补。</p>
     *
     * <p>有对象没删掉就抛出：调用方会跳过这条事件的回执，明天重来。删对象本身是幂等的
     * （S3 对不存在的 key 回 204），重跑不会出错。</p>
     */
    private Purge purgePlace(long placeId) {
        List<Photo> photos = photoMapper.selectByPlaceIdIncludingDeleted(placeId);
        if (photos.isEmpty()) {
            return new Purge(0, 0);
        }

        int softDeleted = photoMapper.softDeleteByPlaceId(placeId, OffsetDateTime.now());

        int removed = 0;
        RuntimeException firstFailure = null;
        for (Photo photo : photos) {
            for (String key : keysOf(photo)) {
                try {
                    storage.remove(key);
                    removed++;
                } catch (RuntimeException e) {
                    if (firstFailure == null) {
                        firstFailure = e;
                    }
                    log.warn("对象删除失败: photoId={} key={} err={}", photo.getId(), key, e.toString());
                }
            }
        }

        log.info("地点照片已清理: placeId={} 记录={}（本次新软删 {}）对象={}",
                placeId, photos.size(), softDeleted, removed);
        if (firstFailure != null) {
            throw firstFailure;
        }
        return new Purge(photos.size(), removed);
    }

    /**
     * 全量扫孤儿：桶里没有任何有效记录引用的对象，写入超过宽限期才删。
     *
     * <p>单轮扫描量是"三个前缀下的全部对象"，对本地几百张照片来说是几千条元数据，
     * 毫秒级；真到十万张再考虑分片，现在提前拆只会增加出错的面积。</p>
     */
    private Sweep sweepOrphans() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(graceDays));
        Set<String> liveKeys = liveKeys();

        int scanned = 0;
        int removed = 0;
        for (String prefix : List.of(properties.originPrefix() + "/",
                properties.webpPrefix() + "/", properties.midPrefix() + "/",
                properties.thumbPrefix() + "/")) {
            for (S3Storage.StoredObject object : storage.list(prefix)) {
                scanned++;
                if (liveKeys.contains(object.key())) {
                    continue;
                }
                // 刚写进来的对象一律先放过：它可能正是正在上传的那一张，记录还没落库
                if (object.lastModified() == null || !object.lastModified().isBefore(cutoff)) {
                    continue;
                }
                try {
                    storage.remove(object.key());
                    removed++;
                    log.info("孤儿对象已删除: key={} 写入于 {}（超过 {} 天）",
                            object.key(), object.lastModified(), graceDays);
                } catch (RuntimeException e) {
                    log.warn("孤儿对象删除失败，下次再试: key={} err={}", object.key(), e.toString());
                }
            }
        }

        log.info("孤儿扫描: 对象={} 有效引用={} 删除={} 宽限={}天", scanned, liveKeys.size(), removed, graceDays);
        return new Sweep(scanned, removed);
    }

    private Set<String> liveKeys() {
        Set<String> keys = new HashSet<>();
        for (Photo photo : photoMapper.selectLiveKeys()) {
            addIfPresent(keys, photo.getObjectKey());
            addIfPresent(keys, photo.getWebpKey());
            // 少了这一行，mids/ 下的对象会被当成孤儿删掉——活照片的中间档就没了
            addIfPresent(keys, photo.getMidKey());
            addIfPresent(keys, photo.getThumbKey());
        }
        return keys;
    }

    private static List<String> keysOf(Photo photo) {
        List<String> keys = new ArrayList<>(4);
        addIfPresent(keys, photo.getObjectKey());
        addIfPresent(keys, photo.getWebpKey());
        addIfPresent(keys, photo.getMidKey());
        addIfPresent(keys, photo.getThumbKey());
        return keys;
    }

    private static void addIfPresent(Collection<String> target, String key) {
        if (key != null && !key.isBlank()) {
            target.add(key);
        }
    }

    /**
     * 一轮对账的结果。手工触发时直接当响应体返回，日志里也原样打一遍——
     * "任务跑了"和"任务跑了但一条也没处理"必须能分开看出。
     *
     * @param eventsFetched  本轮从 place 取到多少条待处理事件
     * @param eventsAcked    实际置为已处理的条数（少于取到的说明有失败或并发）
     * @param placesPurged   真正清出照片的地点个数（没有照片的地点不计）
     * @param photosPurged   清掉的照片记录数（含此前已软删的残留）
     * @param objectsRemoved 成功发出的对象删除次数。一张照片三个对象（原图 / webp / 缩略图）；
     *                       已软删行的对象多半早被删过，那几次 DELETE 会 204 并计在这里，
     *                       所以这个数会大于"桶里真的少了多少个"
     * @param failures       清理失败、留到下一轮的事件数
     * @param orphansScanned 全量扫描看到的对象数
     * @param orphansRemoved 全量扫描删掉的对象数
     * @param eventError     拉事件失败的原因；null 表示事件那半截正常
     */
    public record ReconcileReport(int eventsFetched, int eventsAcked, int placesPurged, int photosPurged,
                                  int objectsRemoved, int failures, int orphansScanned, int orphansRemoved,
                                  String eventError, long elapsedMs) {

        /** 一行中文摘要，给日志和人的眼睛用，不用来解析。 */
        public String summary() {
            return "事件 取=%d 回执=%d 失败=%d | 地点=%d 照片=%d 对象=%d | 孤儿 扫描=%d 删除=%d | 用时=%dms%s"
                    .formatted(eventsFetched, eventsAcked, failures, placesPurged, photosPurged,
                            objectsRemoved, orphansScanned, orphansRemoved, elapsedMs,
                            eventError == null ? "" : " | 事件接口异常: " + eventError);
        }
    }

    private record Purge(int photos, int objects) {
    }

    private record Sweep(int scanned, int removed) {
    }
}
