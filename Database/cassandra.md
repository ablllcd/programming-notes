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
- **主键（Primary Key）**：由分区键 + 聚簇列组成，唯一标识一行。
- **聚簇列（Clustering Columns）**：决定同一分区内各行的排序顺序。
- **列族（Column Family）**：Cassandra 的表结构，支持宽列存储。
- **一致性级别（Consistency Level）**：控制读写操作的数据一致性要求。

在 Cassandra 中，“节点（Node）”通常指的是集群中的一台服务器（物理机或虚拟机）。每个节点都运行 Cassandra 实例，负责存储和管理部分数据。你可以把“一台电脑 = 一个节点”理解为最常见的部署方式。每个节点之间是对等的，没有主从之分。多个节点组成集群，共同实现数据的分布式存储和高可用性


## Cassandra 架构

### 分区与节点的关系

Cassandra 把整个 token 空间首尾相接成一个环（token ring）。**分区键哈希得到 token，token 落在环上哪个节点负责的范围，哪个节点就是主副本**；再按副本因子 RF 沿环继续取节点做副本。

下面是一个 4 节点、单数据中心、使用 SimpleStrategy、RF=3 的简化例子。为方便阅读，把 token 空间归一化成 0~10000（实际是 64 位有符号整数）。

```text
                            token 0
                       .-----------------.
                   .--'                   '--.
                 .'           Node A            '.
                /           0 ~ 2500              \
               ;                                    ;
       Node D  ;               token ring           ;  Node B
     7500~10000;               （顺时针）           ; 2500~5000
               ;                                    ;
                \                                  /
                 '.           Node C             .'
                   '--.    5000 ~ 7500        .--'
                       '--------------------'
```

具体走一遍：

1. 查分区键 `K1`，哈希得到 `token = 3000`。
2. `3000` 落在 Node B 的范围（2500~5000），所以 **Node B 是主副本**。
3. 沿环顺时针再取 Node C、Node D 做副本，所以这个分区的**全部行**完整存在于 B、C、D 三台节点上，不会把行拆到不同节点。
4. 换成其他分区键：`K2` 的 token = 100 → 主副本 Node A，副本 A、B、C；`K3` 的 token = 8200 → 主副本 Node D，副本 D、A、B。

| 分区键 | token | 主副本 | RF=3 的副本节点 |
|---|---|---|---|
| K1 | 3000 | B | B、C、D |
| K2 | 100 | A | A、B、C |
| K3 | 8200 | D | D、A、B |

从图里可以直接看出：

* **一个分区对应一组副本节点，而不是一台独占节点**：同一分区的所有行都存在这组副本节点上，每台各存一份完整副本；RF=1 时才只落在一台。
* **一台节点承载很多分区**：Node A 同时存着 K2 的主副本、K3 的副本，以及大量其他分区；分区与节点是多对多关系。
* **分区落到环上哪里是哈希结果，和业务含义无关**：K1、K2、K3 的 token 只是哈希后碰巧落在不同位置。
* **副本不是随意挑机器**：SimpleStrategy 就是沿环顺时针取下一个不同节点；NetworkTopologyStrategy 还会考虑机架和数据中心，副本尽量分散到不同 rack/DC。
* **图中每个节点只有一段是为了简化**：实际使用 vnode 时，一台物理节点会在环上占多段不连续的小范围，数据分布更均匀，但“token 落在哪段就归哪台节点”的规则不变。
* **一个分区在节点上也不是单独一个文件**：逻辑上是一个分区，物理上可能分散在 memtable 和多个 SSTable 中。

### 节点内的数据定位

hash（token）只决定“去哪些节点找”，到了节点上还要继续定位“具体哪个分区、分区里哪些行”。整条链路分几层：

| 层级 | 依据 | 作用 |
|---|---|---|
| 节点路由（协调节点） | `token = hash(分区键)` | 找到该 token 范围的副本节点 |
| SSTable 级跳过（目标节点） | token 范围、Bloom filter（按分区键） | 排除不可能包含该分区的 SSTable |
| 分区定位（目标节点） | token / 分区索引 | 找到分区在数据文件中的偏移 |
| 分区内定位行 | 聚簇列及其排序 | 等值/范围过滤、ORDER BY |
| 普通列过滤 | 二级索引（2i/SAI）或 ALLOW FILTERING | 对已读出的行再筛选 |

* **hash 只用到分区这一层**：同一分区的所有行分区键相同、token 相同，所以分区键本身无法在分区内再区分行。复合分区键作为一个整体算 token，分区内这些列的值都相同。
* 到达目标节点后，节点会用 token 找到该分区的起始偏移，并用分区键查 Bloom filter/分区索引，跳过不含该分区的 SSTable；这一步仍然只是“定位分区”。
* 分区内的行按聚簇列有序存放，所以能用聚簇列做最左前缀的等值/范围查询和排序，定位到的是一段连续的行。
* 只按分区键查、不限定聚簇列条件时，读的是整个分区（可能很多行），分区键定位不会自动缩小到某几行。
* 普通列既不参与排序也没有全局顺序：要么建索引，要么 ALLOW FILTERING 读出来再逐行判断。



TODO: 其余分布式架构（gossip、snitch、读写路径等），等用到了再补。

## Cassandra 数据模型

Cassandra 使用Column-Family(列族) 数据模型，类似于关系型数据库的表格结构，但更灵活。主要概念包括： Keyspace（键空间）、Column-Family（表）、Row（行）、Column（列）等。

* Keyspace（键空间）：类似于关系型数据库的数据库，定义数据的复制策略。
* Column-Family（表）：存储数据的结构，类似于关系型数据库的表。
* Row（行）：表中的一条记录，由一个唯一的主键（分区键 + 聚簇列）标识。
* Column（列）：行中的数据字段，也是最小数据存储单元，包含（列名、值、时间戳）。

### 整体结构

![alt text](cassandraPIC/keyspace.jpg)

最外层是 Keyspace，类似于关系型数据库的数据库。每个 Keyspace 包含多个 Column-Family（表）。

其中Keyspace可以定义数据的复制因子和副本放置策略：
* 复制因子： 指定数据在集群中复制的节点数。例如，复制因子为3表示每条数据会存储在3个不同的节点上，以提高容错性和可用性。
* 副本放置策略： 定义数据副本在集群中的分布方式。

每个Keyspace下包含多个 Column-Family（表），其中每个Column Family可以类别RDBMS中的表,其结构如下：

![alt text](cassandraPIC/cassandra_column_family.jpg)

Column-Family（表）包含多行（Row），每行由主键（分区键 + 聚簇列）唯一标识；同一分区键下可以有多行，按聚簇列排序。每行包含多个列（Column），每列由列名、值和时间戳组成:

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

## 主键结构与查询约束

Cassandra 的许多“怪癖”（不能随便 WHERE、必须带主键、排序受限）都源于同一个设计：**数据按分区键分布到节点，分区内按聚簇列排序**。理解主键的结构，才能理解查询限制。

### 主键的组成

CQL 中主键（PRIMARY KEY）由两部分组成：

```sql
PRIMARY KEY ((分区键列...), 聚簇列...)
```

* **分区键（Partition Key）**：决定数据分布到哪个节点（`token = hash(分区键)`），也决定查询定位数据的最小单位。同一个分区键的所有行在同一个节点（及其副本）上。
* **聚簇列（Clustering Columns）**：决定同一个分区内各行的物理排序顺序和唯一性，可以有多列。
* **主键 = 分区键 + 聚簇列**，两者一起唯一标识一行；只给分区键无法唯一确定一行。

常见写法对照：

| 主键写法 | 分区键 | 聚簇列 | 说明 |
|---|---|---|---|
| `PRIMARY KEY (user_id)` | `user_id` | 无 | 一个分区只有一行 |
| `PRIMARY KEY (user_id, activity_time)` | `user_id` | `activity_time` | 一个用户分区内按时间排序 |
| `PRIMARY KEY ((org_id, user_id), activity_time)` | `org_id, user_id` | `activity_time` | 复合分区键，两列一起算 token |

> 注意括号：`PRIMARY KEY (a, b)` 中只有 `a` 是分区键，`b` 是聚簇列；`PRIMARY KEY ((a, b), c)` 中 `a, b` 都是分区键。
> 聚簇列的排序方向可以在建表时用 `WITH CLUSTERING ORDER BY (activity_time DESC)` 指定，默认 ASC。

### 分区与行

* 一个**分区（Partition）** = 具有相同分区键的所有行，是 Cassandra 读写和存储的最小单位（分区内可以有很多行，即“宽行”）：

```text
分区 user_id = u001:
  activity_time=2024-01-01 10:00  →  ...
  activity_time=2024-01-01 11:00  →  ...
  activity_time=2024-01-02 09:00  →  ...
```

* 同分区内的行按聚簇列有序存储，所以定位到分区后，按聚簇列做范围查询很快（顺序扫描即可）。
* 相同主键的 `INSERT` 是 upsert（覆盖/合并），不会报主键冲突。

> 分区落在哪些节点、如何副本，见「Cassandra 架构 → 分区与节点的关系」。

### 查询限制

Cassandra 的查询必须能“高效定位到分区”，因此：

1. **通常必须提供完整的分区键（等值）**。复合分区键必须全部给出，不能只给一部分：

   ```sql
   -- 表 PRIMARY KEY ((org_id, user_id), activity_time)
   WHERE org_id = ? AND user_id = ? AND activity_time > ?   -- ✅
   WHERE org_id = ? AND activity_time > ?                   -- ❌ 缺 user_id
   ```

2. **聚簇列过滤遵循最左前缀**。可以只用第一个聚簇列，或连续使用前几个；不能跳过前面的聚簇列只过滤后面的：

   ```sql
   -- 表 PRIMARY KEY (user_id, activity_time, activity_type)
   WHERE user_id = ? AND activity_time = ?                      -- ✅
   WHERE user_id = ? AND activity_type = ?                      -- ❌ 跳过了 activity_time
   WHERE user_id = ? AND activity_time = ? AND activity_type = ? -- ✅
   ```

3. **范围条件只能加在最后一个被过滤的聚簇列上**。一旦某列用了范围（`>`、`<`、`BETWEEN`），它后面的聚簇列就不能再作为条件：

   ```sql
   WHERE user_id = ? AND activity_time > ?                      -- ✅
   WHERE user_id = ? AND activity_time > ? AND activity_type = ? -- ❌ activity_type 在范围列之后
   ```

4. **ORDER BY 只能按聚簇列排序**，且要遵循主键中聚簇列的顺序，可以整体反向（不能混用 ASC/DESC），不能对任意列排序。查询多个分区时，排序只在分区内有序，不保证全局有序。
5. **非主键列不能直接过滤**，需要建立二级索引（2i/SAI），或显式 `ALLOW FILTERING`（服务端逐行过滤，可能扫描大量数据，生产环境慎用）。
6. **不带分区键的查询会扇出到所有节点**，代价高、性能不可控；索引只能减少“读多少数据”，不能改变“要问很多节点”的本质。
7. 分区键上的 `IN` 可用，但等价于对多个分区分别查询，可能造成扇出；`UPDATE` / `DELETE` 同样要求 WHERE 能定位到分区（或具体主键行）。

> 一句话：先按查询选分区键，需要排序的数据放聚簇列，剩余过滤需求交给索引或单独建表；**不要把 `ALLOW FILTERING` 当成万能 WHERE**。

## Cassandra 索引

Cassandra 的数据只按主键（分区键 + 聚簇列）组织，查询时必须能定位到具体分区，聚簇列的过滤遵循最左前缀（详见下方「主键结构与查询约束」）。而在非主键列上创建索引，就可以在查询时按非主键列进行过滤。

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

### 3. 分区键设计原则

核心问题不是“分区内数据越多越好”还是“分区越多越好”，而是两个独立目标同时满足：

* **分区键基数要够高**：数据能均匀分布到各节点，不出现热点分区。
* **单个分区要有界**：不能无限增长，避免“宽分区/大分区”。
* **查询尽量只命中少量分区**：每次查询最好只定位到一个（或少数几个）分区。

#### 常见反模式

1. **分区键基数太低 → 热点分区**
   * 如 `PRIMARY KEY (status)`、`PRIMARY KEY (day)`：只有少数几个分区，所有读写集中到对应节点。
   * 典型表现：某个节点 CPU/IO 明显高于其他节点。
2. **只按实体作分区键 → 分区无限增长（宽分区）**
   * 如 `PRIMARY KEY (device_id)` 存设备历史读数：单设备数据不断累积，最终一个分区几 GB。
   * 大分区的问题：读要扫描大量行、内存/缓存压力大、compaction/repair/streaming 变慢、墓碑难以及时清理。
3. **只按时间作分区键 → 当前桶成热点**
   * 如 `PRIMARY KEY (day)`：数据分散在不同天，但所有新写入都落在“今天”这一个分区，且按时间范围查询会扫大量小分区。
4. **分区键过于随机/切得过碎 → 查询无法利用分区**
   * 如每行一个随机 UUID 分区键：写入分散得很好，但“查某设备某时段的记录”只能逐个分区扫，失去分区内有序扫描的价值。

#### 推荐做法：实体 + 时间桶

把“查询要定位的实体”和“有界的桶”一起放进分区键，把大分区切成有界的多个分区：

```sql
-- 按设备 + 天分桶，每个分区只装一天的数据
CREATE TABLE device_readings (
    device_id UUID,
    day DATE,
    ts TIMESTAMP,
    value FLOAT,
    PRIMARY KEY ((device_id, day), ts)
);
```

* 桶粒度 = 目标每分区行数 / 单实体写入速率。例如每设备每小时写 1000 条、希望单分区 1 万行左右，就按天或小时分桶。
* 好处：同一实体内仍按 `ts` 聚簇有序，范围查询高效；不同实体/不同桶散落到不同节点。
* 代价：跨时间范围查询要按桶查多个分区（每个桶一次查询），这是有意为之的权衡。
* 桶内按 `ts` 聚簇是 Cassandra 宽行（wide row）的强项，但要**有界**，不能无限增长。

#### 经验阈值与监控

* 常见经验：单分区控制在约 **100MB / 10 万行** 以内比较安全；更保守的实践会压到约 10MB / 1 万行。这不是硬上限，需结合行宽、读写模式和压测确定。
* 用 `nodetool tablehistograms <keyspace>.<table>` 查看分区大小分布，确认没有异常大的分区或严重倾斜。
* 极端热点实体（如某个“大客户”）可在分区键里加 salt/shard 位拆分热点，代价是查询时要遍历多个 shard，非必要不用。

> 结论：**分区既不是越少越好，也不是越多越好**。目标是“分区键基数高 → 分布均匀；单分区有界 → 不拖垮节点；一次查询命中少量分区 → 高效”。分区键列写入后不能 `UPDATE`，设计时就要考虑好。

## Compaction（压缩策略）

> 这里的 compaction 指合并、整理 SSTable，不是数据块压缩（compression，如 LZ4/Snappy/Zstd）。

写入先到 memtable，刷盘生成不可变的 SSTable。多次写入会不断产生 SSTable：读一个 key 可能要查多个文件，被覆盖的数据和 TTL 过期数据也要靠 compaction 清理。compaction 把多个 SSTable 合并成更大的，不同策略的区别在于**把哪些文件放在一起合并**。

### 1. STCS（SizeTieredCompactionStrategy）——按大小合并

**一句话：大小差不多的 SSTable 攒够几个就合并成更大的。**

```text
[10MB][10MB][10MB][10MB]  +  [40MB][40MB]
        └──合并──┘              └─合并─┘
          [40MB]                  [80MB]

再往后：40MB 攒够几个 → 合并成 80MB、160MB…… 像台阶一样往上长
```

* **写放大低**：每份数据被重写的次数少，写入快。
* **读放大高**：文件大小分好几个等级，key 范围互相重叠，查一个 key 可能要查多个文件。
* **空间放大较高**：合并期间新旧文件同时存在。
* **适合**：写多读少的通用场景，长期是 Cassandra 的默认策略。

### 2. LCS（LeveledCompactionStrategy）——按层摆放

**一句话：分层存放，下一层容量约为上一层的 10 倍，层内文件 key 范围不重叠。**

```text
L0:  [0~100][0~100][0~100]    ← 新数据，可能互相重叠
          │ 合并进 L1
          ▼
L1:  [0~25][25~50][50~75][75~100]   ← 段内不重叠
          │ L1 满了，连同 L2 重叠部分一起重写下沉
          ▼
L2:  [0~12][12~25][25~37]...       ← 更大的一层
```

* **读放大低**：每层查一个文件就能定位，读延迟稳定；空间放大较低。
* **写放大高**：数据层层下沉时会被反复重写。
* **适合**：读多、更新多、对读延迟敏感的场景；写压力大时代价高。
* **注意**：L0 文件之间可能重叠，读时仍可能查多个 L0 文件。

### 3. TWCS（TimeWindowCompactionStrategy）——按时间归档

**一句话：按时间窗口分组，窗口内合并，跨窗口一般不合并；配合 TTL，过期窗口可整块丢弃。**

```text
窗口 10:00~11:00: [10:05][10:20][10:50] ──合并──▶ 一个 SSTable
窗口 11:00~12:00: [11:03][11:40]        ──合并──▶ 一个 SSTable
窗口 12:00~13:00: [12:10] ...           ──合并──▶ 一个 SSTable

不同窗口之间不互相合并；TTL 到期后可整块丢弃
```

* **过期回收高效**：TTL 到期的旧窗口整个 SSTable 直接丢弃，不用逐行删。
* **适合**：时间序列、日志、监控指标等追加写 + TTL 场景。
* **限制**：
  * 写入时间要大致递增，乱序写入或使用很旧的时间戳会打乱窗口边界；
  * 不适合频繁更新/删除，墓碑难跨窗口清理；
  * 查询跨越多个时间窗口时，每个窗口至少一个文件，读放大随窗口数增长；
  * 窗口太小文件多，窗口太大单个文件大、过期回收粒度粗。

### 对比总结

| 策略 | 通俗理解 | 读写取舍 | 典型场景 |
|---|---|---|---|
| **STCS** | 按大小摞，大小相近就合并 | 写便宜、读贵 | 写多读少、通用 |
| **LCS** | 按层摆，层内 key 范围不重叠 | 读便宜、写贵 | 读多、更新多、要求读延迟稳定 |
| **TWCS** | 按时间装盒，过期的整盒扔 | 写较便宜、依赖 TTL 和有序写入 | 时间序列 + TTL |

一句话记：**STCS 按大小攒，LCS 按层搬，TWCS 按时间归档。**

### 配置方式

按表指定，不同表可以用不同策略：

```sql
-- STCS
ALTER TABLE users WITH compaction = {
    'class': 'SizeTieredCompactionStrategy'
};

-- LCS
ALTER TABLE users WITH compaction = {
    'class': 'LeveledCompactionStrategy'
};

-- TWCS：按小时划分窗口
ALTER TABLE events WITH compaction = {
    'class': 'TimeWindowCompactionStrategy',
    'compaction_window_unit': 'HOURS',
    'compaction_window_size': 1
};
```

修改策略后，已有 SSTable 会按新策略逐步重写，不会立刻全部生效。

> 注：Cassandra 5.0 还引入了 UnifiedCompactionStrategy（UCS），这里只记录三种经典策略。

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
* 分布问题：分区键在默认的 Murmur3Partitioner 下按哈希分散，自增 id 作为分区键本身并不会集中到某些节点；但若使用按序分区器（ByteOrderedPartitioner），顺序值会落在相邻节点。另外用粗粒度时间值做分区键时，最新写入会集中到当前桶（写热点），用细粒度时间值则会切出大量小分区。关键还是分区键基数与单分区大小（见「分区键设计原则」）。

UUID 由算法生成，不依赖全局协调，长度足够长几乎可以保证唯一性，因此适合做分布式环境的主键。但要注意：如果每行都用随机 UUID 做分区键，虽然分布均匀，却会让数据切得过碎、失去按实体/时间分组的范围查询能力；是否用 UUID 做分区键仍取决于查询模式。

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





