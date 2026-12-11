package org.example.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
public class EvalCase {
    private String id;
    private String question;
    @JsonProperty("gold_chunk_ids")
    private List<String> goldChunkIds;
    @JsonProperty("answer_keywords")
    private List<String> answerKeywords;
    private boolean answerable;
    @JsonProperty("question_type")
    private String questionType;

    // getter / setter
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getQuestion() { return question; }
    public void setQuestion(String question) { this.question = question; }
    public List<String> getGoldChunkIds() { return goldChunkIds; }
    public void setGoldChunkIds(List<String> goldChunkIds) { this.goldChunkIds = goldChunkIds; }
    public List<String> getAnswerKeywords() { return answerKeywords; }
    public void setAnswerKeywords(List<String> answerKeywords) { this.answerKeywords = answerKeywords; }
    public boolean isAnswerable() { return answerable; }
    public void setAnswerable(boolean answerable) { this.answerable = answerable; }
    public String getQuestionType() { return questionType; }
    public void setQuestionType(String questionType) { this.questionType = questionType; }
}