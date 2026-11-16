package com.hc.lifemap.stats.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hc.lifemap.stats.dto.StatsSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 点亮结果的 Redis 缓存：key {@code lifemap:stats:lightup:v2}，TTL 5 分钟。
 *
 * <p><b>为什么不主动失效</b>（dev_doc §9.4 T03 的取舍）：单用户场景下，新增/删除地点后
 * 最多 5 分钟才反映到点亮图上，用户完全能接受；为此让 place 在写路径上回调 stats
 * 或者发消息，换来的是两个服务的耦合与一堆失败重试。这笔账不划算——真到了多用户，
 * 缓存键和后端都得重做，那时再引入失效机制。</p>
 *
 * <p><b>key 带版本号</b>：聚合口径一旦改（比如省从 2 位改 3 位），旧结果就是错的。
 * 换 {@code v1 → v2} 立刻生效，不必干等 5 分钟，也不必写一段一次性清理脚本。</p>
 *
 * <p><b>Redis 挂了不能连累首页</b>：所有异常都吞成 {@code Optional.empty()} 返回，
 * 调用方据此直连 place。WARN 只在故障首次出现时打一行——Redis 挂一小时会带来
 * 上千次请求，每个请求打一行等于用日志把磁盘写满。</p>
 */
@Component
public class LightupCache {

    private static final Logger log = LoggerFactory.getLogger(LightupCache.class);

    /**
     * 口径变了就换版本号，别改 key 的其他部分。
     *
     * <p>v1 → v2：B3 给 {@link com.hc.lifemap.stats.dto.RegionLightup} 加了 {@code lastVisitedOn}。
     * 旧缓存里没有这个字段，反序列化出来会是 null —— 不报错，但"最近一次到访"会整列为空，
     * 而且看起来像是功能没做。换版本号让旧值直接作废，比写清理脚本省事。</p>
     */
    private static final String KEY_VERSION = "v2";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final String key;
    private final Duration ttl;

    /** 当前是否处于降级状态：只在状态翻转时打日志（挂→一行 WARN，恢复→一行 INFO）。 */
    private final AtomicBoolean degraded = new AtomicBoolean(false);

    public LightupCache(StringRedisTemplate redis,
                        ObjectMapper objectMapper,
                        @Value("${lifemap.stats.cache.key-prefix:lifemap:stats:lightup}") String keyPrefix,
                        @Value("${lifemap.stats.cache.lightup-ttl:5m}") Duration ttl) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.key = keyPrefix + ":" + KEY_VERSION;
        this.ttl = ttl;
    }

    /** 命中返回值；未命中、Redis 不可用、缓存内容坏掉，一律返回空让调用方重算。 */
    public Optional<StatsSnapshot> get() {
        String json;
        try {
            json = redis.opsForValue().get(key);
        } catch (Exception e) {
            warnDegraded("读取", e);
            return Optional.empty();
        }

        if (json == null) {
            markHealthy();
            return Optional.empty();
        }
        try {
            StatsSnapshot snapshot = objectMapper.readValue(json, StatsSnapshot.class);
            markHealthy();
            return Optional.of(snapshot);
        } catch (JsonProcessingException e) {
            // 不是 Redis 的错，是内容与当前结构对不上（改过字段、手工改过 key）。
            // 删掉重算，否则接下来 5 分钟每次请求都要解析一遍坏数据。
            log.warn("点亮缓存无法解析，已丢弃 key={} err={}", key, e.getOriginalMessage());
            deleteQuietly();
            return Optional.empty();
        }
    }

    /** 写入失败只降级不抛：这一趟的数据已经算出来了，照常返回给用户。 */
    public void put(StatsSnapshot snapshot) {
        try {
            redis.opsForValue().set(key, objectMapper.writeValueAsString(snapshot), ttl);
            markHealthy();
        } catch (Exception e) {
            warnDegraded("写入", e);
        }
    }

    /**
     * Redis 又能用了：把降级标志翻回去，好让下一次故障还能再报一次。
     *
     * <p>放在读成功处也要调一次——只有写路径调的话，恢复后若一直命中缓存（不写），
     * 标志会永远停在 true，下次真出事时用户看不到任何告警。</p>
     */
    private void markHealthy() {
        if (degraded.compareAndSet(true, false)) {
            log.info("Redis 已恢复，点亮结果重新走缓存 key={}", key);
        }
    }

    private void deleteQuietly() {
        try {
            redis.delete(key);
        } catch (Exception e) {
            log.debug("删除坏缓存失败 key={}: {}", key, e.getMessage());
        }
    }

    private void warnDegraded(String action, Exception e) {
        if (degraded.compareAndSet(false, true)) {
            log.warn("Redis 不可用（{}失败），点亮改走直连 place，同类错误不再重复告警: {}",
                    action, e.getMessage());
        } else {
            log.debug("Redis 仍不可用（{}失败）: {}", action, e.getMessage());
        }
    }
}
