# 安装

## Docker 安装 Cassandra
1. 拉取 Cassandra 镜像
    ```bash
    docker pull cassandra:latest
    ```
2. 运行 Cassandra 容器
    ```bash
    docker run --name my-cassandra -d cassandra:latest
    ```
3. 进入 Cassandra 容器
    ```bash
    docker exec -it my-cassandra bash
    ```
4. 连接到 Cassandra shell
    ```bash
    cqlsh
    ```

# 理论

## 教程网址
1. https://www.echo.cool/docs/database/cassandra/cassandra-data-modeling/cassandra-primary-key-design/

## 什么是 Cassandra

Apache Cassandra 是一个开源的分布式 NoSQL 数据库系统，最初由 Facebook 开发。它以高可用性、可扩展性和容错性著称，适用于处理大规模结构化数据。Cassandra 采用无中心化的对等架构，支持多数据中心复制，能够实现无单点故障的数据存储。其数据模型基于宽列存储，适合写密集型和高吞吐量的应用场景，如物联网、日志收集和实时分析等。

**主要特点：**
- 分布式与去中心化架构
- 高可用性与容错性
- 可横向扩展
- 支持多数据中心复制
- 灵活的 Schema 设计

## 核心概念

- **集群（Cluster）**：由多个节点组成的集合，协同存储和管理数据。
- **数据中心（Data Center）**：节点的逻辑分组，通常对应物理位置或用途。
- **节点（Node）**：Cassandra 集群中的单个服务器。
- **键空间（Keyspace）**：类似于关系型数据库的数据库，定义数据的复制策略。
- **表（Table）**：存储数据的结构，类似于关系型数据库的表。
- **分区键（Partition Key）**：决定数据分布到哪个节点的键。
- **列族（Column Family）**：Cassandra 的表结构，支持宽列存储。
- **一致性级别（Consistency Level）**：控制读写操作的数据一致性要求。

在 Cassandra 中，“节点（Node）”通常指的是集群中的一台服务器（物理机或虚拟机）。每个节点都运行 Cassandra 实例，负责存储和管理部分数据。你可以把“一台电脑 = 一个节点”理解为最常见的部署方式。每个节点之间是对等的，没有主从之分。多个节点组成集群，共同实现数据的分布式存储和高可用性


## Cassandra 架构

TODO:分布式架构，等用到了再看。

## Cassandra 数据模型

Cassandra 使用Column-Family(列族) 数据模型，类似于关系型数据库的表格结构，但更灵活。主要概念包括： Keyspace（键空间）、Column-Family（表）、Row（行）、Column（列）等。

* Keyspace（键空间）：类似于关系型数据库的数据库，定义数据的复制策略。
* Column-Family（表）：存储数据的结构，类似于关系型数据库的表。
* Row（行）：表中的一条记录，由一个唯一的分区键标识。
* Column（列）：行中的数据字段，也是最小数据存储单元，包含（列名、值、时间戳）。

### 整体结构

![alt text](cassandraPIC/keyspace.jpg)

最外层是 Keyspace，类似于关系型数据库的数据库。每个 Keyspace 包含多个 Column-Family（表）。

其中Keyspace可以定义数据的复制因子和副本放置策略：
* 复制因子： 指定数据在集群中复制的节点数。例如，复制因子为3表示每条数据会存储在3个不同的节点上，以提高容错性和可用性。
* 副本放置策略： 定义数据副本在集群中的分布方式。

每个Keyspace下包含多个 Column-Family（表），其中每个Column Family可以类别RDBMS中的表,其结构如下：

![alt text](cassandraPIC/cassandra_column_family.jpg)

Column-Family（表）包含多行（Row），每行由一个唯一的分区键（Partition Key）标识。每行包含多个列（Column），每列由列名、值和时间戳组成:

* 分区键（Partition Key）： 决定数据分布到哪个节点的键。Cassandra 根据分区键的哈希值将数据分布到集群中的不同节点。它是由一个或多个列组成的复合键。
* 列（Column）： 行中的数据字段，也是最小数据存储单元。每列包含以下三个部分：
    * 列名（Column Name）： 列的标识符，可以是字符串或其他数据类型。
    * 值（Value）： 列存储的实际数据，可以是各种数据类型，如字符串、整数、布尔值等。
    * 时间戳（Timestamp）： 每列都有一个时间戳，用于记录该列最后一次更新的时间。Cassandra 使用时间戳来解决数据冲突，确保最新的数据被保留。
* 超级列（Super Column）： 是一种特殊的列，包含多个子列(column)。超级列用于实现更复杂的数据结构，但在现代 Cassandra 版本中不常用。

### 为什么Cassandra创建表时需要指出列名？

作为NoSQL和Column-Family数据库，Cassandra的底层存储模型确实非常灵活——在内部它本质是一个**排序映射（Sorted Map）**，存储结构是 `(RowKey, ColumnName, Value, Timestamp)` 的四元组，这意味着每行理论上可以有不同的列集合。

但 CQL（Cassandra Query Language）要求创建表时指定列名，也就是给出类似MySQL的表结构定义，这背后有几个关键原因：

#### 1. CQL 是关系型抽象层，而非底层 Thrift API

Cassandra 其实可以看做两部分：上层的 CQL 查询语言和下层的 Thrift 存储模型。

- Cassandra 最早通过 **Thrift API** 访问，那才是真正的"无模式"——你可以动态地为任何行添加任意列，列名本身就是数据的一部分。相当于直接操作底层的物理结构。

- **CQL 是后来引入的**，它刻意模仿 SQL 语法，提供了**结构化、类型安全**的访问方式。这是设计上的权衡：牺牲部分灵活性，换来更好的可用性、工具生态和查询优化能力。

#### 2. 必须知道主键（分区键 + 排序列）

Cassandra 的性能和分布策略严重依赖于主键的定义：

- **分区键（Partition Key）**：决定数据分布到哪个节点，CQL 必须知道哪些列是分区键才能正确计算哈希值、做数据分布。
- **排序列（Clustering Columns）**：决定了同一分区内数据的物理排序顺序，这是 Cassandra 高效范围查询和排序能力的基石。

```sql
CREATE TABLE sensor_data (
    device_id UUID,        -- 分区键
    timestamp TIMESTAMP,   -- 排序列
    temperature FLOAT,
    humidity FLOAT,
    PRIMARY KEY (device_id, timestamp)  -- 复合主键
);
```

没有列名定义，Cassandra 不知道如何分布和排序数据。

#### 3. 类型系统与序列化

CQL 需要知道每列的数据类型（TEXT、INT、UUID、TIMESTAMP 等），以便：

- 正确地**序列化/反序列化**数据到底层存储格式
- 提供**数据验证**，避免插入非法数据
- 支持**二级索引**功能
- 进行**查询过滤和类型转换**

#### 4. 但你仍然有灵活性

CQL 虽要求定义列名，但 Cassandra 仍然提供了多种灵活机制：

| 机制 | 说明 |
|------|------|
| **动态添加列** | 随时可通过 `ALTER TABLE ... ADD` 增加新列，无需迁移数据 |
| **MAP 集合类型** | `MAP<TEXT, TEXT>` 可实现真正的动态键值对存储 |
| **宽行（Wide Row）** | 通过聚类列，一行可以存储数百万个列（如时间序列数据） |
| **静态列（STATIC）** | 同一分区内共享的列，减少数据冗余 |

```sql
-- 使用 MAP 实现动态列
CREATE TABLE dynamic_data (
    id UUID PRIMARY KEY,
    attributes MAP<TEXT, TEXT>  -- 动态键值对
);

-- 可以插入任意属性
INSERT INTO dynamic_data (id, attributes)
VALUES (uuid(), {
    'color': 'red',
    'weight': '10kg',
    'material': 'plastic'
});
```

#### 5. 一句话总结

> **Cassandra 的底层存储模型是无模式的（列名本身就是数据），但 CQL 作为上层查询语言，为了提供类型安全、查询优化和易用性，选择了一个折中方案——要求定义静态列的 Schema，同时保留 ALTER TABLE 和集合类型来维持灵活性。**

## Cassandra 索引

Cassandra 的数据只按主键（分区键 + 聚簇列）组织，查询时也只能针对主键列进行最左匹配查询。而在非主键列上创建索引，就可以在查询时按非主键列进行过滤。

### 二级索引 2i

二级索引的逻辑很简单，就是针对索引列单独创建一张表(自动维护，对用户隐藏其存在)，该表的主键是索引列，值是原表的主键。查询时先查索引表拿到主键，再去原表取数据。

```
原表 users
┌─────────────┬──────────┬────────┬─────────┐
│ user_id(PK) │ name     │ city   │ age     │
├─────────────┼──────────┼────────┼─────────┤
│ u001        │ Alice    │ 北京   │ 28      │
│ u002        │ Bob      │ 上海   │ 35      │
│ u003        │ Carol    │ 北京   │ 22      │
│ u004        │ Dave     │ 北京   │ 41      │
│ u005        │ Eve      │ 广州   │ 30      │
└─────────────┴──────────┴────────┴─────────┘

隐式索引表（CREATE INDEX ON users(city) 自动创建）
┌──────────────┬──────────────────────┐
│ city(索引PK) │ user_id(原表PK)      │
├──────────────┼──────────────────────┤
│ 北京         │ u001, u003, u004     │  ← 同一值对应一行，存原表PK列表
│ 上海         │ u002                 │
│ 广州         │ u005                 │
└──────────────┴──────────────────────┘
```

二级索引表有以下特点：

* **二级索引 VS 新表**：通过二级索引查询要先查索引表，再去原表取数据，查询效率不如`为本次查询再设计新的表`。但是其只存储了原表的主键，空间开销会更小。
* **本地存储**： 二级索引只在本地存储，每个节点都有自己的索引表来会话本节点的数据。查询时协调节点会把请求发给所有节点，收集结果后返回给客户端，这引入固定的`网络开销`。
* **不支持范围查询**：二级索引表的底层实现类似于`哈希表`，查询时只能按索引列的值精确匹配，不能按范围查询（如 age < 30）。

#### 2i 的适用列

先补充一个概念：

| 概念 | 含义 | 例子 |
|---|---|---|
| 基数（cardinality） | 这一列有多少个不同的取值 | user_id 基数 = 表的行数；city 基数 = 300；is_active 基数 = 2 |
| 选择性（selectivity） | 某个具体条件能过滤掉多少行 | city='北京' 命中 30%；user_id='u001' 命中一行 |

而索引到底省略了什么：
```
示例：users 表，假设 1 亿行，city 有 300 个值，均匀分布再三个节点上

不带索引（ALLOW FILTERING）
  每个节点：把自己1/3的数据全扫一遍 → 读 3000 万行/节点
  成本 ≈ 一次完整的顺序扫描

带二级索引
  每个节点：读索引里 city='北京' 那一段 → 拿到 PK → 按 PK 回表读 3000 万行/节点
  成本 ≈ 一次索引扫描 + 3000 万次随机点读
```
所以索引节省的是`不匹配的那些行`，所以选择性太小的索引没有意义。

那么索引能过滤越多越好么？不完全是，主要是索引本身的维护成本：
```
`email`、`uuid` 这种几乎每行都不同的列，一次查询只命中 1 行，但协调节点仍要问遍所有节点，N 次扇出只换回 1 行；而且每次写入都要维护一条几乎独占的索引项，维护开销随不同取值的个数增长。
```

所以总体来说：
```
基数        2~10          几十~几千        唯一（email/uuid）
          布尔/状态        城市/类目        几乎每行不同
选择性      几十 %          千分之几        1 行
2i 结论     最差（巨行）    最合适          能忍但不划算（扇出 N 次换 1 行）
```


### SAI 存储附加索引

#### 核心特性

SAI（Storage Attached Indexing，存储附加索引）是 Cassandra 5.0 引入的索引实现，官方现在推荐用它替代 2i。先不看内部结构，记住下面几条就能用起来。

**它放开的能力**

2i 只能按索引列精确匹配，且一次查询只用一个索引。SAI 把这两条都放开了：

* **范围能查**：`age <= 23`、`ts > '2024-01-01'` 这类数值/时间范围，不用再靠 `ALLOW FILTERING`。
* **多条件能组合**：`WHERE age <= 23 AND country = 'ITA'` 会同时用上两个索引求交，而不是筛完一个再逐行判断另一个。
* **集合能查**：`teams CONTAINS 'Team A'`。
* **向量能查**：`ORDER BY vec ANN OF [...] LIMIT 3`，这是 2i 完全做不到的。

**它省的成本**

* **磁盘**：索引跟数据文件放一起，只比原数据多 20~35%；2i 要另存一份，还要单独维护。
* **写**：写入时同步进索引，没有异步补建；删除也不会在索引里堆墓碑，频繁删改不会像 2i 那样把索引撑爆。
* **搬迁**：索引是数据文件的一部分，新节点加进来时跟着文件流过去，不用重建。

**但它的定位没变**

* 仍然**不是全局索引**：查询不带分区键时，协调节点还是要把请求发给很多节点，只是不必把所有行都读出来判断。
* 所以用法上是「表已经按主键设计好，再额外加一个筛选维度」，不是「任意字段随便查」。
* 也别一列一个全铺上：索引数有上限（每表默认 10 个），维护索引本身也有成本。

**用法速览**

```sql
-- 一个索引只能建在一列上，没有联合索引
CREATE INDEX age_idx ON demo.users (age) USING 'sai';

-- 字符串列可以忽略大小写、做 Unicode 规范化
CREATE INDEX ctry_idx ON demo.users (country) USING 'sai'
  WITH OPTIONS = {'case_sensitive': 'false', 'normalize': 'true'};

-- 查询：等值、范围、多条件、集合
SELECT * FROM users WHERE age <= 23;
SELECT * FROM users WHERE age <= 23 AND country = 'ITA';
SELECT * FROM users WHERE teams CONTAINS 'Team A';
```

**几条边界**

* 只能用于 `SELECT`，不能拿索引列当 `UPDATE` / `DELETE` 的条件。
* 一个查询里 `AND` 最多真正用上两个索引，再多就退回逐行后过滤。
* 单列分区键上不需要也不能建索引（报 `InvalidQuery`）；只支持 `Murmur3Partitioner`。
* 不是搜索引擎：全文检索、模糊匹配、相关度排序该上 Elasticsearch。

#### 基本原理

一句话：2i 是`另建一张「值 → 主键」的索引表`，SAI 是`每个数据文件自带一本「值 → 行号」的目录`。

**索引贴在 SSTable 上**

SAI 不建独立的表，而是把索引信息附着在存数据的 SSTable 上，索引和数据文件同生同灭：

| 动作 | 2i（独立隐藏表） | SAI（附着在 SSTable） |
|---|---|---|
| 写入 ack | 数据和索引表各写一份 | ack 时索引已经写好（同步） |
| flush | 索引表自己 flush | 索引随 SSTable 一起刷盘 |
| compaction | 索引表也参与 compaction | 数据合并时，新 SSTable 的索引就地重写，旧索引原子替换 |
| 搬迁 / bootstrap | 索引要重新传输或重建 | 索引随 SSTable 零拷贝传输，接收端不重建 |
| 删文件 | 两套东西分别清理 | 数据文件没了，索引跟着没 |

**索引项存的是行号，不是主键**

每个 SSTable 在写入时给自己的行编号（row ID 就是这份文件里的行序号），所以索引的 postings 存的是：

```
term（索引列的值）──> [row 17, row 902, row 4311, ...]   ← 按 token 排序的 row ID
```

此外还有两份 **SSTable 级、被该表所有列索引共用**的组件：

* `row ID → token` 的映射（压缩数组，下标就是 row ID）
* `row ID → 分区的偏移量`的映射，用于直接 seek 到分区

> token就是分区键的哈希值，Cassandra 用它来决定数据分布到哪个节点。因为rowId只是SSETABLE局部位置，如果需要全局位置，则需要用到token.

因为存的是序号而不是主键，又能被多列索引共用，所以磁盘只比原数据多 20~35%。代价是 row ID 只在**本 SSTable 内**有意义，所以每个数据文件各有一份索引，查询时要把多份索引合起来看。

**写路径：两阶段 flush**

Memtable 里的索引是一张**按 term 排序**的表（term → PK）。flush 分两步：

```
阶段 1：数据行写入新 SSTable
       ├─ 每行分配 row ID
       ├─ 写 rowID → token 映射
       ├─ 写分区偏移
       └─ 建临时映射 PK → rowID
阶段 2：遍历 memtable 里按 term 排好的索引
       ├─ 字符串列：写有序 trie（term 前缀压缩），叶子指向 postings
       ├─ 数值列  ：写平衡 kd-tree
       └─ postings：term → 按 token 排好序的 row ID 列表
```

**读路径：索引条件变成一次按 token 顺序的 range read**

2i 的读法是「每个节点读索引 → 拿 PK → 回表」，SAI 的读法是：

```
① 协调节点：估算每个可用索引能命中多少行，挑最有选择性的先筛
   （多条件时其余条件留到后过滤）

② 塞进 distributed range read：
   沿 token ring 顺序推进，按 concurrency factor 决定并发问多少个副本，
   每轮按返回结果重算并发度 —— 凑够 LIMIT 立刻停

③ 副本端：Query Plan 把 memtable 索引 + 各 SSTable 索引合成一条 Token Flow
       iterate    顺序走 postings
       skip       跳过不匹配的 token / 翻页边界
       intersect  多个索引求交

④ postings 给出 row ID → 查 rowID→token → 查分区偏移
   → 直接 seek，做单分区读

⑤ 取到行后再用 filter tree 后过滤：
   宽分区里不是每行都匹配 / 命中行可能已被 tombstone 覆盖 / 没有索引的条件
```

第 ② 步的「凑够就停」是 SAI 比 2i 快的核心：2i 必须把每个节点上的索引读干净才能返回，SAI 可以提前终止。反过来这也解释了 `LIMIT` 大于匹配总数时它停不下来，必须把所有副本问一遍才能确认。

**它没有改变的事**

SAI 依旧是**每节点本地、按 token 分布**的。不带分区键时协调节点仍然要扫 token ring、问很多副本 ——「先按主键建模」这条铁律没变，变的只是扫描方式：从「每个副本把每行读出来逐行判断」变成「按 token 顺序读 postings，凑够即停」。

> 一句话：2i 是两次点读（索引表 + 回表），SAI 是每个文件自带目录、顺着目录走、够数就停。

#### 核心特性

## Cassandra 表的设计原则

与传统关系型数据库不同，Cassandra的数据模型是基于查询需求设计的，而不是基于实体关系模型（ER模型）。这意味着你需要根据应用程序的查询模式来设计表结构，而不是试图将数据规范化。

### 1. 基于查询设计表
Cassandra 的 数据模型设计应围绕查询需求进行。这部分主要针对主键设计，因为cassandra的查询要求**查询必须能够定位到具体的 partition，并且对 clustering columns 的过滤要符合主键顺序**。

**示例**
假设我们需要设计一个用户活动日志系统，记录用户的登录和操作日志。以下是我们的查询需求：
* 查询某个用户的所有活动日志。
* 查询某个用户在某个时间段内的活动日志。

```sql
CREATE TABLE user_activity_logs (
    user_id UUID,
    activity_time TIMESTAMP,
    activity_type TEXT,
    details TEXT,
    PRIMARY KEY (user_id, activity_time)
);
```

### 2. 一个查询一张表

Cassandra 的表设计应针对每个查询需求创建单独的表，而不是试图通过一个表满足所有查询需求。这种设计方式被称为“查询驱动建模”。


**示例**
要知道客户的需求往往是变化的，上刚刚的日志例子中，如果客户提了新需求：
* 查询某个时间段内所有用户的活动日志。

对此的最佳实践是创建一张新的表来满足这个查询需求，而不是在原有的表上增加复杂的索引或查询逻辑。

```sql
CREATE TABLE activity_logs_by_time (
    activity_time TIMESTAMP,
    user_id UUID,
    activity_type TEXT,
    details TEXT,
    PRIMARY KEY (activity_time, user_id)
);
```

> 当前这会导致数据冗余存储，但是这是 Cassandra 的设计哲学：通过冗余来换取查询性能和可扩展性。别忘了cassandra本身对写操作的优化是非常高效的，所以这种冗余存储不会带来太大的性能问题。

## Cassandra 一致性级别

Cassandra作为一个分布式数据库，数据在多个节点上进行复制和存储。考虑到性能和一致性之间的权衡，Cassandra 提供了多种一致性级别，允许开发者根据应用需求选择适当的级别。

也就是说，不同节点上的数据可能在某一时刻不完全一致，但是通过CASSANDRA的同步机制，这些数据最终会达到一致状态。这种特性被称为**最终一致性**。Cassandra的一致性级别指的是`操作完成时，数据库的一致性级别`。

一致性级别表现在读写操作中：`系统需要多少个副本节点确认操作成功，才能认为该操作是成功的`。

### 一致性级别分类

1. One：只需要一个副本节点确认操作成功。
2. Quorum：需要超过一半的副本节点确认操作成功。
3. All：所有副本节点都需要确认操作成功。
4. Local_One：只需要本地数据中心的一个副本节点确认操作成功。
5. local_Quorum：需要本地数据中心超过一半的副本节点确认操作成功。
6. Each_Quorum：每个数据中心都需要超过一半的副本节点确认操作成功。

这里的Local指的就是`本地数据中心`啦，不是基于数据中心，就是基于整个集群了。

示例： 
```text
假设你有两个数据中心，每个数据中心的复制因子（RF）都是 3。那么整个集群共有 6 个副本。使用 QUORUM 需要 4 个副本确认。这 4 个副本可能来自不同的数据中心，协调节点必须等待跨机房的网络通信，这会显著增加写操作和读操作的延迟。而使用 LOCAL_QUORUM 只需要本地数据中心的 2 个副本确认即可，这样可以减少跨机房的网络延迟，提高性能。
```

### 读一致性和写一致性

写一致性很容易理解，就是在写入数据时，系统需要写入多个个副本。

读一致性则稍微复杂一点：
1. 向某个节点发起读请求，该节点则作为协调节点（coordinator node）；
2. 协调节点会根据一致性级别，向所需的副本节点发送读请求；
3. 协调节点收到足够数量的副本节点响应后，会将结果在内存中比对，选择最新的数据返回给客户端。

#### 强一致性

Cassandra 的经典规则是：如果写副本数（W）+ 读副本数（R）> 总副本数（RF），就能保证强一致性，也就是读到的数据一定是最新的。

例如，如果你在写入数据时使用了`QUORUM`一致性级别，而在读取数据时也使用了`QUORUM`一致性级别，那么你就可以保证强一致性。因为读和写的副本一定有交集，也就意味着一定能读到最新的数据。

## Cassandra 数据类型

### 基本数据类型

1. int：32位有符号整数
2. bigint：64位有符号整数
3. text：UTF-8编码的字符串
4. boolean：布尔值，true 或 false
5. float：32位单精度浮点数
6. double：64位双精度浮点数
7. uuid：通用唯一标识符（UUID）
8. timestamp：时间戳，表示自1970年1月1日以来的毫秒数

#### 为什么提供uuid类型？

在mysql中，通常使用INT类型的自增id作为主键，这样可以保证唯一性和顺序性。而在cassandra中，由于其分布式特性，使用INT类型自增id作为主键存在以下问题：

* 唯一性问题：在分布式环境中，多个节点可能同时生成相同的自增id，导致主键冲突。而避免冲突又需要全局锁，会带来单点瓶颈问题。
* 不均匀问题：自增id会导致数据集中在某些节点上，造成数据分布不均匀，影响性能。

而uuid则是通过算法来生成`均匀的随机值`，而且由于uuid的长度较长，几乎可以保证唯一性，因此在分布式环境中使用uuid作为主键是一个更好的选择。

### 集合数据类型

1. list：有序集合，允许重复元素
2. set：无序集合，不允许重复元素
3. map：键值对集合，键唯一，值可以重复

```sql
CREATE TABLE user_preferences (

    user_id uuid PRIMARY KEY,
    favorite_colors set<text>,
    recent_activities list<text>,
    settings map<text, text>

);
```

### 用户定义类型

用户定义类型（User Defined Types, UDTs）允许你创建自定义的数据类型，以便在表中使用。UDTs 可以包含多个字段，每个字段都有自己的数据类型。

```sql
CREATE TYPE address (
    street text,
    city text,
    state text,
    zip_code int
);

CREATE TABLE users (
    user_id uuid PRIMARY KEY,
    name text,
    email text,
    home_address frozen<address>,
    work_address frozen<address>
);
```

#### frozen关键字的作用
`frozen` 关键字用于指定一个 UDT 或集合类型在存储时是不可变的。如果没有fronzen, 可以修改UDT或集合类型的单个字段，而不需要替换整个对象。

使用 `frozen` 的主要原因是：
1. **性能优化**：当一个 UDT 或集合类型被标记为 `frozen` 时，Cassandra 会将整个对象作为一个整体进行存储和检索，而不是将其拆分为单独的字段。这可以提高查询性能，尤其是在读取整个对象时。
2. **数据一致性**：`frozen` 确保了在更新 UDT 或集合类型时，整个对象必须被替换，而不是部分更新。这有助于保持数据的一致性，避免部分更新导致的数据不一致问题。



# 使用
## 基本操作

Cassandra 使用 CQL（Cassandra Query Language）进行数据操作，语法类似 SQL。

### Cassandra连接
```bash
cqlsh [host] [port] -u [username] -p [password]
cqlsh -u [username] -p [password]  # 默认连接到本地 Cassandra
cqlsh -u [username] # 通过交互输入密码
```

### 集群操作
```sql
-- 查看集群信息
SELECT cluster_name, release_version, data_center, rack, bootstrapped FROM system.local;    # 查看本地节点信息
SELECT peer, data_center, rack, release_version FROM system.peers;          # 查看集群中其他节点信息
```

### KeySpace 操作
```sql
-- 创建 Keyspace
CREATE KEYSPACE my_keyspace WITH REPLICATION = {
    'class': 'SimpleStrategy',
    'replication_factor': 3
};
-- 查看所有 Keyspace
DESCRIBE KEYSPACES;
-- 使用 Keyspace
USE my_keyspace;
```

### Table 操作
```sql
-- 创建表
CREATE TABLE my_keyspace.users (
    user_id UUID PRIMARY KEY,
    name TEXT,
    age INT
);  

-- 查看所有表
DESCRIBE TABLES;  
-- 查看表结构
DESCRIBE TABLE my_keyspace.users; 
-- 删除表
DROP TABLE my_keyspace.users; 
```

### Row 操作
```sql
SELECT * FROM my_keyspace.users WHERE user_id = ...;
INSERT INTO my_keyspace.users (user_id, name, age) VALUES (uuid(), 'Alice', 30);
UPDATE my_keyspace.users SET age = 31 WHERE user_id = ...;
DELETE FROM my_keyspace.users WHERE user_id = ...;
```

### Column 操作

Cassandra 支持对表的列进行更改。你可以使用 `ALTER TABLE` 语句添加新列或删除已有列，但不能直接修改已有列的数据类型（需要先删除再添加）。常见操作如下：

```sql
ALTER TABLE my_keyspace.users ADD email TEXT;
ALTER TABLE my_keyspace.users DROP age;
```

注意：删除列后，已有数据中的该列内容会被标记为删除（Tombstone），实际物理删除会在后台进行。

### 索引操作
```sql
-- 创建SAI索引
CREATE INDEX lastname_sai_idx ON cycling.cyclist_semi_pro (lastname)
USING 'sai'
WITH OPTIONS = {'case_sensitive': 'false', 'normalize': 'true', 'ascii': 'true'};

CREATE INDEX age_sai_idx ON cycling.cyclist_semi_pro (age)
USING 'sai';
```


### 一致性操作

```
CONSISTENCY ONE;          # 设置一致性级别为 ONE
CONSISTENCY QUORUM;      # 设置一致性级别为 QUORUM
CONSISTENCY ALL;          # 设置一致性级别为 ALL
CONSISTENCY LOCAL_QUORUM;  # 设置一致性级别为 LOCAL_QUORUM
CONSISTENCY LOCAL_ONE;     # 设置一致性级别为 LOCAL_ONE
CONSISTENCY EACH_QUORUM;  # 设置一致性级别为 EACH_QUORUM
```
> 注意，一致性级别是针对`当前会话`的设置，所有后续的读写操作都会使用该一致性级别，直到你再次更改它。





