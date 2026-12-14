# Brownfield AI-Native 全流程开发提示词框架

一套面向**存量系统演进（Brownfield Engineering）**、契约式设计与 AI Agent 工程化的高确定性提示词框架，覆盖软件开发全生命周期：**存量锚定与需求边界 → 高阶算法 `grill-me` → 证据驱动 AI-Native SDD 与独立审计 → 契约编码（双熔断）与独立验收**。

> 已有算法原文、想先验证关键规则？可单独试用[从原始材料到算法基线](./algorithm-baseline-trial/README.md)。最多两轮澄清和一次确认，附四个试跑示例。

---

## 核心原则：Codebase as First Evidence

在整个流水线中，**项目原有代码库是唯一第一事实来源（Ground Truth）**，优先级严格高于自然语言文档、口头需求与 AI 通用最佳实践：

1. 任何架构分析、接口设计或代码改动，必须先实读检索并引用真实文件路径、行号、逐字类/函数签名及调用链（`EV-xx`）。
2. 严禁在存量已有现成基础设施、工具类或既定模式（`PAT-xx`）的情况下，擅自发明平行抽象层或引入异构风格。
3. 当需求/文档与真实代码行为存在冲突时，必须以原代码事实为准，显式登记冲突（`CONF-xx` / `CR-xx`）并请求人工裁决或触发回溯，严禁静默覆盖或硬编码绕过。

---

## 全生命周期流水线架构图

```mermaid
flowchart TD
    Repo[("存量代码库 — Ground Truth")]
    Req(["原始需求输入"])

    subgraph PH1 ["Phase 1: 存量架构锚定与需求收敛"]
        P1["P1: 存量架构锚定与需求收敛器"]
        A1["产物: 01_Context_&_Boundary.md"]
        G1{"人工门禁 G1: 确认证据 / Non-Goals / 冲突裁决"}
    end

    subgraph PH2 ["Phase 2: 高阶 grill-me 算法拷问与架构对齐"]
        P2["P2: 高阶 grill-me 算法与架构拷问官"]
        G2{"人工门禁 G2: 确认反向复述 + 3 个极端反例"}
        A2["产物: 02_Algorithm_Brief.md"]
    end

    subgraph PH3 ["Phase 3: 基于证据的 AI-Native SDD 编写与歧义审计"]
        P3A["P3-A: 证据驱动 SDD 生成器"]
        A3D["草稿: 03_SDD_Spec.draft.md"]
        P3B["P3-B: 独立 SDD 歧义与事实审计员"]
        G3{"审计门禁 G3: 零虚构 / 零歧义 / Deviation 批准"}
        A3["冻结产物: 03_SDD_Spec.md"]
    end

    subgraph PH4 ["Phase 4: SDD 驱动高保真实现与熔断验收"]
        P4A["P4-A: SDD 驱动高保真实现器"]
        CB{"双熔断检测: Spec 漏洞 OR 与代码事实冲突?"}
        CR["熔断产物: 04_Conflict_Report.md"]
        Code["产物: Source_Code 与 Git Diff"]
        P4B["P4-B: 独立契约验收与架构合规审查员"]
        G4{"验收门禁 G4: 边界测试通过且零架构漂移?"}
        A4["产物: 04_Verification_Report.md"]
    end

    %% 主干与取证流
    Req --> P1
    Repo -.->|"1. 存量取证: 文件/签名/调用链"| P1
    P1 --> A1
    A1 --> G1
    G1 -->|"驳回/补充取证"| P1
    G1 -->|"冻结边界"| P2

    Repo -.->|"2. 核验并发/数据流/性能基线"| P2
    P2 -->|"前提假设被推翻: 回溯 P1"| P1
    P2 --> G2
    G2 -->|"反例未收口: 继续限轮拷问"| P2
    G2 -->|"确认冻结"| A2

    A1 --> P3A
    A2 --> P3A
    Repo -.->|"3. 核验真实签名与可复用组件"| P3A
    P3A --> A3D
    A3D --> P3B
    A1 -.-> P3B
    A2 -.-> P3B
    Repo -.->|"4. 独立零偏见代码事实审计"| P3B
    P3B --> G3
    G3 -->|"存在虚构接口/未定义分支: 打回修订"| P3A
    G3 -->|"审计通过 + 人工签发 Deviation"| A3

    A3 --> P4A
    A1 -.-> P4A
    Repo -.->|"5. 风格对齐与实装"| P4A
    P4A --> CB
    CB -->|"触发任一熔断: 立即中止编码"| CR
    CR -->|"强制回溯修正 Spec"| P3A
    CB -->|"无冲突"| Code

    Code --> P4B
    A3 --> P4B
    A1 -.-> P4B
    A2 -.-> P4B
    P4B --> G4
    G4 -->|"实现漂移/测试未覆盖"| P4A
    G4 -->|"暴露 Spec 缺口"| CR
    G4 -->|"验收通过"| A4
```

---

## Prompt 模板目录与输入输出映射

每个模板文件均自包含完整 5 大强制模块：`Trigger & Inputs`、`Executable Prompt`、`Output Schema`、`Alignment / Self-Check`、`Failure Mode Mitigated`，可直接部署为独立 Agent Skill 或系统提示词。

| 编号 | 阶段 | 模板文件 | 运行模式 | 必需输入（Inputs） | 产出交接物（Outputs） | 门禁 / 熔断 | 主克制翻车模式 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **P1** | Phase 1 | [P1_context_and_boundary.md](./prompts/P1_context_and_boundary.md) | 只读取证 + 边界收敛 | 原始需求 + 存量代码库 | `01_Context_&_Boundary.md` | G1 人工门禁；检索盲区/严重冲突熔断 | FM-1, FM-2 |
| **P2** | Phase 2 | [P2_algorithm_grill_me.md](./prompts/P2_algorithm_grill_me.md) | 限轮对抗对话（≤ 3 轮 + Gate G2） | `01_Context_&_Boundary.md` + 存量代码库 | `02_Algorithm_Brief.md` | G2 反向复述 + 3 极端反例；前提推翻回溯 P1 | FM-3, FM-1, FM-2 |
| **P3-A** | Phase 3.1 | [P3A_sdd_generator.md](./prompts/P3A_sdd_generator.md) | 单轮契约编译 / 反馈修订 | `01` + `02` + 存量代码库 (+ 修订反馈) | `03_SDD_Spec.draft.md` | Brief 冲突熔断；未定义缺口熔断；`DEV-xx` 显式声明 | FM-1, FM-4 |
| **P3-B** | Phase 3.2 | [P3B_sdd_auditor.md](./prompts/P3B_sdd_auditor.md) | **独立干净会话**（五维对抗审计） | `03_SDD_Spec.draft.md` + `01` + `02` + 存量代码库 | 驳回：`03_SDD_Audit_Issues.md`<br>通过：冻结版 `03_SDD_Spec.md` | G3 零幻觉/零歧义门禁 + `DEV-xx` 人工审批锁 | FM-4, FM-1 |
| **P4-A** | Phase 4.1 | [P4A_sdd_implementer.md](./prompts/P4A_sdd_implementer.md) | 受限写权限高保真编码 | 冻结版 `03_SDD_Spec.md` + `01` + 代码库 | 正常：`Source_Code` + 移交单<br>熔断：`04_Conflict_Report.md` | **双熔断硬中断**（Spec 漏洞 OR 与代码事实冲突 → 回溯 P3-A） | FM-4, FM-1 |
| **P4-B** | Phase 4.2 | [P4B_contract_verifier.md](./prompts/P4B_contract_verifier.md) | **独立干净会话**（测试矩阵 + Diff 审查） | `Git Diff` + 冻结版 `03` + `02` + `01` + 代码库 | `04_Verification_Report.md`（暴露 Spec 漏洞时同步产出 `04_Conflict_Report.md`） | G4 100% 边界测试 + 6 维架构合规 Diff 审查 | FM-1, FM-4 |

---

## 跨阶段证据追踪 ID 规范（Traceability Chain）

| 阶段 | ID 前缀 | 含义与作用 |
| :--- | :--- | :--- |
| **Phase 1** | `EV-xx` / `EV-P2-xx` / `EV-P3-xx` | 经实读核验的存量代码证据（路径、行号、逐字签名与调用链） |
| **Phase 1** | `PAT-xx` / `CON-xx` | 存量架构模式与强制复用基线 / 存量硬约束与技术债雷区 |
| **Phase 1** | `IN-xx` / `NG-xx` / `CONF-xx` / `OPEN-xx` | 纳入范围 / 非目标 / 需求与代码冲突项 / 待拍板模糊边界 |
| **Phase 2** | `INV-xx` / `CP-xx` / `CE-01`~`CE-03` | 可断言核心不变量 / 存量架构耦合接入点 / 人工确认的三类极端反例 |
| **Phase 3** | `REUSE-xx` / `CHG-xx` / `DEV-xx` | 强制复用的存量组件 / 授权变更文件围栏 / 显式架构偏离豁免项 |
| **Phase 3** | `ST-xx` / `ERR-xx` / `AUD-xx` | 状态或决策表规则 / 确定性错误码契约 / 审计缺陷项 |
| **Phase 4** | `CR-xx` / `TC-xx` / `VER-xx` | 双熔断冲突报告项 / Spec 驱动边界测试用例 / 验收缺陷项 |

---

## 部署与运行铁律

1. **严格会话隔离**：`P3-B`（SDD 审计员）与 `P4-B`（契约验收员）**必须**在独立干净会话中执行，严禁继承 `P3-A` 或 `P4-A` 的生成上下文。
2. **门禁冻结生效**：上游产物的 YAML Frontmatter 未达到对应冻结状态（`FROZEN_BY_HUMAN` / `FROZEN_FOR_IMPLEMENTATION`）时，下游模板会触发前置熔断拒止。
3. **熔断零绕过**：当 `P4-A` 或 `P4-B` 产出 `04_Conflict_Report.md` 时，必须清理半成品改动并回溯 `P3-A` 修订 Spec，严禁在代码层打临时补丁绕过。
