package org.example.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 这个 ChatClientConfig 类的作用是：向 Spring 容器注册一个配置好的 ChatClient Bean，
 * 并为其装配了检索增强生成（RAG）能力。核心在于通过 QuestionAnswerAdvisor，
 * 让 AI 在回答用户问题前，自动从向量数据库中检索相关文档作为上下文，从而基于你的私有知识来作答
 *
 *
 */
@Configuration
public class ChatClientConfig {

    @Bean
    public ChatClient chatClient(ChatModel chatModel, VectorStore vectorStore) {
        return ChatClient.builder(chatModel)
                .defaultAdvisors(QuestionAnswerAdvisor.builder(vectorStore).build())
                .build();
    }
}