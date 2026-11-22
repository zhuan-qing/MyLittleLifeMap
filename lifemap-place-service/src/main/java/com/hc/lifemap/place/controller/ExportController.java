package com.hc.lifemap.place.controller;

import com.hc.lifemap.common.constant.HeaderConstants;
import com.hc.lifemap.place.service.ExportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 全量导出（P6-T02 / B1）：{@code GET /api/export} → 一个 zip（{@code index.html} +
 * {@code data/place.json} + {@code photos/} + {@code thumbs/} + {@code README.md}）。
 * 包内布局见 {@code ExportLayout}。
 *
 * <p>三条约定：</p>
 * <ol>
 *   <li><b>流式</b>：返回 {@link StreamingResponseBody}，容器一边生成一边往客户端推。
 *       先落临时文件再 send 的写法会让"500 张照片"占满磁盘 IO，也让用户在前 30 秒看不到任何反应。</li>
 *   <li><b>不套 {@code ApiResponse}</b>：二进制包没有地方放 {@code code/message}。所以失败必须是
 *       "还没开始写"的失败——{@code ExportService.prepare()} 在返回 {@code ResponseEntity}
 *       之前就把地点与照片清单取好，那一步抛的 {@code BizException} 仍能被
 *       {@code GlobalExceptionHandler} 翻译成正常的 JSON 错误。</li>
 *   <li><b>traceId 要跟进异步线程</b>：{@link StreamingResponseBody} 在另一条线程执行，
 *       MDC 不会自动带过去；不手动搬一次，导出的日志就只剩一半能按 traceId 搜到。</li>
 * </ol>
 */
@RestController
@RequestMapping("/api")
public class ExportController {

    private static final Logger log = LoggerFactory.getLogger(ExportController.class);

    /** 文件名带分钟级时间戳：同一分钟内多次导出会覆盖，正好符合"最新一份"的直觉。 */
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

    private final ExportService exportService;

    public ExportController(ExportService exportService) {
        this.exportService = exportService;
    }

    /**
     * 全量或按筛选导出。
     *
     * <p>没有参数 = 全量（老行为不变）；带了参数 = 只打包这些记录及其照片，
     * 参数与时间轴页面一一对应，所以页面上写"导出当前 4 条"，包里就是 4 条。
     * 未知参数不影响结果，避免前端多传一个字段就导出空包。</p>
     */
    @GetMapping("/export")
    public ResponseEntity<StreamingResponseBody> export(
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) String province,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String rating,
            @RequestParam(required = false) String has) {
        // 关键顺序：快照必须在返回 ResponseEntity 之前取（此刻响应头还没发）。
        // media 挂掉时 prepare() 抛 BizException，由 GlobalExceptionHandler 翻成
        // HTTP 200 + code 50000 的 JSON —— 前端能弹出"为什么失败"。
        // 若把这一步挪进下面的 lambda（异步线程），状态码 200 早已发出，客户端只会拿到一个
        // 0 字节或半截的 zip，还会以为导出成功。
        ExportService.Plan plan = exportService.prepare(
                new ExportService.Filters(year, month, province, city, keyword, rating, has));

        String root = "lifemap-export-" + FILE_STAMP.format(LocalDateTime.now());
        String fileName = root + ".zip";
        String traceId = MDC.get(HeaderConstants.MDC_TRACE_ID);

        StreamingResponseBody body = out -> {
            if (traceId != null) {
                MDC.put(HeaderConstants.MDC_TRACE_ID, traceId);
            }
            try {
                exportService.write(plan, root, out);
            } catch (IOException ex) {
                // 已经开始写了，只能用日志留下证据（响应头早就发出去了，改不了状态码）
                log.error("导出中断（客户端可能已断开）: {}", ex.toString());
                throw ex;
            } finally {
                MDC.remove(HeaderConstants.MDC_TRACE_ID);
            }
        };

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                // 导出的是一份快照，不要让浏览器/代理缓存它
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }
}
