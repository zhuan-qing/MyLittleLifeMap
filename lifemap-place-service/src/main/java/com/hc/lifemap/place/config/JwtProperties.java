package com.hc.lifemap.place.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 登录凭证配置（{@code lifemap.jwt}）。
 *
 * <p>{@code secret} 只从环境变量 / Nacos 注入，代码库里不出现真值——仓库是给未来的自己看的，
 * 也是备份会带走的东西，密钥进去了就等于公开。空值不拦启动（与 {@code AmapProperties} 的
 * 处理一致：缺配置不该让整个地点服务起不来），但登录时会直接报可读的 50000，而不是
 * 让 jjwt 抛 {@code WeakKeyException} 这种看不出所以然的栈。</p>
 *
 * <p>{@code ttl} 默认七天：自用产品，太短会天天被踢回登录页，太长等于没设过期。</p>
 */
@ConfigurationProperties(prefix = "lifemap.jwt")
public record JwtProperties(String secret, Duration ttl) {

    public JwtProperties {
        secret = secret == null ? "" : secret.trim();
        ttl = (ttl == null || ttl.isZero() || ttl.isNegative()) ? Duration.ofDays(7) : ttl;
    }

    /** 按 UTF-8 计算字节数——HS256 的要求是 256 位密钥，不是 32 个字符。 */
    public int secretLengthInBytes() {
        return secret.getBytes(StandardCharsets.UTF_8).length;
    }
}
