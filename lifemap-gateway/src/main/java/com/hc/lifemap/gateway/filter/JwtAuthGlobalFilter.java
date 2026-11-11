package com.hc.lifemap.gateway.filter;

import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.common.constant.HeaderConstants;
import com.hc.lifemap.gateway.config.JwtProperties;
import com.hc.lifemap.gateway.web.ApiResponseWriter;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 统一鉴权：验签 + 注入 {@code X-User-Id} + 剥掉 {@code Authorization}。
 *
 * <p>下游服务不再重复验签（单用户产品也没有权限模型），它们只认网关注入的身份头。</p>
 *
 * <p>顺序紧跟 traceId 之后（{@code HIGHEST_PRECEDENCE + 10}）：401 响应也要带 traceId，
 * 所以清单里的 traceId 过滤器必须先跑。</p>
 */
@Component
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthGlobalFilter.class);

    private static final String BEARER_PREFIX = "Bearer ";

    /** 只有登录与探活免验签。除此之外一律 401——白名单多一条就是一个洞。 */
    private static final List<String> WHITELIST = List.of("/api/login", "/actuator");

    private final SecretKey signingKey;
    private final ApiResponseWriter responseWriter;

    public JwtAuthGlobalFilter(JwtProperties jwtProperties, ApiResponseWriter responseWriter) {
        // 与 place 用同一份密钥：那边签、这边验，值不同就是全站 401
        this.signingKey = Keys.hmacShaKeyFor(jwtProperties.secret().getBytes(StandardCharsets.UTF_8));
        this.responseWriter = responseWriter;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (isWhitelisted(path)) {
            return chain.filter(exchange);
        }

        String authorization = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
            return unauthorized(exchange, "请先登录");
        }

        Claims claims;
        try {
            // verifyWith 让 jjwt 读 header 里的 alg 去验，不要手写死 HS256：
            // 哪天换算法，改签发方一处就够，验收方不用跟着动
            claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(authorization.substring(BEARER_PREFIX.length()).trim())
                    .getPayload();
        } catch (ExpiredJwtException e) {
            return unauthorized(exchange, "登录已过期，请重新登录");
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("凭证解析失败: {}", e.getClass().getSimpleName());
            return unauthorized(exchange, "登录状态无效，请重新登录");
        }

        String userId = claims.getSubject();
        if (userId == null || userId.isBlank()) {
            return unauthorized(exchange, "登录状态无效，请重新登录");
        }

        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> {
                    // set 而不是 add：客户端自己带 X-User-Id 时必须被覆盖，否则等于允许伪造身份
                    headers.set(HeaderConstants.USER_ID, userId);
                    // 下游不需要原始凭证，留着只会让它跟着内网调用到处跑
                    headers.remove(HttpHeaders.AUTHORIZATION);
                })
                .build();
        return chain.filter(exchange.mutate().request(request).build());
    }

    private boolean isWhitelisted(String path) {
        for (String prefix : WHITELIST) {
            if (path.equals(prefix) || path.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }

    /** 401 的 body 与业务服务同构（code 10401 + 可展示文案），前端据此跳登录页。 */
    private Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        log.debug("拒绝请求 {} {}: {}", exchange.getRequest().getMethod(),
                exchange.getRequest().getPath().value(), message);
        return responseWriter.write(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, message);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
