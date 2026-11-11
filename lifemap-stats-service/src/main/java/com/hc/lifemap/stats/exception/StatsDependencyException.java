package com.hc.lifemap.stats.exception;

/**
 * 依赖方（place-service）不可用或返回了业务错误。
 *
 * <p>单独一个类型，是为了让出口能把它当成「可预期的外部故障」处理：打 WARN、
 * 给用户一句能看懂的提示，而不是像未捕获异常那样打一屏堆栈。真出 bug 的路径
 * 仍然走 {@code Exception} 兜底。</p>
 */
public class StatsDependencyException extends RuntimeException {

    public StatsDependencyException(String message) {
        super(message);
    }
}
