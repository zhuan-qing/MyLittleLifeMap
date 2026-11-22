package com.hc.lifemap.media.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.media.dto.ImportBatchVO;
import com.hc.lifemap.media.entity.ImportBatch;
import com.hc.lifemap.media.entity.Photo;
import com.hc.lifemap.media.mapper.ImportBatchMapper;
import com.hc.lifemap.media.mapper.PhotoMapper;
import com.hc.lifemap.media.storage.PhotoUrlResolver;
import com.hc.lifemap.media.storage.S3Storage;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 批次的准入规则与进度口径。
 *
 * <p>不起 Spring、不连库：这里验的是"什么情况下拒绝"和"详情怎么映射"，
 * 真正的落库由上传链路的既有测试覆盖。</p>
 */
@ExtendWith(MockitoExtension.class)
class ImportBatchServiceTest {

    @Mock
    private ImportBatchMapper batchMapper;

    @Mock
    private PhotoMapper photoMapper;

    @Mock
    private PhotoUploadService uploadService;

    @Mock
    private PhotoUrlResolver urlResolver;

    @Mock
    private S3Storage storage;

    @Mock
    private PhotoCommandService commandService;

    private ImportBatchService service;

    @BeforeEach
    void setUp() {
        service = new ImportBatchService(batchMapper, photoMapper, uploadService, urlResolver, storage,
                commandService);
    }

    /**
     * 纯 Mockito 里没有 MyBatis 启动流程，{@code LambdaUpdateWrapper} 解析
     * {@code ImportBatch::getStatus} 时找不到 TableInfo 会抛
     * "can not find lambda cache"。手动注册一次即可，生产环境由 mapper 扫描完成这步。
     */
    @BeforeAll
    static void registerTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ImportBatch.class);
    }

    @Test
    @DisplayName("开批次：状态待确认，有效期约 24 小时")
    void createReturnsPendingBatch() {
        AtomicReference<ImportBatch> saved = new AtomicReference<>();
        when(batchMapper.insert(any(ImportBatch.class))).thenAnswer(invocation -> {
            ImportBatch batch = invocation.getArgument(0);
            batch.setId(11L);
            saved.set(batch);
            return 1;
        });
        when(batchMapper.selectById(11L)).thenAnswer(invocation -> saved.get());

        ImportBatchVO vo = service.create(60);

        assertEquals(ImportBatch.PENDING, vo.status());
        assertEquals(60, vo.total());
        assertEquals(0, vo.uploaded());

        OffsetDateTime expires = OffsetDateTime.parse(vo.expiresAt());
        assertTrue(expires.isAfter(OffsetDateTime.now().plusHours(23)), "至少要留 23 小时");
        assertTrue(expires.isBefore(OffsetDateTime.now().plusHours(25)), "不该超过 25 小时");
    }

    @Test
    @DisplayName("申领张数超过 500：直接拒，不建批次")
    void createRejectsTooManyPhotos() {
        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.create(501));

        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
    }

    @Test
    @DisplayName("过期批次不能再传（任务还没清理它）")
    void uploadRejectsExpiredBatch() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().minusHours(1)));

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.upload(1L, 0, file()));

        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
        assertTrue(e.getMessage().contains("过期"));
    }

    @Test
    @DisplayName("已确认或已撤销的批次不能再传")
    void uploadRejectsFinishedBatch() {
        ImportBatch confirmed = pending(OffsetDateTime.now().plusHours(1));
        confirmed.setStatus(ImportBatch.CONFIRMED);
        when(batchMapper.selectById(1L)).thenReturn(confirmed);

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.upload(1L, 0, file()));

        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
    }

    @Test
    @DisplayName("批次满了 500 张就拒，不多传一张")
    void uploadRejectsFullBatch() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        when(photoMapper.countByBatchId(1L)).thenReturn(500L);

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.upload(1L, 500, file()));

        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
    }

    @Test
    @DisplayName("不传 seq 时用当前张数兜底（兼容路径）")
    void uploadWithoutSeqUsesCount() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        when(photoMapper.countByBatchId(1L)).thenReturn(3L);

        service.upload(1L, null, file());

        // 序号应落在第 4 张（0 基）
        verify(uploadService).uploadToBatch(eq(1L), eq(3), any(MultipartFile.class), isNull());
    }

    @Test
    @DisplayName("客户端给的 lastModified 原样传到底层上传")
    void uploadPassesClientModifiedTime() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        when(photoMapper.countByBatchId(1L)).thenReturn(0L);

        service.upload(1L, 0, file(), 1_764_000_000_000L);

        verify(uploadService).uploadToBatch(eq(1L), eq(0), any(MultipartFile.class), eq(1_764_000_000_000L));
    }

    @Test
    @DisplayName("详情映射：进度按实际张数，坐标为空时是 null 而不是 0")
    void detailMapsPhotos() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));

        Photo located = photo(7L, 2, 120.1445, 30.2451);
        located.setTakenAtSource("filename");
        Photo undated = photo(8L, 3, null, null);
        undated.setTakenAt(null);
        when(photoMapper.selectByBatchId(1L)).thenReturn(List.of(located, undated));
        when(urlResolver.resolve("thumbs/a.webp")).thenReturn("https://signed/a");

        ImportBatchVO vo = service.detail(1L);

        assertEquals(2, vo.uploaded());
        assertEquals("https://signed/a", vo.photos().get(0).thumbUrl());
        assertEquals(Integer.valueOf(2), vo.photos().get(0).seq());
        assertEquals(120.1445, vo.photos().get(0).lngWgs().doubleValue(), 1e-9);
        assertNull(vo.photos().get(1).lngWgs(), "没有 GPS 就是 null，不能写成 0");
        assertNull(vo.photos().get(1).takenAt());
        // 时间的出处要跟着照片一起回去，否则前端没法标"这是推定时间"
        assertEquals("filename", vo.photos().get(0).takenAtSource());
        assertNull(vo.photos().get(1).takenAtSource());
        // 不能是 Z：前端按字符串前 10 位取日期，UTC 表示会让凌晨拍的照片差一天
        assertTrue(vo.photos().get(0).takenAt().endsWith("+08:00"),
                "实际：" + vo.photos().get(0).takenAt());
    }

    @Test
    @DisplayName("批次不存在：10404，不是 500")
    void detailRejectsMissingBatch() {
        when(batchMapper.selectById(9L)).thenReturn(null);

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.detail(9L));

        assertEquals(ErrorCode.NOT_FOUND, e.errorCode());
    }

    /* ---------- 撤销（T15） ---------- */

    @Test
    @DisplayName("撤销：软删记录、把四档对象一次删干净、批次置撤销")
    void revokeDeletesPhotosAndObjects() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        when(photoMapper.selectByBatchId(1L)).thenReturn(List.of(photo(7L, 0, 120.1, 30.2)));

        service.revoke(1L);

        verify(photoMapper).softDeleteByBatchId(eq(1L), any(OffsetDateTime.class));
        // 断言**精确的四个 key**，不是 keys.size() == 4：
        // 上一版这里写的是"三个对象"，于是漏掉 mid 也没人发现——少一档、换一档
        // 都必须让这条用例红。四档 = 原图 + webp(2048) + mid(1200) + 缩略图(480)
        verify(storage).removeAll(argThat(keys -> keys.equals(List.of(
                "originals/a.jpg", "webp/a.webp", "mids/a.webp", "thumbs/a.webp"))));
        verify(batchMapper).update(any(), any());
    }

    @Test
    @DisplayName("已确认的批次不能撤销——那些照片已经绑到记录上了")
    void revokeRejectsConfirmedBatch() {
        ImportBatch confirmed = pending(OffsetDateTime.now().plusHours(1));
        confirmed.setStatus(ImportBatch.CONFIRMED);
        when(batchMapper.selectById(1L)).thenReturn(confirmed);

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.revoke(1L));

        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
    }

    @Test
    @DisplayName("重复撤销是幂等的：不再删照片、不再删对象")
    void revokeIsIdempotent() {
        ImportBatch revoked = pending(OffsetDateTime.now().plusHours(1));
        revoked.setStatus(ImportBatch.REVOKED);
        when(batchMapper.selectById(1L)).thenReturn(revoked);

        service.revoke(1L);

        verify(photoMapper, never()).softDeleteByBatchId(anyLong(), any());
        verify(storage, never()).removeAll(any());
    }

    /* ---------- 确认绑定（T16） ---------- */

    @Test
    @DisplayName("绑完最后一组，批次自动置已确认")
    void confirmMarksBatchWhenNothingLeft() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        when(photoMapper.bindToPlace(1L, 99L, List.of(7L))).thenReturn(1);
        when(photoMapper.countByBatchId(1L)).thenReturn(0L);

        int bound = service.confirm(1L, 99L, List.of(7L));

        assertEquals(1, bound);
        verify(batchMapper).update(any(), any());
    }

    @Test
    @DisplayName("还有照片没绑时，批次保持待确认")
    void confirmKeepsPendingWhenPhotosLeft() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        when(photoMapper.bindToPlace(anyLong(), anyLong(), any())).thenReturn(1);
        when(photoMapper.countByBatchId(1L)).thenReturn(2L);

        service.confirm(1L, 99L, List.of(7L));

        verify(batchMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("空 photoIds 直接拒——静默成功会让前端以为绑上了")
    void confirmRejectsEmptyIds() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.confirm(1L, 99L, List.of()));

        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
    }

    /* ---------- 删掉本批里导错的一张 ---------- */

    @Test
    @DisplayName("删本批的一张：走与详情页同一套删除（软删 + 四个对象）")
    void deletePhotoRemovesOwnPhoto() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        when(photoMapper.selectById(7L)).thenReturn(inBatch(7L, 1L));

        service.deletePhoto(1L, 7L);

        verify(commandService).delete(7L);
    }

    @Test
    @DisplayName("不属于这一批的照片不删——前端传错 id 不该删到别处")
    void deletePhotoRejectsForeignPhoto() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        when(photoMapper.selectById(7L)).thenReturn(inBatch(7L, 2L));

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.deletePhoto(1L, 7L));

        assertEquals(ErrorCode.NOT_FOUND, e.errorCode());
        verify(commandService, never()).delete(anyLong());
    }

    @Test
    @DisplayName("已经绑到记录上的照片（batch_id 为空）不能再从导入页删")
    void deletePhotoRejectsBoundPhoto() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        Photo bound = photo(7L, 0, 120.1, 30.2);
        bound.setPlaceId(99L);
        when(photoMapper.selectById(7L)).thenReturn(bound);

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.deletePhoto(1L, 7L));

        assertEquals(ErrorCode.NOT_FOUND, e.errorCode());
        verify(commandService, never()).delete(anyLong());
    }

    @Test
    @DisplayName("重复删是幂等的：照片早已不在，直接成功")
    void deletePhotoIsIdempotent() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));
        when(photoMapper.selectById(7L)).thenReturn(null);

        service.deletePhoto(1L, 7L);

        verify(commandService, never()).delete(anyLong());
    }

    @Test
    @DisplayName("批次已确认就不再允许删——那一批的照片已经入库了")
    void deletePhotoRejectsFinishedBatch() {
        ImportBatch confirmed = pending(OffsetDateTime.now().plusHours(1));
        confirmed.setStatus(ImportBatch.CONFIRMED);
        when(batchMapper.selectById(1L)).thenReturn(confirmed);

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.deletePhoto(1L, 7L));

        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
        verify(commandService, never()).delete(anyLong());
    }

    /* ---------- 辅助 ---------- */

    /** 一张还挂在批次里的照片（还没绑到记录上）。 */
    private static Photo inBatch(long id, long batchId) {
        Photo photo = photo(id, 0, 120.1, 30.2);
        photo.setBatchId(batchId);
        return photo;
    }

    private static ImportBatch pending(OffsetDateTime expiresAt) {
        ImportBatch batch = new ImportBatch();
        batch.setId(1L);
        batch.setStatus(ImportBatch.PENDING);
        batch.setTotal(10);
        batch.setExpiresAt(expiresAt);
        return batch;
    }

    private static Photo photo(long id, int seq, Double lng, Double lat) {
        Photo photo = new Photo();
        photo.setId(id);
        photo.setBatchSeq(seq);
        photo.setTakenAt(OffsetDateTime.parse("2026-10-02T10:14:47+08:00"));
        photo.setLngWgs(lng == null ? null : BigDecimal.valueOf(lng));
        photo.setLatWgs(lat == null ? null : BigDecimal.valueOf(lat));
        // 四档对象都要有：撤销时按这四个 key 批量删（漏一档就是一堆孤儿）
        photo.setObjectKey("originals/a.jpg");
        photo.setWebpKey("webp/a.webp");
        photo.setMidKey("mids/a.webp");
        photo.setThumbKey("thumbs/a.webp");
        return photo;
    }

    private static MultipartFile file() {
        return new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[]{1, 2, 3});
    }
}
