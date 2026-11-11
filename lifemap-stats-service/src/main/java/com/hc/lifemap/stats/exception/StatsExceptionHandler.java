package com.hc.lifemap.stats.exception;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.common.api.ErrorCode;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 统计服务的错误出口：把「下游挂了」翻成一句用户能看懂的话，HTTP 一律 200 + 业务码
 * （dev_doc §6.2），只有真 bug 才留堆栈。
 *
 * <p><b>basePackages 必须限定在 controller</b>：不限包时 {@code /actuator/health}
 * 也会被本 advice 接管，返回结构变成 {@code ApiResponse}，健康检查脚本会判失败。</p>
 */
@RestControllerAdvice(basePackages = "com.hc.lifemap.stats.controller")
public class StatsExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(StatsExceptionHandler.class);

    /**
     * place 明确返回了业务错误（code != 0），或空响应。
     *
     * <p>message 直接透出：它来自 place 的 {@code ApiResponse.message}，本来就是给人看的
     * （「page 必须从 1 开始」），再包一层「统计服务内部错误」只会丢掉有用信息。</p>
     */
    @ExceptionHandler(StatsDependencyException.class)
    public ApiResponse<Void> handleDependency(StatsDependencyException ex) {
        log.warn("统计依赖不可用: {}", ex.getMessage());
        return ApiResponse.<Void>fail(ErrorCode.INTERNAL_ERROR, ex.getMessage());
    }

    /**
     * 传输层失败：连接不上、读超时、HTTP 4xx/5xx。
     *
     * <p>status 为 -1 是 Feign 对「压根没连上」的表示（含连接超时与读超时），
     * 5xx 则是 place 自己出错。两者对用户的含义不同，分开说，别都糊成「服务异常」。</p>
     *
     * <p>这里只打 WARN 不打堆栈：Feign 已经替我们记了请求行与状态，
     * 再叠一屏堆栈只会把真正的 bug 淹掉。</p>
     */
    @ExceptionHandler(FeignException.class)
    public ApiResponse<Void> handleFeign(FeignException ex) {
        log.warn("调用 place-service 失败 status={} message={}", ex.status(), ex.getMessage());
        String message;
        if (ex.status() <= 0) {
            message = "地点服务暂时不可用，请稍后重试";
        } else if (ex.status() >= 500) {
            message = "地点服务内部错误（HTTP " + ex.status() + "），请稍后重试";
        } else {
            message = "地点服务拒绝了请求（HTTP " + ex.status() + "）";
        }
        return ApiResponse.<Void>fail(ErrorCode.INTERNAL_ERROR, message);
    }

    /** 兜底：真出了 bug 才走这里，必须留堆栈。 */
    @ExceptionHandler(Exception.class)
    public ApiResponse<Void> handleUnexpected(Exception ex) {
        log.error("未捕获异常", ex);
        return ApiResponse.<Void>fail(ErrorCode.INTERNAL_ERROR);
    }
}
