package com.basicframework.framework.operatelog.core.aop;

import cn.hutool.core.util.StrUtil;
import com.basicframework.framework.common.biz.system.logger.OperateLogCommonApi;
import com.basicframework.framework.common.biz.system.logger.dto.OperateLogCreateReqDTO;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.common.util.monitor.TracerUtils;
import com.basicframework.framework.common.util.servlet.ServletUtils;
import com.basicframework.framework.operatelog.core.annotation.OperateLog;
import com.basicframework.framework.security.core.LoginUser;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.common.TemplateParserContext;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 原生 Spring AOP 操作审计日志切面，替代第三方 bizlog-sdk。
 *
 * @author shady
 */
@Aspect
@Slf4j
@RequiredArgsConstructor
public class OperateLogAspect {

    private static final long SYSTEM_USER_ID = 0L;
    private static final ExpressionParser EXPRESSION_PARSER = new SpelExpressionParser();
    private static final TemplateParserContext TEMPLATE_CONTEXT = new TemplateParserContext("#{", "}");
    private static final ParameterNameDiscoverer PARAMETER_NAME_DISCOVERER = new DefaultParameterNameDiscoverer();
    /** 显式结果：成功。 */
    static final String RESULT_SUCCESS = "SUCCESS";
    /** 显式结果：失败。 */
    static final String RESULT_FAILURE = "FAILURE";
    /** 批量操作在 extra 中最多记录的编号个数（20 位 × 50 ≈ 1000 字符，低于 extra 2000 列宽）。 */
    static final int BATCH_ID_LIMIT = 50;

    private final ObjectProvider<OperateLogCommonApi> operateLogApiProvider;

    /**
     * 环绕拦截带 {@link OperateLog} 注解的方法，在业务成功完成后异步记录审计日志；
     * 仅 {@link OperateLog#recordFailure()} 显式开启的操作额外记录失败审计。
     *
     * @param joinPoint 切点
     * @param operateLog 操作日志注解
     * @return 原方法返回值
     * @throws Throwable 原方法抛出的异常原样传播
     */
    @Around("@annotation(operateLog)")
    public Object around(ProceedingJoinPoint joinPoint, OperateLog operateLog) throws Throwable {
        if (!operateLog.recordFailure()) {
            Object result = joinPoint.proceed();
            recordSafely(joinPoint, operateLog, result);
            return result;
        }
        Object result;
        try {
            result = joinPoint.proceed();
        } catch (Throwable ex) {
            // 失败审计不得改变或吞掉原业务异常，也不记录异常消息。
            recordFailureSafely(joinPoint, operateLog);
            throw ex;
        }
        recordOutcomeSafely(joinPoint, operateLog, result);
        return result;
    }

    /**
     * 显式开启失败审计的操作成功返回后：事务提交后记录成功；若事务最终未提交（如提交期回滚），改记失败。
     */
    private void recordOutcomeSafely(ProceedingJoinPoint joinPoint, OperateLog operateLog, Object result) {
        OperateLogCommonApi operateLogApi = operateLogApiProvider.getIfAvailable();
        if (operateLogApi == null) {
            return;
        }
        try {
            OperateLogCreateReqDTO successDTO = buildAuditReqDTO(joinPoint, operateLog, result, true);
            if (!TransactionSynchronizationManager.isSynchronizationActive()) {
                operateLogApi.createOperateLogAsync(successDTO);
                return;
            }
            OperateLogCreateReqDTO failureDTO = buildAuditReqDTO(joinPoint, operateLog, null, false);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    emitSafely(operateLogApi, successDTO, operateLog);
                }

                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        emitSafely(operateLogApi, failureDTO, operateLog);
                    }
                }
            });
        } catch (Exception ex) {
            log.error("[recordOutcomeSafely][type({}) subType({}) 记录操作日志异常]",
                    operateLog.type(), operateLog.subType(), ex);
        }
    }

    /**
     * 显式开启失败审计的操作抛出异常时记录失败；处于事务中时延迟到事务完成（回滚）后独立写入，不受业务事务影响。
     */
    private void recordFailureSafely(ProceedingJoinPoint joinPoint, OperateLog operateLog) {
        try {
            OperateLogCommonApi operateLogApi = operateLogApiProvider.getIfAvailable();
            if (operateLogApi == null) {
                return;
            }
            OperateLogCreateReqDTO failureDTO = buildAuditReqDTO(joinPoint, operateLog, null, false);
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        emitSafely(operateLogApi, failureDTO, operateLog);
                    }
                });
            } else {
                operateLogApi.createOperateLogAsync(failureDTO);
            }
        } catch (Exception ex) {
            log.error("[recordFailureSafely][type({}) subType({}) 记录失败审计异常]",
                    operateLog.type(), operateLog.subType(), ex);
        }
    }

    private static void emitSafely(OperateLogCommonApi operateLogApi, OperateLogCreateReqDTO reqDTO,
                                   OperateLog operateLog) {
        try {
            operateLogApi.createOperateLogAsync(reqDTO);
        } catch (Exception ex) {
            log.error("[emitSafely][type({}) subType({}) bizId({}) 写入操作日志异常]",
                    operateLog.type(), operateLog.subType(), reqDTO.getBizId(), ex);
        }
    }

    /**
     * 构建显式成功/失败审计记录：仅包含操作者、链路、请求元数据、业务编号、动作描述及有界的结果/范围拓展字段。
     */
    private static OperateLogCreateReqDTO buildAuditReqDTO(ProceedingJoinPoint joinPoint, OperateLog operateLog,
                                                           Object result, boolean success) {
        EvaluationContext context = buildContext(joinPoint, result);
        OperateLogCreateReqDTO reqDTO = new OperateLogCreateReqDTO();
        reqDTO.setTraceId(TracerUtils.getTraceId());
        fillUserFields(reqDTO);
        reqDTO.setType(operateLog.type());
        reqDTO.setSubType(operateLog.subType());
        reqDTO.setBizId(resolveBizId(operateLog.bizId(), context));
        reqDTO.setAction(success
                ? resolveTemplate(operateLog.action(), operateLog.subType(), context)
                : resolveTemplate(operateLog.failAction(), operateLog.subType() + "失败", context));
        reqDTO.setExtra(buildResultExtra(operateLog.batchIds(), context, success));
        fillRequestFields(reqDTO);
        return reqDTO;
    }

    /**
     * 生成仅含固定键与数值的 extra JSON，长度受 {@link #BATCH_ID_LIMIT} 约束，远低于 extra 列宽。
     */
    private static String buildResultExtra(String batchIdsExpr, EvaluationContext context, boolean success) {
        StringBuilder extra = new StringBuilder("{\"result\":\"")
                .append(success ? RESULT_SUCCESS : RESULT_FAILURE).append('"');
        if (StrUtil.isNotBlank(batchIdsExpr)) {
            Set<Long> ids = resolveBatchIds(batchIdsExpr, context);
            extra.append(",\"count\":").append(ids.size()).append(",\"ids\":[");
            int written = 0;
            for (Long id : ids) {
                if (written >= BATCH_ID_LIMIT) {
                    break;
                }
                if (written > 0) {
                    extra.append(',');
                }
                extra.append(id.longValue());
                written++;
            }
            extra.append(']');
            if (ids.size() > BATCH_ID_LIMIT) {
                extra.append(",\"idsTruncated\":true");
            }
        }
        return extra.append('}').toString();
    }

    private static Set<Long> resolveBatchIds(String batchIdsExpr, EvaluationContext context) {
        Set<Long> ids = new LinkedHashSet<>();
        try {
            Object value = EXPRESSION_PARSER.parseExpression(batchIdsExpr).getValue(context);
            Iterable<?> items = value instanceof Iterable<?> iterable ? iterable
                    : value instanceof Object[] array ? Arrays.asList(array) : List.of();
            for (Object item : items) {
                // 仅接受数值编号，忽略其他类型，避免把任意对象内容写入审计。
                if (item instanceof Number number) {
                    ids.add(number.longValue());
                }
            }
        } catch (Exception ex) {
            log.debug("[resolveBatchIds][expr({}) 解析失败，降级为空集合]", batchIdsExpr, ex);
        }
        return ids;
    }

    private void recordSafely(ProceedingJoinPoint joinPoint, OperateLog operateLog, Object result) {
        OperateLogCommonApi operateLogApi = operateLogApiProvider.getIfAvailable();
        if (operateLogApi == null) {
            return;
        }
        OperateLogCreateReqDTO reqDTO = new OperateLogCreateReqDTO();
        try {
            EvaluationContext context = buildContext(joinPoint, result);
            reqDTO.setTraceId(TracerUtils.getTraceId());
            fillUserFields(reqDTO);
            reqDTO.setType(operateLog.type());
            reqDTO.setSubType(operateLog.subType());
            reqDTO.setBizId(resolveBizId(operateLog.bizId(), context));
            reqDTO.setAction(resolveAction(operateLog, context));
            reqDTO.setExtra("{}");
            fillRequestFields(reqDTO);
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        operateLogApi.createOperateLogAsync(reqDTO);
                    }
                });
            } else {
                operateLogApi.createOperateLogAsync(reqDTO);
            }
        } catch (Exception ex) {
            log.error("[recordSafely][type({}) subType({}) bizId({}) 记录操作日志异常]",
                    operateLog.type(), operateLog.subType(), reqDTO.getBizId(), ex);
        }
    }

    private static EvaluationContext buildContext(ProceedingJoinPoint joinPoint, Object result) {
        SimpleEvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding().build();
        context.setVariable("result", result);
        if (joinPoint.getSignature() instanceof MethodSignature signature) {
            Method method = signature.getMethod();
            String[] paramNames = PARAMETER_NAME_DISCOVERER.getParameterNames(method);
            Object[] args = joinPoint.getArgs();
            if (paramNames != null) {
                for (int i = 0; i < Math.min(paramNames.length, args.length); i++) {
                    context.setVariable(paramNames[i], args[i]);
                }
            }
        }
        return context;
    }

    private static Long resolveBizId(String bizIdExpr, EvaluationContext context) {
        if (StrUtil.isBlank(bizIdExpr)) {
            return 0L;
        }
        try {
            Object value = EXPRESSION_PARSER.parseExpression(bizIdExpr).getValue(context);
            if (value instanceof Number number) {
                return number.longValue();
            }
            if (value instanceof String str && StrUtil.isNotBlank(str)) {
                return Long.parseLong(str.trim());
            }
        } catch (Exception ex) {
            log.debug("[resolveBizId][expr({}) 解析失败，降级为 0]", bizIdExpr, ex);
        }
        return 0L;
    }

    private static String resolveAction(OperateLog operateLog, EvaluationContext context) {
        return resolveTemplate(operateLog.action(), operateLog.subType(), context);
    }

    private static String resolveTemplate(String template, String fallback, EvaluationContext context) {
        if (StrUtil.isBlank(template)) {
            return fallback;
        }
        if (!template.contains("#{")) {
            return template;
        }
        try {
            String evaluated = EXPRESSION_PARSER.parseExpression(template, TEMPLATE_CONTEXT)
                    .getValue(context, String.class);
            return StrUtil.isNotBlank(evaluated) ? evaluated : fallback;
        } catch (Exception ex) {
            log.debug("[resolveTemplate][template({}) 解析失败，降级为默认描述]", template, ex);
            return fallback;
        }
    }

    private static void fillUserFields(OperateLogCreateReqDTO reqDTO) {
        LoginUser loginUser = SecurityFrameworkUtils.getLoginUser();
        if (loginUser == null) {
            reqDTO.setUserId(SYSTEM_USER_ID);
            reqDTO.setUserType(UserTypeEnum.ADMIN.getValue());
            return;
        }
        reqDTO.setUserId(loginUser.getId());
        reqDTO.setUserType(loginUser.getUserType());
    }

    private static void fillRequestFields(OperateLogCreateReqDTO reqDTO) {
        HttpServletRequest request = ServletUtils.getRequest();
        if (request == null) {
            reqDTO.setRequestMethod("INTERNAL");
            reqDTO.setRequestUrl("");
            reqDTO.setUserIp("");
            reqDTO.setUserAgent("");
            return;
        }
        reqDTO.setRequestMethod(request.getMethod());
        reqDTO.setRequestUrl(request.getRequestURI());
        reqDTO.setUserIp(StrUtil.blankToDefault(ServletUtils.getClientIP(request), ""));
        reqDTO.setUserAgent(StrUtil.blankToDefault(ServletUtils.getUserAgent(request), ""));
    }

}
