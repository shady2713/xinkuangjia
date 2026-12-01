package com.basicframework.module.system.dal.redis.oauth2;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证 {@link OAuth2AccessTokenRedisDAO} 的空闲活动标记读写、续期与批量清理键格式。
 *
 * @author shady
 */
@ExtendWith(MockitoExtension.class)
class OAuth2AccessTokenRedisDAOTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    private OAuth2AccessTokenRedisDAO dao;

    @BeforeEach
    void setUp() {
        dao = new OAuth2AccessTokenRedisDAO();
        ReflectionTestUtils.setField(dao, "stringRedisTemplate", stringRedisTemplate);
    }

    @Test
    void managesActivityMarkersAndDeletesLegacyKeys() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        dao.setActive("tok-1", Duration.ofMinutes(30));
        verify(valueOperations).set("oauth2_access_token_active:tok-1", "1", 1_800_000L, TimeUnit.MILLISECONDS);

        when(stringRedisTemplate.expire("oauth2_access_token_active:tok-1", 1_800_000L, TimeUnit.MILLISECONDS))
                .thenReturn(true);
        assertThat(dao.refreshActive("tok-1", Duration.ofMinutes(30))).isTrue();

        when(stringRedisTemplate.hasKey("oauth2_access_token_active:tok-1")).thenReturn(true);
        assertThat(dao.isActive("tok-1")).isTrue();

        dao.delete("tok-1");
        verify(stringRedisTemplate).delete("oauth2_access_token:tok-1");

        dao.deleteActive("tok-1");
        verify(stringRedisTemplate).delete("oauth2_access_token_active:tok-1");

        dao.deleteList(List.of("tok-1", "tok-2"));
        verify(stringRedisTemplate).delete(List.of("oauth2_access_token:tok-1", "oauth2_access_token:tok-2"));
        verify(stringRedisTemplate).delete(List.of("oauth2_access_token_active:tok-1", "oauth2_access_token_active:tok-2"));
    }
}
