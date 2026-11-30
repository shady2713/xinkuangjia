package com.basicframework.framework.operatelog.core.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 操作审计日志注解，基于原生 Spring AOP 在业务方法成功返回后异步写入操作日志。
 *
 * @author shady
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface OperateLog {

    /**
     * 操作模块类型（如：用户管理、角色管理）。
     */
    String type();

    /**
     * 操作子类型/动作名称（如：创建用户、更新角色）。
     */
    String subType();

    /**
     * 业务对象编号 SpEL 表达式（支持方法参数名及 {@code #result} 返回值），默认 0。
     */
    String bizId() default "";

    /**
     * 操作描述模板，支持普通文本或 {@code #{...}} SpEL 片段。
     */
    String action() default "";

    /**
     * 是否额外记录业务失败审计（显式开启）。
     *
     * <p>默认 {@code false}：保持仅在业务成功（且事务提交后）记录。开启后：成功仍在事务提交后记录，
     * 业务抛出异常或事务回滚时在事务完成后独立记录一条失败审计，原异常原样抛出；
     * 两种结果均在 {@code extra} 中写入显式 {@code result}（{@code SUCCESS}/{@code FAILURE}）。
     * 失败审计不记录异常消息、请求体或参数明细。</p>
     */
    boolean recordFailure() default false;

    /**
     * 失败审计的操作描述模板，仅在 {@link #recordFailure()} 开启时生效，可引用方法参数（不可引用 {@code #result}）。
     * 为空时使用 {@code subType + "失败"}。
     */
    String failAction() default "";

    /**
     * 批量操作对象编号集合的 SpEL 表达式（如 {@code #ids}），仅在 {@link #recordFailure()} 开启时生效。
     * 配置后 {@code extra} 记录去重后的数量及有限个数值编号，超出上限时标记截断。
     */
    String batchIds() default "";

}
