package com.basicframework.framework.operatelog.core.aop;

import com.basicframework.framework.common.biz.system.logger.OperateLogCommonApi;
import com.basicframework.framework.common.biz.system.logger.dto.OperateLogCreateReqDTO;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.operatelog.core.annotation.OperateLog;
import com.basicframework.framework.security.core.LoginUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 在 {@code basic-framework-core} 模块内直接验证 {@link OperateLogAspect} 的 SpEL 解析、
 * 事务提交/回滚时机、批量 ID 截断、无 API 降级及切面异常不干扰业务主流程契约。
 *
 * @author shady
 */
class OperateLogAspectCoreTest {

    private final StubTxManager txManager = new StubTxManager();
    private final List<OperateLogCreateReqDTO> logs = new ArrayList<>();
    private OperateLogCommonApi api;
    private ObjectProvider<OperateLogCommonApi> apiProvider;
    private SampleTarget proxy;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        api = mock(OperateLogCommonApi.class);
        doAnswer(inv -> logs.add(inv.getArgument(0))).when(api).createOperateLogAsync(any());
        apiProvider = mock(ObjectProvider.class);
        when(apiProvider.getIfAvailable()).thenReturn(api);

        AspectJProxyFactory factory = new AspectJProxyFactory(new SampleTarget());
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(txManager, new AnnotationTransactionAttributeSource()));
        factory.addAspect(new OperateLogAspect(apiProvider));
        proxy = factory.getProxy();

        LoginUser user = new LoginUser();
        user.setId(7L);
        user.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/admin-api/demo/action");
        req.setQueryString("password=secret");
        req.addHeader("User-Agent", "CoreTestAgent");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
        MDC.put("traceId", "trace-core-1");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
        MDC.remove("traceId");
    }

    @Test
    void recordsSuccessOnPlainMethodAndSkipsWhenRecordFailureIsFalse() {
        Long id = proxy.createItem("demo");
        assertThat(id).isEqualTo(99L);
        assertThat(logs).hasSize(1);
        assertThat(logs.get(0).getBizId()).isEqualTo(99L);
        assertThat(logs.get(0).getAction()).isEqualTo("创建了【demo】");
        assertThat(logs.get(0).getRequestUrl()).isEqualTo("/admin-api/demo/action");

        logs.clear();
        assertThatThrownBy(() -> proxy.createItem("fail"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(logs).isEmpty();
    }

    @Test
    void recordsFailureAndTruncatesLargeBatchIdsAndHandlesCommitFailure() {
        List<Long> ids = LongStream.rangeClosed(1, 60).boxed().toList();
        assertThatThrownBy(() -> proxy.batchDelete(ids, true))
                .isInstanceOf(IllegalStateException.class);
        assertThat(logs).hasSize(1);
        assertThat(logs.get(0).getAction()).isEqualTo("批量删除失败");
        assertThat(logs.get(0).getExtra()).contains("\"result\":\"FAILURE\"", "\"count\":60", "\"idsTruncated\":true");

        logs.clear();
        txManager.failCommit = true;
        assertThatThrownBy(() -> proxy.batchDelete(List.of(1L, 2L), false))
                .isInstanceOf(TransactionSystemException.class);
        assertThat(logs).hasSize(1);
        assertThat(logs.get(0).getExtra()).contains("\"result\":\"FAILURE\"", "\"count\":2", "\"ids\":[1,2]");
    }

    @Test
    void ignoresMissingApiAndSwallowsAsyncEmitExceptions() {
        when(apiProvider.getIfAvailable()).thenReturn(null);
        assertThat(proxy.createItem("no-api")).isEqualTo(99L);
        assertThat(logs).isEmpty();

        when(apiProvider.getIfAvailable()).thenReturn(api);
        doThrow(new RuntimeException("queue full")).when(api).createOperateLogAsync(any());
        assertThat(proxy.createItem("broken-api")).isEqualTo(99L);
    }

    public static class SampleTarget {
        @OperateLog(type = "示例", subType = "创建", bizId = "#result", action = "创建了【#{#name}】")
        public Long createItem(String name) {
            if ("fail".equals(name)) {
                throw new IllegalArgumentException("bad name");
            }
            return 99L;
        }

        @Transactional(rollbackFor = Exception.class)
        @OperateLog(type = "示例", subType = "批量删除", action = "批量删除成功",
                recordFailure = true, failAction = "批量删除失败", batchIds = "#ids")
        public void batchDelete(List<Long> ids, boolean shouldFail) {
            if (shouldFail) {
                throw new IllegalStateException("denied");
            }
        }
    }

    private static final class StubTxManager extends AbstractPlatformTransactionManager {
        private boolean failCommit;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            if (failCommit) {
                throw new TransactionSystemException("commit failed");
            }
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
