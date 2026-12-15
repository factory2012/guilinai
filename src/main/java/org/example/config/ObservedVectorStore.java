package org.example.config;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

import java.util.List;

/**
 * VectorStore 装饰器：在 similaritySearch 外层开一个手动 span，
 * 让 Jaeger 里能看到 PGVector 检索的耗时。
 * 原因：PgVectorStore 是手动 builder 出来的，不在 Spring AI 自动观测范围内。
 */
public class ObservedVectorStore implements VectorStore {

    private final VectorStore delegate;
    private final Tracer tracer;

    public ObservedVectorStore(VectorStore delegate, Tracer tracer) {
        this.delegate = delegate;
        this.tracer = tracer;
    }

    @Override
    public void add(List<Document> documents) {
        delegate.add(documents);
    }

    @Override
    public void delete(List<String> idList) {
        delegate.delete(idList);
    }

    @Override
    public void delete(Filter.Expression filterExpression) {
        // 按过滤条件删除，直接委托给真正的 VectorStore
        delegate.delete(filterExpression);
    }

    @Override
    public void delete(String id) {
        delegate.delete(id);
    }

    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        // 手动开 span，名字叫 vectorStore.similaritySearch
        Span span = tracer.nextSpan().name("vectorStore.similaritySearch");
        try (Tracer.SpanInScope ws = tracer.withSpan(span.start())) {
            List<Document> result = delegate.similaritySearch(request);
            // 把检索结果数量打到 span 的 tag 里，方便在 Jaeger 里直接看到
            span.tag("vectorStore.resultCount", String.valueOf(result.size()));
            return result;
        } finally {
            span.end();
        }
    }
}