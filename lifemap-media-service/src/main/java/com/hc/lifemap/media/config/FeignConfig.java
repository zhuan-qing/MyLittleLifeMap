package com.hc.lifemap.media.config;

import com.hc.lifemap.common.constant.HeaderConstants;
import feign.RequestInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/**
 * media 侧 Feign 配置：只做 traceId 透传（P6-T04 补）。
 *
 * <p>media 在 P6-T03 之后第一次成为调用方（对账要问 place 要待处理事件）。没有这个拦截器，
 * place 会给自己造一个新号，"对账这条链路"在两边日志里各有一个号，拼不起来。
 * 与 place / stats 的同名 bean 一致：<b>MDC 没值时跳过，不凭空造号</b>——造出来的号跟谁都对不上，
 * 比没有更误导。</p>
 *
 * <p>超时不在这里配：media 调的是 place 的一条内部查询（毫秒级），Feign 默认的 10s/60s
 * 对这个场景足够宽，真超了就是 place 出了问题，早点暴露比调参数更有用。</p>
 */
@Configuration(proxyBeanMethods = false)
public class FeignConfig {

    private static final Logger log = LoggerFactory.getLogger(FeignConfig.class);

    @Bean
    public RequestInterceptor traceIdRelayInterceptor() {
        return template -> {
            String traceId = MDC.get(HeaderConstants.MDC_TRACE_ID);
            if (StringUtils.hasText(traceId)) {
                template.header(HeaderConstants.TRACE_ID, traceId);
            } else {
                // 定时任务线程没有 MDC：这是正常的（没有用户请求就没有号），留一行 debug 备查
                log.debug("MDC 无 traceId，Feign 请求不带头 url={}", template.url());
            }
        };
    }
}
