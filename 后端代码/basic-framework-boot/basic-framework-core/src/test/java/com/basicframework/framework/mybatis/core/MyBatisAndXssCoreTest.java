package com.basicframework.framework.mybatis.core;

import com.basicframework.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.basicframework.framework.xss.core.clean.JsoupXssCleaner;
import com.basicframework.framework.xss.core.filter.XssRequestWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 {@link LambdaQueryWrapperX} 条件构造与 {@link XssRequestWrapper} 参数/头清洗与认证头豁免。
 *
 * @author shady
 */
class MyBatisAndXssCoreTest {

    @Test
    void lambdaQueryWrapperXSkipsEmptyValuesAndAppendsPresentConditions() {
        LambdaQueryWrapperX<SampleEntity> empty = new LambdaQueryWrapperX<SampleEntity>()
                .likeIfPresent(SampleEntity::getName, "  ")
                .inIfPresent(SampleEntity::getId, List.of())
                .inIfPresent(SampleEntity::getId, (Object[]) new Long[0])
                .eqIfPresent(SampleEntity::getName, "")
                .neIfPresent(SampleEntity::getName, null)
                .gtIfPresent(SampleEntity::getId, null)
                .geIfPresent(SampleEntity::getId, null)
                .ltIfPresent(SampleEntity::getId, null)
                .leIfPresent(SampleEntity::getId, null)
                .betweenIfPresent(SampleEntity::getId, null, null);
        assertThat(empty.isEmptyOfWhere()).isTrue();

        LambdaQueryWrapperX<SampleEntity> populated = new LambdaQueryWrapperX<SampleEntity>()
                .likeIfPresent(SampleEntity::getName, "abc")
                .inIfPresent(SampleEntity::getId, List.of(1L, 2L))
                .inIfPresent(SampleEntity::getId, 3L, 4L)
                .eqIfPresent(SampleEntity::getName, "exact")
                .neIfPresent(SampleEntity::getName, "other")
                .gtIfPresent(SampleEntity::getId, 1L)
                .geIfPresent(SampleEntity::getId, 2L)
                .ltIfPresent(SampleEntity::getId, 10L)
                .leIfPresent(SampleEntity::getId, 9L)
                .betweenIfPresent(SampleEntity::getId, 1L, 5L)
                .betweenIfPresent(SampleEntity::getId, 2L, null)
                .betweenIfPresent(SampleEntity::getId, null, 8L);
        assertThat(populated.isEmptyOfWhere()).isFalse();
        assertThat(populated.getExpression().getNormal()).hasSizeGreaterThanOrEqualTo(10);
    }

    @Test
    void xssRequestWrapperCleansParametersHeadersAndPreservesAuthHeaders() {
        MockHttpServletRequest raw = new MockHttpServletRequest("GET", "/admin-api/demo");
        raw.setParameter("q", "<script>alert(1)</script>hello");
        raw.addParameter("tags", new String[]{"<b>ok</b>", "<img src=x onerror=alert(1)>"});
        raw.setAttribute("msg", "<script>x</script>hi");
        raw.setAttribute("num", 42);
        raw.addHeader("Authorization", "Bearer a+b/c=<>");
        raw.addHeader("X-Custom-Note", "<script>bad()</script>note");
        raw.setQueryString("q=<script>1</script>");

        XssRequestWrapper wrapped = new XssRequestWrapper(raw, new JsoupXssCleaner());
        assertThat(wrapped.getParameter("q")).isEqualTo("hello");
        assertThat(wrapped.getParameter("missing")).isNull();
        assertThat(wrapped.getParameterValues("tags")).hasSize(2);
        assertThat(wrapped.getParameterValues("tags")[1]).doesNotContain("onerror");
        assertThat(wrapped.getParameterValues("missing")).isNull();
        Map<String, String[]> map = wrapped.getParameterMap();
        assertThat(map.get("q")[0]).isEqualTo("hello");
        assertThat(wrapped.getAttribute("msg")).isEqualTo("hi");
        assertThat(wrapped.getAttribute("num")).isEqualTo(42);
        // Authorization 等协议头保留原值，普通自定义头执行清洗
        assertThat(wrapped.getHeader("Authorization")).isEqualTo("Bearer a+b/c=<>");
        assertThat(wrapped.getHeader("X-Custom-Note")).isEqualTo("note");
        assertThat(wrapped.getHeader("Missing-Header")).isNull();
        assertThat(Collections.list(wrapped.getHeaders("Authorization"))).containsExactly("Bearer a+b/c=<>");
        assertThat(Collections.list(wrapped.getHeaders("X-Custom-Note"))).containsExactly("note");
        assertThat(wrapped.getQueryString()).doesNotContain("<script>");
    }

    private static final class SampleEntity {
        private Long id;
        private String name;

        Long getId() {
            return id;
        }

        String getName() {
            return name;
        }
    }
}
