# Configurable XML Consumption Engine Demo (Java)

零第三方依赖的纯 JDK 演示工程，完整实现了针对 `Map<String, List<Map<String, Object>>>` 的**配置化多跳关联 + 固定列数 CSV 消费架构**，并包含 **20MB XML × 50 并发消费者 × 200 固定列** 的实测压测。

## 核心架构与设计模式映射

1. **只读门面 + 享元懒加载二级索引（`XmlDataContext` / `CompositeKey`）**
   - 50 个消费者并发共享同一份内存结构与二级索引缓存（支持单键与组合键），每个索引最多只构建 1 次。
2. **两阶段执行计划 + DAG 编译器（`JoinDagPlanner`）**
   - **Stage 1（关系图装配）**：合并全局 `config/domain-relations.json` 与消费者局部 `localRelations`，执行 **DFS 拓扑排序 + 环检测 + 死关联自动裁剪（Dead-Join Pruning）**，将别名编译为紧凑整数下标 `slotIndex`。
   - **Stage 2（扁平列投影）**：所有固定 CSV 列退化为 `O(1)` 槽位直取或预编译策略执行。
   - **级联空值短路**：1~4 跳中任意一跳未命中，后续跳零开销短路置空，无 NPE。
3. **4 层渐进式扩展与逃生舱（应对局部不一致行为）**
   - **L1 声明式**：直接路径 `ref`、同一 Class 下的 `LIST` 槽位多规则筛选/排序/聚合、`fromSlot` 内存子集派生、`coalesce` 多源兜底、转换器责任链（`trim`/`scale`/`date`/`mask` 等）。
   - **L2 预编译表达式（`SimpleExprEngine`）**：启动期编译为 AST，运行期零字符串解析。
   - **L3 单列 Java 函数（`ColumnFunction`）**：单列下沉为纯 Java，可同时读取 `RowView` 与全量 `XmlDataContext`。
   - **L4 虚拟派生槽位（`DerivedSlotProvider`）**：接入 DAG，每行仅算 1 次并同时供给多个 CSV 列。
4. **零 VO 双数组复用 + 严格固定列 RFC-4180 流式写出（`CsvConsumerEngine` / `FastCsvRowWriter`）**
   - 非 `EXPAND` 消费者全程复用单组 `Object[] slots` 与 `String[] csvRow`，算一行写一行；支持 `EXPAND`（1:N `LEFT JOIN` 裂行 + 下游多跳）。

## 目录结构

```text
xml-consumer-demo/
├── config/
│   ├── domain-relations.json                # 全局领域 4 跳关联图（含组合键、LIST/FIRST 派生）
│   ├── field-groups.json                    # 可复用公共字段组（include）
│   └── consumers/
│       ├── consumer_01_full_4hop.json       # 全量 4 跳 + 同 Class 5 种不同规则 + L1/L2/L3/L4
│       ├── consumer_02_pruned_1hop.json     # 死关联裁剪验证（自动裁掉 C/D/E）
│       └── consumer_03_expand_1toN.json     # 1:N EXPAND LEFT JOIN + 下游第 2 跳 + RFC-4180 转义
├── src/main/java/com/demo/xmlconsumer/
│   ├── context/                             # XmlDataContext, CompositeKey
│   ├── xml/                                 # StaxXmlStructuredParser
│   ├── config/                              # SimpleJsonParser, ConfigModels, ConfigLoader
│   ├── spi/                                 # RowView, ColumnFunction, DerivedSlotProvider, ValueConverter, ExtensionRegistry
│   ├── expr/                                # SimpleExprEngine (预编译 AST)
│   ├── planner/                             # JoinDagPlanner, JoinStep, SlotValueExtractor, CompiledColumn, CompiledCsvPlan
│   ├── csv/                                 # FastCsvRowWriter
│   ├── engine/                              # CsvConsumerEngine, FanOutDispatcher
│   └── demo/                                # DemoExtensions, SampleDataGenerator, DemoMain
├── src/test/java/com/demo/xmlconsumer/
│   └── XmlConsumerArchitectureTest.java     # 自动化架构验证测试集
└── run.sh                                   # 一键编译 + 单测 + 20MB×50消费者压测
```

## 快速运行

```bash
cd xml-consumer-demo
bash run.sh
```

> 生产环境接入 Spring Boot / Maven 时，仅需将 `SimpleJsonParser` 替换为 Jackson（JSON/YAML）、将 `ExtensionRegistry` 接入 Spring Bean 自动扫描即可，核心编译器与引擎层零改动。

---

## 参考改进方向（生产落地按需取舍）

> **说明**：以下条目对照 Spark SQL / Apache Calcite / DuckDB / Spring Batch 等业界通用实践整理，当前 Demo 保持最小可运行形态未强行引入；建议先拿到真实项目中试跑后，按实际痛点、数据规模与运维要求逐步取舍。

### P0｜生产上线前优先评估

1. **编译期强契约校验（防“静默数据错乱”）**
   - **切入点**：`JoinDagPlanner`、`ConfigModels`
   - **改进内容**：
     - 引入源数据结构清单（`xml-schema.json` 或由 XSD 提取），编译期校验所有 `alias.attr` 和表达式变量是否存在，杜绝字段拼写错误静默输出空值。
     - 消费者配置增加 `expectedColumnCount` 强契约与 `header` 重复检查，防止误增删列破坏固定列数接口。
     - 对 `FIRST` 关联补充 `onMultiple: WARN | FAIL | FIRST` 策略，防止上游脏数据导致 1:1 隐性退化为 1:N 时被静默截断。
   - **建议启用时机**：接入真实业务配置、字段数超过百列或涉及强契约报送接口时。

2. **原子写盘与分级容错旁路（DLQ）**
   - **切入点**：`CsvConsumerEngine`、`FastCsvRowWriter`
   - **改进内容**：
     - **Temp-then-Rename 原子落盘**：先写 `*.csv.tmp`，`flush + close` 成功后 `Files.move(..., ATOMIC_MOVE)` 重命名，避免异常中断留下半截 CSV。
     - **可配置 `ErrorPolicy`**：支持 `FAIL_FAST`（严格中断）、`FIELD_FALLBACK`（单字段异常写默认值并输出 `(consumerId, a1, header, rawVal, error)` 审计日志）、`SKIP_ROW_WITH_LIMIT`（脏行进死信文件，超阈值才失败）。
   - **建议启用时机**：存在上游脏数据容忍需求，或下游有实时扫盘任务监听 CSV 文件生成时。

3. **基础组件替换为成熟纯 Java 轮子**
   - **切入点**：`SimpleJsonParser`、`SimpleExprEngine`、`FastCsvRowWriter`
   - **改进内容**：
     - 配置解析：替换为 **Jackson**（支持 YAML/JSON + `@Valid` 校验 + 精确行号报错）。
     - L2 表达式：替换为 **AviatorScript**（字节码编译、原生 `BigDecimal` 金融精度、空安全与丰富内置函数）或 **Janino**。
     - CSV 写出：替换为 **FastCSV**（纯 Java 零依赖、高性能、严格 RFC-4180）。
   - **建议启用时机**：正式迁入 Maven/Gradle 工程后，优先替换自研解析器以规避边界语法/精度问题。

### P1｜性能压榨与运维可观测性

4. **跨消费者「单次扫描多路扇出」（Merged Super-DAG）**
   - **切入点**：`JoinDagPlanner`、`FanOutDispatcher`、`CsvConsumerEngine`
   - **改进内容**：将共享同一 `baseCategory` 且无 `EXPAND` 的消费者合并为一张超级 DAG，按 `ClassA` 水平分片并行扫描 1 遍，公共 1~4 跳关联与 L4 派生计算每条主记录仅算 1 次，直接同步扇出写入多个 `FastCsvRowWriter`。
   - **建议启用时机**：单 XML 体积显著超过 20MB、消费者数量进一步扩张、或 L4 派生计算成为 CPU 瓶颈时。

5. **紧凑行模型替代上游裸 `HashMap`**
   - **切入点**：`StaxXmlStructuredParser`、`XmlDataContext`、`SlotValueExtractor.DirectSlotExtractor`
   - **改进内容**：上游结构化数据改用“类别级共享 Schema（`attrName -> int colIdx`）+ `Object[] values`”（类比 Spark `InternalRow`），显著降低 JVM 堆膨胀并将 `map.get()` 进一步优化为双整数下标直取 `slots[slotIdx][attrIdx]`。
   - **建议启用时机**：有权限改造上游解析层，且希望在更小堆内存下并发处理多份大 XML 时。

6. **血缘追踪、Join 命中率监控与双跑比对工具**
   - **切入点**：`JoinDagPlanner`、`CsvConsumerEngine`、`XmlDataContext`
   - **改进内容**：
     - **自动血缘/影响面分析**：基于已编译 DAG 反向输出“某上游字段变更 → 受影响的消费者与列清单”。
     - **运行时质量指标**：统计每跳关联 `missRate`（未命中率突增即时告警）、每消费者耗时与索引构建次数。
     - **灰度双跑比对（Shadow Diff）**：迁移旧硬编码消费者时，同一份 XML 双跑新旧输出逐行逐列 diff 验证。
   - **建议启用时机**：准备分批替换现有 50 个旧消费者代码、或需要降低长期配置维护成本时。

### P2｜面向未来的架构演进预留

7. **保持配置层纯关系代数语义（为未来平滑演进 Spark SQL / DuckDB 留后路）**
   - **约束原则**：L1/L2 配置尽量只描述标准关系语义（`LEFT JOIN`、过滤、排序取 Top1、分组聚合、`coalesce`、标准表达式），不泄露 Java `Map` 细节；L3/L4 扩展尽量保持无状态纯函数。
   - **长期收益**：当前阶段零改造成本在纯 Java 运行；若未来单 XML 增长到 GB 级需要迁移到 Spark SQL，可基于同一套配置编写 `SparkSqlTranspiler` 直接转译为 Spark SQL + UDF，避免 50 份业务规则二次重写。
