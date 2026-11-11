package com.hc.lifemap.gateway.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.gateway.filter.TraceIdGlobalFilter;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 网关自己的错误出口：把 {@link ApiResponse} 写进 WebFlux 的响应。
 *
 * <p>不能复用业务服务的 {@code GlobalExceptionHandler}——那是 Servlet 栈的，
 * 网关这边只有一个 {@link ServerHttpResponse} 要手写字节。</p>
 *
 * <p>三个容易漏的点：Content-Type 要带 {@code charset=UTF-8}（否则中文在部分客户端里按 latin-1 解，
 * 变成问号）；{@code Content-Length} 要显式设（不设是 chunked，axios 能收但有些网关/代理会改写）；
 * body 必须 {@code wrap} 成 {@link DataBuffer}，直接 write 字符串是不认的。</p>
 */
@Component
public class ApiResponseWriter {

    /** 与业务服务的响应头保持一致：JSON + 明确编码。 */
    private static final MediaType JSON_UTF8 = MediaType.parseMediaType("application/json;charset=UTF-8");

    private final ObjectMapper objectMapper;

    public ApiResponseWriter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 写一个与业务服务同构的错误响应。
     *
     * @param status  HTTP 状态码（网关注重传输层语义：401 就是 401，不像业务接口那样一律 200）
     * @param code    业务码，前端按它跳登录页
     * @param message 可直接展示给用户的文案
     */
    public Mono<Void> write(ServerWebExchange exchange, HttpStatus status, ErrorCode code, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(JSON_UTF8);

        ApiResponse<Void> body = ApiResponse.<Void>fail(code, message)
                .withTraceId(TraceIdGlobalFilter.traceIdOf(exchange));
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (Exception e) {
            // 兜底：序列化都不可能失败（结构固定），真失败也不能让请求悬着
            bytes = ("{\"code\":" + code.code() + ",\"message\":\"" + code.message() + "\"}")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        response.getHeaders().setContentLength(bytes.length);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }
}
