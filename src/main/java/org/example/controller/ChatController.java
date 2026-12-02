package org.example.controller;
import org.example.handler.ProjectInfoTools;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ChatController {

    private final ChatClient chatClient;
    private final VectorStore vectorStore;

    private final ProjectInfoTools projectInfoTools;

    // 构造器注入 ChatClient.Builder，Spring AI 会自动配置好 DeepSeek 的连接
    public ChatController(ChatClient.Builder chatClientBuilder,
                          @Qualifier("chatClient") ChatClient ragClient, VectorStore vectorStore, ProjectInfoTools projectInfoTools) {
        this.chatClient = chatClientBuilder.build();
        this.vectorStore = vectorStore;
        // 真正配置了 RAG 的是 ChatClientConfig 里定义的那个 Bean
        this.projectInfoTools = projectInfoTools;
    }

    @GetMapping("/ai/chat")
    public String chat(@RequestParam(value = "message", defaultValue = "你好，请介绍一下你自己") String message) {
        return chatClient.prompt()
                .user(message)
                .call()
                .content(); // 直接提取返回的文本内容
    }

    @GetMapping("/ai/rag")
    public String rag(@RequestParam String question) {
        return chatClient.prompt()
                // 表示这个接口才是 RAG + 工具的组合接口。如果所有接口基于RAG+工具，则可以直接在 ChatClient.Builder 中配置
                .advisors(QuestionAnswerAdvisor.builder(vectorStore).build())
                .user(question)
                .tools(projectInfoTools)   // 模型可自主决定是否调用工具
                .call()
                .content();
    }
}