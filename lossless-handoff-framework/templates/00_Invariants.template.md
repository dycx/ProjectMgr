---
doc_id: "DOC-00-INVARIANTS"
doc_type: "CONSTITUTION"
schema_version: "1.0"
revision: "rev-01"
append_only: true
counters:
  inv_total_issued: 3          # 单调递增；实际条目总数 != 此值即判定文件遭非法删改
  inv_active_count: 3          # 当前 status == ACTIVE 的条目数
---

# 00_Invariants — 全局不可违背宪法

> **Session 强制协议**：
> 1. 本文件为**只增不减（Append-Only）**硬约束注册表；所有独立 Session 启动时 MUST 首位加载。
> 2. 准入标准：仅收录“违背即导致算法错误、架构腐化、数据损坏或资源越界”的硬约束；MUST NOT 收录代码风格、命名偏好或软性建议。
> 3. 禁止物理删除或静默修改任何已分配的 `INV-*` 条目。若确需废止或收紧，原条目 MUST 置 `status: SUPERSEDED` + `superseded_by: INV-NEW`，并在文末追加新条目（填写 `supersedes` 与审批记录）。
> 4. 下游文档或代码与任一 `status: ACTIVE` 条目冲突时，MUST 立即中止并输出 `99_Conflicts/CONF-NNN.md`，MUST NOT 自行降级或绕过。

## 域前缀约定
- `INV-ALG-*`：核心算法数学不变量 / 数值稳定性 / 确定性约束
- `INV-ARCH-*`：存量架构红线 / 线程并发模型 / 模块单向依赖边界
- `INV-PERF-*`：硬性延迟 / 内存 / 吞吐 / 配额上限
- `INV-DATA-*`：持久化 Schema / 外部协议向后兼容红线

---

## Active & Historical Invariants（按时间顺序只增不减）

<!-- 使用时请替换下方 3 条示例为项目真实硬约束，并同步修正 Frontmatter counters -->
```yaml
- id: "INV-ALG-001"
  status: "ACTIVE"                      # ACTIVE | SUPERSEDED
  introduced_at: "STAGE-00-INIT"        # STAGE-00-INIT | STAGE-01-BASELINE | STAGE-02-SDD | STAGE-03-TEST | STAGE-04-DEV
  source_ref: "01_Raw_Algorithm.md#L42"
  scope: "<受约束的模块 / 算法阶段 / 接口>"
  statement: "<单一、可证伪的硬性命题，MUST 使用 MUST / MUST NOT 与精确数值或数学关系>"
  falsification_test: "<如何在检视或自动化测试中证伪该命题是否被破坏>"
  rationale_ref: "<1~2 句根因，附代码符号或历史事故/公式出处>"
  violation_action: "HALT_AND_ESCALATE"
  supersedes: null
  superseded_by: null
  approved_by: "<OWNER_NAME_AND_DATE>"

- id: "INV-ARCH-001"
  status: "ACTIVE"
  introduced_at: "STAGE-00-INIT"
  source_ref: "src/core/runtime.py::EventLoop (L88-L115)"
  scope: "<受约束的存量架构红线范围>"
  statement: "热路径处理函数 MUST NOT 执行任何阻塞 I/O 或获取跨进程文件锁。"
  falsification_test: "AST/静态扫描禁止在 hotpath 模块调用 sync IO；压测下主事件循环单 tick 延迟 p99 <= 2ms。"
  rationale_ref: "存量调度器为单线程协作式事件循环，阻塞将导致心跳超时雪崩。"
  violation_action: "HALT_AND_ESCALATE"
  supersedes: null
  superseded_by: null
  approved_by: "<OWNER_NAME_AND_DATE>"

- id: "INV-PERF-001"
  status: "ACTIVE"
  introduced_at: "STAGE-00-INIT"
  source_ref: "SLA-Contract-v2"
  scope: "<受约束的资源/性能指标边界>"
  statement: "单请求工作集增量内存 MUST NOT 超过 64 MiB。"
  falsification_test: "在最大 batch 夹具下运行内存剖析断言 peak_delta_bytes <= 67108864。"
  rationale_ref: "容器硬限制为 512 MiB 且并发槽位固定为 6。"
  violation_action: "HALT_AND_ESCALATE"
  supersedes: null
  superseded_by: null
  approved_by: "<OWNER_NAME_AND_DATE>"
```
