# Longhorn — 分布式块存储

## 概述

Longhorn 是 CNCF 毕业项目，轻量级 K8s 原生分布式块存储。使用节点磁盘组成存储池，通过 CSI 驱动提供 PV。
相比 Mayastor + 自建 NFS Server，一个 Longhorn 就能同时提供 replicated 块设备 + 原生 RWX，且支持在线扩容。

**核心特性**

- 支持裸盘、分区、目录三种磁盘类型，新增磁盘后自动加入存储池
- 内置 RWX 支持：自动为每个 RWX PVC 创建 Share Manager（NFSv4 导出），无需手动管理 NFS Server
- Volume 在线扩容：扩 PVC 即可，底层自动处理
- 快照、备份、恢复原生支持
- Web UI 管理

---

## 组件详解

### Pod / Deployment

```
NAME                                   类型        节点分布        说明
longhorn-manager-xxxxx                 DaemonSet   每节点 1 个     管理大脑，监听 CR 变化、注册磁盘、调度卷、响应 WebUI
longhorn-csi-plugin-xxxxx              DaemonSet   每节点 1 个     CSI 驱动，处理 kubelet 的挂载/创建请求
engine-image-ei-xxxxx-xxxxx            DaemonSet   每节点 1 个     引擎镜像预热，确保节点上有 longhorn-engine 镜像
instance-manager-xxxxxxxx-xxxxxxxx     Pod         每节点 1 个     实际处理卷 I/O，管理 replica 文件读写
share-manager-pvc-xxxxxxxx-xxxx        Pod         按 RWX 卷创建   NFS 导出端，把 Longhorn 卷通过 NFSv4 暴露给多个 Pod
longhorn-ui-xxxxx                      Deployment  2 副本          Web 管理界面
longhorn-driver-deployer-xxxxx         Deployment  1 副本          部署 CSI 组件
csi-attacher-xxxxx                     Deployment  3 副本          K8s 内置 sidecar，处理 VolumeAttachment
csi-provisioner-xxxxx                  Deployment  3 副本          K8s 内置 sidecar，调用 CSI 驱动创建/删除卷
csi-resizer-xxxxx                      Deployment  3 副本          K8s 内置 sidecar，处理卷扩容
csi-snapshotter-xxxxx                  Deployment  3 副本          K8s 内置 sidecar，处理卷快照
```

**DaemonSet vs Deployment 的选择逻辑**

判断一个组件用 DaemonSet 还是 Deployment，核心看它是否需要访问节点本地资源：

| 需要访问节点本地资源的 -> DaemonSet | 不需要的 -> Deployment |
|---|---|

**DaemonSet 的原因**：
- **longhorn-manager**：操作本机磁盘（读写下 /var/lib/longhorn/、检测裸盘），管理本机的 instance-manager 进程，无法跨节点工作
- **longhorn-csi-plugin**：kubelet 只在本地节点调用 CSI 驱动挂载卷，每节点必须有一个 CSI Pod 等在那里
- **engine-image-ei-xxx**：预热引擎镜像到每个节点的容器运行时，确保 instance-manager 启动时有镜像可用

**Deployment 的原因**：
- **longhorn-ui**：纯前端，不接触节点资源，只通过 API 与 longhorn-manager 通信。做成 Deployment 可以任意调度、按需扩缩容、滚动更新
- **csi-provisioner / csi-attacher / csi-resizer / csi-snapshotter**：处理集群级别的操作（创建/删除/扩容/快照），与具体节点无关，多副本只是为了高可用
- **longhorn-driver-deployer**：一次性部署任务，负责把 CSI 组件部署到集群中，部署完就稳定运行

### 核心组件

#### longhorn-manager（大脑，每节点 1 个）

内部并排跑着十几个「控制器」，**每个控制器不是独立 Pod**，只是同一个进程里的一段 watch 循环：

| 控制器 | 盯的 CR | 负责 |
|---|---|---|
| 卷控制器 | `volumes.longhorn.io` | attach/detach 状态机、起引擎、补副本、更新 robustness |
| 副本控制器 | `replicas.longhorn.io` | 决定副本进程该不该活（通过 instance-handler 调 IM） |
| 引擎控制器 | `engines.longhorn.io` | 引擎进程生命周期 |
| 窗口控制器 | `sharemanagers.longhorn.io` | 建/删 SM Pod、维护 lease 工牌与 attachment ticket |
| IM 控制器 | `instancemanagers.longhorn.io` | 建/删 instance-manager Pod，上报其状态 |

日志里靠字段区分岗位：`controller=longhorn-volume` / `longhorn-replica` / `longhorn-share-manager`。同一条日志流里几个岗位各说各话是正常的。

#### instance-manager（手，每节点 1 个）

- 常驻 Pod，本身不读写任何数据；
- 只做一件事：按 longhorn-manager 的 gRPC 请求 fork 出 `longhorn replica` / `longhorn controller` 进程，并回报 IP、端口、状态；
- 这些进程是它的**子进程**：节点重启 → 容器重建 → 进程全部消失。**它不会自己去磁盘上把上次的副本「捡」回来**，只有收到创建请求才干活；

#### share-manager（窗口，每个 RWX 卷 1 个）

- **纯消费者，没有调度能力**，不命令任何人；
- 启动后只做一件事：轮询等待 `/dev/longhorn/<volume>` 出现（日志每 5 秒 `Waiting with nfs server start, volume is not attached`），出现后才格式化/挂载 → 起 NFS-Ganesha → 导出；
- **只有 NFS 起来之后才会去 acquire 工牌（lease）**——这一点是 RWX 死锁的关键前提。

#### 谁命令谁

| 角色 | 能命令谁 |
|---|---|
| longhorn-manager | 唯一的发令者：命令 IM 起/停进程，命令 K8s 建 SM Pod |
| instance-manager | 只执行，不做决策 |
| share-manager | 谁也不命令，只消费块设备 |

### Replica / Volume / Engine 概念

最容易混的一点：Longhorn 里「副本（replica）」同时指三样东西——磁盘上的一份数据、一个 CR 对象、一个正在跑的进程，它们不是一回事。

| 层 | 是什么 | 在哪 | 谁负责 |
|---|---|---|---|
| **数据** | `/var/lib/longhorn/replicas/<vol>-<hash>/` 下的 `volume.meta` + `volume-head-000.img`（稀疏文件）+ 快照文件 | 节点磁盘 | 没人主动管，进程打开时才「活」 |
| **进程** | `longhorn replica`（副本）、`longhorn controller`（引擎），两个普通进程 | instance-manager 容器内 | **instance-manager** 拉起 / 监控 / 杀掉 |
| **控制** | `replicas.longhorn.io`、`volumes.longhorn.io` 等 CR 的 `spec.desireState` | etcd / API Server | **longhorn-manager** 写 CR、调 IM 的 gRPC |

所以：`spec.desireState=running` 只是「想让它跑」，`status.currentState=running` 只是「上次汇报时它在跑」，**都不代表此刻真有一个进程**。判断有没有在跑只能看 `ps -ef | grep engine-binaries`、instance-manager 日志、`/dev/longhorn/`。

#### Volume / Engine / Replica 是同一份数据的三层视图

> 上面那张表说的是「副本」一个词的三种含义；下面换个角度，把 Volume / Engine / Replica 三个**对象**摆在一起看。

| 层 | 对象 | 一句话 | 落点 |
|---|---|---|---|
| **逻辑卷** | `Volume` CR（`volumes.longhorn.io`），外面套 K8s 的 PV/PVC | 纯逻辑描述：要一块多大的盘、几副本、什么访问模式。**本身不含数据，也不占空间** | 只在 etcd / API Server，没有本地实体 |
| **引擎** | `Engine`（`engines.longhorn.io` + `longhorn controller` 进程） | 把 N 份副本**合成一块盘**的那层：写时同时写所有副本，任一存活即可读 | 附着节点（RWX 时就是 SM 所在节点） |
| **副本** | `Replica`（`replicas.longhorn.io` + `.img` 目录） | 同一份数据的一份**拷贝**，完整落在某块磁盘上 | 各节点磁盘 |

「逻辑卷」是纯 CR：它是一张「说明书」，差不多是K8S侧的PV； 「引擎」是进程：它是「中间人」，把 N 份副本合成一块盘，它的表现形式是/dev/longhorn/<卷名>,实际的POD挂载的就是这个设备；「副本」是数据：它是一份真实的字节流，落在某块磁盘上。

数据方向：`Volume（逻辑）→ Engine（聚合）→ Replica（真实字节）`

观测方向：`Replica 的 .img → Engine 合并 → /dev/longhorn/<卷名> → Pod / NFS`

所以三者不是三种东西，而是**同一份数据的三个身份**：用户看到的是「卷」，内核看到的是「设备」，磁盘上躺的是「副本」，而引擎是让前两者成立的那一层。

#### `/dev/longhorn/<卷名>` 是什么

**它是引擎进程把多份副本抽象成「一块盘」之后，在本机露出来的入口**——一个块设备节点，不是数据本身。

- 引擎（`longhorn controller`，跑在卷所附着的节点上，RWX 时就是 share-manager 所在节点）把 N 个副本合成一块盘，`/dev/longhorn/<卷名>` 就是这块盘的名字；
- **一个卷只有一个设备**，不管配了几个副本——对外呈现的是引擎，不是副本；
- **数据不在里面**：字节仍在 `replicas/<vol>-<hash>/*.img`，这里只是入口；
- **生命周期跟着引擎走**：引擎活 → 设备在；引擎停 / 卷 detach / 节点重启 → 设备消失。所以「设备在不在」是**判断引擎是否真在跑的最硬指标**，比 CR 里的 `state: attached` 可靠；
- **谁在用它**：RWO 的普通 Pod 由 kubelet 挂进容器；RWX 的 share-manager 把它挂到 `/export/<卷名>` 再 NFS 导出。SM Pod 之所以要 `hostPath: /dev` 挂宿主机 `/dev`，就是为了能看见这个设备节点。

### Service

```
NAMESPACE        NAME                    类型        说明
longhorn-system  longhorn-frontend       ClusterIP   Longhorn Web UI 入口，暴露 80 端口
longhorn-system  longhorn-engine-manager ClusterIP   管理 instance-manager 的 gRPC 端点
longhorn-system  longhorn-csi            ClusterIP   CSI 驱动的 gRPC 端点（内部使用）
```

### StorageClass

| SC 名称 | Provisioner | 默认 | 访问模式 | 说明 |
|---|---|---|---|---|
| `longhorn` | `driver.longhorn.io` | 是 | RWO | 自动创建的默认 SC，2 副本 |
| `longhorn-rwx` | `driver.longhorn.io` | 否 | RWX | 手动创建，2 副本，支持多 Pod 共享读写 |
| `longhorn-static` | `driver.longhorn.io` | 否 | RWO | 用于已存在的 Longhorn 卷导入 |

### 关键 CRD

Longhorn 通过自定义资源（CRD）管理所有状态，核心的有：

| CRD | 作用 | 查看命令 |
|---|---|---|
| `nodes.longhorn.io` | 每个 Longhorn 节点。记录节点上的磁盘列表、调度状态、资源使用 | `kubectl -n longhorn-system get nodes.longhorn.io` |
| `volumes.longhorn.io` | 每个 Longhorn 卷。记录卷大小、副本数、健康状态、所在节点 | `kubectl -n longhorn-system get volumes.longhorn.io` |
| `replicas.longhorn.io` | 每个副本。记录副本在哪个节点的哪个磁盘上、是否健康 | `kubectl -n longhorn-system get replicas.longhorn.io` |
| `engineimages.longhorn.io` | 卷引擎镜像版本管理 | `kubectl -n longhorn-system get engineimages.longhorn.io` |
| `instancemanagers.longhorn.io` | instance-manager 实例 | `kubectl -n longhorn-system get instancemanagers.longhorn.io` |
| `sharemanagers.longhorn.io` | Share Manager（RWX 导出实例） | `kubectl -n longhorn-system get sharemanagers.longhorn.io` |
| `backups.longhorn.io` / `backupvolumes.longhorn.io` | 备份相关 | `kubectl -n longhorn-system get backups.longhorn.io` |

修改 `nodes.longhorn.io` 的 `spec.disks` 就是添加/移除磁盘的入口。

---

## 核心流程

### 体系架构：三层解耦

Longhorn 的 RWX 由三个独立层组成，**每层可以独立调度到不同节点上**：

```
用户层           App Pod A (node2)         App Pod B (node3)
                    \                        /
                     \______ NFSv4 _________/
                            (ClusterIP)
                            |
导出层            Share Manager Pod (可在任意节点)
                    | 内含 NFSd，挂载 Longhorn block volume
                    | 宕机后自动在其他节点重建
                    |
                    | iSCSI（跨节点网络访问）
                    |
存储层         replica 1 (node1 磁盘)    replica 2 (worker-1 磁盘)
```


**关键性质：三层不绑定。**
- Share Manager 不需要和 replica 在同一节点，它通过 iSCSI 跨节点访问
- App Pod 不需要和 Share Manager 在同一节点，它通过 NFS ClusterIP 跨节点访问
- 即使 Share Manager 所在节点宕机，Longhorn 会在另一个节点重建它，挂载同一个 volume 继续导出
- **2 节点限制**：replica 必须 ≤ 节点数（我们设 2），Share Manager 和 App Pod 可以跑在任一节点上

**注意**，Share Manager只是挂载了Longhorn卷，并通过NFSv4导出数据，它不是利用Longhorn来提供自己的存储和SC，这和Mayastor + NFS方案不同。

```
  用户创建 PVC (RWX, longhorn-rwx)
          │
          ▼
  Longhorn 卷 (block device, 2 replicas)
          │
          ▼
  Share Manager Pod ─── 内部挂载这个卷 (RWO 方式)
     (内含 NFSv4 Server)    │
                            │  通过 NFSv4 导出同一份数据
                            ▼
                    用户 Pod A (node1)
                    用户 Pod B (worker-1)
                    用户 Pod C (node1)

```

### 创建 RWX PVC 的完整流程

```
1. kubectl apply -f pvc.yaml
        │
        ▼
2. K8s API Server 收到 PVC 创建请求
        │  PVC 声明了 storageClassName: longhorn-rwx
        │  K8s 找到 Provisioner: driver.longhorn.io
        ▼
3. csi-provisioner（K8s 内置组件，跑在 Pod 里）
        │  通过 CSI gRPC 调用 Longhorn CSI 驱动的 CreateVolume()
        ▼
4. Longhorn CSI 驱动
        │  调用 longhorn-manager 的 API 请求创建卷
        ▼
5. longhorn-manager
        │  a. 检查当前磁盘池（nodes.longhorn.io），找出有足够空间的磁盘
        │  b. 根据 numberOfReplicas=2，挑选 2 个节点
        │  c. 创建 replicas.longhorn.io 资源（2 个 replica 对象）
        │  d. 通知对应节点上的 instance-manager 开始构建 .img 文件
        ▼
6. instance-manager（在目标节点上）
        │  在对应磁盘上创建 volume-head-000.img 稀疏文件（大小 = PVC容量）
        │  初始化 replica metadata，准备接收 I/O
        ▼
7. K8s 标记 PVC 为 Bound
        │  PV 创建完成，状态 = Available → Bound
        ▼
8. Pod 调度并挂载时：
        │  kubelet → csi-node（longhorn-csi-plugin 内）→ NodeStageVolume / NodePublishVolume
        │  卷通过 iSCSI 协议挂载到节点，再 bind mount 到 Pod
        ▼
9. 对于 RWX 卷（步骤 5 之后多一步）：
        longhorn-manager 创建 sharemanagers.longhorn.io CR
        → 在节点上拉起 share-manager-pvc-xxx Pod
        → Share Manager 把 Longhorn 卷通过 NFSv4 导出
        → 所有使用该 PVC 的 Pod 挂载 NFS 共享
```

### RWX 卷的 lease（工牌）生命周期

RWX 卷的「同一时刻只有一个写者」靠一张 **K8s 原生 Lease** 保证（`coordination.k8s.io/v1`，不是 Longhorn CR，也不是 SM 的字段）。它和 ShareManager 是 1:1，且**归 SM 所有**：

- 名字 = 卷名（`pvc-xxxx`），namespace = `longhorn-system`；
- `ownerReferences` 指向该卷的 `sharemanagers.longhorn.io` → **删 SM 会级联删掉 lease**；
- **只有 `rwx-volume-fast-failover = true` 时才会创建**；关掉则根本没有这个对象，也就没有后面的封条机制。

| 字段 | 含义 | 谁写 |
|---|---|---|
| `holderIdentity` | 当前在服务的节点名 | SM Pod 首次 acquire 时写 |
| `acquireTime` | 正式接管时间（资格证） | SM Pod acquire 时写；**被判定 delinquent 时清零 = 封条** |
| `renewTime` | 最后一次心跳 | SM Pod 秒级续期 |
| `leaseDurationSeconds` | 过期阈值，代码里固定 **7 秒** | 创建时写死 |
| `leaseTransitions` | 换过几次主人 | 每次易主 +1 |

**用途（就两件事）：**

1. **防双写 —— 决定「谁有资格写」**
   Volume跟ShareManager是1:1，但是网络变化/分区等特殊情况会误判旧的SM已经死掉，导致新SM在别的节点上起来并接管相同的volume，此时就出现了【双写】。所以要有一个「资格证」来判定谁有资格服务这个卷，**只有持有资格证的 SM 才能挂载卷**。
2. **快速发现失联 —— 决定「该不该换人」**
   没有它，只能等 K8s 认为节点 NotReady（默认 40 秒 + 5 分钟驱逐，约 6 分钟）。
   有了它，7 秒没打卡就能判定旧主人失联，立刻开始把 SM 搬到别处——这就是 `fast failover` 把恢复时间从 6 分钟压到 ~74 秒的全部原因。

> 它只决定「谁有资格服务」，不负责挂载、也不搬数据。真正把卷挂到某节点上的是 **attachment ticket + 引擎**，两者别混。

**状态迁移（跟着 SM 走）：**

```
① 创建 SM 时（status=starting）
     SM 控制器在准备 SM Pod 的同时，顺手建好这张 lease：
     holder 为空、两个时间戳都是零            ← 此时"没人值班"

② SM Pod 挂上 /dev/longhorn/<卷>、NFS 起来
     SM 自己 acquire：holder=<本节点>、acquireTime=now、renewTime=now
     （日志："Took lease for volume ... as holder node1"）

③ 运行期
     SM 秒级刷新 renewTime；K8s 侧就看 renewTime 是否超过 7s

④ 失联（节点宕机 / Pod 挂了 / 卷挂不上）
     renewTime 停住超过 7 秒
       └─ 发现者：longhorn-manager 的窗口控制器（每秒扫一遍所有 RWX 卷的 lease）
       └─ 它做两件事：
            1) 在那张 lease 上打标记：把 acquireTime 清零        ← 这就是"封条"
            2) 重建 SM Pod 时避开这台可疑节点（加反亲和）

⑤ 新 SM 在别的节点起来并 acquire
     holder 换人、acquireTime 写回 → 封条自动解除，leaseTransitions +1

⑥ 删除 SM CR
     ownerReferences 级联删除 Lease
```

**谁在读它：**

| 读的人 | 用途 |
|---|---|
| SM 控制器 | 判断是否失联、是否贴封条、SM Pod 该躲开哪个节点 |
| 副本控制器 / 实例处理 | `IsNodeDelinquent(node, volume)` → 该节点上的实例允不允许启动（见案例复盘） |

一句话：**`renewTime` 是心跳，`acquireTime` 是资格证；心跳断了就作废资格证，资格证作废后那台机器上的东西一律不许启动。**

### 修改 CR 时，longhorn-manager 如何响应

```
kubectl edit node.longhorn.io <node> -n longhorn-system
        │  修改 spec.disks，例如新增 /dev/sdb
        ▼
longhorn-manager（节点上的 Pod）
        │  Informer 机制监听到 nodes.longhorn.io 变化
        ▼
      ┌─ 验证：路径存在？读写权限？是否已被占用？
      │  如果是裸盘：检查是否有分区表/文件系统
      │  如果是目录：检查是否可写
      ▼
      验证通过后：
      │  在磁盘上初始化 Longhorn metadata
      │  （目录盘：创建 longhorn-disk.cfg / metadata 目录）
      │  （裸盘：写入 Longhorn 标识到设备头部）
      ▼
      更新 nodes.longhorn.io status
      │  status.diskStatus.磁盘路径.conditions → Ready
      │  storageAvailable / storageMaximum 更新
      ▼
      Longhorn 调度器现在可以在这个磁盘上安排 replica
```

这个过程**完全在线**，已有卷的 replica 不受影响。新增的磁盘只参与后续新卷的调度，或者当你扩展现有卷容量时才会被使用。

---

## 容量相关理论

### 容量字段速查

Longhorn 的容量字段分散在「磁盘 / 卷 / 设置」三层，名字相近但含义完全不同。先把这几张表当作索引，后面直接引用这些字段。

#### 磁盘级（`nodes.longhorn.io/<node>`）

| 字段 | 位置 | 含义 | 单位 |
|---|---|---|---|
| `storageMaximum` | `status.diskStatus.<diskID>` | 磁盘容量：`filesystem` 盘取文件系统总大小，`block` 盘取块设备大小 | 字节 |
| `storageReserved` | `spec.disks.<diskID>` | **账本上的**预留量：不计入 Longhorn 可分配池，留给宿主机/文件系统自己用 | 字节 |
| `storageAvailable` | `status.diskStatus.<diskID>` | 文件系统**当前真实空闲**字节（≈ `df` 的 available，向下取整到 100MiB） | 字节 |
| `storageScheduled` | `status.diskStatus.<diskID>` | 该盘上所有副本的**声明容量**之和（每个副本取所属卷的 `spec.size`） | 字节 |
| `scheduledReplica` | `status.diskStatus.<diskID>` | `storageScheduled` 的明细：`{replica 名: 声明字节}` | map |
| `diskPath` / `diskType` | `status.diskStatus.<diskID>` | 磁盘路径与类型（`filesystem` / `block`） | - |
| `allowScheduling` | `spec` 或 `spec.disks.<diskID>` | 是否允许往该节点/磁盘调度新副本 | bool |
| `conditions.Schedulable` | `status.diskStatus.<diskID>` | 物理闸的**结果**：`Available/Maximum < floor%` 时置 `False` | condition |

注意 `storageReserved` 只在 `spec` 里；`status.diskStatus` 中**没有**这个字段（那里只有 maximum / available / scheduled）。

#### 卷级（`volumes.longhorn.io/<volume>`）

| 字段 | 位置 | 含义 |
|---|---|---|
| `size` | `spec` | PVC 声明容量；创建 replica 时按它 `truncate` 稀疏文件 |
| `numberOfReplicas` | `spec` | 期望副本数（由 StorageClass 参数注入，之后可单卷改） |
| `actualSize` | `status` | 该卷实际写入的数据量（含快照）；REST API 中在 `controllers[0].actualSize` |
| `state` / `robustness` | `status` | `attached/detached/...` / `healthy/degraded/faulted/unknown` |
| `kubernetesStatus.pvcName` / `.namespace` | `status` | 反查 PVC（Longhorn 对象本身不带 StorageClass 名） |

卷级 `size` 与 `actualSize` 的物理含义（`.img` 稀疏文件、apparent vs allocated）见下一节「容量口径」。

#### 设置级（`settings.longhorn.io/<name>`）

| 设置 | 默认 | 作用 |
|---|---|---|
| `storage-reserved-percentage-for-default-disk` | 30 | **新节点**自动创建默认盘时，按该百分比算出 `storageReserved` |
| `storage-minimal-available-percentage` | 25 | 物理闸阈值，全集群一份，不能按节点覆盖 |
| `storage-over-provisioning-percentage` | 100 | 记账闸允许的声明总量相对池容量的比例（100 = 不超卖） |
| `default-replica-count` | 3 | StorageClass 未指定副本数时的默认值 |

#### 派生量与换算

```
storageMaximum (C)
├── storageReserved (R)          ← 宿主机预留，不参与 Longhorn 记账
└── Longhorn 池 = C − R
     ├── storageScheduled (S)    ← 已分配（按声明计）
     └── 账面可再调度 = C − R − S

storageAvailable (F) = C − 实际已用（宿主机 + Longhorn 数据 + 快照）
物理闸条件：F / C ≥ storage-minimal-available-percentage
```

| 想知道 | 公式（CR 字段） | 对应 metrics |
|---|---|---|
| 池容量 | `storageMaximum − storageReserved` | `longhorn_disk_capacity_bytes − longhorn_disk_reservation_bytes` |
| 池已分配 | `storageScheduled` | `longhorn_node_storage_scheduled_bytes` |
| 文件系统已用 | `storageMaximum − storageAvailable` | `longhorn_disk_usage_bytes` |
| Longhorn 实际数据 | `Σ(status.actualSize)`（v1 引擎每个副本一份全量） | `longhorn_volume_actual_size_bytes` |

#### 四个最容易混的点

1. **`storageAvailable` ≠ 可调度余量**：它是文件系统空闲；真正还能排多少是 `F − R − S`，且必须同时满足物理闸。
2. **`storageScheduled` ≠ 实际占用**：按 `spec.size` 记账，薄分配下可以差两个数量级（实测 118.0 GiB 声明 / 5.0 GiB 实际）。
3. **`storageReserved` 不是物理隔离**：共享文件系统时宿主机仍可能写穿预留区，它只影响 Longhorn 的记账与调度。
4. **单位全是字节**：CR、REST API、metrics 都如此；Longhorn UI 显示 GiB，命令输出要自己除 1024³。

### 容量口径：声明大小 vs 实际占用

目录型磁盘上，一个 replica 目录通常包含：

```
volume.meta
volume-head-000.img            # 当前活动文件（编号会递增）
volume-snap-<id>.img           # 普通快照
volume-snap-expand-<bytes>.img # 扩容前自动打的快照
```

同一个 `.img` 有两种「大小」，不要混用：

| 口径 | 查看方式 | 含义 |
|---|---|---|
| 逻辑大小（apparent size） | `ls -lh`、`stat -c %s`、`volume.meta` 的 `Size` | 卷的声明容量。稀疏文件创建时就按这个大小 `truncate`，等于 Longhorn `volumes.longhorn.io` 的 `.spec.size` |
| 实际占用（allocated） | `du -h`、`stat -c %b`（已分配块数） | 真正写到磁盘、已经分配块的字节数；没写到的稀疏区间不计 |

所以 `du` 远小于 `ls` 是正常的：

- `ls -l volume-head-*.img` 看到的是「这块虚拟盘有多大」= PVC 声明容量；
- `du -sh replicas/<vol>-<hash>/` 看到的是「这些文件实际占了多少盘」≈ Longhorn CR 里的 `status.actualSize`；
- Longhorn UI 里的 `Size` 对应前者，`Actual Size` 对应后者。

几个容易踩的点：

- **不要用整个 replica 目录的 `du` 判断卷大小**：目录里除了 head 还有快照，`du` 是 head + 所有快照实际块的总和；`du --apparent-size` 更会把所有文件的逻辑大小相加（例如 15G 的 head + 10G/10G 的旧快照 = 36G），没有实际含义。
- **扩容会留下旧大小的快照**：`volume-snap-expand-<目标字节数>.img` 的大小是**扩容前**的 size。例如 10GiB 扩到 15GiB，目录里会出现 10G 的 snap 和 15G 的 head；只有 head 的 `ls` 大小会跟随 `spec.size` 更新。
- **调度按逻辑大小算**：Longhorn 的 `storageScheduled` 使用 `.spec.size`，不是 `du`；`df` 的空闲字节约等于 Longhorn 的 `storageAvailable`（文件系统盘向下取整到 100MiB），但「能调度多少」还要扣掉 `storageReserved`、受 `storageMinimalAvailablePercentage` 限制（见下文「记账闸与物理闸」）。因此「声明很大、实际几乎没写」是允许的（thin provisioning）；但真写满时仍同时受物理盘和声明大小限制，超过 `spec.size` 会报 `No space left on device`。
- **删除快照/清理数据**只会让 `du` / `actualSize` 下降，`spec.size` 不变；缩容仍然不支持。

快速核对：

```bash
# 声明容量（字节）与 head 文件
cat /var/lib/longhorn/replicas/<volume>-<hash>/volume.meta
ls -lh /var/lib/longhorn/replicas/<volume>-<hash>/volume-head-*.img

# 实际占用（含快照）
du -sh /var/lib/longhorn/replicas/<volume>-<hash>/

# Longhorn 侧的逻辑大小 / 实际大小
kubectl -n longhorn-system get volumes.longhorn.io \
  -o custom-columns='VOLUME:.metadata.name,PVC:.status.kubernetesStatus.pvcName,SIZE:.spec.size,ACTUAL:.status.actualSize'
```



### 记账闸与物理闸

本节涉及的字段定义见上一节「容量字段速查」，这里只讲判断逻辑。

「这块盘还能不能再放一个 replica」由两道**互相独立**的判断决定，任何一道拦下，该磁盘都会停止接收新副本：

| | 记账闸（按声明） | 物理闸（按实际） |
|---|---|---|
| 判断依据 | `storageScheduled`：该盘上所有副本 `.spec.size` 之和（声明容量，不是 `du`） | `storageAvailable`：文件系统**真实空闲**字节 |
| 阈值 | `(storageMaximum − storageReserved) × overProvisioning%` | `storage-minimal-available-percentage`（默认 25） |
| 触发条件 | 新增副本后超出预算 | `storageAvailable / storageMaximum < floor%` → 磁盘 `Schedulable=False` |
| 受影响的因素 | 卷声明容量的累积 | 宿主机写盘、快照膨胀、副本重建、Longhorn 数据实际增长 |
| 示例（`C = 1875.7 GiB`、`R = 30%`） | 已声明 118.0 GiB / 上限 1313.0 GiB | 已用 6.2%–8.4% / 阈值 75% |

Longhorn UI 节点列表的列可以直接对上：

- **Size** = `storageMaximum − storageReserved`（Longhorn 池）
- **Allocated** = `storageScheduled / ((storageMaximum − storageReserved) × overProvisioning% / 100) × 100%`
- **Used** = `(storageMaximum − storageAvailable) / storageMaximum`

> 两条闸都只影响「新副本落盘」，**不会阻止已有卷继续写入**。已有卷可以一直写到物理盘 100%，届时该节点上的副本会 `ENOSPC` / faulted。真正兜底的是监控告警，而不是这两条阈值。

#### 两者不是叠加关系

设磁盘容量 `C`、宿主机实际占用 `H`（含 openebs localpv、docker 镜像等）、Longhorn 实际数据 `D`：

```
物理闸:  H + D ≤ (1 − floor%) × C   →  Longhorn 实际最多长到 (1 − floor%) × C − H
记账闸:  Longhorn 声明 ≤ (C − R) × overProvisioning%
```

以 `C = 1875.7 GiB`、`R = 30% = 562.7 GiB`、`floor = 25%`、`overProvisioning = 100%` 为例：

| 量 | 值 |
|---|---|
| 记账闸上限（Longhorn 池） | `1875.7 × 70%` = **1313.0 GiB** |
| 物理闸允许 Longhorn 实际长到 | `1875.7 × 75% − H` |
| 若 `H = 30% × C`（562.7 GiB） | Longhorn 实际最多 **844.1 GiB** |
| 差额（声明了但兑现不了） | **468.9 GiB**（正好是 floor 那 25%） |

所以 `storageReserved` 和 `minimal-available` 不是「30% + 25% = 55% 的保护」，而是两个维度各自生效。宿主机把预留区吃掉时，Longhorn 的物理天花板被同步压低，但记账闸不变——**声明容量会大于物理可兑现容量**。

#### storageReserved 怎么算才不超卖

希望「声明容量 ≈ 物理可兑现容量」时：

```
storageReserved = 宿主机预算 H + floor% × C
Longhorn 池     = (1 − floor%) × C − H
```

| 口径 | storageReserved | Longhorn 池 | 物理可兑现 |
|---|---|---|---|
| 只给宿主机留 30% | 562.7 GiB | 1313.0 GiB | 844.1 GiB（缺口 468.9） |
| 诚实账本 | 1031.6 GiB | 844.1 GiB | 844.1 GiB |

三种取舍：

1. **独立分区 / 独占裸盘（推荐）**：把整块盘挂到 `/var/lib/longhorn`（或 `diskType: block` 独占）。宿主机不再共享，`storageReserved` 可设为 0（或很小），物理闸只保护 Longhorn 自己，账面与物理天然一致。
2. **共享盘 + 诚实账本**：按上式设 `storageReserved`，接受池容量变小，换取「排得下就写得下」。
3. **共享盘 + 激进账本**：保持较小的 `storageReserved`，依赖「实际/声明比很低」（实测 118.0 GiB 声明 / 5.0 GiB 实际 ≈ 4%），但必须配磁盘水位告警和宿主机侧配额，否则宿主机增长会直接吃穿物理闸。

#### filesystem 盘的逻辑隔离

目录型磁盘（`diskType: filesystem`，即 `/var/lib/longhorn` 只是某个文件系统上的一个目录）没有分区边界，宿主机和 Longhorn 共享同一个文件系统。这种情况下**可以用记账闸在逻辑上把一块盘切成两段**：

```
[0, storageReserved)                    宿主机（系统、docker、openebs localpv、日志…）
[storageReserved, storageMaximum]       Longhorn 池（Σ 声明容量上限）
```

- 想让 Longhorn 最多只占 40%，就令 `storageReserved = 60% × C`（`overProvisioning = 100` 时）：
  ```
  storageReserved = (1 − Longhorn 目标占比) × C      （overProvisioning = 100）
  ```
- 它为什么能当「隔离」用：调度器保证该盘 `Σ 声明 ≤ C − R`，而每个卷的写入又受自身 `spec.size` 约束，所以在**没有大量快照膨胀**时，Longhorn 的物理占用也被近似钉在 `C − R` 以内，宿主机因此得到 R 的保护区。
- **方向是不对称的**：
  - 能挡住 Longhorn 挤占宿主机 ✅（Longhorn 自己记账、自己守规矩）
  - 挡不住宿主机挤占 Longhorn ❌（宿主机不参与 Longhorn 记账，写穿 R 只会让物理闸停止**新调度**，已有的卷照写不误）
- **快照会削弱上限**：快照是写时复制增量，多快照叠加后实际占用可能超过声明容量，而 `storageScheduled` 不含快照。
- 因此它是**调度层配额**，不是内核强制配额：
  - 适合宿主机占用可预测、可控（少量系统文件 + docker + 日志）且愿意用监控兜底的场景；
  - 要双向硬隔离，仍然只能靠独立分区 / 独占裸盘（或对目录所在的文件系统做 quota/project quota）；
  - 若同时还要求「声明不超卖」，`R` 还要再加回物理闸余量，即上一小节的 `R = H + floor% × C`。

> 一句话：filesystem 盘上，`storageReserved` 就是给宿主机划的**逻辑保护区**——把 Longhorn 关进笼子可以，把宿主机关进笼子不行。

#### 查看

```bash
# 三个相关全局阈值
kubectl -n longhorn-system get settings.longhorn.io \
  storage-minimal-available-percentage storage-over-provisioning-percentage \
  storage-reserved-percentage-for-default-disk

# 每块盘的容量四件套（字节），池已分配按 overProvisioning=100 计算
curl -s http://longhorn-backend.longhorn-system:9500/v1/nodes | python3 -c '
import sys,json
for n in json.load(sys.stdin)["data"]:
    for did,d in (n.get("disks") or {}).items():
        c=d["storageMaximum"]
        print("%-9s %-32s 已用=%5.2f%%  池已分配=%6.2f%%" % (
            n["id"], did,
            (c-d["storageAvailable"])/c*100,
            d["storageScheduled"]/(c-d["storageReserved"])*100))
'
```

## Longhorn API

### 谁提供：longhorn-manager

每个节点跑一个 `longhorn-manager` Pod（2/2：`longhorn-manager` 主容器 + `pre-pull-share-manager-image` sidecar）。它是控制面的执行者——监听 CR、驱动 replica/engine、维护磁盘状态，同时**对外暴露一个 HTTP 服务**：

| 端口 | 名称 | 用途 |
|---|---|---|
| 9500 | manager | REST API `/v1/...` + Prometheus `/metrics` |
| 9502 | admission-wh | 准入 webhook |
| 9503 | recov-backend | 数据恢复后端（DR/backup） |



> 9500 **没有鉴权**：集群内任何 Pod 都能读写（`diskUpdate`、`attach`、`detach`、删除卷…）。对外暴露必须自己加 NetworkPolicy / 网关。

API 是 hypermedia 风格：根路径 `/v1` 返回所有 collection 的链接，`/v1/schemas` 自描述每个类型的字段和允许的方法；写操作大多通过 `?action=<name>` 子资源完成。

### 主要端点

| 端点 | 方法 | 返回什么 |
|---|---|---|
| `/v1/nodes` | GET | 所有节点；`disks` 已把 **spec + status 合并**：`path`/`allowScheduling`/`storageReserved`（来自 spec）+ `storageMaximum`/`storageAvailable`/`storageScheduled`/`scheduledReplica`/`conditions`（来自 status） |
| `/v1/nodes/{node}` | GET / PUT | 单节点；`PUT ?action=diskUpdate` 可改磁盘的 `storageReserved`/`allowScheduling`/`tags` |
| `/v1/volumes` | GET / POST | 所有卷；每卷含 `size`、`numberOfReplicas`、`state`、`robustness`、`replicas[]`、`controllers[]`、`kubernetesStatus` |
| `/v1/volumes/{id}` | GET / DELETE | 单卷详情；`controllers[0].actualSize` 就是实际占用 |
| `/v1/volumes/{id}?action=...` | POST | `attach`、`detach`、`expand`、`updateReplicaCount`、`snapshotCreate`、`snapshotPurge`、`salvage` 等 30+ 个动作 |
| `/v1/settings`、`/v1/settings/{id}` | GET / PUT | 全局设置；PUT 只改 `{"value": "..."}` |
| `/v1/events` | GET | Longhorn 事件 |
| `/v1/schemas` | GET | 类型定义、字段、可用方法（自描述，适合排查字段名） |
| `/metrics` | GET | Prometheus 指标（与 REST 同端口） |

> **没有** `/v1/replicas`、`/v1/engines` 这两个 collection：根链接里虽然列出来了，实际访问返回 404。副本和引擎只能从 `/v1/volumes[].replicas[]` / `controllers[]` 里取。

### 返回示例

节点（`/v1/nodes`，节选）：

```json
{
  "id": "node1",
  "allowScheduling": true,
  "disks": {
    "default-disk-be266eee436cabd9": {
      "path": "/var/lib/longhorn/",
      "diskType": "filesystem",
      "allowScheduling": true,
      "storageReserved": 604203179212,
      "storageMaximum": 2014010597376,
      "storageAvailable": 1845388902400,
      "storageScheduled": 126701535232,
      "scheduledReplica": {
        "pvc-09dd67c8-...-r-c2ad10e6": 16106127360
      }
    }
  }
}
```

卷（`/v1/volumes`，节选）：

```json
{
  "id": "pvc-09dd67c8-ae87-4fae-9945-0dff4562da44",
  "size": "16106127360",
  "numberOfReplicas": 2,
  "state": "attached",
  "robustness": "healthy",
  "kubernetesStatus": {
    "namespace": "site-1",
    "pvcName": "frigate-pvc-data",
    "pvName": "pvc-09dd67c8-ae87-4fae-9945-0dff4562da44",
    "pvStatus": "Bound"
  },
  "controllers": [{ "actualSize": "327606272" }],
  "replicas": [
    { "name": "...-r-b54d3f75", "hostId": "worker-1", "diskPath": "/var/lib/longhorn/", "mode": "RW", "running": true },
    { "name": "...-r-c2ad10e6", "hostId": "node1",    "diskPath": "/var/lib/longhorn/", "mode": "RW", "running": true }
  ]
}
```

两个易错点：

- `size`、`actualSize` 在 JSON 里是**字符串**（`"16106127360"`），不是数字，解析时要转换；
- `actualSize` 不在卷对象的顶层，而在 `controllers[0]` 里；卷 `detached` 时 `controllers` 可能残留最后一次挂载的数值，不宜当作实时数据。

### 所有 StorageClass 的副本都会计入

API 返回的是 Longhorn 对象的**全集**，不区分创建来源：

- `/v1/volumes` 列出 `volumes.longhorn.io` 里的每一个卷，不管它由 `longhorn`、`longhorn-minio`、`longhorn-static` 还是手工 CR 创建；
- `storageScheduled` = 该盘上**所有**卷的副本声明容量之和，跨 StorageClass、跨 namespace 一并累加；`scheduledReplica` 给出逐副本的声明值；
- 每个卷的 `replicas[]` 是它自己的全部副本，副本数由该卷的 `numberOfReplicas` 决定，不同 SC 可以不同，API 一视同仁。




### 精度：声明到副本，实际到卷

| 口径 | API 字段 | 粒度 |
|---|---|---|
| 声明容量 | `volume.size` | 卷 |
| 声明容量（逐副本） | `node.disks[].scheduledReplica[<replica 名>]` | 副本 |
| 声明容量（按盘汇总） | `node.disks[].storageScheduled` | 磁盘 |
| 实际占用 | `volume.controllers[0].actualSize` | **卷**（API 不提供逐副本实际占用） |

要估算某块盘上 Longhorn 的真实数据量：把该盘 `scheduledReplica` 里的副本名对应回卷，累加它们的 `actualSize`（v1 引擎每个副本存一份全量）。



### 与 `/metrics` 的分工

| | REST API | `/metrics` |
|---|---|---|
| 数据范围 | 全局：所有节点、卷、副本 | 每个 manager 只导出自己视角：volume 指标按「卷当前挂载节点」**分片** |
| 配置类字段 | 有（`storageReserved`、`allowScheduling`、`path`…） | 无，只有数值 |
| 历史/告警 | 无（只有当前快照） | 有（Prometheus 存储，可做趋势和告警） |
| 适合 | 查询现状、做容量 API | 监控面板、告警、趋势 |

### `/metrics` 指标清单

与 REST API **同端口**（`http://<manager>:9500/metrics`），全部以 `longhorn_` 为前缀，当前版本实测 **50 个**（配置了 backup target 时会再多一个 `longhorn_backup_target_backup_volume_count`）。下表按用途分组（类型、标签均取自实测输出）。

#### 磁盘 / 节点存储

| 指标 | 类型 | 标签 | 含义 |
|---|---|---|---|
| `longhorn_disk_capacity_bytes` | gauge | `disk,node` | 磁盘容量（`storageMaximum`） |
| `longhorn_disk_reservation_bytes` | gauge | `disk,node` | 预留宿主机/系统的空间（`storageReserved`） |
| `longhorn_disk_usage_bytes` | gauge | `disk,node` | 文件系统已用（**含宿主机数据**） |
| `longhorn_disk_status` | gauge | `condition,condition_reason,disk,node` | 磁盘状态位，`condition=ready` / `schedulable` 时 1 |
| `longhorn_disk_health` | gauge | `disk,node` | SMART 健康（1 健康 / 0 异常） |
| `longhorn_disk_health_attribute_raw` | gauge | `attribute,attribute_id,disk,node` | SMART 原始属性值（温度、通电时间、坏道等） |
| `longhorn_node_storage_capacity_bytes` | gauge | `node` | 节点存储总容量 （所有磁盘 storageMaximum 之和） |
| `longhorn_node_storage_reservation_bytes` | gauge | `node` | 节点预留 |
| `longhorn_node_storage_scheduled_bytes` | gauge | `node` | 节点已分配（副本声明容量之和） |
| `longhorn_node_storage_usage_bytes` | gauge | `node` | 节点已用 |

#### 卷

| 指标 | 类型 | 标签 | 含义 |
|---|---|---|---|
| `longhorn_volume_capacity_bytes` | gauge | `node,pvc,pvc_namespace,volume` | 卷声明容量（`spec.size`） |
| `longhorn_volume_actual_size_bytes` | gauge | `node,pvc,pvc_namespace,volume` | 卷实际占用 |
| `longhorn_volume_state` | gauge | `node,pvc,pvc_namespace,volume,state` | 状态位：`attached/attaching/detached/detaching/creating/deleting` |
| `longhorn_volume_robustness` | gauge | `node,pvc,pvc_namespace,volume,state` | 健壮性位：`healthy/degraded/faulted/unknown` |
| `longhorn_volume_encrypted` | gauge | `node,pvc,pvc_namespace,volume` | 是否加密（1/0） |
| `longhorn_volume_last_backup_at` | gauge | `node,pvc,pvc_namespace,volume` | 最近一次成功备份的 Unix 时间戳，无备份为 0 |
| `longhorn_volume_read_iops`、`longhorn_volume_write_iops` | gauge | `node,pvc,pvc_namespace,volume` | 读/写 IOPS |
| `longhorn_volume_read_throughput`、`longhorn_volume_write_throughput` | gauge | `node,pvc,pvc_namespace,volume` | 读/写吞吐（Bytes/s） |
| `longhorn_volume_read_latency`、`longhorn_volume_write_latency` | gauge | `node,pvc,pvc_namespace,volume` | 读/写延迟（ns） |

#### 副本 / 引擎

| 指标 | 类型 | 标签 | 含义 |
|---|---|---|---|
| `longhorn_replica_info` | gauge | `data_engine,disk_path,node,replica,volume` | 副本静态信息，值恒为 1；可用来数副本分布 |
| `longhorn_replica_state` | gauge | `node,replica,volume,state` | 状态位：`running/stopped/starting/stopping/error/unknown` |
| `longhorn_engine_info` | gauge | `data_engine,engine,frontend,image,node,volume` | 引擎静态信息 |
| `longhorn_engine_state` | gauge | `engine,node,volume,state` | 引擎状态位 |
| `longhorn_engine_replica_mode` | gauge | `engine,mode,replica,volume` | 引擎报告的副本模式（`RW/WO/ERR`） |

#### 节点 / 组件自身资源

| 指标 | 类型 | 标签 | 含义 |
|---|---|---|---|
| `longhorn_node_count_total` | gauge | - | 节点数 |
| `longhorn_node_status` | gauge | `condition,condition_reason,node` | 节点状态位（Ready / Schedulable / …） |
| `longhorn_node_cpu_capacity_millicpu`、`longhorn_node_cpu_usage_millicpu` | gauge | `node` | 节点可分配 CPU / 已用（millicpu） |
| `longhorn_node_memory_capacity_bytes`、`longhorn_node_memory_usage_bytes` | gauge | `node` | 节点可分配内存 / 已用 |
| `longhorn_manager_cpu_usage_millicpu`、`longhorn_manager_memory_usage_bytes` | gauge | `manager,node` | longhorn-manager 自身开销 |
| `longhorn_instance_manager_cpu_requests_millicpu`、`longhorn_instance_manager_cpu_usage_millicpu` | gauge | `instance_manager,instance_manager_type,node` | instance-manager CPU 请求 / 使用 |
| `longhorn_instance_manager_memory_requests_bytes`、`longhorn_instance_manager_memory_usage_bytes` | gauge | `instance_manager,instance_manager_type,node` | instance-manager 内存请求 / 使用 |

#### 快照 / 备份

| 指标 | 类型 | 标签 | 含义 |
|---|---|---|---|
| `longhorn_snapshot_actual_size_bytes` | gauge | `snapshot,user_created,volume` | 单个快照的实际占用 |
| `longhorn_backup_target_backup_volume_count` | gauge | `backup_target` | 备份目标上的卷数量（未配置 backup target 时不出现） |

#### 运行时内部指标（一般不用）

| 指标 | 类型 | 说明 |
|---|---|---|
| `longhorn_workqueue_adds_total`、`longhorn_workqueue_retries_total` | counter | 各工作队列的入队 / 重试总数 |
| `longhorn_workqueue_depth`、`longhorn_workqueue_longest_running_processor_seconds`、`longhorn_workqueue_unfinished_work_seconds` | gauge | 队列深度、最长执行时间、卡住的工作 |
| `longhorn_workqueue_queue_duration_seconds`、`longhorn_workqueue_work_duration_seconds` | histogram | 排队 / 处理耗时 |
| `longhorn_rest_client_requests_total` | counter | 内部 API 调用计数（按 `code,method,host`） |
| `longhorn_rest_client_request_latency_seconds`、`longhorn_rest_client_rate_limiter_latency_seconds` | histogram | 内部 API 调用 / 限流延迟 |

#### 使用注意

- **按节点分片**：`disk_*`、`node_storage_*`、`node_*`、`replica_*` 只含本节点；`volume_*` 只含 engine 在本节点的卷（`detached` 卷按最后挂载节点）。所以 Prometheus 必须抓取**所有** manager Pod，单抓一个会缺卷、缺副本。
- **状态位是「每个状态一条序列」**：例如 `longhorn_volume_state{state="attached"}`、`longhorn_disk_status{condition="schedulable"}` 命中为 1、未命中为 0，判断时要写 `== 0` / `== 1`，不能只看指标名。
- **类型**：除 `workqueue_*` 和 `rest_client_*` 是 counter/histogram 外，其余都是 gauge；histogram 在没有观测数据时可能一条序列都不出现。
- **单位**：bytes、millicpu、seconds、ns，基本都体现在指标名里。

常用查询：

```promql
# 各节点池已分配占比（overProvisioning = 100 时）
longhorn_node_storage_scheduled_bytes
  / (longhorn_node_storage_capacity_bytes - longhorn_node_storage_reservation_bytes)

# 磁盘被物理闸标记为不可调度
longhorn_disk_status{condition="schedulable"} == 0

# 卷实际用量 / 声明用量
longhorn_volume_actual_size_bytes
longhorn_volume_capacity_bytes

# 副本不在 running（异常/停止/未知）
longhorn_replica_state{state!="running"} == 1
```

> 本集群已接入 Longhorn 指标：清单见 `deploy/longhorn/00-servicemonitor.yaml`（ServiceMonitor `longhorn-metrics`，`job=longhorn`，每节点一个 target）。已用 `metricRelabelings` 丢弃 `workqueue_*` / `rest_client_*` 内部指标，序列数从约 8900 降到约 400；`scrapeTimeout` 放宽到 25s 以容忍 manager 偶发的慢抓取。

## 磁盘管理

### 支持的磁盘类型

| 类型 | diskType 值 | 路径示例 | 说明 |
|---|---|---|---|
| 目录（文件系统） | `filesystem` | `/var/lib/longhorn/` | Longhorn 在目录里创建稀疏文件（`.img`）模拟块设备，适合利用空闲空间 |
| 裸块设备 | `block` | `/dev/sdb` 或 `/dev/nvme1n1` | Longhorn 直接接管整块磁盘，不依赖文件系统，性能更好 |

`filesystem` 和 `block` 可以混用，同一个卷的 replica 可以一个在目录盘上、一个在裸盘上，互相不受影响。

### 磁盘管理底层原理

Longhorn 在每个节点上跑一个 `longhorn-manager`，它做的事情就像一个轻量级的 LVM + iSCSI target：

```
裸盘 /dev/sdb ──┐
                ├──→ Longhorn 磁盘池 ──→ 副本 (replica)
目录 /var/lib/longhorn/ ──┘                     │
                                            ┌────┴────┐
                                            │  卷 A   │
                                            │ replica │
                                            │ (1G .img)│
                                            └─────────┘
```

- 对 **裸盘**：Longhorn 直接在上面创建稀疏文件作为 volume 数据
- 对 **目录**：Longhorn 在目录里创建稀疏文件（`volume-head-000.img`），这个文件会按需增长，最大到 PVC 声明的容量
- 每个卷有 N 个 replica（我们设的 2），每个 replica 是一个独立的 `.img` 文件，分布在不同的节点上
- 每个 replica `.img` 文件只能落在一张磁盘上，**不能跨磁盘拆分**。申请 600G 的 3 副本卷，要求每块盘剩余的可调度额度 ≥ 600G，即 `(storageMaximum − storageReserved) × over-provisioning% − storageScheduled` ≥ 600G，且物理空闲仍高于 `storage-minimal-available-percentage` 阈值（见上文「记账闸与物理闸」）
- 稀疏文件有硬上限，**就是 PVC 声明的容量**。写到上限时报 `No space left on device`，不能超
- 用户读写穿透到所有 replica，写入时数据同时写到所有健康的 replica，只要有任一 replica 存活数据就不丢

### 添加新磁盘

**新增磁盘三种方法，都是动态的，不影响已有卷的运行：**

#### 方法一：Longhorn Web UI（推荐）

1. 浏览器访问 Longhorn UI（`kubectl port-forward` 或 NodePort）
2. Node → 选择节点 → 点 ⋮ → Edit Disks
3. 点 Add Disk，填入路径和类型
4. Save

#### 方法二：kubectl

```bash
kubectl edit node.longhorn.io <node-name> -n longhorn-system
```

在 `spec.disks` 中新增一个 disk entry：

```yaml
spec:
  disks:
    /var/lib/longhorn/:              # 已有的目录盘
      allowScheduling: true
      diskType: filesystem
      path: /var/lib/longhorn/
      storageReserved: 0
      tags: []
    /dev/sdb:                         # 新增的裸盘
      allowScheduling: true
      diskType: block
      path: /dev/sdb
      storageReserved: 0
      tags: []
```

#### 方法三：新节点加入，自动创建默认 disk

新节点加入 K8s 集群后，只要满足条件就会自动被 Longhorn 纳入管理：

```bash
# 1. 安装依赖
apt install -y open-iscsi nfs-common
systemctl enable --now iscsid

# 2. 创建目录（默认路径 /var/lib/longhorn）
mkdir -p /var/lib/longhorn

# 3. 打标签触发自动创建默认 disk
kubectl label node <new-node> node.longhorn.io/create-default-disk=true

# 4. 验证
kubectl -n longhorn-system get nodes.longhorn.io -o wide
```

### 迁移/移除磁盘

如果某块盘要退役，Longhorn 支持 **eviction**，先把盘上所有 replica 迁到其他盘，迁移过程中卷不中断：

```bash
# 在 Longhorn UI 中操作
# Node → 选择节点 → Edit Disks → 在目标磁盘上勾选 Eviction Requested → Save
# Longhorn 会自动把这个盘上的 replica 逐个迁移到其他可用磁盘
# 迁移完成后，再物理移除磁盘
```

### 裸盘注意事项

- 裸盘不能有已有分区表或文件系统，加入前需清空：
  ```bash
  wipefs -a /dev/sdb
  ```
- 裸盘被 Longhorn 接管后，不能同时用于其他用途（如普通挂载）
- 裸盘没有文件系统层开销（无 ext4 journal、inode 等），IO 延迟略低于目录模式

---

## 前置条件

每个节点需要安装以下依赖：

```bash
# Longhorn CSI 依赖：iscsiadm
apt install -y open-iscsi

# 启动 iscsid 服务
systemctl enable --now iscsid

# NFS 客户端（nfs-common 已安装）
# 用于挂载 Longhorn 的 RWX Share Manager 导出的 NFS 卷
```

内核模块验证（一般默认已有）：

```bash
lsmod | grep -E 'iscsi_tcp|nfsv4'
```

## Helm 安装

### 1. 添加 Helm 仓库

```bash
helm repo add longhorn https://charts.longhorn.io
helm repo update
```

### 2. 创建专用数据目录

建议在每个节点上创建专用目录（比如利用根分区的空闲空间）：

```bash
mkdir -p /var/lib/longhorn
```

### 3. 安装 Longhorn

2 节点集群需要将默认副本数改为 2：

```bash
helm upgrade --install longhorn longhorn/longhorn --namespace longhorn-system --create-namespace \
  --set defaultSettings.replicaCount=2 \
  --set defaultSettings.createDefaultDiskLabeledNodes=true \
  --set persistence.defaultClassReplicaCount=2 \
  --set csi.kubeletRootDir=/var/lib/kubelet \
  --timeout 10m
```

说明：
- `defaultSettings.replicaCount=2` — 全局默认副本数，2 节点集群必须设 ≤ 节点数
- `persistence.defaultClassReplicaCount=2` — 默认 StorageClass 的副本数
- `createDefaultDiskLabeledNodes=true` — 只在使用 `node.longhorn.io/create-default-disk=true` label 的节点上自动创建默认 disk

### 4. 给节点打标签

只有打了标签的节点才会被 Longhorn 纳入默认 disk 管理：

```bash
kubectl label node node1 node.longhorn.io/create-default-disk=true
kubectl label node worker-1 node.longhorn.io/create-default-disk=true
```

### 5. 验证

```bash
kubectl -n longhorn-system get pods -w
```

所有 pod Running 后，确认 Longhorn UI 可访问：

```bash
kubectl -n longhorn-system port-forward svc/longhorn-frontend 8080:80
# 浏览器打开 http://localhost:8080
```

---

## 创建 RWX StorageClass

安装后 Longhorn 会自动创建默认 StorageClass `longhorn`，但它是 RWO 的。
需要为 RWX 创建独立的 StorageClass。**注意参数值必须用引号包裹，否则 API server 会报错**：

```bash
kubectl create -f - << 'JSONEOF'
{
  "apiVersion": "storage.k8s.io/v1",
  "kind": "StorageClass",
  "metadata": { "name": "longhorn-rwx" },
  "provisioner": "driver.longhorn.io",
  "allowVolumeExpansion": true,
  "parameters": {
    "numberOfReplicas": "2",
    "staleReplicaTimeout": "2880",
    "fsType": "ext4",
    "dataLocality": "best-effort"
  },
  "reclaimPolicy": "Delete",
  "volumeBindingMode": "Immediate"
}
JSONEOF
```

---

## 用户使用 Longhorn

用户只需要关心三个步骤：创建 SC（一次性的）、创建 PVC、创建 Deployment。

### 1. 创建 RWX StorageClass（仅首次）

Helm 安装后会自动生成 longhorn SC（RWO），但 RWX 的 SC 需要手动创建一次：

```bash
kubectl create -f - << 'JSONEOF'
{
  "apiVersion": "storage.k8s.io/v1",
  "kind": "StorageClass",
  "metadata": { "name": "longhorn-rwx" },
  "provisioner": "driver.longhorn.io",
  "allowVolumeExpansion": true,
  "parameters": {
    "numberOfReplicas": "2",
    "fsType": "ext4",
    "dataLocality": "best-effort"
  },
  "reclaimPolicy": "Delete",
  "volumeBindingMode": "Immediate"
}
JSONEOF
```

### 2. 创建 PVC

```yaml
# my-data-pvc.yaml
apiVersion: v1
kind: PersistentVolumeClaim
metadata:
  name: my-app-data
  namespace: production
spec:
  accessModes:
    - ReadWriteMany
  storageClassName: longhorn-rwx
  resources:
    requests:
      storage: 10Gi
```

```bash
kubectl apply -f my-data-pvc.yaml
```

PVC 创建后，Longhorn 会自动在后台完成：
- 选择 2 个节点，在每个节点的磁盘上创建 replica（.img 文件）
- 如果是 RWX 卷，额外拉起一个 Share Manager Pod 做 NFSv4 导出
- PVC 状态变为 Bound

### 3. 创建 Deployment 使用 PVC

```yaml
# my-app.yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: my-app
  namespace: production
spec:
  replicas: 3
  selector:
    matchLabels:
      app: my-app
  template:
    metadata:
      labels:
        app: my-app
    spec:
      containers:
      - name: app
        image: nginx:latest
        volumeMounts:
        - name: data
          mountPath: /data
      volumes:
      - name: data
        persistentVolumeClaim:
          claimName: my-app-data
```

```bash
kubectl apply -f my-app.yaml
```

多个副本的 Pod 会被调度到不同节点（K8s 默认调度），所有 Pod 通过 NFSv4 共享同一份数据。

### 用户不需要关心的

- Share Manager 的创建和销毁
- replica 在哪些节点、哪些磁盘上
- 数据的同步复制
- 卷的挂载格式和协议

用户只需要声明"我要多大、什么模式、用哪个 SC"，剩下的 Longhorn 处理。

## 在线扩容

Longhorn 卷支持挂载状态下扩容，Pod 不需要重启。完整操作步骤、状态流转、排错与实测数据见 [../pvc-extend.md](../pvc-extend.md)。

要点：StorageClass 需 `allowVolumeExpansion: true`（默认 SC `longhorn` 与 `longhorn-minio` 均已开启），改 PVC 的 `spec.resources.requests.storage` 即可，在线/离线两条路径都支持；只能增不能减。副本数 2 时扩容 X，每个承载副本的节点 `storageScheduled` +X（实际磁盘按写入量稀疏增长，但调度按逻辑容量计）。

---

## 常用命令

### 集群状态

```bash
# 查看所有 Longhorn 组件的 Pod 状态
kubectl -n longhorn-system get pods -o wide

# 查看 StorageClass
kubectl get sc | grep longhorn

# 查看节点磁盘池
kubectl -n longhorn-system get nodes.longhorn.io

# 查看节点磁盘容量和使用量（详细）
kubectl -n longhorn-system get nodes.longhorn.io -o yaml | grep -E 'name:|path:|storage(Available|Maximum|Scheduled):'

# 查看卷列表
kubectl -n longhorn-system get volumes.longhorn.io -o wide

# 查看副本分布
kubectl -n longhorn-system get replicas.longhorn.io -o wide

# 查看 Share Manager（RWX 导出实例）
kubectl -n longhorn-system get sharemanagers.longhorn.io
```

### 磁盘管理

```bash
# 添加磁盘（编辑节点 CR）
kubectl edit node.longhorn.io <node-name> -n longhorn-system

# 触发磁盘 eviction（迁移 replica）
# 在 UI 中勾选 Eviction Requested，或通过 kubectl patch
kubectl patch node.longhorn.io <node-name> -n longhorn-system -p '{"spec":{"disks":{"/path/to/disk":{"evictionRequested":true}}}}' --type=merge
```

### 卷操作

```bash
# 创建 RWO PVC
kubectl apply -f - << 'EOF'
apiVersion: v1
kind: PersistentVolumeClaim
metadata:
  name: demo-rwo
spec:
  accessModes: [ReadWriteOnce]
  storageClassName: longhorn
  resources: { requests: { storage: 1Gi } }
EOF

# 创建 RWX PVC
kubectl apply -f - << 'EOF'
apiVersion: v1
kind: PersistentVolumeClaim
metadata:
  name: demo-rwx
spec:
  accessModes: [ReadWriteMany]
  storageClassName: longhorn-rwx
  resources: { requests: { storage: 1Gi } }
EOF

# 查看 PVC 状态
kubectl get pvc -A

# 在线扩容
kubectl patch pvc <pvc-name> -n <namespace> -p '{"spec":{"resources":{"requests":{"storage":"10Gi"}}}}'

# 删除 PVC（会自动清理卷和 replica）
kubectl delete pvc <pvc-name> -n <namespace>
```

### 调试

```bash
# 查看 longhorn-manager 日志
kubectl -n longhorn-system logs -l app=longhorn-manager

# 查看 CSI 插件日志
kubectl -n longhorn-system logs -l app=longhorn-csi-plugin

# 查看卷详细信息
kubectl -n longhorn-system describe volumes.longhorn.io <volume-name>

# 查看节点磁盘详情
kubectl -n longhorn-system describe nodes.longhorn.io <node-name>

# 端口转发访问 Longhorn UI
kubectl -n longhorn-system port-forward svc/longhorn-frontend 8080:80
# 浏览器打开 http://localhost:8080
```

### 验证 RWX

```bash
# 部署 2 副本测试应用，强制跨节点调度
kubectl apply -f - << 'EOF'
apiVersion: apps/v1
kind: Deployment
metadata:
  name: rwx-test
spec:
  replicas: 2
  selector:
    matchLabels: { app: rwx-test }
  template:
    metadata:
      labels: { app: rwx-test }
    spec:
      affinity:
        podAntiAffinity:
          requiredDuringSchedulingIgnoredDuringExecution:
          - labelSelector:
              matchLabels: { app: rwx-test }
            topologyKey: kubernetes.io/hostname
      containers:
      - name: alpine
        image: alpine:3.19
        command: ["sleep", "infinity"]
        volumeMounts:
        - name: data
          mountPath: /data
      volumes:
      - name: data
        persistentVolumeClaim:
          claimName: demo-rwx
EOF

# A 写，B 读
POD1=$(kubectl get pods -l app=rwx-test -o jsonpath='{.items[0].metadata.name}')
POD2=$(kubectl get pods -l app=rwx-test -o jsonpath='{.items[1].metadata.name}')
kubectl exec $POD1 -- sh -c 'echo "hello" > /data/test.txt'
kubectl exec $POD2 -- cat /data/test.txt
```

---

## 实际安装记录

**环境**

- 集群：2 节点（node1 + worker-1）
- 磁盘方案：根分区（/dev/sda3 ext4）有空闲空间，使用目录 `/var/lib/longhorn/`
- 安装时间：2026-07-17
- 版本：Longhorn v1.12.0

**安装步骤**

1. 每个节点安装 open-iscsi 并启动 iscsid：

```bash
apt install -y open-iscsi
systemctl enable --now iscsid
```

2. 每个节点创建数据目录：

```bash
mkdir -p /var/lib/longhorn
```

3. Helm 安装：

```bash
helm repo add longhorn https://charts.longhorn.io
helm repo update
helm upgrade --install longhorn longhorn/longhorn --namespace longhorn-system --create-namespace \
  --set defaultSettings.replicaCount=2 \
  --set defaultSettings.createDefaultDiskLabeledNodes=true \
  --set persistence.defaultClassReplicaCount=2 \
  --set csi.kubeletRootDir=/var/lib/kubelet \
  --timeout 10m
```

4. 节点打标签触发默认 disk 创建：

```bash
kubectl label node node1 node.longhorn.io/create-default-disk=true
kubectl label node worker-1 node.longhorn.io/create-default-disk=true
```

**安装过程遇到的问题和解决**

- Worker-1 节点 Longhorn manager CrashLoopBackOff：原因是未安装 open-iscsi。安装后重启 Pod 恢复。
- `staleReplicaTimeout` 参数在 YAML 中必须用引号包裹 `"2880"`，否则 Kubernetes API server 报 `cannot unmarshal number into Go struct field StorageClass.parameters of type string`。

**验证结果**

- `longhorn` StorageClass 自动创建，设为默认（`storageclass.kubernetes.io/is-default-class: true`）
- `longhorn-rwx` RWX SC 手动创建，验证通过
- RWX PVC 创建后自动 Bound，Share Manager Pod 自动拉起
- 两个 Pod 分别跑在 node1 和 worker-1，同时读写同一卷，数据一致
- PVC 删除后 Longhorn 自动清理 Share Manager

---

## 与现有 Mayastor + NFS 方案对比

| 项目 | Mayastor + NFS Server | Longhorn |
|---|---|---|
| 副本 | Mayastor replicated | 原生配置 |
| RWX | 手动部署 NFS Server + nfs-csi | 内置 Share Manager，自动创建 |
| 在线扩容 | 不支持 | 原生支持 |
| 新盘加给现有 RWX | 不行，必须起新 NFS Server | 直接 PVC resize |
| 管理界面 | Mayastor CLI + kubectl | Web UI + kubectl |
| 快照/备份 | 需额外工具 | 内置 |
| 运维复杂度 | 两层（Mayastor + NFS） | 一层 |

---


## 高可用与故障恢复

### Share Manager 的可用性方案

Longhorn 的 RWX 卷通过 Share Manager Pod 以 NFSv4 导出。当 Share Manager 所在节点宕机时，恢复时间取决于检测和迁移机制。

**两种机制对比：**

| 机制 | 依赖 | 恢复时间 | 误判风险 |
|---|---|---|---|
| K8s 默认节点驱逐 | node-monitor-grace-period(40s) + pod-eviction-timeout(5min) | ~6 分钟 | 低 |
| RWX Fast Failover (Lease 心跳) | Lease 健康检测，独立于 K8s 节点状态 | **~30-60 秒** | 略高（网络抖动可能误触发） |

### RWX Fast Failover 配置

```bash
# 开启 Lease 心跳检测（默认关闭）
kubectl -n longhorn-system patch settings.longhorn.io rwx-volume-fast-failover -p '{"value":"true"}' --type=merge

# 可选：缩短 K8s 节点检测时间（默认 40s）
# 在 /etc/kubernetes/manifests/kube-controller-manager.yaml 中修改：
# --node-monitor-grace-period=40s → 10s
# kubelet 自动重启 kube-controller-manager 静态 Pod
```

### 测试记录

**环境：** 2 节点集群（node1 + worker-1），Longhorn v1.12.0

**测试方法：** 在 node1 的 App Pod 中持续写入文件（每秒一次），拔掉 worker-1 网线模拟节点宕机，记录写入中断时长。

| 配置 | 恢复时间 | 说明 |
|---|---|---|
| 全部默认 | ~6 分钟 | 等 K8s 驱逐 + 重建 |
| 仅开启 rwx-volume-fast-failover | **~98 秒** | Lease 检测到迁移完成 |
| + node-monitor-grace-period=10s | **~74 秒** | 缩短节点状态检测时间 |

**74 秒的时间线（优化后）：**

```
00:00  写中断，节点断网
00:10  节点标记 Unknown（grace-period 10s）
00:30  Lease 检测到 Share Manager 失联（~20s 心跳超时）
00:40  Longhorn 开始迁移，旧 Pod 标记删除
00:50  新 Share Manager 调度到另一节点
00:55  容器启动（镜像已预拉，秒级）
01:00  NFSd 就绪
01:05  NFS 客户端自动重连
01:14  写入恢复，总中断约 74 秒
```

**结论：** 74 秒已接近当前架构的极限，主要瓶颈在 Lease 心跳超时周期（~20s）和 Pod 重建流程。对大多数业务场景（媒体共享、文件服务等）已经足够。

> **⚠️ 前提条件**：上面 74 秒成立的前提是「**另一节点上还有健康且运行中的 replica**」。如果故障发生前集群已经只剩一个节点的副本（例如另一个节点早已下线），那台节点一重启就会同时失去所有运行中的副本——这时不是「恢复慢」的问题，而是**根本恢复不了**（会被 delinquent 封条锁死）。见文末「案例复盘」。

## 案例复盘：单节点存活时重启该节点，RWX 卷永久卡死（2026-11-04）

### 环境

- 2 节点：node1（control-plane）+ worker-1
- 副本数 2，PVC 用的是默认 SC `longhorn`（`staleReplicaTimeout: "30"`）
- `rwx-volume-fast-failover = true`（Lease 7s 过期判定；NFS 客户端侧宽限 20s / 30s）
- 三个两副本的卷

### 现象

> **要回答的问题**：只是 node1 这一台机器重启了一次，为什么这三个旧 PVC 就从「可用」变成「永久不可用」？

```
worker-1   10-30 18:42 停止上报（NotReady），此后 4 天只有 node1 存活
node1      11-04 10:41 重启（这一点是整个事故的扳机）
```

重启后：

- 3 个 share-manager Pod 全部被重建到 node1，`Running` 但 `0/1`；
- SM 日志每 5 秒：`Waiting with nfs server start, volume is not attached`；
- `longhorn-manager` 日志每 30 秒：`Volume is attached but dependent resources are not opened`（`controller=longhorn-volume`，即卷控制器）；
- volume CR显示： `attached` + `robustness=unknown`，`Current Engine Node ID` 为空；
- replica CR显示：`desireState=running` 但 `currentState=unknown`、`ip` 为空。
- `ps -ef | grep engine-binaries` 找不到这三个卷的副本/引擎进程，`/dev/longhorn/` 下也没有它们的块设备；

**总结：当前运行中的副本数 = 0，导致SM无法工作，并且SM的lease过期导致longhorn-manager不会去IM中重建副本/引擎进程。**

### 根因：delinquent（「封条」）死锁

先看工牌（lease）：

```bash
kubectl -n longhorn-system get leases \
  -o custom-columns=NAME:.metadata.name,HOLDER:.spec.holderIdentity,ACQUIRE:.spec.acquireTime,RENEW:.spec.renewTime,DUR:.spec.leaseDurationSeconds
```

```
NAME               HOLDER  ACQUIRE  RENEW  DUR
pvc-ecca6ef4-...   node1   <nil>    <nil>  7
pvc-4cf6d5df-...   node1   <nil>    <nil>  7
pvc-e9e67200-...   node1   <nil>    <nil>  7
```

三张工牌的 `acquireTime` 全是 `<nil>`（正常卷这里会有一个时间戳）。`nil` 就是封条，触发条件是 SM 的 lease 超过 `leaseDurationSeconds`（实测对象里是 **7s**）没有续期——也就是「NFS 窗口失联超过 7 秒」。

**死锁链条：**

```
① node1 重启 → NFS 窗口随之消失 → 工牌 7s 没续期
     └─ longhorn-manager 刚重启完（不知道自己死过），盘点工牌：已过期 → 贴封条
        （封的是「工牌上记录的节点 node1」，不是 share manager 本身）

② 副本控制器：工牌可疑 + 可疑节点就是本机
     └─ 把 node1 上副本的 status.currentState 强制写成 unknown，并清空 IP / StorageIP

③ 副本控制器只在 currentState == stopped 时才调 instance-manager 创建进程
     └─ 现在是 unknown → 不发创建请求 → IM 里没有副本进程（其日志无 "Creating instance"）

④ 卷控制器起引擎前检查「有没有 running 的副本」
     └─ 一个都没有 → 直接 return，不创建引擎 → 没有 /dev/longhorn/<pvc>

⑤ share-manager 只等这个设备
     └─ 等不到 → NFS 不启动 → 0/1（它无权触发任何东西）

⑥ 封条只能靠「窗口开张后重新 acquire 工牌」解除
     └─ 窗口开张要设备，设备要引擎，引擎要副本，副本卡在 ②③ → 闭环
```

一句话：**longhoram-manager发现SM没有心跳则添加封条来「安全地搬家」；但这次搬家的目的地不存在（另一节点已下线），起点又被封条封住，于是永久停摆。**

对应的 v1.12.0 代码位置（`longhorn/longhorn-manager`）：

| 位置 | 逻辑 |
|---|---|
| `controller/instance_handler.go` `ReconcileInstanceState` | 只有 `status.CurrentState == stopped` 才会走到 `createInstance()` |
| 同上 `syncStatusWithInstanceManager` | `im == nil \|\| im 状态 unknown \|\| isDelinquent` → 强制 `unknown` 并清空 IP |
| `controller/volume_controller.go` `openVolumeDependentResources` | 遇到非 running 副本 → `return nil`，不创建引擎 |
| 同上 `reconcileAttachDetachStateMachine` | attached 分支只「尝试打开依赖资源」，失败仅打印告警 |
| `controller/share_manager_controller.go` | `markShareManagerDelinquent()` 把 lease `acquireTime` 清零 |

### 为什么这次不会自愈

- 封条只是「搬家」的第一步。第二步是：搬到另一个节点 → 新窗口干活 → 拿到工牌 → 封条自动失效；
- 本案例第二步无路可走：worker-1 已经下线 4 天，唯一存活的就是被封的 node1；
- 于是第一步做完了、第二步永远做不成，**没有任何超时、重试或重启能打破它**——等多久都不会好。

### 恢复步骤

```bash
# 删 share manager CR：级联清理 pod、lease、attachment ticket（都是 ownerRef 关系）
kubectl -n longhorn-system delete sharemanagers.longhorn.io pvc-ecca6ef4-a8e4-40a0-89bf-127d562f757f

# 观察顺序（按这个顺序出现就说明在恢复）
kubectl -n longhorn-system get volumes.longhorn.io -w          # unknown → detached → attaching → attached/degraded
kubectl -n longhorn-system logs -f instance-manager-<node1>    # "Creating instance ... type=replica" → type=engine
ls -l /dev/longhorn/                                          # 出现 /dev/longhorn/<pvc>
kubectl -n longhorn-system logs -f share-manager-pvc-<vol>     # "Starting nfs server, volume is ready for export"
kubectl -n longhorn-system get pod share-manager-pvc-<vol>     # 1/1
```

要点：

- **数据不会丢**：全程不删 `replicas.longhorn.io`，`/var/lib/longhorn/replicas/<vol>-<hash>/` 原地保留；副本进程重新启动只是「打开」已有文件（日志 `Opening replica: dir ..., state: closed`）；
- 删 SM CR 后，卷控制器（`ReconcileShareManagerState`）会自动重建它；
- 逐个卷处理，先拿最不关键的卷验证。

### 教训

1. **2 节点 + 2 副本时，单节点存活期间绝对不能重启该节点。** 副本必然一边一份，另一节点已下线时，重启 = 同时失去所有运行中的副本。
2. `staleReplicaTimeout` 单位是**分钟**。`30` 表示节点离线半小时就把远端副本判死，失去恢复窗口；默认 `2880` 更合理。
3. `rwx-volume-fast-failover` 的 7 秒过期判定非常灵敏，代价是会把「正在重启的自己」判成「死了的别人」。**只在 ≥3 节点集群里划算**，2 节点会把自己锁死。
4. 排查顺序（照抄即可）：
   ```bash
   kubectl -n longhorn-system get lease <pvc-name> -o jsonpath='{.spec.acquireTime}'   # 是否输出 null
   kubectl -n longhorn-system get replicas.longhorn.io -o wide    # currentState 是否 unknown
   kubectl -n longhorn-system logs <longhorn-manager> | grep 'dependent resources'
   kubectl -n longhorn-system logs <instance-manager> | grep 'Creating instance'
   ps -ef | grep engine-binaries; ls -l /dev/longhorn/
   ```
5. **`spec.desireState=running` ≠ 有进程，`status.started=true` 可能是残留。** 判断「活没活」只信 `ps` / IM 日志 / `/dev/longhorn/`。

## 注意事项

1. **2 节点集群**：所有副本数参数必须 ≤ 2，否则卷创建后一直 Pending
2. **dataLocality**：默认是 `disabled`（写远程副本），可改为 `best-effort` 减少延迟
3. **磁盘调度**：建议用 tag 区分 SSD/HDD，通过 StorageClass 的 `diskSelector` 参数控制
4. **新节点加入后，已有卷的 replica 不会自动迁移过去**，需要手动在 UI 里调整 replica 分布
5. **Replica 不能跨磁盘**：一个 replica 的 `.img` 文件必须完整落在一块磁盘上，Longhorn 不会跨盘拆分单个 replica。单卷逻辑大小受该磁盘 `storageAvailable` 与 `storageOverProvisioningPercentage` 约束，且 卷大小 × 副本数不能超过所有节点的可调度容量之和（按 `.spec.size` 调度，实际 `du` 可能远小于声明，见「容量口径」）
6. **PVC 容量是硬限制**：虽然 `.img` 文件是稀疏的（按需增长），但最大不能超过 PVC 声明的容量，写满后报 `No space left on device`
7. **升级**：Helm 升级会自动处理，建议先读 changelog
