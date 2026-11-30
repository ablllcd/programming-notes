# Prometheus 入门：核心概念、逻辑与用法

> 目标：先建立整体框架，知道它是什么、数据怎么流动、日常怎么用。TSDB 内部实现、高可用部署、remote write 调优等细节这里先不展开。

## 一句话理解

Prometheus 是一个**开源的监控与告警系统**：它周期性地去被监控目标上"拉"指标数据，存成时序数据库（TSDB），再用 PromQL 查询、画图、触发告警。

由 SoundCloud 开源，现为 CNCF 毕业项目，是云原生监控的事实标准。

它只管**指标（metrics）**，不管日志和链路追踪（日志用 Loki，链路用 Tempo，属于同一生态但独立组件）。

## 核心概念

### 指标（Metric）与时序（Time Series）

Prometheus 里的数据单位叫**样本（sample）**：

```
时间戳 + 指标名 + 一组标签 + 数值
```

举例，一行指标文本这样拆：

```
http_requests_total{job="api", status="200"}   1027   @ 10:00:00
└──────┬──────────┘ └────────┬────────┘        └─┬─┘
    指标名              标签（键值对）          样本值
```
* `http_requests_total` 是**指标名**：说明"这是什么数据"（HTTP 请求总数）。
* `job="api", status="200"` 是**标签**：说明"是哪一份数据"（哪个服务、哪个状态码）。
* 二者合起来才唯一确定一条**时序**，缺一不可。

同一条时序按时间排列，就是时间序列。下面三行是**同一条时序的三个样本**，不是三条数据：

```
http_requests_total{job="api", status="200"}  1027  @ 10:00:00
http_requests_total{job="api", status="200"}  1103  @ 10:00:15
http_requests_total{job="api", status="200"}  1180  @ 10:00:30
```

因为这是 Counter（只增不减），数值一路往上走；15 秒涨了 76，所以 QPS ≈ 76/15 ≈ 5.1，这正是 `rate()` 做的事。

关键点：**指标名相同、标签组合不同，就是不同的时序**。例如下面三条是完全独立的数据，各自累积：

```
http_requests_total{job="api", status="200"}  1027
http_requests_total{job="api", status="500"}    12
http_requests_total{job="web", status="200"}    88
```

所以查询 `http_requests_total` 不写标签时，返回的是**一堆时序的集合**。这既是 Prometheus 的强大之处，也是"基数爆炸"的根源。

### 标签（Label）

标签是键值对，用来区分同一指标的维度，例如 `method`、`status`、`instance`、`job`。

```promql
http_requests_total{job="api", method="GET", status="500"}
```

注意：

* 指标名 + 标签共同唯一确定一条时序，**不要用标签存会无限增长的值**（用户 ID、请求 ID、URL 全路径）。
* 标签一旦写进数据就不可修改，改标签等于换了一条新时序，历史数据对不上。

### 四种指标类型

| 类型 | 含义 | 典型例子 | 注意事项 |
| --- | --- | --- | --- |
| Counter | 只增不减的累计值 | 请求总数、错误总数、发送字节数 | 查询时用 `rate()`/`increase()`，不能直接比较绝对值 |
| Gauge | 可升可降的瞬时值 | 内存占用、温度、在线连接数 | 直接看数值、做算术 |
| Histogram | 按桶（bucket）统计分布 | 请求耗时分布 | 服务端分桶，可聚合；能用 `histogram_quantile()` 算分位数 |
| Summary | 客户端预先算好的分位数 | 请求耗时 P99 | 分位数**不可跨实例聚合**，一般优先用 Histogram |

**类型是语义，不是存储格式。** 四种类型在 TSDB 里都存成 `(时间戳, float64)` 的样本，底层没有区别；类型只决定"这个数值该怎么解读、该用哪个函数"。真正的差别在暴露出来的数据形态：

* **Counter / Gauge**：一个指标名，一条（组）时序，一个数值。
* **Histogram / Summary**：按命名约定展开成多条时序，下面是一个 Histogram 的原始输出：

```
# TYPE http_request_duration_seconds histogram
http_request_duration_seconds_bucket{le="0.1"} 100
http_request_duration_seconds_bucket{le="0.5"} 300
http_request_duration_seconds_bucket{le="+Inf"} 320
http_request_duration_seconds_sum 45.2
http_request_duration_seconds_count 320
```

每一行都是独立时序（`le` 是标签），`http_request_duration_seconds` 本身没有数值，只是这些序列的公共前缀。所以 N 个桶 = N+2 条序列，这也是 Histogram 会增加基数成本的原因。

关于"要不要先声明类型"：

* **埋点时**必须选——用 client library 创建 `Counter`/`Gauge`/`Histogram` 对象时类型就定了。
* **暴露文本时** `# TYPE` 行可省略，省略则视为 `untyped`；它只是元数据，不影响能否采集。
* **查询时** PromQL 基本不做类型校验，拿 `rate()` 去算 Gauge 不会报错，只会得到没有意义的结果。

另外，经典 Histogram 用多条序列表达分布；可选的**原生直方图（native histogram）**则把分布编码进一条序列的特殊样本里（2.40+ 实验特性），那时存储编码才真正不同。

命名习惯：Counter 以 `_total` 结尾；单位用基本单位（秒、字节），如 `request_duration_seconds`、`node_memory_MemAvailable_bytes`。

### Exporter 与 /metrics

#### Exporter是什么

**Exporter 是"指标翻译器"**：一个独立运行的小程序，把某个系统内部的运行状态读出来，翻译成 Prometheus 认识的文本指标，通过 HTTP 的 `/metrics` 暴露出去，等 Prometheus 来抓。

为什么需要它？因为 Prometheus 只懂一种协议：HTTP GET 到某个地址，拿到特定格式的文本。而 Linux、MySQL、Redis 根本不知道 Prometheus 是什么。于是中间需要一个适配层——

```
Linux 的 /proc/stat  ──┐
MySQL 的 SHOW STATUS ──┤  exporter（读取 + 翻译）
Redis 的 INFO        ──┘        │
                                 ▼
                    GET /metrics → 文本指标 → Prometheus
```

Exporter 只做三件事：**读目标状态、转成指标、暴露 HTTP 端点**。它不存储数据、不做聚合，也不决定采集频率（频率由 Prometheus 的 `scrape_interval` 控制）。

两类常见形态：

1. **独立 exporter 进程**（最常见）：一个 exporter 专门翻译一类目标，通常和 Prometheus 分开部署。
   * `node_exporter`：主机指标（CPU、内存、磁盘、网络，读 `/proc`、`/sys` 等）
   * `mysqld_exporter` / `redis_exporter`：连到数据库、缓存上取状态
   * `cadvisor`：容器指标
   * `blackbox_exporter`：主动探测（HTTP/TCP/ICMP），适合那些本身不会暴露指标的目标
   * 端口习惯：node_exporter 用 `9100`、mysqld_exporter 用 `9104`、blackbox_exporter 用 `9115`

2. **应用内埋点**：自己的服务引入官方 client library（Go/Java/Python...），在代码里定义 Counter/Gauge 等指标，库会自动把 `/metrics` 挂出来。此时不需要单独的进程，应用自己就充当了 exporter。另一种轻量做法是脚本把指标写成文本文件，交给 `node_exporter` 的 textfile collector 暴露。

#### /metrics 的文本格式

/metrics 返回的的内容必须是 *Prometheus exposition format*，文本暴露格式：

```
# HELP http_requests_total Total HTTP requests.
# TYPE http_requests_total counter
http_requests_total{method="GET",path="/api/users",status="200"} 1027
```

| 行类型 | 形式 | 是否必需 |
|--------|------|----------|
| 注释/元数据 | `# HELP <名字> <说明>`、`# TYPE <名字> <类型>` | 可选，但建议带上 |
| 注释 | `# 任意文字` | 可选，会被忽略 |
| 样本 | `<指标名>{<标签>="<值>", ...} <数值> [<毫秒时间戳>]` | 必需 |

自查办法：直接把 `/metrics` 的输出喂给 promtool 校验：

```bash
curl -s localhost:9100/metrics | promtool check metrics
```


**关于 exporter 的三个常见问题：**

* **谁提供？** 大多不在 Prometheus 主仓库里，而是同一组织下的独立项目（`prometheus`、`prometheus-community` 在 GitHub 上的仓库，如 node_exporter、blackbox_exporter、postgres_exporter）；也有厂商或社区维护的（Redis、Nginx、各类中间件，也有像 etcd、Envoy、Kubernetes 那样直接内建 `/metrics` 的）；自己的应用则用官方 client library 自己产出。
* **装 Prometheus 会自带吗？** 不会。`prometheus` 二进制和官方镜像里只有服务端、`promtool` 和它自己的指标。exporter 要单独装：下载二进制、跑 Docker 镜像、用发行版包（如 Debian/Ubuntu 的 `prometheus-node-exporter`），或在 Kubernetes 上用 `kube-prometheus-stack` 这类 Helm chart 一次装齐（含 node-exporter、kube-state-metrics、Alertmanager、Grafana）。
* **Prometheus 怎么知道有哪些 exporter？** 它不会自动发现。**必须把目标写进 `scrape_configs`**，或由服务发现动态给出（Kubernetes、Consul、`file_sd` 等）。exporter 和 Prometheus 之间没有注册机制，只有固定的端口约定。没写进配置的 exporter，即使正在运行也不会被采集。

## 核心逻辑：Pull 模型

Prometheus 默认采用 **拉（pull）** 模型，而不是等别人推数据过来：

1. Prometheus Server 按 `scrape_interval`（默认 1m，实际项目常用 15s）周期性地 HTTP GET 目标的 `/metrics`；
2. 解析返回的样本，加上 `job`、`instance` 等标签，写入本地 TSDB；
3. 查询时用 PromQL 从 TSDB 读取，告警规则也按 `evaluation_interval` 周期性执行。

拉模型的好处：目标是否存活一目了然（抓取失败就是 `up == 0`）、配置集中、不怕客户端把服务打挂。

它的短板是**短生命周期任务**（批处理 Job 跑完就没了），所以有 **Pushgateway**：任务主动 push 到 Pushgateway，Prometheus 再去拉 Pushgateway。仅用于这类场景，不要拿它当通用推送通道。

### 数据流全景

```
  被监控目标                        Prometheus Server
┌──────────────┐   HTTP GET    ┌────────────────────────┐
│ exporter/app │ ◄──────────── │ ① 抓取 scrape (pull)    │
│  /metrics    │               │ ② 存储 TSDB（本地磁盘）  │
└──────────────┘               │ ③ PromQL 查询 / 规则评估 │
                               └───────┬───────────┬────┘
                                       │           │
                               ┌───────▼───┐  ┌────▼──────────┐
                               │  Grafana  │  │  Alertmanager │──► 邮件/Slack/Webhook
                               │ (可视化)   │  │ (分组/抑制/静默)│
                               └───────────┘  └───────────────┘
```

各组件职责：

* **Prometheus Server**：抓取 + 存储 + 查询 + 按规则判断告警（只负责"触发"，不负责"通知"）。
* **Grafana**：只是查询 Prometheus 并画图，不存监控数据。
* **Alertmanager**：接收 Prometheus 发来的告警，做去重、分组、抑制、静默，再路由到通知渠道。
* **Pushgateway**：短任务指标的中转站，可选。

## 配置

Prometheus 只有一份主配置 `prometheus.yml`；告警规则写在单独文件里，由 `rule_files` 引用。Alertmanager 是独立进程，用自己的 `alertmanager.yml`，与 Prometheus 互不影响。

配置文件放哪没有硬性规定，由启动参数 `--config.file` 决定（默认 `prometheus.yml`，相对路径按进程工作目录解析）。官方 Docker 镜像放在 `/etc/prometheus/prometheus.yml`、数据目录 `/prometheus`；systemd 包放在 `/etc/prometheus/prometheus.yml`、数据目录 `/var/lib/prometheus/`。**路径建议写绝对路径**，否则换一种启动方式就可能"文件明明在，却加载不到"。

### 一份最小配置，逐块解释

`prometheus.yml`：

```yaml
# 全局默认值，单个 job 可以覆盖
global:
  scrape_interval: 15s        # 抓取间隔；不写默认 1m，实际常用 15s
  evaluation_interval: 15s    # 告警 / 记录规则的评估间隔

# 规则文件，支持 glob；相对路径按工作目录解析，建议绝对路径
rule_files:
  - "/etc/prometheus/alert.rules.yml"

# 告警发送目标：不配则告警只显示在 UI 里，不会真正通知
alerting:
  alertmanagers:
    - static_configs:
        - targets: ["alertmanager:9093"]

# 抓取任务：一个 job 对应一类目标
scrape_configs:
  - job_name: "prometheus"    # job 名会自动变成指标的 job 标签
    static_configs:
      - targets: ["localhost:9090"]   # 会去 GET http://localhost:9090/metrics

  - job_name: "node"
    static_configs:
      - targets: ["node-exporter:9100"]
```

几个注释里看不出来的点：

* `scrape_interval` 不写时默认 60 秒；`evaluation_interval` 同理。
* 默认抓 `http://<target>/metrics`；换路径用 `metrics_path`，换协议用 `scheme: https`。
* 要给一组目标统一加标签，写在 `static_configs` 条目里：`labels: {env: "prod"}`，标签会附加到样本上。
* Prometheus 自动给样本加 `job` 和 `instance` 两个标签：前者来自 `job_name`，后者来自 target 地址。
* 抓取失败不会让进程报错退出，只会让 `up{job=...,instance=...}` 变成 0。

### 启动参数

| 参数 | 默认值 | 作用 |
| --- | --- | --- |
| `--config.file` | `prometheus.yml` | 主配置路径 |
| `--storage.tsdb.path` | `data/` | 数据目录 |
| `--storage.tsdb.retention.time` | `15d` | 数据保留时长 |
| `--web.listen-address` | `:9090` | 监听地址 |

```bash
prometheus \
  --config.file=/etc/prometheus/prometheus.yml \
  --storage.tsdb.path=/var/lib/prometheus \
  --web.listen-address=:9090
```

### 快速跑起来（docker-compose）

把上面的配置和一份 `alert.rules.yml` 挂进容器：

```yaml
services:
  prometheus:
    image: prom/prometheus:latest   # 生产环境请固定版本号
    volumes:
      - ./prometheus.yml:/etc/prometheus/prometheus.yml
      - ./alert.rules.yml:/etc/prometheus/alert.rules.yml   # 文件要先存在，否则会被 Docker 建成目录
    ports:
      - "9090:9090"

  alertmanager:
    image: prom/alertmanager:latest   # 先用镜像自带默认配置，真实通知要换 alertmanager.yml
    ports:
      - "9093:9093"

  node-exporter:
    image: prom/node-exporter:latest
    ports:
      - "9100:9100"

  grafana:
    image: grafana/grafana:latest
    ports:
      - "3000:3000"
```

```bash
docker compose up -d
```

启动后：

* http://localhost:9090 —— Prometheus 自带 UI；`Status → Targets` 看抓取状态，`Graph` 里跑 PromQL。
* http://localhost:9093 —— Alertmanager UI，看收到哪些告警。
* http://localhost:9100/metrics —— 直接看 exporter 输出的原始指标。
* http://localhost:3000 —— Grafana，添加 Prometheus 数据源（URL 用 `http://prometheus:9090`），再导入 Node Exporter 面板（如 ID `1860`）。

### 改完怎么生效

* **抓取、规则配置**：`SIGHUP` 或 `curl -X POST http://localhost:9090/-/reload`（需启动时加 `--web.enable-lifecycle`），不用重启进程。
* **启动参数**：必须重启进程。
* **Alertmanager 配置**：它自己独立重载（`SIGHUP` 或 `/-/reload`），和 Prometheus 无关。
* 改之前先校验：

```bash
promtool check config /etc/prometheus/prometheus.yml
promtool check rules /etc/prometheus/alert.rules.yml
```

生产环境一般还会用 service discovery（`kubernetes_sd_configs`、`file_sd_configs`、Consul 等）代替手写 `static_configs`，这里先略过。

## PromQL 基础

PromQL 是 Prometheus 的查询语言，日常掌握下面这些就够用了。

**1. 选时序**

```promql
# 指标名
http_requests_total

# 标签精确匹配
http_requests_total{job="api", status="500"}

# 正则匹配（=~、!~）
http_requests_total{status=~"5.."}
```

**2. 范围向量与速率**

```promql
# 最近 5 分钟的所有原始样本（范围向量，一般只给函数用）
http_requests_total[5m]

# 每秒请求数：对 counter 求 rate
rate(http_requests_total[5m])

# 最近 5 分钟增量
increase(http_requests_total[5m])
```

⚠️ `rate()`/`increase()` 只能用于 Counter；直接在 Gauge 上用会得到错误结果。

**3. 聚合**

```promql
# 按接口分组求 QPS
sum by (path) (rate(http_requests_total[5m]))

# 5xx 占比
sum(rate(http_requests_total{status=~"5.."}[5m]))
  / sum(rate(http_requests_total[5m]))

# 按实例求内存使用率（Gauge 直接算）
100 * (1 - node_memory_MemAvailable_bytes / node_memory_MemTotal_bytes)
```

常用聚合符：`sum`、`avg`、`min`、`max`、`count`、`topk`；常用函数：`rate`、`irate`、`increase`、`histogram_quantile`、`absent`、`up`。

小技巧：`up == 0` 能立刻列出所有抓取失败的目标，是排查"数据为什么没了"的第一条查询。

**查询结果为空？** UI 显示 `Empty query result` 且没有红色报错，说明查询合法、只是没有时序匹配。按顺序排查：

1. **指标不存在**：`http_requests_total` 只是本文的示例，只有应用埋点或 exporter 暴露后才会出现在库里。先查 `up` 或 `node_cpu_seconds_total`，确认数据是通的。
2. **目标没抓到**：`Status → Targets` 看是否 DOWN，或查 `up == 0`。
3. **标签写错**：`=` 是精确匹配、`=~` 才是正则，大小写敏感。
4. **时间不对**：范围查询的时间段里，指标可能还没开始采集。

列出当前实际存在的指标名（也可以用 UI 输入框的自动补全）：

```promql
count by (__name__) ({__name__=~".+"})
```

或走接口：

```bash
curl -s 'http://localhost:9090/api/v1/label/__name__/values' | jq -r '.data[]' | head
```

### PromQL 是怎么执行的

严格说，**PromQL 不在 TSDB 内部执行**。TSDB 只做两件事：按标签找到序列（倒排索引）、按时间读出原始样本；而 `rate()`、聚合、向量匹配这些语义，都由 Prometheus 的查询引擎在内存里计算。

一次查询的路径大致是：

```
PromQL 文本
  → 解析成 AST，按时间点求值
  → 存储层 Querier：倒排索引找序列 → 读 chunk 解压样本
  → 引擎计算 rate / sum / 二元运算
  → 结果序列化成 JSON
```

几个直接后果：

* **计算全在 Prometheus 进程里**，所以大范围、高基数的查询会消耗 CPU 和内存，压力性质和"数据库慢查询"类似。
* **TSDB 不理解 PromQL**，它只提供样本；这也让同一套查询引擎可以被 Thanos、Mimir 复用，语义保持一致。
* 配置了 `remote_read` 时，查询会同时读本地 TSDB 和远端存储，再合并结果——此时数据来源就不止本地了。
* `query_range` 本质上是按 `step` 在多个时间点重复求值；即时选择器默认只回看最近 5 分钟（`--query.lookback-delta`）。

## 下游怎么使用这些数据

前面讲的都是数据"怎么进来"。反方向，下游要用数据，**唯一正规的入口是 Prometheus 的 HTTP API**——它本质上是一个"PromQL 查询服务"。

**不要去读 TSDB 目录里的文件**：那是内部存储格式，没有稳定文档、随版本变化，而且绕过了 PromQL，`rate()`、聚合、标签匹配这些逻辑都没法表达。官方也从不承诺文件格式兼容。

### 查询 API

| 端点 | 用途 |
| --- | --- |
| `GET/POST /api/v1/query` | 即时查询：某个时刻的值 |
| `GET/POST /api/v1/query_range` | 区间查询：一段时间内的序列（画图、算趋势） |
| `/api/v1/series`、`/api/v1/labels`、`/api/v1/label/<name>/values` | 元数据：有哪些序列、标签、取值 |
| `/api/v1/targets`、`/api/v1/rules`、`/api/v1/alerts` | 运行状态：目标、规则、告警 |
| `/api/v1/metadata` | 指标的类型、帮助信息 |

最小例子——查"当前 API 的 QPS"：

```bash
curl -sG 'http://localhost:9090/api/v1/query' \
  --data-urlencode 'query=sum(rate(http_requests_total{job="api"}[5m]))'
```

返回是 JSON：

```json
{
  "status": "success",
  "data": {
    "resultType": "vector",
    "result": [
      { "metric": {}, "value": [1732780000.123, "42.7"] }
    ]
  }
}
```

`resultType` 有 `vector`（即时）、`matrix`（区间）、`scalar`、`string` 几种；每个 `value` 是 `[unix 秒, "数值字符串"]`。`query_range` 额外要 `start`、`end`、`step` 三个参数，`step` 决定返回点的间隔。

### 应用怎么接

1. **展示**：Grafana 就是标准消费者——配置 Prometheus 数据源，面板里写 PromQL。多数监控看板根本不用写代码。
2. **程序读取**：业务代码调上面的 API 解析 JSON。Go 有官方 client，其他语言用普通 HTTP 客户端即可：

```python
import requests

resp = requests.get(
    "http://localhost:9090/api/v1/query",
    params={"query": 'sum(rate(http_requests_total{job="api"}[5m]))'},
    timeout=5,
)
result = resp.json()["data"]["result"]
qps = float(result[0]["value"][1]) if result else 0.0
```

3. **告警联动**：不要让你的服务去轮询告警，而是让 Alertmanager 通过 webhook 把通知推过来。
4. **大规模 / 长期存储**：用 remote read、remote write 对接 Thanos、Mimir、VictoriaMetrics，查询仍用 PromQL；应用不需要改代码。

顺带一提：Prometheus 自带 UI 的 Graph 页面，和你调用的 `/api/v1/query_range` 是同一套接口——浏览器开发者工具里能看到它发的请求，可以直接拿来当参考。

### 注意事项

* **没有内置鉴权与多租户**：`/api/v1` 默认谁都能访问。放内网、在反向代理加认证，或用 `--web.config.file` 配 basic auth / TLS。
* **数据是采样值**：15 秒一个点，适合看趋势、做阈值判断，不适合精确计费、审计、逐笔对账。
* **小心大查询**：高基数 + 长时间范围的 `query_range` 会吃掉大量内存；重查询用 recording rules 预先算好再查。
* **别当业务数据库用**：它是监控系统，不是通用时序库；业务侧强一致、低延迟的读取需求应另选方案。

### 有"推送"吗？

要分两种数据看：

* **指标数据：只有拉，没有推。** 没有订阅接口、没有 WebSocket、没有"数据变化回调"。下游想要数据，只能自己调 API（Grafana 也是这么做的）。这是刻意的设计：消费者自负节奏，新增一个消费者不用改 Prometheus，也不存在背压问题。
* **告警：是推的。** Prometheus 评估规则命中后，把告警 POST 给 Alertmanager；Alertmanager 再按路由把通知 push 到 webhook、邮件、Slack 等。这是 Prometheus 生态里唯一"主动推给应用"的通道，前提是你的服务暴露一个 webhook 接收端点。

另外有一个容易被忽略的出方向：**remote write**。Prometheus 可以主动把样本推给 Thanos、Mimir、VictoriaMetrics 等后端，但接收方是存储系统而不是业务应用，目的是长期存储和跨集群汇总。

## 告警

Prometheus 的告警分两层：**规则判断在 Prometheus，通知在 Alertmanager**。

告警规则 `alert.rules.yml`：

```yaml
groups:
  - name: api
    rules:
      - alert: HighErrorRate
        expr: |
          sum(rate(http_requests_total{status=~"5.."}[5m]))
            / sum(rate(http_requests_total[5m])) > 0.05
        for: 5m                       # 持续 5 分钟才真正触发，避免抖动
        labels:
          severity: critical
        annotations:
          summary: "接口 5xx 比例超过 5%"
          description: "当前比例 {{ $value | humanizePercentage }}"
```

状态机：表达式成立后先进入 `pending`，持续满足 `for` 时长后变 `firing`，然后推给 Alertmanager。

Alertmanager 的四件事：

* **分组（grouping）**：同类告警合成一条通知，避免短信轰炸。
* **抑制（inhibition）**：高级别告警压制低级别告警（如机器宕机时不再报它的磁盘满）。
* **静默（silence）**：维护期间手动屏蔽指定标签的告警。
* **路由（routing）**：按标签把不同告警发给不同接收方（`receivers` + `route`）。

## 和周边组件的关系

| 组件 | 角色 | 容易混淆的点 |
| --- | --- | --- |
| Prometheus | 采集、存储、查询、告警判断 | 单机为主，不是分布式数据库 |
| Grafana | 可视化 | 不存储指标数据，换数据源也能用 |
| Alertmanager | 告警通知 | Prometheus 自己不发邮件 |
| exporter | 指标生产端 | 只负责暴露 `/metrics` |
| Pushgateway | 短任务指标中转 | 不是通用消息队列，数据不会自动过期 |

## 常见误区

1. **拿 Prometheus 存日志或做精确计费**。它存的是采样后的数值指标，适合趋势、容量、告警，不适合逐条审计和账单。
2. **标签里塞高基数值**。`user_id`、`request_id`、完整 URL 会让时序数量爆炸，内存和查询直接崩。
3. **对 Counter 求平均或直接比较绝对值**。服务重启后 Counter 归零，必须用 `rate()`/`increase()` 处理。
4. **把 Pushgateway 当推送方案**。它只在拉不到目标的场景用；推上去的指标不会自动消失，会一直"假装"目标还活着。
5. **以为装了 Prometheus 就有数据**。没有 exporter 或应用埋点，`/metrics` 就是空的。
6. **扩容靠加 Prometheus 实例**。单实例不共享数据，横向扩展要靠 remote write + Thanos / Mimir / VictoriaMetrics 这类方案。
7. **绕过 API 直接读 TSDB 文件取数据**。文件格式是内部实现，随版本变化；且跳过了 PromQL，`rate()`、聚合、标签匹配都无从谈起。下游一律走 HTTP API（大规模场景走 remote read）。

## 学习路径（后续再深入）

* PromQL 进阶：子查询、`offset`、`@`、`absent`、record rules 预计算。
* 服务发现：Kubernetes、Consul、文件动态发现，relabel 的用法。
* 高可用与长期存储：remote write、Thanos / Mimir / VictoriaMetrics、联邦。
* 告警工程：告警分级、SLO / 错误预算、Alertmanager 路由树设计。
* 应用埋点：client library 的 Counter/Gauge/Histogram 选择与命名规范。
