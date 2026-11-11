package com.hc.lifemap.stats.client;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.common.constant.HeaderConstants;
import com.hc.lifemap.stats.dto.RegionPageResponse;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * P4-T01/T02 的验收集：用一个 JDK 自带的 {@link HttpServer} 假扮 place，
 * 把「解码 / 超时 / 错误可见 / traceId 透传」四条一次性钉住。
 *
 * <p>为什么不连真 place：超时要验证「3 秒内失败」，真 place 得故意 sleep 5 秒才有意义，
 * 那种改造不该进主代码；假 server 想多慢有多慢，还能造 500 与空列表。</p>
 *
 * <p>为什么还要起 Spring 上下文：只测 Feign builder 证明不了 {@code @EnableFeignClients}、
 * 服务名、{@link com.hc.lifemap.stats.config.FeignConfig} 的 bean 真的被装配上了。
 * 负载均衡用 properties 里的 url 顶掉（{@code spring.cloud.openfeign.client.config.<name>.url}），
 * 不必为一个用例起 Nacos 注册与真实实例。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.cloud.nacos.discovery.enabled=false",
                "spring.cloud.nacos.config.enabled=false"
        })
class PlaceClientTest {

    /** 假 place：静态启动，{@link DynamicPropertySource} 求值时端口就已确定。 */
    private static final HttpServer FAKE_PLACE = startFakePlace();

    private static volatile int responseStatus = 200;
    private static volatile String responseBody = "{\"code\":0,\"data\":{\"regions\":[],\"total\":0}}";
    private static volatile long delayMillis = 0;
    private static final AtomicReference<String> LAST_TRACE_ID = new AtomicReference<>();
    private static final AtomicReference<String> LAST_URI = new AtomicReference<>();

    @Autowired
    private PlaceClient placeClient;

    @DynamicPropertySource
    static void feignTarget(DynamicPropertyRegistry registry) {
        // 覆盖 @FeignClient 的服务名解析：Feign 会直连这里，不走 LoadBalancer
        registry.add("spring.cloud.openfeign.client.config.place-service.url",
                () -> "http://127.0.0.1:" + FAKE_PLACE.getAddress().getPort());
    }

    @BeforeEach
    void resetFake() {
        responseStatus = 200;
        responseBody = "{\"code\":0,\"data\":{\"regions\":[],\"total\":0}}";
        delayMillis = 0;
        LAST_TRACE_ID.set(null);
        LAST_URI.set(null);
        MDC.clear();
    }

    @AfterAll
    static void stopFake() {
        FAKE_PLACE.stop(0);
    }

    @Test
    @DisplayName("成功响应：data 解出 regions/total，请求打到 /internal/places/regions 并带上分页参数")
    void shouldDecodeRegions() {
        responseBody = """
                {"code":0,"message":"ok","data":{"regions":[
                  {"adcode":"330106","province":"浙江省","city":"杭州市"},
                  {"adcode":null,"province":null,"city":null}],"total":2},
                 "traceId":"t-from-place","timestamp":"2026-11-11T10:00:00Z"}
                """;

        ApiResponse<RegionPageResponse> response = placeClient.regions(1, 2000);

        assertThat(response.code()).isZero();
        assertThat(response.data().total()).isEqualTo(2);
        assertThat(response.data().regions()).hasSize(2);
        assertThat(response.data().regions().get(0).adcode()).isEqualTo("330106");
        assertThat(response.data().regions().get(0).province()).isEqualTo("浙江省");
        assertThat(response.data().regions().get(1).adcode()).isNull();
        assertThat(response.data().isEmpty()).isFalse();
        assertThat(LAST_URI.get()).isEqualTo("/internal/places/regions?page=1&size=2000");
    }

    @Test
    @DisplayName("空数据：regions 为空列表时 isEmpty 为 true，不抛 NPE")
    void shouldTreatEmptyPageAsEmpty() {
        responseBody = "{\"code\":0,\"data\":{\"regions\":[],\"total\":0}}";

        ApiResponse<RegionPageResponse> response = placeClient.regions(2, 2000);

        assertThat(response.data().isEmpty()).isTrue();
        assertThat(response.data().total()).isZero();
    }

    @Test
    @DisplayName("读超时生效：假 place sleep 5s，调用约 3s 就失败而不是一直挂着")
    void shouldFailWithinReadTimeout() {
        delayMillis = 5_000;

        long startNanos = System.nanoTime();
        assertThatThrownBy(() -> placeClient.regions(1, 2000))
                .isInstanceOf(FeignException.class)
                .hasMessageContaining("Read timed out");
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000;

        // 读超时 3s；给调度留 1s 余量，同时必须明显短于下游的 5s
        assertThat(elapsedMillis).isBetween(2_500L, 4_000L);
    }

    @Test
    @DisplayName("place 返回 500：异常带状态码，不吞成空结果")
    void shouldSurfaceUpstreamError() {
        responseStatus = 500;
        responseBody = "{\"code\":50000,\"message\":\"服务内部错误\"}";

        assertThatThrownBy(() -> placeClient.regions(1, 2000))
                .isInstanceOf(FeignException.class)
                .satisfies(ex -> assertThat(((FeignException) ex).status()).isEqualTo(500));
    }

    @Test
    @DisplayName("traceId 透传：MDC 里的号原样进 X-Trace-Id，stats 与 place 的日志能拼起来")
    void shouldRelayTraceId() {
        MDC.put(HeaderConstants.MDC_TRACE_ID, "trace-p4-t01");

        placeClient.regions(1, 10);

        assertThat(LAST_TRACE_ID.get()).isEqualTo("trace-p4-t01");
    }

    @Test
    @DisplayName("没有 traceId 时不发脏头：宁可没有，也不要造一个对不上的号")
    void shouldNotSendTraceIdWhenAbsent() {
        placeClient.regions(1, 10);

        assertThat(LAST_TRACE_ID.get()).isNull();
    }

    private static HttpServer startFakePlace() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/places/regions", PlaceClientTest::handle);
            server.setExecutor(Executors.newFixedThreadPool(2));
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("假 place 启动失败", e);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        LAST_TRACE_ID.set(exchange.getRequestHeaders().getFirst(HeaderConstants.TRACE_ID));
        LAST_URI.set(exchange.getRequestURI().toString());
        if (delayMillis > 0) {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
        exchange.sendResponseHeaders(responseStatus, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }
}
