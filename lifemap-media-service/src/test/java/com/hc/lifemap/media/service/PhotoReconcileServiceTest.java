package com.hc.lifemap.media.service;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.media.client.PlaceEventClient;
import com.hc.lifemap.media.config.S3Properties;
import com.hc.lifemap.media.entity.Photo;
import com.hc.lifemap.media.mapper.PhotoMapper;
import com.hc.lifemap.media.storage.S3Storage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P6-T03 对账的四条口径：事件清照片、删失败不回执、宽限期边界、地点没删不动手。
 *
 * <p>这一层不碰真库真桶，验的是<b>判定</b>而不是"能不能删"：什么时候该删、什么时候必须留、
 * 什么时候不能回执。真机上的对象消失由验收记录负责。</p>
 */
@ExtendWith(MockitoExtension.class)
class PhotoReconcileServiceTest {

    private static final S3Properties PROPS = new S3Properties("http://127.0.0.1:9000", "key", "secret",
            "lifemap", Duration.ofHours(1), "originals", "webp", "mids", "thumbs");

    @Mock
    private PhotoMapper photoMapper;

    @Mock
    private S3Storage storage;

    @Mock
    private PlaceEventClient placeEventClient;

    private PhotoReconcileService newService() {
        return new PhotoReconcileService(photoMapper, storage, PROPS, placeEventClient, 7, 500);
    }

    private static Photo photo(long id, long placeId, String base) {
        Photo photo = new Photo();
        photo.setId(id);
        photo.setPlaceId(placeId);
        photo.setObjectKey("originals/2026/11/" + base + ".png");
        photo.setWebpKey("webp/2026/11/" + base + ".webp");
        photo.setMidKey("mids/2026/11/" + base + ".webp");
        photo.setThumbKey("thumbs/2026/11/" + base + ".webp");
        return photo;
    }

    private void emptyBucket() {
        when(storage.list("originals/")).thenReturn(List.of());
        when(storage.list("webp/")).thenReturn(List.of());
        when(storage.list("mids/")).thenReturn(List.of());
        when(storage.list("thumbs/")).thenReturn(List.of());
        when(photoMapper.selectLiveKeys()).thenReturn(List.of());
    }

    @Test
    @DisplayName("地点已删：四个对象都删掉，事件回执，报告里的数字对得上")
    void purgesObjectsThenAcks() {
        when(placeEventClient.pending(500)).thenReturn(ApiResponse.ok(List.of(
                new PlaceEventClient.PendingEvent(47L, 18L, "PLACE_DELETED", true))));
        when(photoMapper.selectByPlaceIdIncludingDeleted(18L)).thenReturn(List.of(photo(21L, 18L, "a")));
        when(placeEventClient.ack(List.of(47L))).thenReturn(ApiResponse.ok(1));
        emptyBucket();

        PhotoReconcileService.ReconcileReport report = newService().reconcile();

        assertEquals(1, report.eventsFetched());
        assertEquals(1, report.eventsAcked());
        assertEquals(1, report.placesPurged());
        assertEquals(1, report.photosPurged());
        // 一张照片四个对象：原图 / 2048 / 1200 / 480，少删一个就是漏
        assertEquals(4, report.objectsRemoved());
        assertEquals(0, report.failures());
        verify(storage).remove("originals/2026/11/a.png");
        verify(storage).remove("webp/2026/11/a.webp");
        verify(storage).remove("mids/2026/11/a.webp");
        verify(storage).remove("thumbs/2026/11/a.webp");
    }

    @Test
    @DisplayName("删对象失败：事件不回执，留到下一轮；失败数进报告")
    void keepsEventPendingWhenDeleteFails() {
        when(placeEventClient.pending(500)).thenReturn(ApiResponse.ok(List.of(
                new PlaceEventClient.PendingEvent(52L, 23L, "PLACE_DELETED", true))));
        when(photoMapper.selectByPlaceIdIncludingDeleted(23L)).thenReturn(List.of(photo(24L, 23L, "b")));
        doThrow(new S3Storage.StorageException("桶断了", null)).when(storage).remove(anyString());
        emptyBucket();

        PhotoReconcileService.ReconcileReport report = newService().reconcile();

        assertEquals(1, report.failures());
        assertEquals(0, report.eventsAcked());
        verify(placeEventClient, never()).ack(anyList());
    }

    @Test
    @DisplayName("7 天宽限：新写入的孤儿对象留着，超过 7 天才删")
    void keepsFreshOrphanDeletesOldOne() {
        when(placeEventClient.pending(500)).thenReturn(ApiResponse.ok(List.of()));
        when(photoMapper.selectLiveKeys()).thenReturn(List.of());
        String fresh = "originals/2026/11/fresh.png";
        String old = "originals/2026/11/old.png";
        when(storage.list("originals/")).thenReturn(List.of(
                new S3Storage.StoredObject(fresh, Instant.now().minus(Duration.ofHours(1)), 10L),
                new S3Storage.StoredObject(old, Instant.now().minus(Duration.ofDays(8)), 10L)));
        when(storage.list("webp/")).thenReturn(List.of());
        when(storage.list("mids/")).thenReturn(List.of());
        when(storage.list("thumbs/")).thenReturn(List.of());

        PhotoReconcileService.ReconcileReport report = newService().reconcile();

        assertEquals(2, report.orphansScanned());
        assertEquals(1, report.orphansRemoved());
        verify(storage).remove(old);
        verify(storage, never()).remove(fresh);
    }

    @Test
    @DisplayName("事件说删了但地点还活着：一张照片也不动，事件仍回执")
    void doesNotTouchPhotosOfLivePlace() {
        when(placeEventClient.pending(500)).thenReturn(ApiResponse.ok(List.of(
                new PlaceEventClient.PendingEvent(60L, 30L, "PLACE_DELETED", false))));
        when(placeEventClient.ack(List.of(60L))).thenReturn(ApiResponse.ok(1));
        emptyBucket();

        PhotoReconcileService.ReconcileReport report = newService().reconcile();

        assertEquals(1, report.eventsAcked());
        assertEquals(0, report.photosPurged());
        verify(photoMapper, never()).selectByPlaceIdIncludingDeleted(anyLong());
        verify(storage, never()).remove(anyString());
    }

    @Test
    @DisplayName("有效记录引用的对象不在扫描视野内：哪怕很旧也不删")
    void neverDeletesReferencedObject() {
        when(placeEventClient.pending(500)).thenReturn(ApiResponse.ok(List.of()));
        when(photoMapper.selectLiveKeys()).thenReturn(List.of(photo(1L, 2L, "live")));
        when(storage.list("originals/")).thenReturn(List.of(new S3Storage.StoredObject(
                "originals/2026/11/live.png", Instant.now().minus(Duration.ofDays(30)), 10L)));
        when(storage.list("webp/")).thenReturn(List.of());
        when(storage.list("mids/")).thenReturn(List.of());
        when(storage.list("thumbs/")).thenReturn(List.of());

        PhotoReconcileService.ReconcileReport report = newService().reconcile();

        assertEquals(0, report.orphansRemoved());
        verify(storage, never()).remove(eq("originals/2026/11/live.png"));
    }
}
