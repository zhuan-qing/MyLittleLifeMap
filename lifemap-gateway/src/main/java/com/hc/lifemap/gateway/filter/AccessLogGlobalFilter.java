package com.hc.lifemap.gateway.filter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 网关访问日志：每个请求一行，带上 traceId、方法、路径、状态码与耗时（P6-T04 补的"统一日志入口"）。
 *
 * <p>为什么需要它：没有这一行，"按 traceId 搜网关日志"永远搜不到东西——下游抛异常的堆栈在 place
 * 的日志里，而"这个请求到底进没进网关、被谁挡下来的"在网关侧没有任何痕迹。排查一次 401 与一次
 * 下游 500 时，缺这两条信息只能靠猜。</p>
 *
 * <p><b>traceId 显式写进消息体，不走 MDC</b>：网关是 WebFlux，一次请求会在不同 EventLoop 线程间跳，
 * {@code MDC.put} 写下的值在下游线程读不到（P3-T02 的坑）。所以这里从 {@code exchange} 的属性里取
 * （由 {@link TraceIdGlobalFilter} 放进去），日志 pattern 里那个 {@code %X{traceId}} 在网关这侧
 * 永远是空的——这两件事放在一起看，正好是"网关没有依赖 MDC"的证据。</p>
 *
 * <p>顺序夹在 traceId（最高优先级）与鉴权（+10）之间：必须比鉴权先跑，否则被 401 短路掉的请求
 * 根本到不了这里，而 401 恰恰是最需要日志的那类。</p>
 */
@Component
public class AccessLogGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AccessLogGlobalFilter.class);

    /** 探活不进访问日志：健康检查每几秒一次，记下来只会把真正的请求淹掉。 */
    private static final String SKIP_PREFIX = "/actuator";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getPath().value();
        if (path.startsWith(SKIP_PREFIX)) {
            return chain.filter(exchange);
        }

        String traceId = TraceIdGlobalFilter.traceIdOf(exchange);
        long startedAt = System.nanoTime();

        // doFinally 而不是成功回调：401/503/下游异常都是不同分支，只有 finally 保证每种结局都记一行
        return chain.filter(exchange).doFinally(signal -> {
            HttpStatusCode status = exchange.getResponse().getStatusCode();
            long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;
            log.info("[traceId={}] {} {} -> {} ({}ms)", traceId, request.getMethod(), path,
                    status == null ? "-" : status.value(), elapsedMs);
        });
    }

    @Override
    public int getOrder() {
        // traceId 是 HIGHEST_PRECEDENCE，鉴权是 +10，这里取中间值
        return Ordered.HIGHEST_PRECEDENCE + 5;
    }
}
