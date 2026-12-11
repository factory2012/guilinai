package org.example.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.handler.ProjectInfoTools;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

/**
 * 第7周：检索侧 + 答案侧联合评测脚本。
 *
 * 输出三块指标：
 * 1. 检索侧：Recall@5、全中率、MRR（和第6周逻辑一致，保留作为对比基线）
 * 2. 答案侧：对可答题走完整 ChatClient 链路拿回答，按“关键词命中比例”判正确率
 * 3. 不可答题：拿回答但不脚本判对错，打印原文供人工判定是否拒答
 *
 * 开关：application.yaml 顶层 eval.retrieval.enabled=true 才跑，默认不跑。
 */
@Component
@ConditionalOnProperty(name = "eval.retrieval.enabled", havingValue = "true")
public class EvalRunner implements CommandLineRunner {

    /** 和线上 ChatClientConfig 的 topK 保持一致 */
    private static final int TOP_K = 5;
    /** 和线上 similarityThreshold 保持一致 */
    private static final double SIMILARITY_THRESHOLD = 0.5;
    /** 单题调用 ChatClient 的超时秒数，超时判失败，避免整个评测卡死 */
    private static final long CHAT_TIMEOUT_SECONDS = 60;
    /** 答案侧判定阈值：命中的关键词数 / 该题关键词总数 >= 此值，算这道题答案正确 */
    private static final double KEYWORD_HIT_RATIO = 0.6;

    private final VectorStore vectorStore;
    private final ChatClient chatClient;
    private final ProjectInfoTools projectInfoTools;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /** 用于给 ChatClient 调用加超时兜底的线程池 */
    private final ExecutorService timeoutExecutor = Executors.newSingleThreadExecutor();

    public EvalRunner(VectorStore vectorStore,
                      ChatClient chatClient,
                      ProjectInfoTools projectInfoTools) {
        this.vectorStore = vectorStore;
        this.chatClient = chatClient;
        this.projectInfoTools = projectInfoTools;
    }

    @Override
    public void run(String... args) throws Exception {
        // ---------- 1. 读评测集 ----------
        List<EvalCase> cases;
        try (InputStream is = new ClassPathResource("json/eval_dataset.json").getInputStream()) {
            cases = objectMapper.readValue(is, new TypeReference<List<EvalCase>>() {});
        }

        System.out.println("========== 第7周评测开始 ==========");
        System.out.printf("评测集共 %d 题，其中可答 %d 题，不可答 %d 题%n",
                cases.size(),
                cases.stream().filter(EvalCase::isAnswerable).count(),
                cases.stream().filter(c -> !c.isAnswerable()).count());

        // ---------- 2. 逐题跑：可答题同时算检索指标 + 答案指标 ----------
        int answerableTotal = 0;
        int retrievalHitCount = 0;       // 检索侧：至少命中一个 gold chunk
        int retrievalFullHitCount = 0;   // 检索侧：所有 gold chunk 都被召回
        double reciprocalRankSum = 0.0;  // 检索侧：MRR 累加
        int answerCorrectCount = 0;      // 答案侧：关键词比例达标

        List<String> detailLines = new ArrayList<>();   // 明细，最后可写文件
        List<String> manualJudgeLines = new ArrayList<>(); // 不可答题，人工判定区

        for (EvalCase c : cases) {
            if (!c.isAnswerable()) {
                // 不可答题：拿回答，但不脚本判对错
                String answer = callChatWithTimeout(c.getQuestion());
                manualJudgeLines.add(String.format(
                        "%s | %s%n  模型回答：%s%n  请人工判定：含拒答表述算对，硬编答案算错。",
                        c.getId(), c.getQuestion(), answer == null ? "【超时或异常】" : answer
                ));
                continue;
            }

            answerableTotal++;
            Set<String> goldIds = new HashSet<>(c.getGoldChunkIds());

            // ---------- 2.1 检索侧：只调 VectorStore，不调对话模型 ----------
            List<Document> docs = vectorStore.similaritySearch(
                    SearchRequest.builder()
                            .query(c.getQuestion())
                            .topK(TOP_K)
                            .similarityThreshold(SIMILARITY_THRESHOLD)
                            .build()
            );
            List<String> returnedIds = docs == null ? List.of() :
                    docs.stream().map(Document::getId).collect(Collectors.toList());

            // 临时调试：只对 q10、q17 打印全量检索结果和分数
//            if ("q10".equals(c.getId()) || "q17".equals(c.getId())) {
//                System.out.println("===== DEBUG " + c.getId() + " 全量检索结果 =====");
//                List<Document> debugDocs = vectorStore.similaritySearch(
//                        SearchRequest.builder()
//                                .query(c.getQuestion())
//                                .topK(20)                    // 放大到20，看gold到底排第几
//                                .similarityThreshold(0.0)    // 阈值设0，不滤掉任何候选
//                                .build()
//                );
//                for (int i = 0; i < debugDocs.size(); i++) {
//                    Document d = debugDocs.get(i);
//                    System.out.printf("  排名%d | score=%.4f | id=%s | gold=%s%n",
//                            i + 1, d.getScore(), d.getId(), goldIds.contains(d.getId()) ? "★" : "");
//                }
//                System.out.println("===== DEBUG 结束 =====");
//            }

            boolean anyHit = returnedIds.stream().anyMatch(goldIds::contains);
            boolean allHit = returnedIds.containsAll(goldIds);
            int firstRank = 0;
            for (int i = 0; i < returnedIds.size(); i++) {
                if (goldIds.contains(returnedIds.get(i))) { firstRank = i + 1; break; }
            }
            double rr = firstRank > 0 ? 1.0 / firstRank : 0.0;
            reciprocalRankSum += rr;
            if (anyHit) retrievalHitCount++;
            if (allHit) retrievalFullHitCount++;

            // ---------- 2.2 答案侧：走完整 ChatClient 链路拿回答 ----------
            String answer = callChatWithTimeout(c.getQuestion());

            // 按比例模式判关键词命中
            List<String> keywords = c.getAnswerKeywords() == null ? List.of() : c.getAnswerKeywords();
            int hitKeywords = 0;
            if (answer != null && !keywords.isEmpty()) {
                for (String kw : keywords) {
                    if (answer.replaceAll("\\s+", "").contains(kw.replaceAll("\\s+", "")))
                        hitKeywords++;
                }
            }
            double hitRatio = keywords.isEmpty() ? 0.0 : (double) hitKeywords / keywords.size();
            boolean answerCorrect = hitRatio >= KEYWORD_HIT_RATIO;
            if (answerCorrect) answerCorrectCount++;

            String line = String.format(
                    "%s | %s | 检索命中:%s 全中:%s 首位排名:%d RR:%.3f | 答案正确:%s (关键词 %d/%d = %.2f) | 返回ID:%s",
                    c.getId(), c.getQuestion(),
                    anyHit ? "是" : "否", allHit ? "是" : "否", firstRank, rr,
                    answerCorrect ? "是" : "否", hitKeywords, keywords.size(), hitRatio,
                    returnedIds
            );
            detailLines.add(line);
            System.out.println(line);
            if (!answerCorrect && answer != null) {
                // 判错时把模型回答打出来，方便你人工复核是“真错”还是“关键词匹配误伤”
                System.out.println("    模型回答：" + answer.replaceAll("\\s+", " ").trim());
            }
        }

        // ---------- 3. 汇总指标 ----------
        double recallAtK = answerableTotal == 0 ? 0 : (double) retrievalHitCount / answerableTotal;
        double fullRecallRate = answerableTotal == 0 ? 0 : (double) retrievalFullHitCount / answerableTotal;
        double mrr = answerableTotal == 0 ? 0 : reciprocalRankSum / answerableTotal;
        double answerAccuracy = answerableTotal == 0 ? 0 : (double) answerCorrectCount / answerableTotal;

        System.out.println("\n========== 检索侧结果（同第6周） ==========");
        System.out.printf("可答题数: %d%n", answerableTotal);
        System.out.printf("Recall@%d（至少命中一个gold）: %.4f (%d/%d)%n", TOP_K, recallAtK, retrievalHitCount, answerableTotal);
        System.out.printf("全中率（所有gold都被召回）: %.4f (%d/%d)%n", fullRecallRate, retrievalFullHitCount, answerableTotal);
        System.out.printf("MRR: %.4f%n", mrr);

        System.out.println("\n========== 答案侧结果 ==========");
        System.out.printf("答案准确率（关键词比例 >= %.2f 算对）: %.4f (%d/%d)%n",
                KEYWORD_HIT_RATIO, answerAccuracy, answerCorrectCount, answerableTotal);
        System.out.println("说明：答案准确率低不一定是模型答错，可能是关键词表述差异导致误判，判错的题上方已打印模型回答供复核。");

        System.out.println("\n========== 不可答题（人工判定区） ==========");
        if (manualJudgeLines.isEmpty()) {
            System.out.println("本次评测集无不可答题。");
        } else {
            for (String s : manualJudgeLines) {
                System.out.println(s);
                System.out.println("-----");
            }
        }
        System.out.println("============================================");

        // 关闭线程池，避免应用无法退出（CommandLineRunner 跑完通常应用会继续运行，这里只是清理）
        timeoutExecutor.shutdown();
    }

    /**
     * 调用完整 ChatClient 链路（带 tools，和 ChatController 一致），加超时兜底。
     * 超时或异常返回 null，由调用方判为失败。
     */
    private String callChatWithTimeout(String question) {
        Future<String> future = timeoutExecutor.submit(() -> {
            ChatClientResponse response = chatClient.prompt()
                    .user(question)
                    .tools(projectInfoTools)
                    .call()
                    .chatClientResponse();
            return response.chatResponse().getResult().getOutput().getText();
        });
        try {
            return future.get(CHAT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            System.err.println("[评测] ChatClient 调用超时：" + question);
            future.cancel(true);
            return null;
        } catch (Exception e) {
            System.err.println("[评测] ChatClient 调用异常：" + question + "，原因：" + e.getMessage());
            return null;
        }
    }
}