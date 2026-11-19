package com.hc.lifemap.place.service;

import com.hc.lifemap.place.client.StatsCacheClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 写操作之后的点亮缓存失效（B4）。
 *
 * <p><b>为什么单独一个组件</b>：失效是"尽力而为"的旁路动作，不能污染
 * {@link PlaceCommandService} 的事务语义——三个写方法里各塞一个 try/catch，
 * 读代码的人会以为它和落库是一件事。这里把"跨服务 + 吞异常"收在一处。</p>
 *
 * <p><b>为什么在 controller 层调用</b>：{@code delete} 的事务边界在 service 的方法上，
 * 方法返回（controller 拿到返回值）时已经提交。在那里清缓存，读路径才不会
 * 把"提交前的旧数据"重新聚合回快照——这是最常见的缓存失效竞态。</p>
 *
 * <p><b>失败只记日志</b>：写操作已经成功，cache 清不掉最坏退化成 5 分钟内不一致，
 * 前端还有本地校正兜底。让删除接口因为"统计服务抖了一下"返回 500 才是真的错。</p>
 */
@Component
public class StatsCacheInvalidator {

    private static final Logger log = LoggerFactory.getLogger(StatsCacheInvalidator.class);

    private final StatsCacheClient client;

    public StatsCacheInvalidator(StatsCacheClient client) {
        this.client = client;
    }

    /**
     * 尽力清掉 stats 的点亮快照；任何异常都吞掉。
     *
     * <p>不设重试：重试三次仍失败时用户已经等了几秒，而结果只是"晚 5 分钟"，
     * 收益低于把写请求拖长的代价。</p>
     */
    public void evictQuietly() {
        try {
            client.evictLightup();
            log.debug("已请求 stats 失效点亮缓存");
        } catch (RuntimeException e) {
            // 只记类型：Feign 异常消息里带完整 URL，写多了会把日志刷满
            log.warn("点亮缓存失效失败，写操作已成功，最多 5 分钟内不一致: {}", e.getClass().getSimpleName());
        }
    }
}
