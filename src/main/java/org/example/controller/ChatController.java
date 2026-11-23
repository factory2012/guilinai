package org.example.controller;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ChatController {

    private final ChatClient chatClient;
    private final ChatClient ragClient;

    // 构造器注入 ChatClient.Builder，Spring AI 会自动配置好 DeepSeek 的连接
    public ChatController(ChatClient.Builder chatClientBuilder,
                          @Qualifier("chatClient") ChatClient ragClient) {
        this.chatClient = chatClientBuilder.build();
        // 真正配置了 RAG 的是 ChatClientConfig 里定义的那个 Bean
        this.ragClient = ragClient; // 使用带 RAG 的 ChatClient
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
        return ragClient.prompt()
                .user(question)
                .call()
                .content();
    }
}