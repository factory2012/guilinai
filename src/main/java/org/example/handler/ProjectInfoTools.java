package org.example.handler;

import io.micrometer.observation.annotation.Observed;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.*;

@Component
public class ProjectInfoTools {

    private static final long TOOL_TIMEOUT_SECONDS = 3;
    /** 最大重试次数：失败后再试2次，总共最多执行3次 */
    private static final int MAX_RETRIES = 2;
    /** 重试基础间隔（毫秒），第n次重试等待 base * 2^(n-1)，即 200ms、400ms */
    private static final long RETRY_BASE_INTERVAL_MS = 200;

    private final ExecutorService toolExecutor = Executors.newFixedThreadPool(4);

    private static final Map<String, String> PROJECT_STATUS = Map.of(
            "登录模块", "已完成重构，接口平均响应时间 180ms，P99 为 420ms",
            "支付模块", "进行中，预计下周完成联调，当前阻塞项：第三方证书未下发",
            "周报提交", "本周周报已提交，下次截止时间：下周五 18:00"
    );

    @Observed(name = "tool.getProjectStatus", contextualName = "tool-getProjectStatus")
    @Tool(description = "查询指定项目模块的当前状态、进度或阻塞信息。当用户询问项目进展、模块状态、周报情况时使用此工具。")
    public String getProjectStatus(
            @ToolParam(description = "项目模块名称，例如：登录模块、支付模块、周报提交、你吃饭了吗？") String moduleName) {

        Exception lastException = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            if (attempt > 0) {
                // 指数退避：第1次重试等200ms，第2次等400ms
                long waitMs = RETRY_BASE_INTERVAL_MS * (1L << (attempt - 1));
                try {
                    Thread.sleep(waitMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return buildErrorResponse("TOOL_INTERRUPTED", "查询被中断，请稍后重试。");
                }
            }

            Future<String> future = toolExecutor.submit(() -> doGetProjectStatus(moduleName));
            try {
                return future.get(TOOL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                future.cancel(true);
                lastException = e;
                // 超时视为可重试：继续下一轮
            } catch (Exception e) {
                lastException = e;
                // 非超时异常：判断是否可重试。这里简单处理：除参数类错误外都可重试。
                // 实际企业里会按异常类型分类，比如连接超时可重试、参数非法不可重试。
                if (e.getCause() instanceof IllegalArgumentException) {
                    return buildErrorResponse("TOOL_INVALID_PARAM", "参数不合法：" + e.getCause().getMessage());
                }
            }
        }

        // 重试耗尽，走降级：返回友好提示，不抛异常
        String reason = lastException instanceof TimeoutException ? "多次查询超时" : "多次查询失败";
        return buildErrorResponse("TOOL_RETRY_EXHAUSTED",
                reason + "，模块「" + moduleName + "」的状态暂时无法获取，请稍后再试或联系管理员。");
    }

    private String doGetProjectStatus(String moduleName) throws Exception {
//        Thread.sleep(4000);
//        if(true){
//            throw new RuntimeException("runtimeException");
//        }
        if (moduleName == null || moduleName.isBlank()) {
            throw new IllegalArgumentException("模块名称不能为空");
        }
        String status = PROJECT_STATUS.get(moduleName.trim());
        if (status == null) {
            return "未找到模块「" + moduleName + "」的记录。当前可查询的模块："
                    + String.join("、", PROJECT_STATUS.keySet());
        }
        String queryTime = LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        return String.format("模块【%s】状态：%s（查询时间：%s）", moduleName, status, queryTime);
    }

    /**
     * 构建结构化错误响应。格式简单但信息完整，Agent 能直接读懂。
     * 实际企业里可能返回 JSON 字符串，这里为了简单用文本。
     */
    private String buildErrorResponse(String code, String message) {
        return String.format("[工具调用失败] 错误码：%s，说明：%s", code, message);
    }
}