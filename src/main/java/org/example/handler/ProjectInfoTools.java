package org.example.handler;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

@Component
public class ProjectInfoTools {

    // 模拟项目数据，实际可替换为数据库/配置中心查询
    private static final Map<String, String> PROJECT_STATUS = Map.of(
            "登录模块", "已完成重构，接口平均响应时间 180ms，P99 为 420ms",
            "支付模块", "进行中，预计下周完成联调，当前阻塞项：第三方证书未下发",
            "周报提交", "本周周报已提交，下次截止时间：下周五 18:00"
    );

    @Tool(description = "查询指定项目模块的当前状态、进度或阻塞信息。当用户询问项目进展、模块状态、周报情况时使用此工具。")
    public String getProjectStatus(
            @ToolParam(description = "项目模块名称，例如：登录模块、支付模块、周报提交") String moduleName) {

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
}