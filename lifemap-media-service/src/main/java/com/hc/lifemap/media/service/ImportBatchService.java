package com.hc.lifemap.media.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.media.dto.ImportBatchVO;
import com.hc.lifemap.media.dto.ImportPhotoVO;
import com.hc.lifemap.media.dto.PhotoVO;
import com.hc.lifemap.media.entity.ImportBatch;
import com.hc.lifemap.media.entity.Photo;
import com.hc.lifemap.media.mapper.ImportBatchMapper;
import com.hc.lifemap.media.mapper.PhotoMapper;
import com.hc.lifemap.media.storage.PhotoUrlResolver;
import com.hc.lifemap.media.storage.S3Storage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * 导入批次（V2-B / T14）：开批次、逐张暂存、查进度。
 *
 * <p><b>为什么照片要真的传上来</b>：V1 的解析接口是不落库的（用户可能放弃）。但批量导入要
 * "断点续传 / 整批撤销 / 刷新后继续"，文件必须已经在服务端——浏览器刷新之后手里那个
 * {@code File} 就没了。</p>
 *
 * <p><b>进度为什么用 {@code count}</b>：内存计数器在刷新、多标签页之后必然分叉，
 * 而"第 n / m 张"正是用户唯一能看见的进度。以库里的行为准，永远不会骗人。</p>
 *
 * <p><b>撤销与清理不在这里</b>：那是 T15 的职责（含对象存储的释放）。本类只保证
 * "写进去的东西是对的"，不负责善后。</p>
 */
@Service
public class ImportBatchService {

    private static final Logger log = LoggerFactory.getLogger(ImportBatchService.class);

    /** 单批次上限。500 张约等于一次长途旅行，再多多半是误操作。 */
    private static final int MAX_PHOTOS = 500;

    /** 批次有效期。过期由对账任务清理（T15）：用户传完就忘，不能一直占着桶。 */
    private static final Duration TTL = Duration.ofHours(24);

    /** 单次清理的批次数上限：一批 200 张要删 600 个对象，一次扫太多会把任务拖长。 */
    private static final int EXPIRED_PER_RUN = 20;

    private final ImportBatchMapper batchMapper;
    private final PhotoMapper photoMapper;
    private final PhotoUploadService uploadService;
    private final PhotoUrlResolver urlResolver;
    private final S3Storage storage;
    private final PhotoCommandService commandService;

    public ImportBatchService(ImportBatchMapper batchMapper, PhotoMapper photoMapper,
                              PhotoUploadService uploadService, PhotoUrlResolver urlResolver,
                              S3Storage storage, PhotoCommandService commandService) {
        this.batchMapper = batchMapper;
        this.photoMapper = photoMapper;
        this.uploadService = uploadService;
        this.urlResolver = urlResolver;
        this.storage = storage;
        this.commandService = commandService;
    }

    /**
     * 开一个批次。
     *
     * @param total 前端申领的容量，只用于进度分母；实际张数看 {@link #detail} 的 uploaded
     */
    public ImportBatchVO create(int total) {
        if (total < 0 || total > MAX_PHOTOS) {
            throw rejected(ErrorCode.BAD_REQUEST, "单批次最多 " + MAX_PHOTOS + " 张，申领了 " + total + " 张");
        }

        ImportBatch batch = new ImportBatch();
        batch.setStatus(ImportBatch.PENDING);
        batch.setTotal(total);
        batch.setExpiresAt(OffsetDateTime.now().plus(TTL));
        batchMapper.insert(batch);

        log.info("导入批次已创建: id={} total={} expires={}", batch.getId(), total, batch.getExpiresAt());
        return detail(batch.getId());
    }

    /**
     * 往批次里加一张照片。
     *
     * @param seq 批内顺序，由前端给（它知道自己传的是第几张）。并发上传时不能用
     *            "当前张数"当序号——两个请求会读到同一个数
     */
    public PhotoVO upload(long batchId, Integer seq, MultipartFile file) {
        return upload(batchId, seq, file, null);
    }

    /**
     * @param clientModifiedMillis 客户端的文件修改时间（epoch 毫秒）。只有 EXIF 里没有拍摄时间
     *                             时才会被用到，取值与校验见 {@code TakenAtResolver}
     */
    public PhotoVO upload(long batchId, Integer seq, MultipartFile file, Long clientModifiedMillis) {
        requireWritable(batchId);

        long uploaded = photoMapper.countByBatchId(batchId);
        if (uploaded >= MAX_PHOTOS) {
            throw rejected(ErrorCode.BAD_REQUEST,
                    "单批次最多 " + MAX_PHOTOS + " 张，已经传了 " + uploaded + " 张");
        }

        int position = seq == null ? (int) uploaded : seq;
        if (position < 0 || position >= MAX_PHOTOS) {
            throw rejected(ErrorCode.BAD_REQUEST, "seq 必须在 0 到 " + (MAX_PHOTOS - 1) + " 之间");
        }

        return uploadService.uploadToBatch(batchId, position, file, clientModifiedMillis);
    }

    /** 批次详情与进度。刷新恢复靠它——所有事实以服务端为准。 */
    public ImportBatchVO detail(long batchId) {
        ImportBatch batch = requireBatch(batchId);
        List<Photo> photos = photoMapper.selectByBatchId(batchId);

        List<ImportPhotoVO> items = photos.stream()
                .map(photo -> new ImportPhotoVO(
                        photo.getId(),
                        photo.getBatchSeq(),
                        // 转成本地偏移再输出：taken_at 是 TIMESTAMPTZ，直接 toString 会得到 Z，
                        // 而前端按"字符串前 10 位"取日期——凌晨拍的照片会整整差一天
                        photo.getTakenAt() == null
                                ? null
                                : photo.getTakenAt()
                                        .atZoneSameInstant(ZoneId.systemDefault())
                                        .toOffsetDateTime()
                                        .toString(),
                        photo.getLngWgs() == null ? null : photo.getLngWgs().doubleValue(),
                        photo.getLatWgs() == null ? null : photo.getLatWgs().doubleValue(),
                        urlResolver.resolve(photo.getThumbKey()),
                        // 时间的出处跟着一起给：前端要据此标"按文件时间推定，可以改"
                        photo.getTakenAtSource()))
                .toList();

        return new ImportBatchVO(
                batch.getId(),
                batch.getStatus(),
                batch.getTotal(),
                items.size(),
                batch.getExpiresAt() == null ? null : batch.getExpiresAt().toString(),
                items);
    }

    /**
     * 撤销一个批次：软删照片 → 删三个对象 → 批次置撤销。
     *
     * <p>顺序不能反：先标记记录再删对象。反过来的话，删对象成功但软删失败，库里会留下
     * "有记录、图 404"的行——那正是 {@code PhotoCommandService} 一直避免的状态。</p>
     *
     * <p><b>对象删失败不回滚</b>：记录已经标记删除了，对象删不掉只是多占点空间，
     * 下一轮对账会扫到（{@code selectLiveKeys} 不再包含它们）。抛出去会让用户点一次
     * "放弃"就收到 500，而他真正想要的"这批不要了"其实已经生效。</p>
     *
     * <p>幂等：已撤销的再调一次直接返回；已确认的拒绝——那些照片已经绑到记录上了。</p>
     */
    @Transactional
    public void revoke(long batchId) {
        ImportBatch batch = requireBatch(batchId);
        int status = batch.getStatus() == null ? ImportBatch.PENDING : batch.getStatus();

        if (status == ImportBatch.CONFIRMED) {
            throw rejected(ErrorCode.BAD_REQUEST, "这批照片已经确认成记录了，不能再撤销");
        }
        if (status == ImportBatch.REVOKED) {
            return;
        }

        List<Photo> photos = photoMapper.selectByBatchId(batchId);
        photoMapper.softDeleteByBatchId(batchId, OffsetDateTime.now());

        // **四档都要在这儿**：原图 + webp(2048) + mid(1200) + 缩略图(480)。
        //
        // 这份清单以前只有三档——mid 是 V4 加的，当时只补了 PhotoCommandService 与
        // PhotoReconcileService，漏了这一处，于是每次"放弃整批"都在 mids/ 下留一份
        // 谁也看不见的孤儿（库里的行已软删，不会再被谁引用）。
        // 再加档位时请同时看另外两份清单，或者干脆抽成一个共用方法。
        List<String> keys = photos.stream()
                .flatMap(photo -> Stream.of(photo.getObjectKey(), photo.getWebpKey(),
                        photo.getMidKey(), photo.getThumbKey()))
                .filter(Objects::nonNull)
                .toList();
        List<String> failed = storage.removeAll(keys);

        batchMapper.update(null, Wrappers.<ImportBatch>lambdaUpdate()
                .eq(ImportBatch::getId, batchId)
                .set(ImportBatch::getStatus, ImportBatch.REVOKED));

        log.info("批次已撤销: id={} photos={} objects={} 未删成={}",
                batchId, photos.size(), keys.size(), failed.size());
    }

    /**
     * 从批次里删掉一张导错的照片（误选进来的截图、表情包）。
     *
     * <p><b>为什么不是复用 {@code DELETE /api/photos/{id}}</b>：那个入口只认照片 id，
     * 既拦不住"删一张已经绑到记录上的照片"，也没有"批次已确认 / 已过期就别动"的闸。
     * 导入页的删除只能动**这一批里还没入库的**照片，所以这道闸放在这里。</p>
     *
     * <p>软删与四个对象的清理交给 {@link PhotoCommandService}：与详情页删照片必须是
     * 同一套（含 V4 的 mid 档），各写一份迟早会漏掉一档派生图。</p>
     *
     * <p>幂等：删两次、两个标签页同时删同一个 id 都不报错——前端重试与双击删除
     * 不该变成一次假的失败提示。</p>
     *
     * @param batchId 只能是这一批：照片不属于它（或已经绑到某条记录上）就 10404，不删
     */
    @Transactional
    public void deletePhoto(long batchId, long photoId) {
        requireWritable(batchId);

        Photo photo = photoMapper.selectById(photoId);
        if (photo == null || photo.getDeletedAt() != null) {
            // 已经不在了（重复点、另一处删过）：当作成功
            return;
        }
        if (photo.getBatchId() == null || photo.getBatchId() != batchId) {
            throw rejected(ErrorCode.NOT_FOUND, "这张照片不在这一批里");
        }

        commandService.delete(photoId);
        log.info("批次内照片已删除: batchId={} photoId={}", batchId, photoId);
    }

    /**
     * 本轮要清理的过期批次 id。
     *
     * <p>只查 id：一次 20 批 × 200 张，把整行读出来没有意义。{@code LIMIT} 用常量拼，
     * 不接外部参数——{@code last()} 拼字符串本来就有注入风险，只有常量是安全的。</p>
     *
     * <p>为什么要由 job 逐个调 {@link #revoke}，而不是在这里循环：同类内部调用不走 Spring
     * 代理，{@code @Transactional} 会静默失效。跨 bean 调用才是接上事务的方式。</p>
     */
    public List<Long> expiredBatchIds() {
        return batchMapper.selectList(Wrappers.<ImportBatch>lambdaQuery()
                        .select(ImportBatch::getId)
                        .eq(ImportBatch::getStatus, ImportBatch.PENDING)
                        .lt(ImportBatch::getExpiresAt, OffsetDateTime.now())
                        .orderByAsc(ImportBatch::getExpiresAt)
                        .last("LIMIT " + EXPIRED_PER_RUN))
                .stream()
                .map(ImportBatch::getId)
                .toList();
    }

    /**
     * 把批次里的若干照片绑定到一条记录上（T16 确认）。
     *
     * <p>为什么一次绑一组：前端是"逐组建记录 → 逐组绑定"，绑完一组用户立刻能在时间轴
     * 看到那条，不必等整批结束。批次什么时候算完成，由剩余张数决定——
     * 绑完还剩 0 张就置已确认。</p>
     *
     * <p>返回实际绑定数：小于请求数说明有 id 不属于本批次或已软删。前端据此提示，
     * 不在这里抛错——那一组照片的其它张已经绑好了，抛错会让调用方以为整组失败。</p>
     */
    @Transactional
    public int confirm(long batchId, long placeId, List<Long> photoIds) {
        requireWritable(batchId);

        if (photoIds == null || photoIds.isEmpty()) {
            throw rejected(ErrorCode.BAD_REQUEST, "没有指定要绑定的照片");
        }

        int bound = photoMapper.bindToPlace(batchId, placeId, photoIds);
        long left = photoMapper.countByBatchId(batchId);

        if (left == 0) {
            batchMapper.update(null, Wrappers.<ImportBatch>lambdaUpdate()
                    .eq(ImportBatch::getId, batchId)
                    .set(ImportBatch::getStatus, ImportBatch.CONFIRMED)
                    .set(ImportBatch::getConfirmedAt, OffsetDateTime.now()));
        }

        log.info("批次绑定: id={} placeId={} 绑定={} 剩余={}", batchId, placeId, bound, left);
        return bound;
    }

    private ImportBatch requireBatch(long batchId) {
        ImportBatch batch = batchMapper.selectById(batchId);
        if (batch == null) {
            throw rejected(ErrorCode.NOT_FOUND, "批次不存在或已被清理");
        }
        return batch;
    }

    /**
     * 能写的前提：待确认 + 没过期。
     *
     * <p>过期判断放在这里而不是只靠清理任务：任务每天跑一次，中间那段时间批次还在库里，
     * 不拦住的话用户可以往一个"即将被清掉"的批次里继续传。</p>
     */
    private ImportBatch requireWritable(long batchId) {
        ImportBatch batch = requireBatch(batchId);
        if (batch.getStatus() == null || batch.getStatus() != ImportBatch.PENDING) {
            throw rejected(ErrorCode.BAD_REQUEST, "这个批次已经结束了，不能再传照片");
        }
        if (batch.getExpiresAt() != null && batch.getExpiresAt().isBefore(OffsetDateTime.now())) {
            throw rejected(ErrorCode.BAD_REQUEST, "批次已过期（超过 24 小时），请重新导入");
        }
        return batch;
    }

    /** 复用上传链路的拒绝类型，让 Controller 一套 ExceptionHandler 就能覆盖两个入口。 */
    private static PhotoUploadService.PhotoRejected rejected(ErrorCode code, String message) {
        return new PhotoUploadService.PhotoRejected(code, message);
    }
}
