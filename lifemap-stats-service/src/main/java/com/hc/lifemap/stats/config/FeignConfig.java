package com.hc.lifemap.stats.config;

import com.hc.lifemap.common.constant.HeaderConstants;
import feign.Request;
import feign.RequestInterceptor;
import feign.Response;
import feign.Util;
import feign.codec.ErrorDecoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Feign 全局配置：超时、错误可见、traceId 透传。
 *
 * <p><b>超时必须显式配。</b>Feign 不配就是 10s/60s 的宽松默认值，而 stats 是同步链上的一环：
 * place 一条慢查询会把 stats 的 Tomcat 线程一起挂住，首页跟着转圈。同机调用给 1s/3s，
 * 超了就是 place 出了问题，早失败早报错。</p>
 *
 * <p><b>重试保持关闭。</b>Spring Cloud 默认就用 {@code Retryer.NEVER_RETRY}，这里不再声明一个
 * 同义 bean，只把结论写下来：谁要打开默认 Retryer（5 次、间隔递增），「3 秒内必须失败」
 * 就会变成「十几秒后才失败」，上面的超时配置等于白配。</p>
 */
@Configuration(proxyBeanMethods = false)
public class FeignConfig {

    private static final Logger log = LoggerFactory.getLogger(FeignConfig.class);

    /** 连接超时：stats 与 place 同机，TCP 握手超过 1s 基本等于对端没在监听。 */
    private static final long CONNECT_TIMEOUT_MS = 1000;

    /** 读超时：adcode 查询是毫秒级 SQL，3s 还没回就是慢查询，不能再等。 */
    private static final long READ_TIMEOUT_MS = 3000;

    /** 响应体进日志的长度上限：正常响应是上千个 adcode，全量打出来只会淹掉日志。 */
    private static final int BODY_LOG_LIMIT = 200;

    /**
     * 连接/读超时。注意别用 {@code new Request.Options(int, int)} 那个重载——它把两个值
     * 当毫秒用，写 1 和 3 会变成「1 毫秒超时」，第一次调用全部直接失败。
     */
    @Bean
    public Request.Options feignRequestOptions() {
        return new Request.Options(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS,
                READ_TIMEOUT_MS, TimeUnit.MILLISECONDS, false);
    }

    /**
     * 错误解码：上游非 2xx 时把状态码与响应体摘要打进 WARN，再把默认解码结果抛出去。
     *
     * <p>为什么不自己抛 {@code IllegalStateException}：调用方要能按 {@code FeignException#status()}
     * 区分「place 返回 500」和「place 连不上」，翻译成不同提示；一律包成运行时异常就把信息抹平了。</p>
     *
     * <p>body 是流，读一次就没了，所以先读成字节、重建 Response 再交给默认解码器，
     * 否则默认解码器拿到空 body，异常里的 {@code content()} 也是空的，排查时只剩一个状态码。</p>
     */
    @Bean
    public ErrorDecoder feignErrorDecoder() {
        ErrorDecoder delegate = new ErrorDecoder.Default();
        return (methodKey, response) -> {
            byte[] body = readBody(response);
            log.warn("Feign 调用失败 method={} status={} body={}",
                    methodKey, response.status(), abbreviate(body));
            return delegate.decode(methodKey, response.toBuilder().body(body).build());
        };
    }

    /**
     * traceId 透传：stats 日志里的号要跟着进 place，否则一次请求在两边各有一个号，拼不起来。
     *
     * <p>MDC 里没有值时跳过，不凭空造号——造出来的号与网关、调用方都对不上，
     * 比没有更误导。stats 请求入口写 MDC 的过滤器属于 T02，本卡不越界。</p>
     */
    @Bean
    public RequestInterceptor traceIdRelayInterceptor() {
        return template -> {
            String traceId = MDC.get(HeaderConstants.MDC_TRACE_ID);
            if (StringUtils.hasText(traceId)) {
                template.header(HeaderConstants.TRACE_ID, traceId);
            }
        };
    }

    /** 把响应体整体读出来；读失败返回空数组，宁可少一行日志也不要让解码再抛一个 IOException。 */
    private static byte[] readBody(Response response) {
        if (response.body() == null) {
            return new byte[0];
        }
        try {
            return Util.toByteArray(response.body().asInputStream());
        } catch (IOException e) {
            log.debug("读取 Feign 错误响应体失败 method={}", response.request().url(), e);
            return new byte[0];
        }
    }

    /** 日志用的摘要：换行压成空格，超长截断——错误体可能是整页 HTML，不能原样进日志。 */
    private static String abbreviate(byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8).replaceAll("\\s+", " ").strip();
        return text.length() <= BODY_LOG_LIMIT ? text : text.substring(0, BODY_LOG_LIMIT) + "...";
    }
}
