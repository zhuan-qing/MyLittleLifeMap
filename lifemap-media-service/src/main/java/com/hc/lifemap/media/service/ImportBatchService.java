package com.hc.lifemap.media.service;

import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.media.dto.ImportBatchVO;
import com.hc.lifemap.media.dto.ImportPhotoVO;
import com.hc.lifemap.media.dto.PhotoVO;
import com.hc.lifemap.media.entity.ImportBatch;
import com.hc.lifemap.media.entity.Photo;
import com.hc.lifemap.media.mapper.ImportBatchMapper;
import com.hc.lifemap.media.mapper.PhotoMapper;
import com.hc.lifemap.media.storage.PhotoUrlResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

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

    private final ImportBatchMapper batchMapper;
    private final PhotoMapper photoMapper;
    private final PhotoUploadService uploadService;
    private final PhotoUrlResolver urlResolver;

    public ImportBatchService(ImportBatchMapper batchMapper, PhotoMapper photoMapper,
                              PhotoUploadService uploadService, PhotoUrlResolver urlResolver) {
        this.batchMapper = batchMapper;
        this.photoMapper = photoMapper;
        this.uploadService = uploadService;
        this.urlResolver = urlResolver;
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

        return uploadService.uploadToBatch(batchId, position, file);
    }

    /** 批次详情与进度。刷新恢复靠它——所有事实以服务端为准。 */
    public ImportBatchVO detail(long batchId) {
        ImportBatch batch = requireBatch(batchId);
        List<Photo> photos = photoMapper.selectByBatchId(batchId);

        List<ImportPhotoVO> items = photos.stream()
                .map(photo -> new ImportPhotoVO(
                        photo.getId(),
                        photo.getBatchSeq(),
                        photo.getTakenAt() == null ? null : photo.getTakenAt().toString(),
                        photo.getLngWgs() == null ? null : photo.getLngWgs().doubleValue(),
                        photo.getLatWgs() == null ? null : photo.getLatWgs().doubleValue(),
                        urlResolver.resolve(photo.getThumbKey())))
                .toList();

        return new ImportBatchVO(
                batch.getId(),
                batch.getStatus(),
                batch.getTotal(),
                items.size(),
                batch.getExpiresAt() == null ? null : batch.getExpiresAt().toString(),
                items);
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
