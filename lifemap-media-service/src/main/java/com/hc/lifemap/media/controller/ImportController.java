package com.hc.lifemap.media.controller;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.media.dto.ConfirmBatchRequest;
import com.hc.lifemap.media.dto.ImportBatchVO;
import com.hc.lifemap.media.dto.PhotoVO;
import com.hc.lifemap.media.image.ImagePipeline;
import com.hc.lifemap.media.service.ImportBatchService;
import com.hc.lifemap.media.service.PhotoUploadService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 批量导入的批次接口（V2-B / T14）。
 *
 * <pre>
 * POST /api/import/batches                     开一个批次
 * POST /api/import/batches/{id}/photos         往批次里加一张（multipart，字段名 file）
 * DELETE /api/import/batches/{id}/photos/{pid} 删掉这一批里导错的一张
 * GET  /api/import/batches/{id}                批次详情与进度（刷新恢复靠它）
 * </pre>
 *
 * <p><b>为什么是 {@code /api/import} 而不是塞进 {@code /api/photos}</b>：媒体服务里"照片"这个
 * 资源已经有两套语义了（按地点上传、按 id 删除），再混进"批次"会让路径越来越难猜。
 * 代价是网关要加一条路由——已经在 {@code gateway.yaml} 里补好，两处（Nacos 与本地
 * fallback）都改了。</p>
 *
 * <p><b>为什么上传是单张而不是批量 multipart</b>：批量请求里一张坏图会让整批 400，
 * 用户不知道是哪一张；单张请求失败只是这一张失败，前端可以跳过并继续。
 * 并发由前端控制（3 个），与 V1 上传同一节奏。</p>
 */
@RestController
@RequestMapping("/api/import")
public class ImportController {

    private static final Logger log = LoggerFactory.getLogger(ImportController.class);

    private final ImportBatchService batchService;

    public ImportController(ImportBatchService batchService) {
        this.batchService = batchService;
    }

    /**
     * 开批次。{@code total} 只是进度分母，可以传 0（前端还不知道总数时），
     * 实际张数一律看详情里的 uploaded。
     */
    @PostMapping("/batches")
    public ApiResponse<ImportBatchVO> create(
            @RequestParam(name = "total", defaultValue = "0") int total) {
        return ApiResponse.ok(batchService.create(total));
    }

    /**
     * 加一张照片。{@code seq} 由前端给（它知道这是第几张）；不传时按当前张数兜底，
     * 并发场景下会撞号，所以只作为兼容路径。
     *
     * <p>{@code lastModified} 是浏览器 {@code File.lastModified}（epoch 毫秒）。微信那批图
     * EXIF 被剥掉了，这是"什么时候拍的"最后一条线索；不传也能传，只是时间会退回上传时刻，
     * 并在 {@code taken_at_source} 里标成 {@code upload}。</p>
     */
    @PostMapping(path = "/batches/{id}/photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<PhotoVO> upload(
            @PathVariable long id,
            @RequestParam(name = "seq", required = false) Integer seq,
            @RequestParam(name = "lastModified", required = false) Long lastModified,
            @RequestParam(name = "file", required = false) MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return ApiResponse.fail(ErrorCode.BAD_REQUEST, "没有收到文件，字段名应为 file");
        }
        return ApiResponse.ok(batchService.upload(id, seq, file, lastModified));
    }

    @GetMapping("/batches/{id}")
    public ApiResponse<ImportBatchVO> detail(@PathVariable long id) {
        return ApiResponse.ok(batchService.detail(id));
    }

    /**
     * 删掉这一批里导错的一张照片（误选进来的截图、表情包）。
     *
     * <p>路径挂在批次下而不是写成 {@code DELETE /api/photos/{id}}：后者只认照片 id，
     * 拦不住"删一张已经绑到记录上的照片"，也不认批次状态。选了哪几张就删哪几张，
     * 前端一张一次——单张失败只是这一张失败，不会让整批回滚。</p>
     *
     * <p>幂等：重复删同一个 id 也返回成功。</p>
     */
    @DeleteMapping("/batches/{id}/photos/{photoId}")
    public ApiResponse<Void> removePhoto(@PathVariable long id, @PathVariable long photoId) {
        batchService.deletePhoto(id, photoId);
        return ApiResponse.ok();
    }

    /**
     * 把批次里的几张照片绑定到一条记录（T16）。
     *
     * <p>放在这里而不是让 place-service 反向调 media：建记录是 place 的事、绑照片是
     * media 的事，由前端按"建完再绑"的顺序调两次，比让两个服务互调好排查。</p>
     */
    @PostMapping("/batches/{id}/confirm")
    public ApiResponse<Integer> confirm(@PathVariable long id,
                                        @Valid @RequestBody ConfirmBatchRequest request) {
        return ApiResponse.ok(batchService.confirm(id, request.placeId(), request.photoIds()));
    }

    /**
     * 放弃这一批：软删照片、释放对象、批次置撤销。
     *
     * <p>幂等——重复调用也是成功。已确认的批次会被拒（那些照片已经绑到记录上了）。</p>
     */
    @DeleteMapping("/batches/{id}")
    public ApiResponse<Void> revoke(@PathVariable long id) {
        batchService.revoke(id);
        return ApiResponse.ok();
    }

    /* ---------- 与 PhotoController 同一套拒绝口径 ---------- */

    @ExceptionHandler(PhotoUploadService.PhotoRejected.class)
    public ApiResponse<Void> onRejected(PhotoUploadService.PhotoRejected e) {
        log.warn("导入被拒: {} {}", e.errorCode().code(), e.getMessage());
        return ApiResponse.fail(e.errorCode(), e.getMessage());
    }

    @ExceptionHandler(ImagePipeline.ImagePipelineException.class)
    public ApiResponse<Void> onPipelineError(ImagePipeline.ImagePipelineException e) {
        // 类型过了但字节不是真图（改名、损坏），口径与 10415 一致
        log.warn("导入图片处理失败: {}", e.getMessage());
        return ApiResponse.fail(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "文件内容不是可解析的图片");
    }
}
