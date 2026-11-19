package com.hc.lifemap.stats.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 缓存失效（B4）：删的是哪个 key、Redis 挂掉时会不会把调用方带崩。
 *
 * <p>不起 Spring、不连 Redis：这里验的是"删 key"与"吞异常"两条约定，
 * 真实 TTL 行为由 Redis 自己保证。</p>
 */
class LightupCacheTest {

    private static final String PREFIX = "lifemap:stats:lightup";
    /** 与 {@code LightupCache.KEY_VERSION} 一致；换版本号时这条也要跟着改。 */
    private static final String EXPECTED_KEY = PREFIX + ":v2";

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    private LightupCache cache;

    @BeforeEach
    void setUp() {
        cache = new LightupCache(redis, new ObjectMapper(), PREFIX, Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("evict：删除带版本号的完整 key")
    void shouldDeleteVersionedKey() {
        when(redis.delete(EXPECTED_KEY)).thenReturn(true);

        assertThat(cache.evict()).isTrue();
        verify(redis).delete(EXPECTED_KEY);
    }

    @Test
    @DisplayName("evict：Redis 不可用时返回 false 且不抛异常")
    void shouldSwallowRedisFailure() {
        when(redis.delete(any(String.class))).thenThrow(new IllegalStateException("redis down"));

        assertThat(cache.evict()).isFalse();
    }
}
