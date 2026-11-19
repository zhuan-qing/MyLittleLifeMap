package com.hc.lifemap.place.service;

import com.hc.lifemap.place.client.StatsCacheClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * 写后失效的容错（B4）：stats 挂了不能把删除/新增接口拖成 500。
 *
 * <p>"尽力而为"是这段代码唯一值得测的性质——正常路径只有一行调用，
 * 出错时的行为才是它存在的理由。</p>
 */
@ExtendWith(MockitoExtension.class)
class StatsCacheInvalidatorTest {

    @Mock
    private StatsCacheClient client;

    private StatsCacheInvalidator invalidator;

    @BeforeEach
    void setUp() {
        invalidator = new StatsCacheInvalidator(client);
    }

    @Test
    @DisplayName("正常：调用一次失效接口")
    void shouldCallClientOnce() {
        invalidator.evictQuietly();

        verify(client).evictLightup();
        verifyNoMoreInteractions(client);
    }

    @Test
    @DisplayName("stats 不可用：吞掉异常，写操作照常成功")
    void shouldSwallowFailure() {
        doThrow(new RuntimeException("503 Service Unavailable"))
                .when(client).evictLightup();

        assertDoesNotThrow(invalidator::evictQuietly);
        verify(client).evictLightup();
    }
}
