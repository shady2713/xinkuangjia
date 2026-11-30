package com.basicframework.framework.xss.core.filter;

import com.basicframework.framework.xss.core.clean.XssCleaner;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Xss 请求 Wrapper
 *
 * @author shady
 */
public class XssRequestWrapper extends HttpServletRequestWrapper {

    /** 协议控制与认证头不属于富文本输入，跳过 HTML 实体清洗避免破坏凭据或标准头语义。 */
    private static final Set<String> NON_HTML_HEADERS = Set.of(
            "authorization", "cookie", "accept", "accept-encoding", "accept-language",
            "content-type", "content-length", "host", "origin", "referer",
            "range", "if-none-match", "if-modified-since", "x-forwarded-for", "x-real-ip"
    );

    private final XssCleaner xssCleaner;

    /**
     * 创建 XssRequestWrapper，并初始化所需依赖与配置。
     *
     * @param request HTTP 请求
     * @param xssCleaner xssCleaner参数
     */
    public XssRequestWrapper(HttpServletRequest request, XssCleaner xssCleaner) {
        super(request);
        this.xssCleaner = xssCleaner;
    }

    // ============================ parameter ============================
    /**
     * 获取参数Map。
     *
     * @return 查询或转换后的结果
     */
    @Override
    public Map<String, String[]> getParameterMap() {
        Map<String, String[]> map = new LinkedHashMap<>();
        Map<String, String[]> parameters = super.getParameterMap();
        for (Map.Entry<String, String[]> entry : parameters.entrySet()) {
            String[] values = entry.getValue();
            if (values == null) {
                map.put(entry.getKey(), null);
                continue;
            }
            String[] cleanedValues = new String[values.length];
            for (int i = 0; i < values.length; i++) {
                cleanedValues[i] = values[i] != null ? xssCleaner.clean(values[i]) : null;
            }
            map.put(entry.getKey(), cleanedValues);
        }
        return map;
    }

    /**
     * 获取参数Values。
     *
     * @param name name 参数
     * @return 查询或转换后的结果
     */
    @Override
    public String[] getParameterValues(String name) {
        String[] values = super.getParameterValues(name);
        if (values == null) {
            return null;
        }
        int count = values.length;
        String[] encodedValues = new String[count];
        for (int i = 0; i < count; i++) {
            encodedValues[i] = values[i] != null ? xssCleaner.clean(values[i]) : null;
        }
        return encodedValues;
    }

    /**
     * 获取参数。
     *
     * @param name name 参数
     * @return 查询或转换后的结果
     */
    @Override
    public String getParameter(String name) {
        String value = super.getParameter(name);
        if (value == null) {
            return null;
        }
        return xssCleaner.clean(value);
    }

    // ============================ attribute ============================
    /**
     * 获取属性。
     *
     * @param name name 参数
     * @return 查询或转换后的结果
     */
    @Override
    public Object getAttribute(String name) {
        Object value = super.getAttribute(name);
        if (value instanceof String) {
            return xssCleaner.clean((String) value);
        }
        return value;
    }

    // ============================ header ============================
    /**
     * 获取Header。
     *
     * @param name name 参数
     * @return 查询或转换后的结果
     */
    @Override
    public String getHeader(String name) {
        String value = super.getHeader(name);
        if (value == null || isNonHtmlHeader(name)) {
            return value;
        }
        return xssCleaner.clean(value);
    }

    /**
     * 获取多值 Header，补齐 Spring MVC {@code @RequestHeader} 的清洗覆盖。
     *
     * @param name 请求头名称
     * @return 清洗后的请求头枚举
     */
    @Override
    public Enumeration<String> getHeaders(String name) {
        Enumeration<String> headers = super.getHeaders(name);
        if (headers == null || isNonHtmlHeader(name)) {
            return headers;
        }
        List<String> cleaned = new ArrayList<>();
        while (headers.hasMoreElements()) {
            String value = headers.nextElement();
            cleaned.add(value != null ? xssCleaner.clean(value) : null);
        }
        return Collections.enumeration(cleaned);
    }

    private static boolean isNonHtmlHeader(String name) {
        return name != null && NON_HTML_HEADERS.contains(name.toLowerCase(Locale.ROOT));
    }

    // ============================ queryString ============================
    /**
     * 获取QueryString。
     *
     * @return 查询或转换后的结果
     */
    @Override
    public String getQueryString() {
        String value = super.getQueryString();
        if (value == null) {
            return null;
        }
        return xssCleaner.clean(value);
    }

}
