package com.hc.lifemap.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.charset.StandardCharsets;

/**
 * 网关侧的 JWT 配置（{@code lifemap.jwt}），只要 secret，ttl 是签发方（place）的事。
 *
 * <p>与 place 的处理不同——这里密钥不合法就直接起不来。地点服务缺 Key 只是地理接口不可用，
 * 网关缺密钥则是全站 401/500，起得来也用不了，与其让人对着"每个请求都失败"猜，不如启动就报。</p>
 */
@ConfigurationProperties(prefix = "lifemap.jwt")
public record JwtProperties(String secret) {

    /** HS256 的硬性要求。 */
    private static final int MIN_SECRET_BYTES = 32;

    public JwtProperties {
        secret = secret == null ? "" : secret.trim();
        if (secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("lifemap.jwt.secret 未配置或短于 " + MIN_SECRET_BYTES
                    + " 字节：网关无法验签。在 .env 里设 LIFEMAP_JWT_SECRET（openssl rand -base64 48），"
                    + "且必须与 place-service 用的是同一个值");
        }
    }
}
