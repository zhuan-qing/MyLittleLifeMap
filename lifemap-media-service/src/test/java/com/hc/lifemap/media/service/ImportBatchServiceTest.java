package com.hc.lifemap.media.service;

import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.media.dto.ImportBatchVO;
import com.hc.lifemap.media.entity.ImportBatch;
import com.hc.lifemap.media.entity.Photo;
import com.hc.lifemap.media.mapper.ImportBatchMapper;
import com.hc.lifemap.media.mapper.PhotoMapper;
import com.hc.lifemap.media.storage.PhotoUrlResolver;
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
import static org.mockito.ArgumentMatchers.eq;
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

    private ImportBatchService service;

    @BeforeEach
    void setUp() {
        service = new ImportBatchService(batchMapper, photoMapper, uploadService, urlResolver);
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
        verify(uploadService).uploadToBatch(eq(1L), eq(3), any(MultipartFile.class));
    }

    @Test
    @DisplayName("详情映射：进度按实际张数，坐标为空时是 null 而不是 0")
    void detailMapsPhotos() {
        when(batchMapper.selectById(1L)).thenReturn(pending(OffsetDateTime.now().plusHours(1)));

        Photo located = photo(7L, 2, 120.1445, 30.2451);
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
    }

    @Test
    @DisplayName("批次不存在：10404，不是 500")
    void detailRejectsMissingBatch() {
        when(batchMapper.selectById(9L)).thenReturn(null);

        PhotoUploadService.PhotoRejected e = assertThrows(PhotoUploadService.PhotoRejected.class,
                () -> service.detail(9L));

        assertEquals(ErrorCode.NOT_FOUND, e.errorCode());
    }

    /* ---------- 辅助 ---------- */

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
        photo.setThumbKey("thumbs/a.webp");
        return photo;
    }

    private static MultipartFile file() {
        return new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[]{1, 2, 3});
    }
}
