package com.basicframework.framework.web.core.filter;

import com.basicframework.framework.common.util.servlet.ServletUtils;
import com.basicframework.framework.excel.core.util.ExcelUtils;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import com.basicframework.framework.xss.core.clean.JsoupXssCleaner;
import com.basicframework.framework.xss.core.filter.XssRequestWrapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证核心框架安全加固项：TraceFilter、可信代理 IP/CIDR 解析、Bearer 头严格校验、XSS 请求包装器与 Excel 公式中和。
 *
 * @author shady
 */
class CoreSecurityHardeningTest {

    @AfterEach
    void tearDown() {
        ServletUtils.setTrustedProxies(List.of());
        MDC.clear();
    }

    /** 验证 TraceFilter 写入 MDC 与 X-Trace-Id 响应头，并在请求结束后清理 MDC。 */
    @Test
    void traceFilterPopulatesAndCleansMdcAndResponseHeader() throws Exception {
        TraceFilter filter = new TraceFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin-api/test");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> mdcInsideChain = new AtomicReference<>();

        FilterChain chain = (req, res) -> mdcInsideChain.set(MDC.get(TraceFilter.MDC_TRACE_ID_KEY));
        filter.doFilter(request, response, chain);

        assertThat(mdcInsideChain.get()).isNotBlank();
        assertThat(response.getHeader(TraceFilter.HEADER_TRACE_ID)).isEqualTo(mdcInsideChain.get());
        assertThat(MDC.get(TraceFilter.MDC_TRACE_ID_KEY)).isNull();
    }

    /** 验证仅当直连来源命中可信代理 CIDR 时才解析 X-Forwarded-For，否则返回真实 remoteAddr。 */
    @Test
    void servletUtilsHonorsTrustedProxyCidrAllowlist() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("198.51.100.10");
        request.addHeader("X-Forwarded-For", "203.0.113.5");

        // 未配置可信代理时忽略 XFF 伪造
        ServletUtils.setTrustedProxies(List.of());
        assertThat(ServletUtils.getClientIP(request)).isEqualTo("198.51.100.10");

        // 配置 CIDR 命中后取右起首个非代理 IP
        ServletUtils.setTrustedProxies(List.of("10.0.0.0/8", "127.0.0.1"));
        MockHttpServletRequest proxied = new MockHttpServletRequest();
        proxied.setRemoteAddr("10.1.2.3");
        proxied.addHeader("X-Forwarded-For", "1.1.1.1, 203.0.113.8, 10.9.9.9");
        assertThat(ServletUtils.getClientIP(proxied)).isEqualTo("203.0.113.8");
    }

    /** 验证 Authorization 仅接受标准 Bearer 方案，忽略 Basic 等其他方案。 */
    @Test
    void securityFrameworkUtilsRejectsNonBearerAuthorizationScheme() {
        MockHttpServletRequest basicReq = new MockHttpServletRequest();
        basicReq.addHeader("Authorization", "Basic dXNlcjpwYXNz");
        assertThat(SecurityFrameworkUtils.obtainAuthorization(basicReq, "Authorization", "")).isNull();

        MockHttpServletRequest bearerReq = new MockHttpServletRequest();
        bearerReq.addHeader("Authorization", "Bearer my-token-123");
        assertThat(SecurityFrameworkUtils.obtainAuthorization(bearerReq, "Authorization", ""))
                .isEqualTo("my-token-123");
    }

    /** 验证 XssRequestWrapper 豁免非 HTML 协议头、覆盖 getHeaders 且对 parameterMap 返回隔离拷贝。 */
    @Test
    void xssRequestWrapperExemptsNonHtmlHeadersAndClonesParameterArrays() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer <abc>");
        request.addHeader("X-Custom", "<script>alert(1)</script>hello");
        request.setParameter("name", "<script>x</script>ok");

        XssRequestWrapper wrapper = new XssRequestWrapper(request, new JsoupXssCleaner());
        assertThat(wrapper.getHeader("Authorization")).isEqualTo("Bearer <abc>");
        assertThat(wrapper.getHeaders("Authorization").nextElement()).isEqualTo("Bearer <abc>");
        assertThat(wrapper.getHeader("X-Custom")).doesNotContain("<script>");

        String[] mapValues = wrapper.getParameterMap().get("name");
        assertThat(mapValues).containsExactly("ok");
        // 修改返回数组不得污染底层原始请求参数
        mapValues[0] = "mutated";
        assertThat(request.getParameterValues("name")[0]).isEqualTo("<script>x</script>ok");
    }

    /** 验证 Excel 公式中和处理前导空白与换行注入。 */
    @Test
    void excelUtilsNeutralizesFormulaInjectionIncludingWhitespaceAndNewlines() {
        assertThat(ExcelUtils.neutralizeFormula("=SUM(A1:A2)")).startsWith("'");
        assertThat(ExcelUtils.neutralizeFormula("  +cmd|' /C calc'!A0")).startsWith("'");
        assertThat(ExcelUtils.neutralizeFormula("\n=1+1")).startsWith("'");
        assertThat(ExcelUtils.neutralizeFormula("normal text")).isEqualTo("normal text");
    }
}
