package org.example.config;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.BatchingStrategy;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

/**
 * RAG 文档加载与向量库配置（增量入库版）。
 *
 * 关键设计：
 * 1. 显式定义 VectorStore Bean，挂载按条数分批的 BatchingStrategy（每批最多 10 条），
 *    解决 Embedding API 限制单次请求最多 10 条的问题。
 * 2. 启动入库改为增量模式：
 *    - 为每个切分后的 Document 生成基于“文件名 + 文本内容”的确定性 UUID；
 *    - 从 PG 向量表查询已存在的 ID 集合；
 *    - 仅对 ID 不在库中的块执行 add，内容未变的块跳过，不重复消耗 Embedding 配额。
 * 3. 需在 application.yml 中排除 PgVectorStoreAutoConfiguration，
 *    避免自动配置注册的 vectorStore 与手动 Bean 冲突。
 */
@Configuration
public class RagConfig {

    /** 单次 Embedding 请求允许的最大文本条数，对应供应商限制 */
    private static final int MAX_EMBEDDING_BATCH_SIZE = 10;

    /**
     * 按文档条数切分的 BatchingStrategy。
     *
     * 默认的 TokenCountBatchingStrategy 按 Token 数切分，
     * 而当前 Embedding 服务限制的是“条数”（最多 10 条），
     * 因此必须替换此策略，否则会触发 HTTP 400: batch size is invalid。
     */
    @Bean
    public BatchingStrategy fixedSizeBatchingStrategy() {
        return documents -> {
            List<List<Document>> batches = new ArrayList<>();
            if (documents == null || documents.isEmpty()) {
                return batches;
            }
            for (int i = 0; i < documents.size(); i += MAX_EMBEDDING_BATCH_SIZE) {
                int end = Math.min(i + MAX_EMBEDDING_BATCH_SIZE, documents.size());
                batches.add(new ArrayList<>(documents.subList(i, end)));
            }
            return batches;
        };
    }

    /**
     * 手动构建 PgVectorStore，挂载自定义分批策略。
     */
    @Bean
    public VectorStore vectorStore(JdbcTemplate jdbcTemplate,
                                   EmbeddingModel embeddingModel,
                                   BatchingStrategy batchingStrategy) {
        return PgVectorStore.builder(jdbcTemplate, embeddingModel)
                .dimensions(1536)
                .batchingStrategy(batchingStrategy)
                .build();
    }

    /**
     * 应用启动后扫描 docs 目录，增量写入 PGVector。
     *
     * 注意：此处直接注入 JdbcTemplate 用于查询已存在的 ID，
     * 表名 public.vector_store 是 PgVectorStore 的默认表名，
     * 若你自定义了表名，请同步修改下方 SQL。
     */
    @Bean
    public ApplicationRunner initVectorStore(VectorStore vectorStore, JdbcTemplate jdbcTemplate) {
        return args -> {
            // 1. 扫描 classpath:docs/ 下所有可读文件
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath:docs/**");

            List<Resource> fileResources = new ArrayList<>();
            for (Resource resource : resources) {
                if (resource.isReadable() && resource.getFilename() != null) {
                    String filename = resource.getFilename();
                    if (!filename.startsWith(".")) {
                        fileResources.add(resource);
                    }
                }
            }

            if (fileResources.isEmpty()) {
                System.err.println("[RAG] 未在 classpath:docs/ 下找到任何可读文件，跳过入库");
                return;
            }

            // 2. 逐文件 Tika 解析，收集 Document
            List<Document> allDocs = new ArrayList<>();
            int successCount = 0;
            int failCount = 0;

            for (Resource resource : fileResources) {
                try {
                    TikaDocumentReader reader = new TikaDocumentReader(resource);
                    List<Document> docs = reader.get();
                    String fileName = resource.getFilename();

                    for (Document doc : docs) {
                        Map<String, Object> metadata = new HashMap<>(doc.getMetadata());
                        metadata.put("source_file", fileName);
                        metadata.putIfAbsent("page_no", 1);
                        allDocs.add(new Document(doc.getText(), metadata));
                    }
                    successCount++;
                } catch (Exception e) {
                    failCount++;
                    System.err.printf("[RAG] 解析文件失败: %s, 原因: %s%n",
                            resource.getFilename(), e.getMessage());
                }
            }

            if (allDocs.isEmpty()) {
                System.err.println("[RAG] 所有文件均解析失败，跳过入库");
                return;
            }

            // 3. 文本切分
            TokenTextSplitter splitter = new TokenTextSplitter();
            List<Document> chunks = splitter.apply(allDocs);

            // 4. 为每个块生成确定性 ID（文件名 + 块文本 → UUID）
            //    内容不变则 ID 不变；内容变更则 ID 改变，会被当作新块入库
            List<Document> fingerprintedChunks = new ArrayList<>();
            for (Document chunk : chunks) {
                String sourceFile = String.valueOf(chunk.getMetadata().getOrDefault("source_file", "unknown"));
                String fingerprintInput = sourceFile + "::" + chunk.getText();

                // UUID.nameUUIDFromBytes 基于输入字节的 MD5 生成标准 UUID 格式，
                // 满足 PgVectorStore 对 ID 为 UUID 格式的解析要求[citation:1]
                String deterministicId = UUID.nameUUIDFromBytes(
                        fingerprintInput.getBytes(StandardCharsets.UTF_8)
                ).toString();

                // 获取当前文件已处理的块数，作为 chunkIndex
                Map<String, Object> newMetadata = new HashMap<>(chunk.getMetadata());
                // 用 source_file 分组计数
                long idx = fingerprintedChunks.stream()
                        .filter(d -> sourceFile.equals(d.getMetadata().get("source_file")))
                        .count();
                newMetadata.put("chunk_index", idx);

                Document fingerprinted = Document.builder()
                        .id(deterministicId)
                        .text(chunk.getText())
                        .metadata(newMetadata)
                        .build();
                fingerprintedChunks.add(fingerprinted);
            }

            // 5. 查询向量库中已存在的 ID 集合
            Set<String> existingIds = new HashSet<>(
                    jdbcTemplate.queryForList(
                            "SELECT id FROM public.vector_store", String.class)
            );

            // 6. 筛选出库中不存在的块（新增或内容已变更的块）
            List<Document> toAdd = fingerprintedChunks.stream()
                    .filter(doc -> !existingIds.contains(doc.getId()))
                    .collect(Collectors.toList());

            if (toAdd.isEmpty()) {
                System.out.printf("[RAG] 所有 %d 个块均已存在，跳过入库（无 Embedding 调用）%n",
                        fingerprintedChunks.size());
                return;
            }

            // 7. 仅对新增/变更块执行入库
            //    PgVectorStore 的 add 对相同 ID 执行 upsert，新 ID 则插入；
            //    由于上方已过滤掉已存在的 ID，这里实际只调用 Embedding API 处理新增部分。
            vectorStore.add(toAdd);

            System.out.printf(
                    "[RAG] 增量入库完成: 成功解析 %d 个文件, 失败 %d 个, 总块数 %d, 本次入库 %d 块%n",
                    successCount, failCount, fingerprintedChunks.size(), toAdd.size()
            );
        };
    }
}