package com.example.rag;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.embedding.EmbeddingModel;
import io.agentscope.core.embedding.dashscope.DashScopeTextEmbedding;
import io.agentscope.core.memory.InMemoryMemory;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.DashScopeChatModel;
import io.agentscope.core.model.EndpointType;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.RAGMode;
import io.agentscope.core.rag.exception.VectorStoreException;
import io.agentscope.core.rag.knowledge.SimpleKnowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.RetrieveConfig;
import io.agentscope.core.rag.reader.ReaderInput;
import io.agentscope.core.rag.reader.SplitStrategy;
import io.agentscope.core.rag.reader.TextReader;
import io.agentscope.core.rag.store.PgVectorStore;
import io.agentscope.core.tool.Toolkit;

import java.util.List;

import static com.example.bean.Constant.MODEL_NAME;

/**
 * 功能：PgVector 向量知识库 RAG 实战示例（建库 → 写入 → 检索 → Agent 问答闭环）。
 * 作者：@SmartSi
 * 博客：https://smartsi.blog.csdn.net/
 * 公众号：大数据生态
 *
 * <p>说明（以 AgentScope 1.0.12 源码为准）：
 * <ul>
 *   <li>{@link PgVectorStore} 是内置向量存储（implements VDBStoreBase, AutoCloseable），<b>无需自定义 RAG 组件</b>；</li>
 *   <li>核心包不含 JDBC 驱动，需在 pom.xml 自备 {@code com.pgvector:pgvector} + {@code org.postgresql:postgresql}；</li>
 *   <li>构造 PgVectorStore 时会自动执行 {@code CREATE EXTENSION IF NOT EXISTS vector}、建 schema/表、建 HNSW 索引，<b>无需手写建表 SQL</b>；</li>
 *   <li>但 jdbcUrl 指向的 <b>database 本身必须先存在</b>（PostgreSQL 不会自动建库），可先连默认 {@code postgres} 库或提前 {@code CREATE DATABASE}。</li>
 * </ul>
 */
public class PgVectorRAGExample {

    /** 向量维度：必须与 Embedding 模型输出维度一致，否则写入/检索会报维度不匹配。 */
    private static final int DIMENSIONS = 1024;

    /** 存储表名：不存在时由 PgVectorStore 自动创建。 */
    private static final String TABLE_NAME = "agentscope_rag_docs";

    // 数据库连接参数（优先读环境变量，便于本地 / CI 覆盖）
    private static final String JDBC_URL = env("PG_JDBC_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String USERNAME = env("PG_USERNAME", "postgres");
    private static final String PASSWORD = env("PG_PASSWORD", "postgres");

    /** 知识库语料（按段落切分后向量化写入）。 */
    private static final String CORPUS = """
            PgVectorStore 是 AgentScope 内置的向量存储实现，基于 PostgreSQL 的 pgvector 扩展，实现了统一的 VDBStoreBase 接口（add / search / delete）。
            构造 PgVectorStore 时会自动执行 CREATE EXTENSION IF NOT EXISTS vector，并按维度自动建表、创建 HNSW 向量索引，开发者无需手写建表 SQL。
            但要注意：JDBC URL 指向的数据库本身必须先存在，PostgreSQL 不会自动创建 database；可以先连接默认的 postgres 库，或提前执行 CREATE DATABASE。
            AgentScope 核心包不包含 JDBC 驱动，使用 PgVector 时需要在 pom.xml 中自备 com.pgvector:pgvector 与 org.postgresql:postgresql 两个依赖。
            PgVectorStore 支持三种距离度量：L2（<->）、INNER_PRODUCT（<#>）、COSINE（<=>，默认），通过 Builder 的 distanceType 方法配置。
            """;

    public static void main(String[] args) throws VectorStoreException {
        // 1. Embedding 模型（DashScope 向量模型，输出 1024 维）
        EmbeddingModel embeddingModel = DashScopeTextEmbedding.builder()
                .apiKey(System.getenv("DASHSCOPE_API_KEY"))
                .modelName("qwen3-vl-embedding")
                .dimensions(DIMENSIONS)
                .build();

        // 2. PgVector 向量存储：构造即自动「建扩展 + 建表 + 建 HNSW 索引」
        PgVectorStore vectorStore = PgVectorStore.builder()
                .jdbcUrl(JDBC_URL)
                .username(USERNAME)
                .password(PASSWORD)
                .tableName(TABLE_NAME)
                .dimensions(DIMENSIONS)
                .distanceType(PgVectorStore.DistanceType.COSINE)
                .build();

        try {
            // 3. 组装知识库（Embedding 模型 + 向量存储）
            Knowledge knowledge = SimpleKnowledge.builder()
                    .embeddingModel(embeddingModel)
                    .embeddingStore(vectorStore)
                    .build();

            // 4. 读取并切分文档 → 向量化 → 写入 PgVector
            TextReader reader = new TextReader(512, SplitStrategy.PARAGRAPH, 50);
            List<Document> docs = reader.read(ReaderInput.fromString(CORPUS)).block();
            knowledge.addDocuments(docs).block();
            System.out.println("✅ 已写入 " + (docs == null ? 0 : docs.size())
                    + " 个文档分片到表 " + TABLE_NAME);

            // 5. 直接检索（验证向量库连通性与召回效果）
            RetrieveConfig retrieveConfig = RetrieveConfig.builder()
                    .limit(3)
                    .scoreThreshold(0.3)
                    .build();
            List<Document> hits = knowledge
                    .retrieve("PgVectorStore 会自动建表吗？", retrieveConfig)
                    .block();
            System.out.println("\n===== 直接检索结果 =====");
            if (hits != null) {
                for (Document doc : hits) {
                    System.out.printf("[score=%s] %s%n",
                            doc.getScore(), doc.getMetadata().getContentText());
                }
            }

            // 6. Agent 问答闭环（AGENTIC 模式：模型自主决定是否调用检索工具）
            DashScopeChatModel chatModel = DashScopeChatModel.builder()
                    .apiKey(System.getenv("DASHSCOPE_API_KEY"))
                    .modelName(MODEL_NAME)
                    .endpointType(EndpointType.MULTIMODAL)
                    .build();

            ReActAgent agent = ReActAgent.builder()
                    .name("PgVectorRAGAssistant")
                    .sysPrompt("你是知识库助手。需要事实信息时使用检索工具从知识库获取，"
                            + "再基于检索结果用简洁中文回答。")
                    .model(chatModel)
                    .memory(new InMemoryMemory())
                    .toolkit(new Toolkit())
                    .knowledge(knowledge)
                    .ragMode(RAGMode.AGENTIC)
                    .retrieveConfig(retrieveConfig)
                    .build();

            Msg response = agent.call(
                    Msg.builder()
                            .role(MsgRole.USER)
                            .textContent("使用 PgVector 需要自己写建表 SQL 吗？还要装什么依赖？")
                            .build()
            ).block();
            System.out.println("\n===== Agent 回答 =====");
            System.out.println(response != null ? response.getTextContent() : "(无响应)");
        } finally {
            // 7. 释放数据库连接
            vectorStore.close();
        }
    }

    /** 读取环境变量，缺省返回默认值。 */
    private static String env(String key, String defaultValue) {
        String v = System.getenv(key);
        return (v == null || v.isBlank()) ? defaultValue : v;
    }
}
