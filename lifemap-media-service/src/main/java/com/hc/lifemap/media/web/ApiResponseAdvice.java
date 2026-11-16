package com.hc.lifemap.media.web;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.common.constant.HeaderConstants;
import org.slf4j.MDC;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 把 {@link TraceIdFilter} 写进 MDC 的 traceId 回填到 {@code ApiResponse}（P6-T04 补）。
 *
 * <p>dev_doc §6.2 要求"所有响应带 traceId"，而 media 在此之前只有响应头有、响应体是 null：
 * 前端把 {@code body.traceId} 当排查凭据时，上传失败的那条会拿到空值。</p>
 *
 * <p>只认 {@code ApiResponse}：media 的 {@code /internal/**} 返回的是裸 map / 裸 list / 裸 record，
 * 那是服务之间的数据契约，不该被套一层统一响应体（P2-T07 的约定）。</p>
 */
@RestControllerAdvice(basePackages = "com.hc.lifemap.media")
public class ApiResponseAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return ApiResponse.class.isAssignableFrom(returnType.getParameterType());
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        // ApiResponse 是 record，withTraceId 返回新实例：必须用返回值
        if (body instanceof ApiResponse<?> apiResponse) {
            return apiResponse.withTraceId(MDC.get(HeaderConstants.MDC_TRACE_ID));
        }
        return body;
    }
}
