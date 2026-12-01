package com.basicframework.framework.common.util.servlet;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 {@link ServletUtils} 客户端 IP 提取对非受信直连伪造转发头的防护与环回地址归一化。
 *
 * @author shady
 */
class ServletUtilsTest {

    /** 恢复静态可信代理配置为默认兼容策略，避免影响其他用例。 */
    @AfterEach
    void resetTrustedProxies() {
        ServletUtils.setTrustedProxies(null);
    }

    /**
     * 验证公网直连请求携带伪造 {@code X-Forwarded-For} 时被忽略，返回真实直连地址。
     */
    @Test
    void ignoresSpoofedForwardedHeadersFromUntrustedRemoteAddress() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.15");
        request.addHeader("X-Forwarded-For", "198.51.100.99");
        request.addHeader("X-Real-IP", "198.51.100.88");

        assertThat(ServletUtils.getClientIP(request)).isEqualTo("203.0.113.15");
    }

    /**
     * 验证来自内网反向代理网段的请求正常解析 {@code X-Forwarded-For} 首跳地址，且 IPv6 环回地址归一化。
     */
    @Test
    void resolvesForwardedIpFromTrustedProxyAndNormalizesIpv6Loopback() {
        MockHttpServletRequest proxied = new MockHttpServletRequest();
        proxied.setRemoteAddr("172.18.0.5");
        proxied.addHeader("X-Forwarded-For", "198.51.100.42, 172.18.0.5");
        assertThat(ServletUtils.getClientIP(proxied)).isEqualTo("198.51.100.42");

        MockHttpServletRequest loopback = new MockHttpServletRequest();
        loopback.setRemoteAddr("0:0:0:0:0:0:0:1");
        assertThat(ServletUtils.getClientIP(loopback)).isEqualTo("127.0.0.1");
    }

    /** 验证多级反向代理场景下按从右向左剔除私网代理并忽略左侧客户端伪造的 XFF 前缀。 */
    @Test
    void extractsRightmostPublicIpAndIgnoresSpoofedXffPrefix() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.18.0.5");
        request.addHeader("X-Forwarded-For", "1.2.3.4, 203.0.113.50, 10.0.0.2, 172.18.0.5");
        request.addHeader("X-Real-IP", "10.0.0.2");

        assertThat(ServletUtils.getClientIP(request)).isEqualTo("203.0.113.50");
    }

    /** 验证内网客户端经过多层代理转发时全部节点均为私网 IP，应回退最左侧合法地址。 */
    @Test
    void fallsBackToLeftmostValidIntranetIpWhenAllXffHopsAreTrustedProxies() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.18.0.5");
        request.addHeader("X-Forwarded-For", "10.1.2.3, 192.168.10.1, 172.18.0.5");

        assertThat(ServletUtils.getClientIP(request)).isEqualTo("10.1.2.3");
    }

    /** 验证包含非法字符串或超长注入载荷的 XFF / X-Real-IP 会被拒绝并回退直连地址或合法 IPv6。 */
    @Test
    void rejectsMalformedForwardedHeadersAndSupportsIpv6Clients() {
        MockHttpServletRequest malformed = new MockHttpServletRequest();
        malformed.setRemoteAddr("172.18.0.5");
        malformed.addHeader("X-Forwarded-For", "unknown, not-an-ip, 999.999.999.999");
        malformed.addHeader("X-Real-IP", "evil-host.example.com");
        assertThat(ServletUtils.getClientIP(malformed)).isEqualTo("172.18.0.5");

        MockHttpServletRequest ipv6Client = new MockHttpServletRequest();
        ipv6Client.setRemoteAddr("fd00:10::5");
        ipv6Client.addHeader("X-Forwarded-For", "2001:db8::1, 172.18.0.5");
        assertThat(ServletUtils.getClientIP(ipv6Client)).isEqualTo("2001:db8::1");
    }

    /** 验证显式 CIDR 配置下公网直连请求忽略伪造转发头，返回直连地址。 */
    @Test
    void explicitCidrsIgnoreForwardedHeadersOnDirectRequest() {
        ServletUtils.setTrustedProxies(List.of("127.0.0.1/32,::1/128,172.16.0.0/12"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.15");
        request.addHeader("X-Forwarded-For", "198.51.100.99");
        request.addHeader("X-Real-IP", "198.51.100.88");

        assertThat(ServletUtils.getClientIP(request)).isEqualTo("203.0.113.15");
    }

    /** 验证显式 CIDR 入口拓扑：剥离白名单内部跳点取右起首个外部 IP；未列入白名单的内网直连不解析转发头。 */
    @Test
    void explicitCidrsResolveClientBehindIngressWithInternalHops() {
        ServletUtils.setTrustedProxies(List.of("172.16.0.0/12", "10.0.0.0/8"));
        MockHttpServletRequest ingress = new MockHttpServletRequest();
        ingress.setRemoteAddr("172.18.0.5");
        ingress.addHeader("X-Forwarded-For", "1.2.3.4, 198.51.100.7, 10.0.0.2, 172.18.0.9");
        assertThat(ServletUtils.getClientIP(ingress)).isEqualTo("198.51.100.7");

        MockHttpServletRequest unlistedIntranet = new MockHttpServletRequest();
        unlistedIntranet.setRemoteAddr("192.168.1.9");
        unlistedIntranet.addHeader("X-Forwarded-For", "198.51.100.7");
        assertThat(ServletUtils.getClientIP(unlistedIntranet)).isEqualTo("192.168.1.9");
    }

    /** 验证混合配置保留合法条目，并输出仅含数量与序号、不含原始值的告警。 */
    @Test
    void mixedConfigKeepsValidEntriesAndWarnsWithoutRawValues() {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            ServletUtils.setTrustedProxies(List.of("not-a-cidr,172.16.0.0/12", "10.0.0.0/33"));
        } finally {
            detachAppender(appender);
        }
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.18.0.5");
        request.addHeader("X-Forwarded-For", "198.51.100.7");
        assertThat(ServletUtils.getClientIP(request)).isEqualTo("198.51.100.7");

        assertThat(appender.list).hasSize(1);
        ILoggingEvent event = appender.list.get(0);
        assertThat(event.getLevel()).isEqualTo(Level.WARN);
        assertThat(event.getFormattedMessage())
                .contains("TRUSTED_PROXIES", "ignored 2 of 3", "[1, 3]")
                .doesNotContain("not-a-cidr", "10.0.0.0/33", "172.16.0.0/12");
    }

    /** 验证显式提供但全部非法的配置不信任任何转发来源，而空白配置仍回退默认兼容策略。 */
    @Test
    void entirelyMalformedConfigTrustsNoForwardedSourcesButBlankKeepsDefault() {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            ServletUtils.setTrustedProxies(List.of("bogus, 300.1.1.1/8", "172.16.0.0/abc"));
        } finally {
            detachAppender(appender);
        }
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.18.0.5");
        request.addHeader("X-Forwarded-For", "198.51.100.7");
        request.addHeader("X-Real-IP", "198.51.100.8");
        assertThat(ServletUtils.getClientIP(request)).isEqualTo("172.18.0.5");
        assertThat(appender.list).hasSize(1);
        assertThat(appender.list.get(0).getFormattedMessage())
                .contains("all 3 configured entries are malformed", "[1, 2, 3]")
                .doesNotContain("bogus", "300.1.1.1", "abc");

        ServletUtils.setTrustedProxies(List.of(" ", " , "));
        assertThat(ServletUtils.getClientIP(request)).isEqualTo("198.51.100.7");
    }

    /** 验证显式配置 {@code none}（不区分大小写）时静默禁用全部转发头信任且不产生告警日志。 */
    @Test
    void explicitNoneDisablesForwardedHeadersWithoutWarning() {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            ServletUtils.setTrustedProxies(List.of(" NONE "));
        } finally {
            detachAppender(appender);
        }
        assertThat(appender.list).isEmpty();

        MockHttpServletRequest intranet = new MockHttpServletRequest();
        intranet.setRemoteAddr("172.18.0.5");
        intranet.addHeader("X-Forwarded-For", "198.51.100.7");
        intranet.addHeader("X-Real-IP", "198.51.100.8");
        assertThat(ServletUtils.getClientIP(intranet)).isEqualTo("172.18.0.5");

        MockHttpServletRequest loopback = new MockHttpServletRequest();
        loopback.setRemoteAddr("127.0.0.1");
        loopback.addHeader("X-Forwarded-For", "198.51.100.9");
        assertThat(ServletUtils.getClientIP(loopback)).isEqualTo("127.0.0.1");
    }

    private static ListAppender<ILoggingEvent> attachAppender() {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(ServletUtils.class)).addAppender(appender);
        return appender;
    }

    private static void detachAppender(ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(ServletUtils.class)).detachAppender(appender);
        appender.stop();
    }

}
