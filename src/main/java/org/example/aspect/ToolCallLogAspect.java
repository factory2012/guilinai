package org.example.aspect;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/**
 * 工具调用日志切面。
 * 切点：所有标注了 @Tool 的方法（org.springframework.ai.tool.annotation.Tool）。
 * 作用：记录每次工具调用的方法名、参数、耗时、成功/失败、返回摘要。
 * 输出格式：单行 JSON 字符串，方便 grep 和后续日志聚合。
 */
@Aspect
@Component
public class ToolCallLogAspect {

    @Around("@annotation(org.springframework.ai.tool.annotation.Tool)")
    public Object logToolCall(ProceedingJoinPoint joinPoint) throws Throwable {
        long start = System.currentTimeMillis();
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        String methodName = signature.getDeclaringType().getSimpleName() + "." + signature.getName();
        String args = Arrays.toString(joinPoint.getArgs());

        try {
            Object result = joinPoint.proceed();
            long cost = System.currentTimeMillis() - start;
            String resultStr = result == null ? "null" : result.toString();
            // 返回摘要截断到120字符，避免日志过长
            if (resultStr.length() > 120) resultStr = resultStr.substring(0, 120) + "...";
            System.out.printf("{\"event\":\"tool_call\",\"method\":\"%s\",\"args\":%s,\"costMs\":%d,\"status\":\"SUCCESS\",\"result\":\"%s\"}%n",
                    methodName, args, cost, escape(resultStr));
            return result;
        } catch (Throwable t) {
            long cost = System.currentTimeMillis() - start;
            System.out.printf("{\"event\":\"tool_call\",\"method\":\"%s\",\"args\":%s,\"costMs\":%d,\"status\":\"FAIL\",\"error\":\"%s\"}%n",
                    methodName, args, cost, escape(t.getMessage()));
            throw t;
        }
    }

    /** 转义 JSON 字符串里的双引号和换行，避免日志格式被破坏 */
    private String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}