package org.example.handler;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.*;

@Component
public class ProjectInfoTools {

    /** 工具方法内部超时时间：3秒。超过这个时间，Agent 应该收到结构化错误而不是一直等。 */
    private static final long TOOL_TIMEOUT_SECONDS = 3;

    /**
     * 用于执行工具实际逻辑的线程池。
     * 为什么需要它：CompletableFuture.supplyAsync 需要一个 Executor，
     * 如果不传，默认用 ForkJoinPool.commonPool()，在 Spring Boot 应用里可能和其他异步任务争抢线程。
     * 这里单独建一个小线程池，避免干扰。
     */
    private final ExecutorService toolExecutor = Executors.newFixedThreadPool(4);

    private static final Map<String, String> PROJECT_STATUS = Map.of(
            "登录模块", "已完成重构，接口平均响应时间 180ms，P99 为 420ms",
            "支付模块", "进行中，预计下周完成联调，当前阻塞项：第三方证书未下发",
            "周报提交", "本周周报已提交，下次截止时间：下周五 18:00"
    );

    @Tool(description = "查询指定项目模块的当前状态、进度或阻塞信息。当用户询问项目进展、模块状态、周报情况时使用此工具。")
    public String getProjectStatus(
            @ToolParam(description = "项目模块名称，例如：登录模块、支付模块、周报提交") String moduleName) {

        // 把实际查询逻辑放进 CompletableFuture，主线程只等 TOOL_TIMEOUT_SECONDS 秒
        Future<String> future = toolExecutor.submit(() -> {
            // 模拟一个可能慢的查询：实际项目里这里可能是查数据库、调外部接口
            // 为了让你能演示超时，这里故意 sleep 一下？不，默认不 sleep，保持正常行为。
            // 第12周演示超时时，我们会临时加一个"慢模块"来触发超时。
            return doGetProjectStatus(moduleName);
        });

        try {
            // future.get(超时时间, 单位) 是核心：最多等3秒，超时抛 TimeoutException
            return future.get(TOOL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            // 超时：取消任务，返回结构化错误，不抛异常
            // 为什么返回字符串而不是抛异常：Agent 拿到异常可能会"幻觉"或直接崩溃，
            // 拿到一段明确的文字，它能理解"这个工具暂时不可用"，然后给用户一个合理的降级回答。
            future.cancel(true);
            return buildErrorResponse("TOOL_TIMEOUT", "查询模块「" + moduleName + "」超时，请稍后重试。");
        } catch (Exception e) {
            // 其他异常（比如 InterruptedException、ExecutionException）同样兜底
            return buildErrorResponse("TOOL_ERROR", "查询模块「" + moduleName + "」时发生错误：" + e.getMessage());
        }
    }

    /**
     * 实际查询逻辑。抽出来是为了让 getProjectStatus 的超时包装层更干净。
     */
    private String doGetProjectStatus(String moduleName) {
        if (moduleName == null || moduleName.isBlank()) {
            return "请提供要查询的模块名称，可选值：" + String.join("、", PROJECT_STATUS.keySet());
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