package org.example.config;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.reader.TextReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 这里用 TextReader 读取 src/main/resources/docs/ 下的文本文件。
 * 如果文档是 PDF/DOCX，可换用 PagePdfDocumentReader 或 TikaDocumentReader
 */
@Configuration
public class RagConfig {

    @Bean
    public VectorStore vectorStore(EmbeddingModel embeddingModel) throws IOException {
        SimpleVectorStore store = SimpleVectorStore.builder(embeddingModel).build();

        // 读取 classpath:docs/ 下所有 .txt 文件
        Resource[] resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath:docs/*.txt");

        List<Document> allDocs = new ArrayList<>();
        for (Resource resource : resources) {
            TextReader reader = new TextReader(resource);
            reader.getCustomMetadata().put("source", resource.getFilename());
            allDocs.addAll(reader.get());
        }

        if (allDocs.isEmpty()) {
            // 健壮性：没有文档时不阻塞启动，但打日志提醒
            System.err.println("[RAG] 未在 classpath:docs/ 下找到任何 .txt 文档，向量库为空");
            return store;
        }

        // 分块：长文档必须切分，否则 embedding 效果差且可能超限
        TokenTextSplitter splitter = new TokenTextSplitter();
        List<Document> chunks = splitter.apply(allDocs);
        store.add(chunks);

        System.out.printf("[RAG] 已加载 %d 个文档，切分为 %d 个块%n", allDocs.size(), chunks.size());
        return store;
    }
}
