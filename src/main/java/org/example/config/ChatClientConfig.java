package org.example.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.template.st.StTemplateRenderer;
import org.springframework.ai.vectorstore.SearchRequest;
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

    /**
     * 自定义 PromptTemplate，让 QuestionAnswerAdvisor 在拼接上下文时，
     * 为每个文档片段带上编号和来源文件名，模型才能输出 [1][2] 标注。
     */
    private static final PromptTemplate RAG_PROMPT_TEMPLATE = PromptTemplate.builder()
            .renderer(StTemplateRenderer.builder().startDelimiterToken('<').endDelimiterToken('>').build())
            .template("""
                    你是一个严谨的助手。请仅依据以下参考资料回答用户问题。
                    每条参考资料前有编号和来源文件，回答时请用 [编号] 标注你引用的内容。
                    如果资料不足以回答，请直接说“根据现有资料无法回答”，不要编造。

                    ---------------------
                    <question_answer_context>
                    ---------------------

                    用户问题：<query>
                    """)
            .build();

    @Bean
    public ChatClient chatClient(ChatModel chatModel, VectorStore vectorStore) {
        QuestionAnswerAdvisor qaAdvisor = QuestionAnswerAdvisor.builder(vectorStore)
                .promptTemplate(RAG_PROMPT_TEMPLATE)
                .searchRequest(SearchRequest.builder().topK(5).similarityThreshold(0.5).build())
                .build();

        return ChatClient.builder(chatModel)
                .defaultAdvisors(qaAdvisor)  // 所有调用默认走 RAG
                .build();
    }
}