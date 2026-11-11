package com.hc.lifemap.gateway.filter;

import com.hc.lifemap.common.constant.HeaderConstants;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 链路 ID 入口：入站取 {@code X-Trace-Id}，没有就生成 16 位，写回响应头并透传给下游。
 *
 * <p>这里是 WebFlux 的 {@link GlobalFilter}，不是 Servlet 的 Filter——网关是反应式栈，
 * 一上来就 {@code MDC.put} 也没用：请求会在不同 EventLoop 线程间跳，下游线程读不到，
 * 同一次请求的两行日志甚至可能落在不同线程上。所以网关只负责"头透传"，
 * 真正写 MDC 由各服务自己的 {@code TraceIdFilter}（见 place-service）在 Servlet 线程里做。</p>
 *
 * <p>顺序排在最高优先级：它必须在鉴权（P3-T04）之前，这样 401 的响应也带 traceId，
 * 用户拿着回执来找问题时，网关与下游的日志能对上号。</p>
 */
@Component
public class TraceIdGlobalFilter implements GlobalFilter, Ordered {

    /** 与各服务 TraceIdFilter 的兜底位数一致，两边日志放一起看不出区别。 */
    private static final int TRACE_ID_LENGTH = 16;

    /**
     * 只收"看起来像 ID"的值：客户端传上来的头可以直接进日志，
     * 放任任意字符就是给了别人往日志里注入假行的机会（日志伪造）。
     * 不合规的一律丢掉重新生成，不报错——链路 ID 不该拦业务请求。
     */
    private static final Pattern SAFE_TRACE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    /** 供后续过滤器（鉴权、限流）读当前请求的 traceId，避免重复解析头。 */
    private static final String ATTR_TRACE_ID = TraceIdGlobalFilter.class.getName() + ".traceId";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String traceId = resolveTraceId(exchange.getRequest().getHeaders().getFirst(HeaderConstants.TRACE_ID));
        exchange.getAttributes().put(ATTR_TRACE_ID, traceId);

        // 请求头：set 而不是 add——客户端自己带的同名头必须被覆盖掉，
        // 否则下游会收到两个 X-Trace-Id，取到哪个看实现，日志就对不上了。
        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> headers.set(HeaderConstants.TRACE_ID, traceId))
                .build();

        // 响应头放进 beforeCommit：等下发的 401/503 是异常处理器写的，那时响应还没提交，
        // 在这里补头才不会被后面的错误处理冲掉。
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set(HeaderConstants.TRACE_ID, traceId);
            return Mono.empty();
        });

        return chain.filter(exchange.mutate().request(request).build());
    }

    /** 读当前请求的 traceId；没经过本过滤器（例如静态资源短路）时返回 null。 */
    public static String traceIdOf(ServerWebExchange exchange) {
        Object value = exchange.getAttributes().get(ATTR_TRACE_ID);
        return value instanceof String id ? id : null;
    }

    private String resolveTraceId(String inbound) {
        if (StringUtils.hasText(inbound) && SAFE_TRACE_ID.matcher(inbound).matches()) {
            return inbound;
        }
        return UUID.randomUUID().toString().replace("-", "").substring(0, TRACE_ID_LENGTH);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
