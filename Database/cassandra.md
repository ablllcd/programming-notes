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

Cassandra 的数据只按主键（分区键 + 聚簇列）组织：给出分区键能直接定位到某台机器上的数据，**其他列在存储里没有任何位置信息**。

所以下面三种写法的命运完全不同：

```sql
create table users (
    id int primary key,
    name text,
    age int
);
```

```sql
SELECT * FROM users;                 -- 合法，全表读一遍
SELECT * FROM users WHERE id = 1;    -- 合法，直接定位
SELECT * FROM users WHERE age > 20;  -- 默认报错！
```

报错内容：

```
Cannot execute this query as it might involve data filtering and thus may have
unpredictable performance. If you want to execute this query despite the
performance unpredictability, use ALLOW FILTERING
```

注意两点：

- **全量扫描不是做不到，而是不让你在不知情的情况下踩坑。** 加上 `ALLOW FILTERING` 就能跑，只是它的代价和「数据总量」成正比，而不是和「结果量」成正比。
- `SELECT *` 和 `WHERE age > 20` 都要扫全表，但前者被允许、后者被拒。区别不在「扫多少」，而在「是否需要边扫边筛」——后者 Cassandra 无法预估会筛掉多少，也就无法预估代价，于是要求你显式签字。

### SAI 存储附加索引

SAI（Storage Attached Index，存储附加索引）是 Cassandra 5.0 引入的索引实现，可以理解为**每个数据文件自带一张小目录**：

- 不另开一本总账，而是在写 Memtable / flush 成 SSTable 时，顺手把索引写到数据旁边
- 数据文件删了、搬走了，索引跟着删、跟着搬，不用单独维护、不用重建
- 查询时把各个文件的索引合起来看，只读命中的那几行

**为什么加了 SAI 就能查 age**：不是这个条件变得合法了，而是多了一个能按 age 定位的结构。查询从「每台机器把每个分区的每一行都翻出来逐行判断」变成「先查索引拿到命中行的位置，再按位置取那几行」。

老索引做不到、SAI 能做到的：

| 能力 | 老二级索引 2i | SAI |
| --- | --- | --- |
| 磁盘开销 | 大（额外存一份） | 只比原数据多 20~35% |
| 数值范围查询 | 差 | 好 |
| 一次查询用多个索引 | 只能用一个 | 可以（多条件求交） |
| 复合分区键的单个子列 | 不能索引 | 能 |
| 向量相似检索 | 无 | 有 |

**基本用法**（需要 5.0+，`docker pull cassandra:latest` 即可，4.x 没有 SAI）：

```sql
-- 一个索引对应一列
CREATE INDEX age_idx ON demo.users (age) USING 'sai';

-- 字符串列可加选项：忽略大小写、Unicode 规范化、非 ASCII 转 ASCII
CREATE INDEX ctry_idx ON demo.users (country) USING 'sai'
  WITH OPTIONS = {'case_sensitive': 'false', 'normalize': 'true', 'ascii': 'true'};

-- 查询
SELECT * FROM users WHERE age <= 23;
SELECT * FROM users WHERE age <= 23 AND country = 'ITA';     -- 两个索引求交
SELECT * FROM users WHERE teams CONTAINS 'Team A';           -- 集合列
SELECT * FROM t ORDER BY vec ANN OF [0.1, 0.2, 0.3] LIMIT 3; -- 向量检索，LIMIT ≤ 1000

-- 查看索引构建状态
SELECT is_queryable, is_building FROM system_views.indexes
WHERE keyspace_name = 'demo' AND table_name = 'users';
```

**限制（容易踩的坑）：**

1. 一个索引只建在一列上，没有联合索引；一个查询里 `AND` 最多真正用上**两个**索引，再多就退回逐行后过滤。
2. 它仍然不是「全局索引」：索引每台机器各管各的，查询不带分区键时协调节点还是要问遍所有机器。**「先按主键建模」这条铁律没变。**
3. 列基数要当心：取值很少的列（如 `country`）散落在所有机器上，索引帮不上忙；`LIMIT` 大于匹配总数时还得把所有副本问完才能确认。
4. 只能用于 `SELECT`，不能拿索引列当 `UPDATE` / `DELETE` 的条件。
5. 只支持 `Murmur3Partitioner`（默认就是，别改）。
6. 单列分区键不需要也不允许建索引，会报 `InvalidQuery`。
7. 每表索引数有上限：`sai_indexes_per_table_failure_threshold`，默认 10 个。
8. 不是搜索引擎：它是过滤引擎，全文检索、模糊匹配、相关度排序该上 Elasticsearch。
9. 列名只允许字母、数字、下划线。

**什么时候用：** 表已按主键设计好，只是偶尔想多一个筛选维度（状态、地区、日期范围）；或想省掉冗余的「查询表」；或要做向量检索。不适合拿它替代查询驱动建模、实现「任意字段随便查」。

> 一句话：没有索引 Cassandra 也能扫，只是要你写 `ALLOW FILTERING` 明确签字；加 SAI 是把它从「逐行排查」变成「查目录定位」，代价从「和数据总量成正比」降到「和命中结果量成正比」——但前提是，你最好先告诉它在哪个分区。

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





