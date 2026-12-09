# 简历素材：广播网关 & CIPE 编排器（BCGW Orchestrator）

> 本文只保留三条核心主线：**实时指标链路**、**会话生命周期与远程一致性**、**网元状态机与自愈**。
> 三条分别对应「高并发 / 分布式一致性 / 复杂状态建模」，互为补充且不重叠。

---

## 一、项目简介（简历抬头）

```text
广播网关 & CIPE 编排器（BCGW Orchestrator）          Java 21 · Spring Boot 4 · gRPC · MySQL · Cassandra
```

> 面向 5G 广播网元（gateway、CIPE、UPF）的编排管理平台，提供配置管理、会话调度、软件版本升级与网元生命周期运维。后端为 27 模块 Maven 工程（约 280 个 Java 源文件），北向以 gRPC 承载网元启动配置拉取与状态上报，南向以 REST 向网元下发会话/服务/升级指令，前端通过 SSE 实时订阅指标；MySQL 存配置与会话，Cassandra 存性能与拓扑数据。

**这 5 行交代了**：业务域、代码规模、模块数、四个方向的通信机制、双库分工。已强于多数简历的"项目描述"。

---

## 二、核心 Bullet

### 2.1 实时指标链路（并发 / 实时推送）

**简历原文**

> 构建网元指标实时链路（gRPC 上报 → 内存聚合 → SSE 推送）：网元按「会话」维度高频上报，前端需按「MCH 信道」维度展示，实现按秒分桶的速率归并——同一秒内以 `DoubleAdder` 无锁累加，换秒时整体替换桶引用，锁仅作用于切换瞬间；订阅侧以 topic 粒度扇出多客户端，按 topic 串行写避免 `SseEmitter` 并发错乱，配 15s 心跳保活与连接回调清理，并对速率类强时效指标关闭重连回放。

**背后的技术事实（仅供自证，不要写进简历）**

| 实现点 | 代码位置 |
|---|---|
| 按秒分桶 + `DoubleAdder` + 换秒切引用 | `MchRateAggregator`（`AtomicLong currentSecond` + `volatile ConcurrentHashMap` + `synchronized rotateBucket`） |
| 指标换算与空值过滤 | `GrpcImpl.pushPerfDataList`（`volume * 8 / duration` 转 bps） |
| SSE 多客户端扇出 | `EmitterManager`（`topicLocks` 按 topic 串行、`shouldReplayLastPayload` 区分强时效） |
| 连接生命周期 | `emitter.onCompletion / onTimeout / onError` 三个回调均做移除，防泄漏 |

**会被追问**

1. **为什么用 `DoubleAdder` 而不是 `AtomicLong`？**
   → 高争用下 `DoubleAdder` 用 cell 分散热点，吞吐更好；代价是 `sum()` 非强一致，但对速率曲线展示可接受。
2. **换桶瞬间的竞态怎么处理？**
   → 锁只保护切换；写侧可能落到新桶，产生少量归属误差，对秒级曲线可容忍。
3. **慢客户端会不会阻塞？**
   → **会**。当前是同步 `send`，没有背压或丢弃策略。主动说出这一点，比被问出来强。

**风险提示**：不要写"自研 SSE 框架"或"高并发场景下支撑海量连接"——没有压测数据支撑。

> 完整的实现拆解（含时序图、算法细节、已知缺陷）见文末「附录 A：2.1 实现详解」。

---

### 2.2 会话生命周期与远程一致性（分布式一致性）

**简历原文**

> 负责会话全生命周期（新建/编辑/启停/批量删除）。编辑运行中会话需串行执行「旧会话置停 → 下发删除 → 落库 → 下发新会话 → 提交」多步流程，在自研 DAO 的显式事务上手工保证回滚；针对本地事务与远程 HTTP 调用无法原子化的问题，沉淀出「仅下发不校验」与「先下发、再按结果回写状态」两条补偿路径，覆盖网元侧已执行而本地事务回滚的不一致场景。

**背后的技术事实**

| 实现点 | 代码位置 |
|---|---|
| 运行中会话的编辑分支 | `SessionConfigService.updateSessionConfig`（按 `state` 分支） |
| 手工事务 | `MysqlTransaction` 的 `commitTransaction / rollback`（非 Spring `@Transactional`） |
| 补偿路径 | `deleteSessionDownstreamOnly`（只下发不校验）、`createSessionAndUpdateDbByResult`（先下发再按结果改库） |
| 带宽准入 | 会话带宽之和 ≤ 所属 MCH 的 `dataRate`，切换 MCH 与修改带宽两条路径分别校验 |

**会被追问**

1. **commit 失败但远程已经成功了怎么办？**
   → 现有补偿覆盖大部分，但仍存在窗口；根本解法是**本地消息表 + 定时对账**，或改为 outbox 模式（先落意图、再由独立 worker 执行下发）。
2. **为什么不用 Spring 声明式事务？**
   → 自研 DAO 层不托管在 Spring 事务管理器下，且流程中夹带远程调用，声明式事务边界无法覆盖。
3. **批量删除失败如何处理？**
   → 逐条事务，失败即中断并抛出；已删除的不会回滚，属于已知限制。

**加分动作**：可以提到代码里 `deleteSession` 上方的 `//todo: 当前接口实现与 API 定义不同`——说明你读得懂历史包袱。

> 一致性问题的根治方案（Outbox + 定时对账）见文末「附录 B」。

---

### 2.3 网元状态机与自愈（复杂状态建模 / 高可用）

**简历原文**

> 设计网元生命周期状态机（STOPPED/RUNNING/STARTING/STOPPING/RESTARTING/INCONSISTENT），其中 gateway 对外暴露的是 gateway 与 UPF 的复合状态，按重启 > 停止 > 启动 > 全部运行的优先级归并，运行起始时间取两者较晚值；网元掉线时自动将运行中的 service/session 置停并缓存 id 快照，待重新上线后延迟触发重建与状态对账，并针对重复上报的启动请求做防重调度。

**背后的技术事实**

| 实现点 | 代码位置 |
|---|---|
| 六态定义 | `NfStatusService` 的 `STATUS_*` 常量 |
| 复合状态归并 | `buildGatewayCompositeStatus` / `resolveGatewayCompositeStatus` |
| 掉线置停与快照 | `afterNfStoped` → `getRunningSessionIds` + `cacheServiceAndSessionIds` |
| 上线重建与对账 | `afterNfStarted` → `recoverServiceAndSessionIdsWhenGatewayReady` |
| 防重调度 | `recoveryScheduled` / `startupReconciliationScheduled` 两个 `volatile` 标志位，`RECOVERY_DELAY_MS = 5000` |

**会被追问**

1. **为什么要 5 秒延迟？**
   → 网元上报"启动完成"时其内部服务未必就绪，延迟后重建可减少无效下发与误判。
2. **重复收到 startupConfig 怎么处理？**
   → 已处于 RUNNING 时走 `scheduleStartupReconciliation` 做对账重建，而非直接返回。
3. **INCONSISTENT 态怎么产生？**
   → gateway 与 UPF 状态组合不出确定结果时（一运行一停止），对外呈现为不一致，提示人工介入。

**关键词命中**：状态机、复合状态、故障自愈、幂等、对账。

---

## 三、能力映射表（对 JD 划勾用）

| Bullet | 命中的 JD 关键词 |
|---|---|
| 2.1 实时指标链路 | 高并发、无锁数据结构、实时推送、连接管理、React 状态管理（Context + `useSyncExternalStore`）、性能意识 |
| 2.2 会话生命周期 | 分布式事务、最终一致性、事务边界、资源准入、异常补偿 |
| 2.3 网元状态机 | 高可用、故障自愈、状态一致性、幂等设计、对账 |

---

## 四、可直接粘贴的最终版

```text
广播网关 & CIPE 编排器（BCGW Orchestrator）                Java 21 / Spring Boot 4 / gRPC / MySQL / Cassandra

面向 5G 广播网元（gateway、CIPE、UPF）的编排管理平台，提供配置管理、会话调度、软件升级与
网元生命周期运维。后端为 27 模块 Maven 工程，北向 gRPC 承载网元配置拉取与状态上报，南向
REST 下发控制指令，前端经 SSE 实时订阅指标。

· 构建网元指标实时链路（gRPC 上报 → 内存聚合 → SSE 推送）：网元按会话维度高频上报、前端按
  MCH 信道维度展示，实现按秒分桶的速率归并；同秒内 DoubleAdder 无锁累加，换秒时整体替换桶
  引用；SSE 以 topic 粒度扇出多客户端并串行写，配心跳保活与强时效指标禁止回放。
· 负责会话全生命周期；针对本地事务与远程下发无法原子化，落地「置停 → 下发删除 → 落库 →
  下发新建 → 提交」的串行流程与两条补偿路径，覆盖网元已执行而事务回滚的不一致场景。
· 设计网元状态机（含 gateway+UPF 复合状态归并、INCONSISTENT 态）；网元掉线时置停并缓存
  运行中 service/session，重新上线后延迟重建与对账，对重复启动上报做防重调度。
```

---

## 五、面试预判

| 会被问 | 作答要点 |
|---|---|
| 本地事务 + 远程调用怎么保证一致？ | 承认窗口 → 现有补偿 → 根治方案是本地消息表 / Outbox / 定时对账 |
| 聚合为什么不用 Flink 或时序库？ | 单机秒级聚合量小，内存桶最简；规模上去应换 TSDB |
| SSE 慢客户端怎么办？ | 目前无背压、会阻塞；方案是异步 send + 有界队列 + 丢弃旧值 |
| 为什么 37 处 `synchronized`？多实例怎么办？ | 承认单实例假设 → 唯一索引 / 乐观锁 / 分布式锁 |
| 项目里最大的坑？ | 讲"编辑运行中会话"的先停后建、回滚与补偿的演进过程 |

---

## 六、需要补的数据（数字必须能撑住，不编造）

```text
[ ] 网元/实例数量：___ 个（gateway / cipe / upf）
[ ] 并发会话峰值：___ 路
[ ] 指标上报频率：___ 次/秒
[ ] 单次全量配置体大小：___ KB
[ ] 配置下发成功率 / 失败率：___
[ ] 支撑业务规模：___ 小区 / ___ 用户
[ ] 团队规模与个人承担比例：___ 人，负责 ___ 个模块
[ ] 个人主导的模块清单：___（决定上面三条用哪几条、怎么写）
```

> 没有数字就写**约束**，效果等价：如"涉及 3 类网元、单次下发链路跨 2 个系统"。

---

## 七、可选改造项（把短板变成第二段经历）

| 问题 | 改造成本 | 改完可写 |
|---|---|---|
| 测试几乎为零（`SessionTest` 为空，`@SpringBootTest` 被注释） | 3～5 天 | 为会话状态机补单测，用 Testcontainers 为 DAO 层建立集成测试基线 |
| 单实例假设（37 处 `synchronized`、静态 `ReentrantLock`） | 3 天（方案设计） | 识别编排器单实例约束，设计基于唯一索引 + 乐观锁的横向扩容方案 |
| 无监控指标 | 2 天 | 接入 Micrometer，暴露会话数 / 下发失败率 / P99 |
| 敏感信息泄露（FTP 密码明文、调试日志打印密码） | 半天 | 修复明文凭据与调试日志泄露 |

**优先做第一、第二项**：前者补工程素养，后者展架构判断力，且与已有领域知识咬合。

---

## 八、附录 A：2.1 实时指标链路实现详解

> ⚠️ **本附录仅供面试准备，请勿粘贴进简历正文。**
> 其中「已知缺陷」与「如何修复」描述的是**建议的改进方向**，不代表线上已实现的代码。
> 简历正文（第二节、第四节）只写实际交付的内容；本附录用于回答"你会怎么改进"这类追问。

> 用于面试前复习。按代码真实执行顺序拆成四段，每段对应到具体类。

### 8.0 全景

```mermaid
sequenceDiagram
    participant NE as 网元(gateway)
    participant G as GrpcImpl
    participant A as MchRateAggregator
    participant E as EmitterManager
    participant F as 前端(EventSource)

    NE->>G: pushPerfDataList(PerfData...)
    G->>A: add(endTime, mchId, rate)
    alt 检测到跨秒
        A-->>G: RotatedResult(上一秒聚合)
        G->>E: sendMessage(MCH_DATARATE_LIST)
        E->>F: SSE message
    end
    G->>E: sendMessage(SESSION_DATARATE_LIST)
    E->>F: SSE message
    G-->>NE: Empty（结束本次 RPC）
```

一句话概括：**网元按周期把「每个会话的流量」推到编排器，编排器换算成速率、按 MCH 归并成「每条广播信道每秒的速率」，再通过 SSE 广播给页面上所有订阅者。**

关键点：网元上报的维度是 **session（会话）**，前端要看的维度是 **MCH（广播信道）**。一个 MCH 下挂多个会话，中间必须有一次「按 key 归并求和」——这就是 `MchRateAggregator` 存在的理由。

---

### 8.1 第一段：入口——谁在推、推什么

`GrpcImpl` 用 `@GrpcService` 注册在 **9090** 端口，继承 protobuf 生成的 `OrchCmdGrpc.OrchCmdImplBase`。

**方向很重要**：这里编排器是 **gRPC Server**，网元是 Client。网元按自己的节奏**主动推**，编排器被动接收。所有方法都是 **unary RPC**（一问一答），不是长连接流——每推一次，`onNext(Empty)` + `onCompleted()` 结束。

指标相关有两个入口：

| 方法 | 频率 | 内容 |
|---|---|---|
| `systemMetrics` | 低（秒~十秒级） | CPU / 内存 / 磁盘 / 温度 + 各网口链路状态 |
| `pushPerfDataList` | 高 | 每个会话的流量体积、n3/n6 汇总流量 |

`systemMetrics` 内部有一个小分岔：若报文里**只有** `interfaceStatusList`、其余数值字段全为 0 且未带时钟同步标志（`isInterfaceOnlySystemMetrics`），则只下发端口状态、跳过系统健康计算——兼容「网元只想报链路状态」的场景。

系统健康部分走 `SystemHealthCache.addAndGet()`：给每个指标（cpu / memory / disk / temperature）维护一条 **最多 30 个点的历史队列**，每次推送把**整段历史副本**一起发出，而不是只发当前值。前端因此拿到的是自带 30 点窗口的曲线，无需自己攒。

---

### 8.2 第二段：清洗与换算（`pushPerfDataList` 内部）

```mermaid
sequenceDiagram
    participant G as GrpcImpl
    participant S as SessionCache
    participant A as MchRateAggregator
    Note over G: 接自主图：逐个 PerfData 处理
    G->>G: 过滤空 measValue，计算 durationSec（≤0 兜底为 1）
    G->>G: rate = volumeBytes × 8 ÷ durationSec
    alt reportType = 1（n3/n6 汇总流量）
        Note over G: 累积到总量变量，循环结束后单独下发<br/>不参与会话维度聚合
    else 普通会话上报
        G->>S: getMchIdBySessionId(ueId)
        S-->>G: mchId 或 null
        opt mchId 存在
            G->>A: add(endTime, mchId, rate)
        end
    end
```

逐条说明：

1. **空列表直接返回**，不产生任何 SSE。
2. **`reportType == 1` 是特例**：其 `measurementCategoryList` 是 `"n3"` / `"n6"` 这类分类名，`measValueList` 是总量。代码按下标对齐两个列表遍历找 n3/n6，存进局部变量后 `continue`，跳过后续所有会话逻辑；循环结束后单独发一条 `TOTAL_DATARATE_LIST`。
3. **`measValueListCount == 0` 的记录直接丢弃**——过滤无性能数据的空记录，避免下发无意义的 0 值把曲线打歪。
4. **`ueId` 在此即 sessionId**。这是系统内的隐含约定：广播会话的 UE 标识与会话 ID 是同一个值。
5. **单位换算 `rate = volumeBytes × 8 / durationSec`**，得 bps。`durationSec = endTime - startTime`，若 `<= 0` 则告警并**兜底为 1**——防除零，也防负速率。
6. **组装 `SessionMetric(id=ueId, value=rate)`** 入列表，稍后统一发 `SESSION_DATARATE_LIST`。
7. **查 `SessionCache` 拿该会话所属 mchId**，拿不到（会话刚删、缓存未刷新）则只发会话维度、不进 MCH 聚合。

**`SessionCache` 为什么存在**：PerfData 里**没有** mchId。它是一张 `sessionId → mchId` 的内存映射，靠监听 `SessionCacheRefreshEvent`（会话增删改时发布）整体重载。构建时先装满一个 `HashMap`，再 `Collections.unmodifiableMap` **整体替换引用**——典型的写时复制，读路径无锁。

---

### 8.3 第三段：分桶聚合（`MchRateAggregator`）——算法核心

#### 问题

网元每秒推一批「某会话在这一秒的平均速率」。要产出的是「**每个 MCH 在这一秒的总速率**」，且**每秒只发一次**（不能每条上报都发，否则前端每秒收几十上百次更新）。

#### 结构：一个可原子替换的桶

```java
private final AtomicLong currentSecond = new AtomicLong(-1);
private volatile ConcurrentHashMap<String, DoubleAdder> currentBucket = new ConcurrentHashMap<>();
```

- `currentSecond`：当前桶属于哪一秒
- `currentBucket`：`mchId → 累加器`，同一秒内所有会话速率往里加

#### 执行逻辑

```java
public RotatedResult add(long epochSecond, String mchId, double rate) {
    RotatedResult rotated = null;
    long sec = currentSecond.get();
    if (sec != epochSecond) {
        rotated = rotateBucket(epochSecond);   // 跨秒了，先把上一秒收口
    }
    currentBucket.computeIfAbsent(mchId, k -> new DoubleAdder()).add(rate);
    return rotated;
}
```

**先切桶、再累加**——所以这条数据一定进新桶，不会被算进刚发出去的那一秒。

```java
private synchronized RotatedResult rotateBucket(long newSecond) {
    long oldSecond = currentSecond.get();
    if (oldSecond == newSecond) return null;   // 别的线程已经切过了

    Map<String, Double> oldAggregated = new HashMap<>();
    if (oldSecond >= 0) {
        currentBucket.forEach((mch, adder) -> oldAggregated.put(mch, adder.sum()));  // 旧桶快照
    }
    currentSecond.set(newSecond);
    currentBucket = new ConcurrentHashMap<>();  // 换新桶

    if (oldSecond < 0) return null;             // 首次初始化，不发
    return new RotatedResult(oldSecond, oldAggregated);
}
```

#### 四个设计要点（面试讲这四句）

**① 锁只在「跨秒」瞬间被竞争。**
同一秒内的所有 `add` 无锁：`ConcurrentHashMap.computeIfAbsent` + `DoubleAdder.add`。只有每秒第一次检测到 `sec != epochSecond` 时才进 `synchronized`。**吞吐不随上报频率线性劣化。**

**② 用 `DoubleAdder` 而非 `AtomicLong`。**
同一秒内多个会话可能并发写同一 mch 的累加器，`DoubleAdder` 用 cell 数组分散热点，高争用下吞吐显著优于 CAS 自旋。代价是 `sum()` 不保证绝对实时的值——但这里只在桶换下后读一次，无所谓。

**③ 双缓冲：换下的桶不会再被写。**
`currentBucket` 被整体替换成新对象，旧桶引用只留在 `rotateBucket` 的局部变量里。所以遍历旧桶做快照是**安全且无锁**的。

**④ 轮转是「数据驱动」，不是定时器驱动。**
没有额外定时线程每秒 flush。好处是零空转、延迟最低（下一秒第一条数据到就把上一秒发出去）；代价见下。

#### 已知缺陷（主动说，别被问出来）

| 缺陷 | 原因 | 后果 |
|---|---|---|
| **最后一次不 flush** | 轮转由"下一秒的数据"触发 | 流停止后最后一个桶永远不发 |
| **倒序轮转** | `rotateBucket` 只校验 `old == new`，**不校验单调递增** | 更旧 `endTime` 的数据迟到时，会把时钟倒拨并发出不完整的桶 |
| **迟到数据归属错** | 迟到的旧秒数据落进当前新桶 | 少量数值错位到下一秒 |
| **无持久化** | 纯内存 | 重启即丢，多实例各算各的 |

> 第二条最值得警惕：`add(100, ...)` 在 `currentSecond == 101` 时会进 `rotateBucket(100)`，把**尚未收集完的 101 桶**快照发出。修法很简单——`rotateBucket` 开头加 `if (newSecond <= oldSecond) return null;`。

---

### 8.4 第四段：SSE 扇出（`EmitterManager`）

```mermaid
sequenceDiagram
    participant F as 前端
    participant R as MchStatusResource
    participant E as EmitterManager
    participant G as GrpcImpl

    F->>R: GET /bcgw/rest/session/mch_status/allDatarateSse
    R->>E: createAndRegister(MCH_DATARATE_LIST)
    E-->>F: 事件 connected
    loop 每 15 秒
        E->>F: 事件 ping
    end
    G->>E: sendMessage(topic, payload)
    E->>E: 取该 topic 的锁，串行写
    E->>F: 事件 message
    Note over E: send 抛异常即移除该 emitter，清理死连接
```

#### 拓扑

6 个 topic，各自一个 GET 端点，`produces = "text/event-stream"`：

| topic | 端点 |
|---|---|
| `SYSTEM_HEALTH` | `/bcgw/rest/system/general_status/...` |
| `PORT_CONNECTION` | 同上 |
| `CLOCK_SYNC` | 同上 |
| `MCH_DATARATE_LIST` | `/bcgw/rest/session/mch_status/allDatarateSse` |
| `SESSION_DATARATE_LIST` | `/bcgw/rest/session/session_status/...` |
| `TOTAL_DATARATE_LIST` | `/bcgw/rest/system/nf_status/...` |

存储结构：

```java
Map<String, CopyOnWriteArrayList<SseEmitter>> emitters;          // topic -> 该 topic 下所有订阅者
Map<String, ReentrantLock>                    topicLocks;        // topic -> 一把锁
Map<String, SseResponse<?>>                   lastPayloadCache;  // 最近一次下发值，用于新连接补发
```

#### 五个控制点

**① 一把 topic 一把锁，而非一个 emitter 一把锁。**
`SseEmitter` 内部不是线程安全的，两个线程并发 `send` 会乱序甚至抛 `IllegalStateException`（内部状态机被踩）。按 topic 加锁牺牲一点并行度，换来**同一订阅者内的事件顺序正确**。

**② 心跳 15 秒，兼做死连接探测。**
单线程 `ScheduledExecutorService`（daemon），每 15s 给所有 emitter 发 `ping`。一是防中间 nginx 空闲超时断连，二是 `send` 失败即说明连接已死 → 顺手移除。

**③ 三个回调都把 emitter 摘掉。**
`onCompletion` / `onTimeout` / `onError` 全部调 `removeEmitter`。少任一个都会泄漏——`CopyOnWriteArrayList` 只增不减，最终每次广播都往死连接里写。

**④ 强时效 topic 禁止回放。**

```java
private boolean shouldReplayLastPayload(String topic) {
    return !SESSION_DATARATE_LIST.equals(topic)
        && !MCH_DATARATE_LIST.equals(topic)
        && !TOTAL_DATARATE_LIST.equals(topic);
}
```

新连接建立时若有 `lastPayloadCache` 会立刻补发一次，页面一打开就有数。但这只对**状态型**数据合理（端口通断、系统健康）；**速率型**数据回放会让用户看到"旧的当前值"（断流了页面还显示 800Mbps）。所以速率三类被排除在缓存之外。

细节很小，但说明设计者**区分过数据的时效语义**——面试讲这个点很加分。

**⑤ `CopyOnWriteArrayList` 的取舍。**
遍历（广播）远多于增删（连接建立/断开），写时复制正好匹配。缺点是每次连接变更都复制整个数组——订阅者在几十量级没问题，上千就该换了。

---

### 8.5 前端分发：一条 SSE 如何分给 N 个元素

> 注意：前端**两套 SSE 模式并存**，并非全站只有一条连接。

| 路径 | 连接数 | 使用位置 |
|---|---|---|
| `MetricSSEProvider` + `metricStore` | **1 条，扇出给 N 个元素** | 系统配置 → 会话列表（每行一个实时速率格子） |
| `useSSEv2` 直接调用 | 每组件一条 | 页脚总流量、Dashboard 会话列表、Monitor 图表 |

#### 一份连接的四个层次

```mermaid
sequenceDiagram
    participant S as 后端SSE端点
    participant P as MetricSSEProvider
    participant St as metricStore
    participant C as MetricCell(每行一个)

    C->>St: subscribe(id, cb)
    S-->>P: message {timestamp, dataList}
    P->>St: setMany(dataList, ts)
    St->>St: data.set(id, metric)
    St->>C: 只通知本次出现过的 id
    C->>St: getSnapshot(id)
    St-->>C: 该 id 的当前值
    Note over C: 数值没变的格子不重渲染
```

**① 连接层** —— `MetricSSEProvider.js`
`useEffect` 内 `new EventSource(url, { withCredentials })`，卸载时 `close()`。整个 provider 子树只建一条连接。

**② 存储层** —— `sseMetricStore.js`（约 60 行手写闭包 store，未引入 Redux / Zustand）

```js
const data = new Map();           // id -> metric
const listenersById = new Map();  // id -> Set<fn>
```

`setMany` 逐条写入，**只通知该 id 的订阅者**：

```js
for (const s of list ?? []) {
  data.set(s.id, { ts: timestamp, receivedAt, ...s });
  const set = listenersById.get(s.id);
  if (set) for (const fn of set) fn();     // 精准通知，不是全量广播
}
```

**③ 注入层** —— React Context + `useRef` + `useMemo`
`useRef` 保证 store 只创建一次，`useMemo` 稳定 context value，避免下游无谓重渲染。

**④ 消费层** —— `MetricCell.jsx`

```jsx
const metric = useSyncExternalStore(
  (cb) => store.subscribe(id, cb),   // 订阅
  () => store.getSnapshot(id)        // 快照
);
```

每行一个 `<MetricCell rowId={row.id} />`，外层再套 `React.memo`。

#### 为什么能「分给不同元素」

1. **后端批量下发**：一条 SSE 消息的 `dataList` 里含多个会话；
2. **store 按 id 拆解 + 精准通知**：`listenersById` 让每个元素只被自己的 key 唤醒；
3. **`useSyncExternalStore` 按引用比对**：快照返回该 id 的对象引用，引用没变就不重渲染。

效果：100 行会话 × 每秒一条消息，只重渲染数值真正变化的格子，而不是整张表。

#### TTL 清理

provider 内每秒跑 `store.evictExpired(5000)`，删掉 5 秒未更新的指标，**并同样通知订阅者**——会话停止后格子显示 `-`，而不是保留最后一次的"僵尸速率"。

#### 另一套：`useSSEv2` 的批处理技巧

不共享连接，解决的是另一个问题：**高频消息不能每条都 setState**。

```js
const metricsBufferRef = useRef({});   // 高频写这里，不触发渲染
// 收到消息只写 ref 并标记 dirty
// 每秒 flush 一次，才真正 setState
```

配套三个细节：`flushFirstMessage`（首条立即渲染，避免首屏空白一秒）、`staleAfterMs`（15s 无消息把状态切为 `stale`）、`pruneStaleMetrics`（过期剔除）。

#### 两套对比

| | Provider + store | useSSEv2 |
|---|---|---|
| 连接数 | 1（子树共享） | 每组件 1 |
| 分发方式 | 按 id 精准订阅 | 整体快照，组件自取 key |
| 渲染粒度 | 单元格级 | 组件级 |
| 适用 | 几十上百个细粒度元素 | 少数聚合展示（页脚、图表） |
| 代价 | 需手写 store，逻辑偏重 | 连接数随组件增长 |

#### 可改进点

页脚、Dashboard、Monitor 若也改走 Provider，全站 SSE 连接可从「1 + 若干」收敛到 1~2 条——浏览器同域并发连接数有限，HTTP/1.1 下尤其明显。

---

### 8.6 为什么这么设计（取舍表）

| 决策 | 替代方案 | 为什么选它 | 付出的代价 |
|---|---|---|---|
| 内存分桶聚合 | Flink / 时序库 / Redis | 单机、秒级、量小，内存桶最简 | 无持久化、不跨实例、重启丢数 |
| 数据驱动轮转 | 定时器每秒 flush | 无空转线程，延迟最低 | 流停了最后一批不发 |
| `DoubleAdder` | `AtomicLong` / 加锁 | 高争用下吞吐更好 | `sum()` 非强一致 |
| topic 级锁 | emitter 级锁 / 无锁 | 保证单连接内事件有序 | 不同连接间不必要串行 |
| 同步 `send` | 异步 + 有界队列 | 实现简单 | **慢客户端阻塞整个 topic** |
| 全量回放 + 白名单 | 不回放 / 全回放 | 页面秒开，又不展示过期速率 | 白名单需人工维护 |

---

### 8.7 必须记住的数（被追问时的锚点）

- gRPC 端口 **9090**，REST 端口 **9000**
- 分桶粒度：**按秒**（以 `endTime` 的 epoch 秒为 key）
- 心跳间隔：**15 秒**
- 系统健康历史窗口：**30 个点**
- 速率换算：**bps = volumeBytes × 8 ÷ durationSec**
- 订阅者容器：**topic → CopyOnWriteArrayList**
- topic 总数：**6 个**

---

### 8.8 三分钟口述版

> 网元通过 gRPC 每秒把每个会话的流量推给编排器。编排器拿到后先换算成 bps，然后分两个维度：会话维度直接攒成列表发出去；MCH 维度需要聚合——因为一个广播信道下挂着多个会话，前端要看的是信道总速率。
>
> 聚合用的是按秒分桶的累加器：当前桶是 `mchId → DoubleAdder`，同一秒内所有会话速率无锁累加，用 `DoubleAdder` 是为了在高争用下分散热点。每秒第一次检测到秒数变化，就进一次同步块，把旧桶快照下来、整体换一个新桶，再通过 SSE 发出。所以锁只在跨秒那一瞬间被竞争，同一秒内写入完全无锁。
>
> 下发侧是按 topic 分组的 SSE。每个 topic 下挂一个 `CopyOnWriteArrayList` 的订阅者列表，因为广播远多于连接增删。`SseEmitter` 有并发写问题，所以每个 topic 配一把锁串行化写。另外每 15 秒发一次心跳，既防代理超时，也用来探测死连接。最后，速率类数据禁掉了重连回放——不然断流了页面还显示旧速率，会误导人。

---

### 8.9 可能被连环追问的 9 个问题

| # | 问题 | 参考答案要点 |
|---|---|---|
| 1 | 为什么不在网元侧先按 MCH 聚合？ | 网元只知道自己的会话，MCH 与会话的归属关系（含带宽准入）由编排器的配置库维护；且编排器要能跨网元统一口径 |
| 2 | 每秒只发一次，那前端想更细粒度怎么办？ | 当前粒度由上报周期决定，编排器只能降频不能提频；要更细需网元提高上报频率并改桶粒度 |
| 3 | `DoubleAdder` 的 `sum()` 能拿到准确值吗？ | 不保证；但只在桶换下后读一次，写入已停止，实际是收敛的 |
| 4 | 如果某一秒完全没有上报？ | 不会产生该秒的 SSE，前端曲线出现断点（比补 0 更真实） |
| 5 | 多实例部署会怎样？ | 每个实例独立分桶，客户端连到哪个实例就看到哪个实例的数据，且配置/会话缓存也各自为政——当前系统是单实例设计 |
| 6 | 慢客户端会不会把别人拖死？ | 会。同 topic 共享一把锁且同步 `send`，一个 TCP 缓冲区满的客户端会阻塞整条广播。改法是每 emitter 一个有界队列 + 丢弃最旧 |
| 7 | 为什么不用 WebSocket？ | 指标是单向广播，SSE 基于 HTTP、天然支持断线重连（`EventSource` 自动重连），实现与运维成本都更低 |
| 8 | 重启后曲线会怎样？ | `SystemHealthCache` 的 30 点窗口与 `lastPayloadCache` 都丢，曲线从空开始；速率类本就不回放 |
| 9 | 前端为什么用 `useSyncExternalStore` 而不是 `useState` + Context？ | 它是 React 18 专为外部 store 设计的 API，能在并发渲染下避免撕裂（tearing）；普通 state 可能读到不一致的快照 |

---

## 九、附录 B：会话下发的一致性改造（对应 2.2）

> ⚠️ 本附录仅供面试准备，描述的是**建议的改造方案**，不代表线上已实现的代码。
> 用于回答「本地事务与远程下发怎么保证一致」「commit 失败但远程成功了怎么办」这类追问。

### 9.1 问题：两种不一致

| 失败模式 | 现象 | 现有代码能否覆盖 |
|---|---|---|
| **A. 本地成功，远程失败** | 库里 state=1，网关无此会话（幽灵会话） | ✅ 抛异常回滚可覆盖 |
| **B. 远程成功，本地失败** | 网关有会话，库里已回滚（孤儿会话） | ❌ 覆盖不了 |

第二种是死结：**本地事务能回滚，HTTP 请求回滚不了**。代码里 `deleteSessionDownstreamOnly`、`createSessionAndUpdateDbByResult` 两个补偿方法，就是在给这个死结打补丁。

### 9.2 核心思路

> 不要把「两个系统的写」当成一个原子动作，而是拆成三步：**先可靠地记录意图 → 再可靠地执行意图 → 最后校验结果**。

原子性只保留在单个数据库内部（业务变更 + 意图记录），这是 MySQL 能保证的；跨系统那一段，用「至少一次投递 + 幂等消费 + 最终对账」去逼近一致。

**最关键的一步：把远程调用从「事务内」挪到「事务后」。**

- 现状：改库 → 调远程 → 失败回滚。只要远程已经执行，回滚就是个谎言。
- 改造：改库并记下要做的事 → 提交 → 之后再做。回滚发生时根本没有远程调用。

### 9.3 第一步：本地消息表（Outbox）

```mermaid
sequenceDiagram
    participant U as 前端
    participant S as SessionConfigService
    participant DB as MySQL
    participant R as OutboxRelay
    participant G as 网关

    U->>S: 启动会话
    S->>DB: 同一事务：改 state + 写 outbox
    S->>DB: COMMIT
    S-->>U: 202 已受理
    R->>DB: 扫 PENDING
    R->>G: createSession
    alt 成功
        R->>DB: status=SENT
    else 失败或超时
        R->>DB: 重试计数 + 退避
    end
```

**关键点**：业务变更与「待下发指令」在**同一个事务**里，所以不会出现「状态改了但指令没记」，也不会「指令记了但状态没改」。事务提交 = 意图落盘，进程此刻崩溃也不丢，重启后 relay 继续扫。

这消掉了失败模式 B：远程调用发生在 commit 之后，本地已经不会再回滚。

```sql
CREATE TABLE session_outbox (
  id            BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id    BIGINT      NOT NULL,
  op            VARCHAR(16) NOT NULL,   -- CREATE / DELETE
  payload       JSON        NOT NULL,   -- 下发用的 SessionDto 快照
  status        VARCHAR(16) NOT NULL,   -- PENDING / SENT / FAILED
  retry_count   INT         DEFAULT 0,
  next_retry_at DATETIME    NULL,
  created_at    DATETIME    DEFAULT NOW()
);
```

### 9.4 第二步：Relay 投递

后台线程扫 `status='PENDING' AND next_retry_at <= NOW()`，执行远程调用，成功置 `SENT`，失败递增重试并指数退避，超阈值置 `FAILED` 转人工/告警。

**注意它给的是「至少一次」，不是「恰好一次」。** 所以下一步是硬前提。

### 9.5 第三步：远程接口必须幂等

超时是最麻烦的情况：请求发出去了，对方到底做没做？**你不知道。** relay 会重试，网关可能收到两次 `createSession(sessionId=4)`。

所以：

- 网关侧 `createSession` 要按 `sessionId` 做 **upsert**（存在则更新，不存在则创建）
- `deleteSession` 天然幂等（删不存在的返回成功即可）

**没有幂等，Outbox 就不能用。** 这是最容易被忽略的前置条件。

### 9.6 第四步：定时对账

Outbox 只保证「我的意图被执行过」，不保证「两边状态最终一致」。残余偏差来源：远程超时后重试成功但状态没更新、网关重启丢内部状态、有人手工改配置、`FAILED` 记录长期未处理。

```mermaid
sequenceDiagram
    participant J as 对账任务
    participant DB as MySQL
    participant G as 网关

    J->>DB: 读本地 state=1 的会话
    J->>G: 查询网关侧会话列表
    alt 网关有、本地无（孤儿）
        J->>G: deleteSession 收敛到本地
    else 本地有、网关无（缺失）
        J->>DB: 重新入队 outbox
    end
    Note over J: 差异写入审计表，避免反复打架
```

两条纪律：**幂等**（跑一百遍结果一样）、**留审计**（每次修正都记一笔，否则两边改来改去没人说得清为什么）。

### 9.7 各组件分工

| 失败模式 | Outbox | Relay | 幂等 | 对账 |
|---|---|---|---|---|
| 改库成功、崩溃前没下发 | ✅ | ✅ | | |
| 下发失败（网关 500） | ✅ | ✅ 重试 | | |
| 下发超时、结果未知 | ✅ | ✅ 重试 | ✅ 防重复 | ✅ 兜底 |
| 远程成功但本地 commit 失败 | ✅ 不可能发生 | | | |
| 网关重启丢状态 | | | | ✅ |
| 被人手工改乱 | | | | ✅ |

**Outbox 管「推得可靠」，对账管「最终对得上」。** 前者主动可靠，后者被动纠偏，缺一不可。

### 9.8 落到本项目

其实**雏形已经有了**：`NfStatusService.afterNfStoped` 会把运行中的 session/service id 写进 `general_cache` 表，网元重启回来后 `recoverServiceAndSessionIdsWhenGatewayReady` 再重放一遍，用的就是 `createSessionAndUpdateDbByResult`。

> 这就是「持久化意图 + 事后重放」，只不过触发条件只有**网元启动**这一种事件，覆盖不了「下发失败 / 超时 / 进程崩溃」。

最小改动清单：

1. 加 `session_outbox` 表（走现有 Flyway migration）
2. 把三处 `downstreamClient.xxx()` 调用从 service 层挪到 relay
3. `updateSessionConfig` 的事务只负责改状态 + 写 outbox，立即返回 202
4. 加 relay 线程（可复用现有 `ScheduledExecutorService` 风格）
5. 加对账任务（30～60 秒一次）
6. `session_config.state` 增加 `2 = STARTING` 瞬时态，靠**已有的 SSE** 把状态流转推给前端

第 6 条是关键：改造后用户点「启动」不会立即成功，必须靠推送告诉他结果——而这套 SSE 基础设施项目里现成就有。

### 9.9 代价

1. **交互模型变了**：从「同步下发、失败即报错」变成「受理（202）+ 异步推进」，前端要接入状态推送。
2. **幂等改造需网关侧配合**：如果网关是别的团队维护且不肯改，就得换方案（例如让网关提供「查询是否存在」接口，再用 CAS 语义）。
3. **运维复杂度上升**：多了 outbox 积压监控、重试告警、对账差异报表。

### 9.10 什么时候不该用

- **要求强一致**（如扣款）：Outbox + 对账给的是最终一致，窗口期内会不一致。
- **远程无法幂等且改不动**：那「至少一次」投递就是灾难。
- **两个系统能共享数据库**：直接本地事务即可，别过度设计。

对会话下发这种场景——**秒级最终一致可接受、重复执行可幂等、失败可重试**——Outbox + 对账是性价比最高的方案。

### 9.11 面试版回答

> 本地事务和远程调用没法原子化，失败有两种：本地成了远程没成、远程成了本地回滚。后一种是死结，因为 HTTP 回滚不了。
>
> 解法是把远程调用从事务内挪到事务后：业务变更和「待下发指令」写在同一个本地事务里，提交即意图落盘；再用一个 relay 线程扫表投递，失败重试；远程接口必须幂等，因为投递是至少一次；最后加定时对账，拉远程真实状态和本地比对，双向收敛。
>
> 一句话概括：原子性只保留在单库内，跨系统那段降级成「可靠消息 + 幂等消费 + 最终对账」。
