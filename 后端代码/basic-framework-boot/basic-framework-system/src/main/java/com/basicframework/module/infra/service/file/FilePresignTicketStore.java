package com.basicframework.module.infra.service.file;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import com.basicframework.module.infra.enums.ErrorCodeConstants;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;

/**
 * 预签名直传一次性凭证存储器，封装 Redis 原子 {@code GETDEL} 消费与单机有界内存降级逻辑。
 *
 * @author shady
 */
final class FilePresignTicketStore {

    /** 预签名直传凭证有效期，与 S3 预签名上传有效期一致。 */
    private static final Duration PRESIGN_TICKET_TTL = Duration.ofMinutes(15);
    /** 无 Redis 环境下的本地预签名凭证缓存上限。 */
    private static final int MAX_LOCAL_PRESIGN_TICKETS = 10_000;
    /** Redis 预签名一次性凭证键前缀。 */
    private static final String PRESIGN_TICKET_KEY_PREFIX = "infra:file:presign:ticket:";

    private final ConcurrentHashMap<String, PresignTicket> localPresignTickets = new ConcurrentHashMap<>();

    /**
     * 预签名直传一次性凭证载荷。
     *
     * @param userId         申请人编号（未登录或无上下文时为 {@code null}）
     * @param contentType    预签名绑定的预期 MIME 类型
     * @param expireAtMillis 本地缓存过期时间戳（毫秒）
     */
    record PresignTicket(Long userId, String contentType, long expireAtMillis) {

        boolean isExpired(long nowMillis) {
            return nowMillis >= expireAtMillis;
        }
    }

    /**
     * 为预签名上传路径签发 15 分钟有效的一次性登记凭证，并绑定申请用户与预期 MIME 类型。
     */
    void issue(StringRedisTemplate redisTemplate, String path, String expectedContentType) {
        Long operatorId = SecurityFrameworkUtils.getLoginUserId();
        String safeContentType = StrUtil.emptyToDefault(expectedContentType, "");
        if (redisTemplate != null) {
            String payload = (operatorId != null ? operatorId : "") + "|" + safeContentType;
            redisTemplate.opsForValue().set(buildKey(path), payload, PRESIGN_TICKET_TTL);
            return;
        }
        long now = System.currentTimeMillis();
        if (localPresignTickets.size() >= MAX_LOCAL_PRESIGN_TICKETS) {
            localPresignTickets.entrySet().removeIf(entry -> entry.getValue().isExpired(now));
            if (localPresignTickets.size() >= MAX_LOCAL_PRESIGN_TICKETS) {
                localPresignTickets.entrySet().stream()
                        .min(Comparator.comparingLong(entry -> entry.getValue().expireAtMillis()))
                        .map(Map.Entry::getKey)
                        .ifPresent(localPresignTickets::remove);
            }
        }
        localPresignTickets.put(path, new PresignTicket(
                operatorId, safeContentType, now + PRESIGN_TICKET_TTL.toMillis()));
    }

    /**
     * 原子消费预签名直传凭证并校验持有人归属，防止伪造路径、过期复用或并发重复登记。
     */
    PresignTicket consume(StringRedisTemplate redisTemplate, String path) {
        PresignTicket ticket;
        if (redisTemplate != null) {
            String raw = redisTemplate.opsForValue().getAndDelete(buildKey(path));
            ticket = parseRedisTicket(raw);
        } else {
            PresignTicket localTicket = localPresignTickets.remove(path);
            ticket = (localTicket != null && !localTicket.isExpired(System.currentTimeMillis()))
                    ? localTicket : null;
        }
        if (ticket == null) {
            throw exception(ErrorCodeConstants.FILE_PRESIGN_TICKET_INVALID);
        }
        if (ticket.userId() != null && !Objects.equals(ticket.userId(), SecurityFrameworkUtils.getLoginUserId())) {
            throw exception(ErrorCodeConstants.FILE_PRESIGN_TICKET_INVALID);
        }
        return ticket;
    }

    private PresignTicket parseRedisTicket(String raw) {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        int sep = raw.indexOf('|');
        if (sep < 0) {
            return null;
        }
        String userPart = raw.substring(0, sep);
        String contentType = raw.substring(sep + 1);
        Long userId = null;
        if (!userPart.isEmpty()) {
            try {
                userId = Long.parseLong(userPart);
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return new PresignTicket(userId, contentType, 0L);
    }

    private static String buildKey(String path) {
        return PRESIGN_TICKET_KEY_PREFIX + DigestUtil.sha256Hex(path);
    }
}
