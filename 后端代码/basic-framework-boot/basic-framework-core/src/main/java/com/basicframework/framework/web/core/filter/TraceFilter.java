package com.basicframework.framework.web.core.filter;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * 请求链路追踪过滤器：为每个 HTTP 请求注入受控格式的 {@code traceId} 到 SLF4J MDC 并在响应头回传，
 * 确保应用日志、登录审计与操作审计日志均具备统一可关联的链路标识。
 *
 * @author shady
 */
public class TraceFilter extends OncePerRequestFilter {

    /** MDC 键名，与 {@link com.basicframework.framework.common.util.monitor.TracerUtils} 及 logback-spring.xml 对齐。 */
    public static final String MDC_TRACE_ID_KEY = "traceId";

    /** 允许外部网关透传的链路追踪响应/请求头名称。 */
    public static final String HEADER_TRACE_ID = "X-Trace-Id";

    /** 严格限制外部传入 traceId 的字符集与长度，防止日志注入或超长截断。 */
    private static final Pattern SAFE_TRACE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{8,64}$");

    @Override
    @SuppressWarnings("NullableProblems")
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String incoming = request.getHeader(HEADER_TRACE_ID);
        String traceId = (StrUtil.isNotBlank(incoming) && SAFE_TRACE_ID_PATTERN.matcher(incoming.trim()).matches())
                ? incoming.trim()
                : IdUtil.fastSimpleUUID();
        MDC.put(MDC_TRACE_ID_KEY, traceId);
        response.setHeader(HEADER_TRACE_ID, traceId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_TRACE_ID_KEY);
        }
    }

}
