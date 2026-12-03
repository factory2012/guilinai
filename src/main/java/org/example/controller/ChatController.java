package org.example.controller;

import org.example.handler.ProjectInfoTools;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.document.Document;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@RestController
public class ChatController {
    private final ChatClient chatClient;
    private final ProjectInfoTools projectInfoTools;

    public ChatController(ChatClient chatClient, ProjectInfoTools projectInfoTools) {
        this.chatClient = chatClient;
        this.projectInfoTools = projectInfoTools;
    }

    @GetMapping("/ai/rag")
    public RagResponse rag(@RequestParam String question) {
        ChatClientResponse response = chatClient.prompt()
                .user(question)
                .tools(projectInfoTools)
                .call()
                .chatClientResponse();

        String answer = response.chatResponse().getResult().getOutput().getText();

        // 从 Advisor 上下文取出检索文档
        @SuppressWarnings("unchecked")
        List<Document> documents = (List<Document>) response.context()
                .getOrDefault(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS, List.of());

        System.out.println("[RAG-DEBUG] retrieved docs = " + documents.size());
        System.out.println("[RAG-DEBUG] answer = " + answer);

        List<Source> sources = buildSources(answer, documents);
        return new RagResponse(answer, sources);
    }

    /**
     * 解析回答中的 [n] 编号，映射为真实文档来源。
     * 只返回被实际引用的来源，按首次出现顺序去重。
     */
    private List<Source> buildSources(String answer, List<Document> documents) {
        if (documents.isEmpty()) return List.of();

        // 1. 先尝试解析模型标注的 [n]
        Pattern pattern = Pattern.compile("\\[(\\d+)]");
        Matcher matcher = pattern.matcher(answer);
        LinkedHashSet<Integer> cited = new LinkedHashSet<>();
        while (matcher.find()) {
            int idx = Integer.parseInt(matcher.group(1)) - 1;
            if (idx >= 0 && idx < documents.size()) cited.add(idx);
        }

        // 2. 如果模型没标编号，兜底返回全部检索文档（标注 cited=false）
        //    这样用户至少能看到“答案基于哪些资料”
        List<Integer> indices = cited.isEmpty()
                ? IntStream.range(0, documents.size()).boxed().toList()
                : cited.stream().toList();

        boolean fallback = cited.isEmpty();
        return indices.stream()
                .map(idx -> {
                    Document doc = documents.get(idx);
                    Map<String, Object> meta = doc.getMetadata();
                    return new Source(
                            idx + 1,
                            String.valueOf(meta.getOrDefault("source_file", "unknown")),
                            meta.get("page_no") instanceof Number n ? n.intValue() : 1,
                            doc.getText().length() > 200 ? doc.getText().substring(0, 200) + "..." : doc.getText(),
                            !fallback   // cited 字段：true=模型明确引用，false=兜底展示
                    );
                })
                .collect(Collectors.toList());
    }

    // ---- DTO ----
    public record RagResponse(String answer, List<Source> sources) {}
    public record Source(int citationId, String file, int page, String snippet, boolean cited) {}
}