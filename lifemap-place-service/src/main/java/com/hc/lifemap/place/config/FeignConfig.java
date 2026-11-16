package com.hc.lifemap.place.config;

import com.hc.lifemap.common.constant.HeaderConstants;
import feign.Request;
import feign.RequestInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.util.concurrent.TimeUnit;

/**
 * place 侧的 Feign 配置：超时与 traceId 透传（B1）。
 *
 * <p>口径与 stats 的 {@code FeignConfig} 一致，但超时给了更多余量：stats 调 place 拉的是一条
 * 毫秒级 SQL，而 place 调 media 拉的是"一页最多 100 个地点的全部照片记录"（含逐条签名 URL）。
 * 同机 2s/5s：连接 2s 远超本地握手需要，5s 足够一次 IN 查询 + 签名，再慢就是 media 出了问题。</p>
 *
 * <p>失败不重试（Spring Cloud 默认 {@code Retryer.NEVER_RETRY}）。这里再叠一次重试的话，
 * 列表接口在 media 抖动时会被拖成"转圈 15 秒后仍然没有照片数"，比干脆降级更糟。</p>
 */
@Configuration(proxyBeanMethods = false)
public class FeignConfig {

    private static final Logger log = LoggerFactory.getLogger(FeignConfig.class);

    /** 同机调用，超过 2s 基本等于对端没在监听。 */
    private static final long CONNECT_TIMEOUT_MS = 2000;

    /** 一页最多 100 个地点 × 每个地点若干张照片，5s 还没回来就不该继续等。 */
    private static final long READ_TIMEOUT_MS = 5000;

    @Bean
    public Request.Options feignRequestOptions() {
        return new Request.Options(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS,
                READ_TIMEOUT_MS, TimeUnit.MILLISECONDS, false);
    }

    /**
     * traceId 透传：同一次列表请求在 place 与 media 的日志里要能拼成一条。
     *
     * <p>MDC 没值时跳过，不凭空造号 —— 造出来的号与网关、与调用方都对不上，比没有更误导。</p>
     */
    @Bean
    public RequestInterceptor traceIdRelayInterceptor() {
        return template -> {
            String traceId = MDC.get(HeaderConstants.MDC_TRACE_ID);
            if (StringUtils.hasText(traceId)) {
                template.header(HeaderConstants.TRACE_ID, traceId);
            } else {
                log.debug("MDC 无 traceId，Feign 请求不带头 url={}", template.url());
            }
        };
    }
}
