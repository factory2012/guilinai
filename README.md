# guilinai：Spring Boot + Spring AI 企业 Agent 练习项目

本项目是一个用于学习和验证 **Spring Boot 集成 AI 能力** 的练习项目，目标不是做一个单纯“能聊天的 Demo”，而是逐步搭建一个接近企业落地形态的 Agent 应用：

- 能让模型回答问题；
- 能基于企业文档做 RAG 问答；
- 能调用业务工具，具备 Agent 的“手”；
- 能返回引用来源，支持答案溯源；
- 能将向量数据持久化到 PostgreSQL + pgvector；
- 能做增量入库，避免重复消耗 Embedding 配额；
- 能做检索侧和答案侧评测；
- 能通过 Jaeger 观察完整调用链路；
- 提供一个简洁的前端工作台页面。

项目采用 Spring Boot 3.4.0、Spring AI 1.0.1、Java 17，内置一个无需独立前端工程的静态页面。

---

## 目录

- [1. 项目功能概览](#1-项目功能概览)
- [2. 技术栈](#2-技术栈)
- [3. 项目结构](#3-项目结构)
- [4. 程序包介绍](#4-程序包介绍)
- [5. 核心工作原理](#5-核心工作原理)
- [6. 环境准备](#6-环境准备)
- [7. 配置说明](#7-配置说明)
- [8. 启动方式](#8-启动方式)
- [9. 页面与使用方式](#9-页面与使用方式)
- [10. API 接口说明](#10-api-接口说明)
- [11. 评测功能](#11-评测功能)
- [12. 可观测性与链路追踪](#12-可观测性与链路追踪)
- [13. 部署说明](#13-部署说明)
- [14. 已知限制与注意事项](#14-已知限制与注意事项)
- [15. 常见问题排查](#15-常见问题排查)
- [16. 后续可扩展方向](#16-后续可扩展方向)

---

## 1. 项目功能概览

### 1.1 已实现能力

| 能力 | 说明 |
|---|---|
| 基础模型对话 | 通过 Spring AI 的 `ChatClient` 调用兼容 OpenAI 协议的模型服务 |
| RAG 知识库问答 | 用户提问前先从向量库检索相关资料，再让模型基于资料回答 |
| 文档自动入库 | 应用启动时扫描 `classpath:docs/`，解析文档、切分文本、生成向量 |
| PGVector 持久化 | 使用 PostgreSQL + pgvector 保存向量，应用重启后无需重新生成全部向量 |
| 增量入库 | 根据“文件名 + 文本内容”生成确定性 UUID，已存在的内容跳过 |
| 引用溯源 | 回答中要求模型输出 `[1][2]` 引用编号，后端映射为真实文档来源 |
| 工具调用 | 通过 `@Tool` 暴露项目状态查询工具，让 Agent 能调用业务方法 |
| 工具容错 | 工具具备超时控制、重试、指数退避和结构化错误返回 |
| 工具日志 | 通过 AOP 切面把每次工具调用记录为 JSON 日志 |
| 链路追踪 | 通过 Micrometer + OTel 将链路上报到 Jaeger |
| 检索观测 | 通过 `ObservedVectorStore` 为向量检索手动创建 span |
| 自动评测 | 通过 `EvalRunner` 计算 Recall@5、全中率、MRR 和答案准确率 |
| 简洁前端页面 | 原生 HTML/CSS/JS 实现会话列表、问答区、来源区和工具过程区 |

### 1.2 典型问答场景

可尝试的问题：

```text
员工手册适用于哪几家公司？
公司的企业愿景是什么？
陪产假有多少天？是自然日还是工作日？
每月几号发工资？如果遇到周末会提前还是顺延？
登录模块进展如何？
周报提交状态怎么样？
食堂有哪些菜品可选？
```

其中：

- 前几个会走 RAG 知识库检索；
- “登录模块进展如何？”会触发工具调用；
- “食堂有哪些菜品可选？”用于测试模型是否能拒答。

---

## 2. 技术栈

| 分类 | 技术/组件 | 版本/说明 |
|---|---|---|
| 后端框架 | Spring Boot | 3.4.0 |
| AI 框架 | Spring AI | 1.0.1 |
| 编程语言 | Java | 17 |
| 构建工具 | Maven | 使用 `pom.xml` 管理依赖 |
| Web | Spring Web MVC | 提供 REST API 和静态资源 |
| 对话模型 | DeepSeek Chat | 通过 OpenAI 兼容协议接入 |
| Embedding 模型 | 阿里云百炼 text-embedding-v3 | 向量维度 1024 |
| 向量库 | PostgreSQL + pgvector | 表名默认 `public.vector_store` |
| 文档解析 | Apache Tika | `TikaDocumentReader` |
| 文本切分 | `TokenTextSplitter` | Spring AI 默认切分器 |
| RAG 顾问 | `QuestionAnswerAdvisor` | topK=5，similarityThreshold=0.5 |
| 工具调用 | Spring AI `@Tool` | 方法级工具暴露 |
| AOP | Spring Boot AOP | 记录工具调用日志 |
| 可观测性 | Actuator + Micrometer + OpenTelemetry | 上报链路到 Jaeger |
| 前端 | 原生 HTML + CSS + JavaScript | 位于 `src/main/resources/static/` |

---

## 3. 项目结构

```text
guilinai/
├── pom.xml
├── README.md
└── src/
    └── main/
        ├── java/
        │   └── org/
        │       └── example/
        │           ├── AiApplication.java
        │           ├── aspect/
        │           │   └── ToolCallLogAspect.java
        │           ├── config/
        │           │   ├── ChatClientConfig.java
        │           │   ├── ObservedVectorStore.java
        │           │   └── RagConfig.java
        │           ├── controller/
        │           │   └── ChatController.java
        │           ├── eval/
        │           │   ├── EvalCase.java
        │           │   └── EvalRunner.java
        │           └── handler/
        │               └── ProjectInfoTools.java
        └── resources/
            ├── application.yaml
            ├── docs/
            │   └── 上海天正员工手册(2024版)-发布版-1.pdf
            ├── eval/
            │   ├── eval_week7_result.txt
            │   ├── eval_week8_baseline.txt
            │   └── eval_week8_result.txt
            ├── json/
            │   └── eval_dataset.json
            └── static/
                ├── index.html
                ├── app.js
                └── style.css
```

---

## 4. 程序包介绍

### 4.1 `org.example`

- `AiApplication.java`
  - 应用启动类。
  - 使用 `@SpringBootApplication` 启动 Spring Boot 容器。

### 4.2 `org.example.config`

| 类 | 作用 |
|---|---|
| `RagConfig` | 配置 PGVector、文档读取、文本切分、增量入库和Embedding分批策略 |
| `ChatClientConfig` | 配置 `ChatClient`，挂载 `QuestionAnswerAdvisor`，定义 RAG Prompt |
| `ObservedVectorStore` | `VectorStore` 装饰器，给 `similaritySearch` 增加链路 span |

#### `RagConfig` 重点

- 自定义 `BatchingStrategy`，每批最多 10 条，适配 Embedding 服务限制；
- 手动构建 `PgVectorStore`，维度为 1024；
- 应用启动时扫描 `classpath:docs/**`；
- 使用 Tika 解析文档；
- 使用 `TokenTextSplitter` 切分文本；
- 使用 `UUID.nameUUIDFromBytes("文件名::文本")` 生成稳定 ID；
- 查询 `public.vector_store` 中已有 ID，仅插入新内容；
- 写入 metadata：
  - `source_file`：来源文件名；
  - `page_no`：页码，当前默认 1；
  - `chunk_index`：同文件内块序号。

#### `ChatClientConfig` 重点

- 定义 RAG Prompt 模板；
- 要求模型仅依据参考资料回答；
- 要求模型用 `[编号]` 标注引用；
- 资料不足时要求模型回答“根据现有资料无法回答”；
- 工具失败时要求模型转述错误码，不要覆盖为普通拒答；
- `QuestionAnswerAdvisor` 配置：
  - `topK = 5`
  - `similarityThreshold = 0.5`

### 4.3 `org.example.controller`

| 类 | 作用 |
|---|---|
| `ChatController` | 提供 `/ai/rag` 接口，调用 `ChatClient`，解析回答和 sources |

`ChatController` 的输出 DTO：

```java
public record RagResponse(String answer, List<Source> sources) {}

public record Source(
        int citationId,
        String file,
        int page,
        String snippet,
        boolean cited
) {}
```

说明：

- `answer`：模型最终回答；
- `sources`：引用来源；
- `citationId`：引用编号；
- `file`：文件名；
- `page`：页码；
- `snippet`：文档片段；
- `cited`：是否为模型明确引用；若为 `false`，表示模型没有输出 `[n]`，系统兜底展示全部检索文档。

### 4.4 `org.example.handler`

| 类 | 作用 |
|---|---|
| `ProjectInfoTools` | Agent 工具集合，当前提供项目状态查询工具 |

工具方法：

```java
@Tool(description = "...")
public String getProjectStatus(String moduleName)
```

当前支持查询：

- 登录模块
- 支付模块
- 周报提交

工具特性：

- 单次执行超时：3 秒；
- 最大重试：2 次；
- 总执行次数最多 3 次；
- 重试间隔：200ms、400ms；
- 失败时返回以 `[工具调用失败]` 开头的错误文本；
- 使用 `@Observed` 生成工具链路 span。

### 4.5 `org.example.aspect`

| 类 | 作用 |
|---|---|
| `ToolCallLogAspect` | 拦截所有 `@Tool` 方法，记录工具名、参数、耗时、状态和结果摘要 |

日志样例：

```json
{"event":"tool_call","method":"ProjectInfoTools.getProjectStatus","args":[登录模块],"costMs":12,"status":"SUCCESS","result":"模块【登录模块】状态：..."}
```

该日志输出到控制台，便于排查 Agent 是否真的调用了工具。

### 4.6 `org.example.eval`

| 类 | 作用 |
|---|---|
| `EvalCase` | 评测集单条用例的数据结构 |
| `EvalRunner` | 应用启动后执行评测，输出检索和答案指标 |

`EvalRunner` 默认关闭，只有配置：

```yaml
eval:
  retrieval:
    enabled: true
```

才会在启动时执行。

---

## 5. 核心工作原理

### 5.1 启动入库流程

```text
应用启动
   ↓
扫描 classpath:docs/
   ↓
TikaDocumentReader 解析文件
   ↓
写入 source_file / page_no metadata
   ↓
TokenTextSplitter 切分文本
   ↓
根据 文件名 + 文本 生成确定性 UUID
   ↓
查询 public.vector_store 已有 ID
   ↓
只对新 ID 调用 Embedding 并写入 PGVector
```

这种设计的好处：

- 重启应用不会重复向量化所有文档；
- 文档没变时不会重复消耗 Embedding 配额；
- 新增文档或文本变化后会自动入库新块。

需要注意：

- ID 只取决于文件名和文本；
- 如果只改 metadata 而不改文本，ID 不变，旧记录不会更新；
- 修改入库逻辑、切分逻辑或 metadata 后，建议清空向量表重新入库。

### 5.2 问答请求流程

```text
用户问题
   ↓
ChatController /ai/rag
   ↓
ChatClient
   ↓
QuestionAnswerAdvisor
   ↓
ObservedVectorStore.similaritySearch
   ↓
PGVector 检索 top5
   ↓
RAG Prompt 拼装
   ↓
DeepSeek 生成回答
   ↓
如有需要，调用 ProjectInfoTools
   ↓
再次生成最终回答
   ↓
解析 [1][2] 引用
   ↓
返回 answer + sources
```

### 5.3 引用溯源逻辑

`ChatController.buildSources()` 的处理流程：

1. 从模型回答中正则匹配 `[1]`、`[2]` 等编号；
2. 将编号映射为检索文档列表中的对应文档；
3. 只返回模型明确引用过的文档；
4. 如果模型没有输出任何编号，则兜底返回全部检索文档，并标记 `cited=false`；
5. 前端把 sources 渲染到右侧引用来源面板。

---

## 6. 环境准备

### 6.1 必需环境

| 环境 | 要求 |
|---|---|
| JDK | 17 或以上 |
| Maven | 3.8+ 推荐 |
| PostgreSQL | 建议 14+ |
| pgvector | PostgreSQL 扩展 |
| 模型服务 | DeepSeek API 或兼容 OpenAI 协议的模型服务 |
| Embedding 服务 | 阿里云百炼 text-embedding-v3 或兼容接口 |

### 6.2 创建数据库

```sql
CREATE DATABASE guilinai;
```

进入数据库后启用 pgvector：

```sql
CREATE EXTENSION IF NOT EXISTS vector;
```

当前配置使用：

```text
数据库：guilinai
用户：postgres
端口：5432
```

实际使用时请按你的本地环境修改 `application.yaml`。

### 6.3 可选环境：Jaeger

用于查看链路追踪：

```bash
docker run -d --name jaeger ^
  -p 16686:16686 ^
  -p 4318:4318 ^
  jaegertracing/all-in-one:latest
```

Jaeger UI：

```text
http://localhost:16686
```

---

## 7. 配置说明

配置文件位置：

```text
src/main/resources/application.yaml
```

### 7.1 数据源配置

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/guilinai
    username: postgres
    password: postgres
```

### 7.2 PGVector 配置

```yaml
spring:
  ai:
    vectorstore:
      pgvector:
        initialize-schema: true
        dimensions: 1024
        index-type: HNSW
        distance-type: COSINE_DISTANCE
```

说明：

- `initialize-schema: true` 表示启动时自动初始化向量表；
- `dimensions: 1024` 必须与 Embedding 模型输出维度一致；
- 当前 Embedding 模型是 `text-embedding-v3`，维度为 1024；
- 默认表名是 `public.vector_store`。

### 7.3 模型配置

当前项目：

- Chat 模型：DeepSeek；
- Embedding 模型：阿里云百炼。

出于安全原因，本 README 不展示真实 API Key。建议将配置改成环境变量形式：

```yaml
spring:
  ai:
    openai:
      api-key: ${DEEPSEEK_API_KEY}
      base-url: https://api.deepseek.com
      chat:
        options:
          model: deepseek-chat
      embedding:
        api-key: ${DASHSCOPE_API_KEY}
        base-url: https://dashscope.aliyuncs.com/compatible-mode
        options:
          model: text-embedding-v3
```

Windows 临时设置示例：

```cmd
set DEEPSEEK_API_KEY=你的DeepSeekKey
set DASHSCOPE_API_KEY=你的百炼Key
```

### 7.4 评测开关

```yaml
eval:
  retrieval:
    enabled: false
```

- `false`：正常启动应用；
- `true`：启动时执行评测脚本。

### 7.5 链路追踪配置

```yaml
management:
  observations:
    annotations:
      enabled: true
  tracing:
    sampling:
      probability: 1.0
  otlp:
    tracing:
      endpoint: http://localhost:4318/v1/traces
```

说明：

- `annotations.enabled=true` 让 `@Observed` 注解生效；
- `sampling.probability=1.0` 表示全采样，适合本地学习；
- 生产环境建议降低采样率，例如 `0.1`。

---

## 8. 启动方式

### 8.1 IDE 启动

运行：

```text
org.example.AiApplication.main()
```

启动成功后访问：

```text
http://localhost:8080/
```

### 8.2 Maven 启动

```bash
mvn spring-boot:run
```

### 8.3 打包后启动

```bash
mvn clean package
java -jar target/guilinai-1.0-SNAPSHOT.jar
```

### 8.4 启动日志

正常启动时，应能看到类似日志：

```text
[RAG] 增量入库完成: 成功解析 1 个文件, 失败 0 个, 总块数 xxx, 本次入库 xxx 块
```

如果所有文档都已入库，则会看到：

```text
[RAG] 所有 xxx 个块均已存在，跳过入库（无 Embedding 调用）
```

---

## 9. 页面与使用方式

项目不需要单独新建前端工程。

前端静态文件位于：

```text
src/main/resources/static/
├── index.html
├── app.js
└── style.css
```

启动后访问：

```text
http://localhost:8080/
```

### 9.1 页面布局

```text
┌──────────────┬──────────────────────────────┬─────────────────────┐
│ 会话列表      │ 顶部：知识库选择               │ 引用来源            │
│              │                              │                     │
│ 历史会话      │ 用户问题                      │ [1] 文件名 页码       │
│ 新会话        │ Agent 回答 [1][2]             │ 原文片段            │
│              │                              │                     │
│              │                              │ 工具调用过程         │
├──────────────┴──────────────────────────────┴─────────────────────┤
│ 固定输入框                                   发送按钮              │
└───────────────────────────────────────────────────────────────────┘
```

### 9.2 前端功能

| 区域 | 功能 |
|---|---|
| 左侧 | 新建会话、切换历史会话 |
| 顶部 | 知识库选择，当前仅“默认知识库” |
| 中间 | 显示问答消息，内容超出时只有消息区滚动 |
| 右侧 | 显示 sources 引用来源和工具调用信息 |
| 底部 | 固定输入框，支持 Enter 发送、Shift + Enter 换行 |

会话保存在浏览器 `localStorage` 中，未落数据库。

### 9.3 注意事项

如果你修改 `src/main/resources/static/` 下的前端文件，但浏览器看到的还是旧页面：

1. 重新 Maven Build；
2. 或直接同步到运行目录 `target/classes/static/`；
3. 浏览器使用 `Ctrl + F5` 强制刷新。

---

## 10. API 接口说明

### 10.1 RAG 问答接口

```http
GET /ai/rag?question=员工手册适用于哪几家公司？
```

请求参数：

| 参数 | 类型 | 说明 |
|---|---|---|
| question | String | 用户问题，必填 |

响应示例：

```json
{
  "answer": "员工手册适用于上海天正信息科技有限公司和上海天正软件有限公司。[1][2]",
  "sources": [
    {
      "citationId": 1,
      "file": "上海天正员工手册(2024版)-发布版-1.pdf",
      "page": 1,
      "snippet": "本手册适用于上海天正信息科技有限公司……",
      "cited": true
    }
  ]
}
```

### 10.2 curl 调用示例

```bash
curl "http://localhost:8080/ai/rag?question=%E5%91%98%E5%B7%A5%E6%89%8B%E5%86%8C%E9%80%82%E7%94%A8%E4%BA%8E%E5%93%AA%E5%87%A0%E5%AE%B6%E5%85%AC%E5%8F%B8%EF%BC%9F"
```

### 10.3 当前接口限制

- 当前接口是同步返回，没有 SSE 流式输出；
- 当前接口没有返回 `toolCalls` 字段；
- 前端已经预留 `toolCalls` 渲染能力，后端后续加字段后页面可自动展示。

---

## 11. 评测功能

### 11.1 评测集

位置：

```text
src/main/resources/json/eval_dataset.json
```

当前共 20 题：

- 18 道可答题；
- 2 道不可答题，用于测试拒答能力。

每条用例字段：

| 字段 | 说明 |
|---|---|
| id | 用例编号 |
| question | 问题 |
| gold_chunk_ids | 应命中的文档块 ID |
| answer_keywords | 答案关键词 |
| answerable | 是否可回答 |
| question_type | 问题类型 |

### 11.2 开启评测

修改 `application.yaml`：

```yaml
eval:
  retrieval:
    enabled: true
```

然后启动应用。评测会在应用启动时执行。

### 11.3 评测指标

`EvalRunner` 输出：

| 指标 | 含义 |
|---|---|
| Recall@5 | top5 检索结果中是否至少命中一个 gold chunk |
| 全中率 | 该题所有 gold chunk 是否都被召回 |
| MRR | 第一个命中结果排名倒数的平均值 |
| 答案准确率 | 关键词命中比例 >= 0.6 视为答对 |

### 11.4 历史结果

结果保存在：

```text
src/main/resources/eval/
├── eval_week7_result.txt
├── eval_week8_baseline.txt
└── eval_week8_result.txt
```

`eval_week8_result.txt` 中的一组结果：

```text
Recall@5: 0.9444 (17/18)
全中率:   0.8889 (16/18)
MRR:      0.7546
答案准确率: 0.7778 (14/18)
```

说明：

- 答案准确率低不一定是模型答错，可能是关键词表述差异；
- 判错的题会打印模型回答，便于人工复核；
- 不可答题主要观察是否正确拒答。

---

## 12. 可观测性与链路追踪

### 12.1 已接入能力

| 能力 | 实现 |
|---|---|
| HTTP 入口追踪 | Spring Boot Observation |
| Chat 调用追踪 | Spring AI 自动观测 |
| 工具调用 span | `@Observed` + `ToolCallLogAspect` |
| 向量检索 span | `ObservedVectorStore` |
| 链路导出 | OTLP HTTP |
| 可视化 | Jaeger UI |

### 12.2 完整链路

在 Jaeger 中可以观察到：

```text
HTTP /ai/rag
  → Embedding
  → vectorStore.similaritySearch
  → Chat
  → Tool.getProjectStatus
  → Chat
```

### 12.3 查看方式

1. 启动 Jaeger；
2. 启动本项目；
3. 访问页面或调用 `/ai/rag`；
4. 打开：

```text
http://localhost:16686
```

5. 选择服务 `ai`，查询最近 trace。

---

## 13. 部署说明

### 13.1 本地部署

```bash
mvn clean package
java -jar target/guilinai-1.0-SNAPSHOT.jar
```

默认端口：

```text
8080
```

### 13.2 环境变量覆盖配置

Spring Boot 支持环境变量覆盖配置，例如：

```cmd
set SPRING_DATASOURCE_URL=jdbc:postgresql://your-host:5432/guilinai
set SPRING_DATASOURCE_USERNAME=your-user
set SPRING_DATASOURCE_PASSWORD=your-password
set DEEPSEEK_API_KEY=your-key
set DASHSCOPE_API_KEY=your-key
java -jar target\guilinai-1.0-SNAPSHOT.jar
```

前提是将 `application.yaml` 中对应值改成 `${ENV_NAME}` 形式。

### 13.3 生产部署建议

如果要把该项目用于更正式的环境，建议至少补充：

- API Key 不放配置文件，改用环境变量或密钥管理服务；
- 增加用户登录和权限控制；
- 关闭或保持 `eval.retrieval.enabled=false`；
- 调低链路采样率；
- 为 PostgreSQL 配置备份；
- 使用 HTTPS；
- 根据模型实际维度统一配置 Embedding 和 PGVector；
- 把前端会话从 `localStorage` 迁移到数据库；
- 增加接口限流和审计日志；
- 增加工具调用白名单和人工确认机制。

当前项目没有 Dockerfile，如需容器化可自行添加。

---

## 14. 已知限制与注意事项

### 14.1 PDF 页码当前固定为 1

当前使用 `TikaDocumentReader` 解析 PDF。它会把文档整体提取成文本，通常不会保留逐页页码。

因此 `RagConfig` 中有：

```java
metadata.putIfAbsent("page_no", 1);
```

这会导致所有文档块默认 `page_no = 1`。

如需真实页码：

1. PDF 改用 `PagePdfDocumentReader`；
2. 将 `page_number` 映射为项目里的 `page_no`；
3. 清空 `public.vector_store`；
4. 重启应用重新入库。

### 14.2 工具调用明细没有返回给前端

目前工具调用信息会：

- 输出到控制台日志；
- 出现在 Jaeger 链路中。

但 `/ai/rag` 的响应里没有 `toolCalls` 字段，因此前端工具调用面板显示占位说明。

前端已支持可选字段：

```json
{
  "toolCalls": [
    {
      "name": "getProjectStatus",
      "arguments": "{\"moduleName\":\"登录模块\"}",
      "result": "模块【登录模块】状态：..."
    }
  ]
}
```

后端补充后，页面无需修改即可展示。

### 14.3 会话只存在浏览器本地

左侧会话列表使用 `localStorage`：

- 优点：简单，无需数据库；
- 缺点：换浏览器或清理缓存后数据丢失；
- 缺点：没有用户隔离。

### 14.4 增量入库只识别文本变化

当前 ID 由：

```text
文件名 + 文本内容
```

生成。

因此：

- 文本不变：不重复入库；
- 文本变化：生成新 ID，重新入库；
- 只改 metadata：ID 不变，旧数据不会更新。

修改切分、页码、metadata 后，建议：

```sql
TRUNCATE TABLE public.vector_store;
```

然后重启应用重新入库。

### 14.5 Embedding 分批策略

当前 Embedding 服务限制单次最多 10 条，`RagConfig` 自定义了按条数分批的 `BatchingStrategy`。

如果更换 Embedding 服务，请按供应商限制调整：

```java
private static final int MAX_EMBEDDING_BATCH_SIZE = 10;
```

---

## 15. 常见问题排查

### 15.1 启动时报数据库连接失败

检查：

1. PostgreSQL 是否已启动；
2. 数据库 `guilinai` 是否存在；
3. 用户名密码是否正确；
4. 端口是否为 5432；
5. 是否已安装 pgvector 扩展。

### 15.2 报 `type vector does not exist`

执行：

```sql
CREATE EXTENSION IF NOT EXISTS vector;
```

需要数据库用户有创建扩展权限。

### 15.3 报 Embedding batch size invalid

确认 `RagConfig` 中的 `BatchingStrategy` 生效，且单批不超过模型服务限制。

### 15.4 报向量维度不匹配

确认以下位置一致：

- Embedding 模型输出维度；
- `application.yaml` 中 `dimensions: 1024`；
- `RagConfig.vectorStore()` 中 `.dimensions(1024)`；
- PostgreSQL 中已有向量表维度。

如已有表维度不一致，需要清表或重建表。

### 15.5 回答没有引用编号

检查 `ChatClientConfig` 中的 RAG Prompt 是否包含：

```text
回答时请用 [编号] 标注你引用的内容
```

如果模型仍不输出编号，右侧会兜底展示全部检索文档，`cited=false`。

### 15.6 页码一直是 1

见 [14.1 PDF 页码当前固定为 1](#141-pdf-页码当前固定为-1)。

### 15.7 前端样式没有更新

按顺序检查：

1. 是否重新构建项目；
2. `target/classes/static/style.css` 是否最新；
3. 浏览器是否强刷 `Ctrl + F5`；
4. 浏览器是否缓存旧 CSS。

### 15.8 工具没有被调用

确认：

1. 问题是否确实与项目状态相关；
2. 工具描述是否清晰；
3. 控制台是否有 `tool_call` JSON 日志；
4. Jaeger 中是否有 `tool.getProjectStatus` span。

---

## 16. 后续可扩展方向

该项目已经具备 Agent 的基础结构，后续可以继续扩展：

1. 接入更可靠的 PDF 分页读取器，修复页码溯源；
2. 引入 rerank 模型，提升 q10 这类低排名金块召回问题；
3. 缩小 `TokenTextSplitter` 的 chunk size，减少跨主题内容稀释；
4. 支持多知识库和知识库选择；
5. 增加文档上传、删除、重新索引页面；
6. 将工具调用字段返回给前端；
7. 将会话存储到数据库；
8. 增加用户登录、角色和权限；
9. 增加 SSE 流式输出；
10. 增加人工审批节点，形成可控的企业 Agent Workflow。

---

## 总结

本项目完整演示了一个 Spring Boot Agent 应用从“模型对话”到“企业 Agent 工作台”的演进过程：

```text
模型对话
  → RAG
  → 工具调用
  → PGVector 持久化
  → 增量入库
  → 引用溯源
  → 评测
  → 链路追踪
  → 简洁前端页面
```

它适合作为学习 Spring AI、RAG、Agent Tool Calling、企业可观测性和评测体系的练习项目。
