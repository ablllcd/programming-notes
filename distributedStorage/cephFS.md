# Rook + CephFS — 分布式共享文件系统

## 概述

CephFS 是 Ceph 的共享文件系统组件，提供原生 **RWX**（多 Pod 读写）能力。Rook 是 Ceph 在 K8s 上的 Operator，将 Ceph 的部署和管理完全 K8s 原生化。

**为什么用 CephFS 替代 Longhorn RWX**

Longhorn 的 RWX 通过 Share Manager（单 Pod NFS 导出）实现，Share Manager 所在节点宕机后需要约 74 秒恢复（Lease 检测 + Pod 重建）。CephFS 的 MDS（元数据服务器）是分布式主备架构，故障切换在秒级完成，无单点瓶颈。

**存储链路**

```
宿主机文件 → Loop → LVM LV → Rook OSD → Ceph Rados → CephFS
```

**核心特性**

- 原生 RWX：MDS 主备架构，无需额外导出层
- Rook 自动化：用 kubectl 管理 Ceph，Operator 自动处理故障迁移
- 支持多种存储后端：裸盘、分区、LVM LV
- 同时提供 CephFS（共享文件系统）和 RBD（块存储）两种 CSI
- 在线扩容支持
- Ceph Dashboard Web UI

---

## 组件详解

### Pod / Deployment

```
NAME                                               类型        节点分布        说明
rook-ceph-operator-xxxxx                           Deployment  1 副本          Rook 大脑，监听 CR 变化、管理 Ceph 集群生命周期
rook-ceph-mon-a/b/c                                Deployment  3 副本(各1节点)  Ceph Monitor，维护集群 Map 和状态
rook-ceph-mgr-a/b                                  Deployment  2 副本          Ceph Manager，管理 Dashboard、指标收集
rook-ceph-osd-N                                    Deployment  每 OSD 1 个     基于 LVM 逻辑卷的 OSD（实际存储引擎）
rook-ceph-mds-myfs-a/b                             Deployment  2 副本(主备)     CephFS 元数据服务器，处理文件目录操作
rook-ceph-osd-prepare-<node>                       Job         每新增节点 1 个  探查节点上的可用设备/卷
rook-ceph-crashcollector-<node>                    DaemonSet   每节点 1 个      收集 Ceph 崩溃日志
rook-ceph-exporter-<node>                          DaemonSet   每节点 1 个      Prometheus metrics 导出
csi-cephfsplugin-xxxxx                             DaemonSet   每节点 1 个      CephFS CSI 驱动，处理 kubelet 的挂载请求
csi-rbdplugin-xxxxx                                DaemonSet   每节点 1 个      RBD CSI 驱动
csi-cephfsplugin-provisioner-xxxxx                 Deployment  2 副本          CSI 外部 Provisioner，处理 PVC 创建
csi-rbdplugin-provisioner-xxxxx                    Deployment  2 副本          RBD 外部 Provisioner
rook-ceph-detected-version-xxxxx                   Job         一次性          探查 Ceph 镜像版本
```

**DaemonSet vs Deployment 的选择逻辑**

| 需要访问节点本地资源的 -> DaemonSet | 不需要的 -> Deployment |
|---|---|

**DaemonSet 的原因**：
- **csi-cephfsplugin / csi-rbdplugin**：kubelet 只在本地节点调用 CSI 驱动挂载卷，每节点必须有 CSI Pod
- **rook-ceph-crashcollector**：收集本机 Ceph 守护进程的崩溃日志
- **rook-ceph-exporter**：采集本机 Ceph 指标暴露给 Prometheus

**Deployment 的原因**：
- **rook-ceph-operator**：集群级控制面，不接触节点资源
- **rook-ceph-mon / mgr**：Ceph 控制面，通过 Ceph 内部网络通信
- **rook-ceph-osd**：虽然读写本地设备，但在 K8s 中以 StatefulSet 管理

### Mon 和 Mgr 的副本数说明

**Mon 为什么 3 个？** 

Mon 使用 Paxos 分布式共识协议，需要**大多数（多数派）**同意才能修改集群 Map。3 个 Mon 允许挂 1 个（2 > 1 多数派仍在），可以正常工作：

```
3 个 Mon: 允许挂 1 个，只要 2 个健康集群就能工作
2 个 Mon: 挂 1 个只剩 1 个，多数派丢失，整个集群锁死
1 个 Mon: 挂了就全挂，单点故障
```

所以最小高可用配置是 3 个，且必须部署在不同节点上（`allowMultiplePerNode: false`）。客户端只需要连上**任意 1 个 Mon** 就能拿到完整的集群 Map，拿到 Map 后直接读写 OSD，不再经过 Mon。如果连的那个 Mon 挂了，客户端会自动换一个重连。

**Mgr 为什么 2 个，而不是 3 个？**

Mgr **不参与任何一致性协议**，只是收集指标和管理接口（Dashboard、Prometheus 等）：

- **Mgr a**（active）— 当前工作的那个
- **Mgr b**（standby）— 热备，等 a 挂了接替

Mgr 挂了对数据读写无影响。如果两个 Mgr 节点都宕机了，只是 Dashboard 和自动平衡功能不可用，CephFS 本身照常运行。所以 2 个主备就够了，不需要 3 个。

**记忆：Mon 像"法院"（需要合议裁决，奇数人投票），Mgr 像"秘书"（一个干活一个备份，没秘书公司照转）。**

**Mon vs Mgr 对比总结**

| 维度 | Monitor (Mon) | Manager (Mgr) |
|---|---|---|
| 角色 | 集群控制面 | 集群辅助面 |
| 核心职责 | 维护集群权威 Map（Mon/OSD/MDS Map），Paxos 共识选主 | 收集运行时指标，运行 Dashboard、Prometheus、balancer 等模块 |
| 数据量 | 极小（几 MB，只有 Map 和 keyring） | 无持久化数据 |
| 挂了的影响 | **集群无法工作**，读写全停 | 数据读写照常，Dashboard 打不开，自动平衡失效 |
| 最少可用数 | 1（但有单点风险） | 1 |
| 建议生产配比 | **3**（奇数个，需多数派） | **2**（主备即可） |
| 客户端交互 | 客户端启动时连接 Mon 获取 Map，后续直接读写 OSD | 客户端不直接连 Mgr，只有管理员和 Dashboard 使用 |
| 是否参与数据路径 | 不参与 | 不参与 |

### Ready 列的含义

```
rook-ceph-mon-a-674f44f759-n8cls   2/2    Running
```

`2/2` 不是 2 个 Pod 副本，而是 **1 个 Pod 内含 2 个容器**：

```
Pod: rook-ceph-mon-a
  ├── 容器 1: mon            — Ceph Monitor 主进程
  └── 容器 2: log-collector  — Rook 的日志收集 sidecar
```

所以 3 个 Mon Pod 总共 6 个容器，不是 6 个 Pod。同理 CSI 插件 `3/3` 也是 1 个 Pod 内 3 个容器（csi-driver + registrar + liveness-probe）。

### Service

```
NAMESPACE    NAME                     TYPE       说明
rook-ceph    rook-ceph-mon-a         ClusterIP   Mon a 监听端口 (6789/3300)
rook-ceph    rook-ceph-mon-b         ClusterIP   Mon b
rook-ceph    rook-ceph-mon-c         ClusterIP   Mon c
```

每个 Mon 独立暴露 ClusterIP Service，CSI 驱动通过 Mon ClusterIP 连接 Ceph。

### StorageClass

| SC 名称 | Provisioner | 访问模式 | 说明 |
|---|---|---|---|
| `cephfs` | `rook-ceph.cephfs.csi.ceph.com` | RWX | 共享文件系统 |
| `ceph-rbd` | `rook-ceph.rbd.csi.ceph.com` | RWO | 块存储 |

### SC / CephFilesystem / Pool 的关系

这三层的关系是：

```
CephFilesystem (myfs)
  ├── metadataPool  ─── 存文件目录结构，副本数独立设置
  └── dataPools
        ├── pool: replicated-2  (size: 2)  ←── SC: cephfs-standard
        └── pool: replicated-3  (size: 3)  ←── SC: cephfs-critical
```

**关键规则**：
- CephFilesystem 可以定义**多个 data pool**，每个 pool 独立设置副本数（size）
- StorageClass 通过参数 `pool: myfs-<pool-name>` 指定使用哪个 pool
- 用户创建 PVC 时选择不同的 SC，就自动落到不同副本数的 pool 里

**RBD 同理**：
```
CephBlockPool (replicapool-2, size: 2)  ←── SC: ceph-rbd-standard
CephBlockPool (replicapool-3, size: 3)  ←── SC: ceph-rbd-critical
```

Rook **不会自动创建 StorageClass**，所有 SC 都是手动创建。Rook 只负责注册 CSI Provisioner，用户决定用什么 pool、副本数多少。

### 关键 CRD

| CRD | 作用 | 查看命令 |
|---|---|---|
| `cephclusters.ceph.rook.io` | Ceph 集群配置 | `kubectl -n rook-ceph get cephcluster` |
| `cephfilesystems.ceph.rook.io` | CephFS 文件系统 | `kubectl -n rook-ceph get cephfilesystem` |
| `cephblockpools.ceph.rook.io` | RBD 块设备池 | `kubectl -n rook-ceph get cephblockpool` |
| `cephfilesystemsubvolumegroups.ceph.rook.io` | CephFS CSI 子卷组 | `kubectl -n rook-ceph get cephfilesystemsubvolumegroup` |

---

## 核心流程

### 总体架构

```

                            MON Cluster
                            /          \ 
用户层       App Pod A (node1)       App Pod B (worker-2)
                     \                     /
                      \                   /
                       \                 /
元数据层      MDS (备) ──── MDS (主)
                       (mon 协调选主)

数据读写      ██████████   ██████████   ██████████
             OSD-0(n1)    OSD-1(w1)    OSD-2(w2)
                 |            |            |
              LVM LV       LVM LV       LVM LV
                 |            |            |
              Loop设备      Loop设备      Loop设备
                 |            |            |
             30G 文件       30G 文件      20G 文件
```

**关键性质**：
- MDS 主备切换由 Ceph Monitor 协调，秒级完成
- 数据直接写入 OSD，不经过 MDS（MDS 只处理元数据）
- OSD 故障时 Ceph 自动在其他 OSD 上重建副本

### 创建 RWX PVC 的流程

```
1. kubectl apply -f pvc.yaml (storageClassName: cephfs)
        │
        ▼
2. csi-cephfsplugin-provisioner（Deployment Pod）
        │  通过 CSI gRPC 调用 CephFS 驱动
        │  参数：fsName=myfs, pool=myfs-replicated
        ▼
3. CephFS CSI 驱动
        │  a. 用 admin 凭证连接 Ceph Monitor
        │  b. 在 CephFS 中创建子卷（subvolume）
        │  c. 返回 volume ID
        ▼
4. K8s 创建 PV, PVC Bound
        │
        ▼
5. Pod 调度后，kubelet 调用 NodePublishVolume
        │  csi-cephfsplugin（DaemonSet）执行挂载
        │  通过内核 ceph 驱动或 ceph-fuse 挂载到 Pod
        ▼
6. Pod 读写 CephFS → 直接访问 OSD（MDS 协助寻址）
```

### 与 Longhorn RWX 的关键差异

| 维度 | Longhorn RWX | CephFS |
|---|---|---|
| 导出层 | Share Manager (NFSv4 单点) | 无导出层，客户端直接访问 |
| 元数据 | NFS Server 管理 | MDS 主备 |
| 数据路径 | NFS → SM → iSCSI → Replica | 客户端 → OSD（MDS 查路径） |
| 故障切换 | Lease 检测 ~30s + 重建 ~70s | MDS 主备切换 ~秒级 |
| 客户端协议 | NFSv4 | 内核 cephfs / ceph-fuse |

---


## 部署流程

### 环境

- 集群：3 节点（node1 + worker-1 + worker-2），K8s v1.28.6
- OSD 存储：根分区（/dev/sda3 ext4）上空闲空间，通过 文件 → Loop → LVM LV 供 Ceph 使用
- Rook v1.17.0 + Ceph Squid v19.2.2

### 前置条件

三个节点上安装 LVM 工具：

```bash
apt-get install -y lvm2
```

### 1. 部署 Rook Operator

```bash
# 下载 Rook v1.17 部署清单
curl -sL https://raw.githubusercontent.com/rook/rook/v1.17.0/deploy/examples/crds.yaml -o crds.yaml
curl -sL https://raw.githubusercontent.com/rook/rook/v1.17.0/deploy/examples/common.yaml -o common.yaml
curl -sL https://raw.githubusercontent.com/rook/rook/v1.17.0/deploy/examples/operator.yaml -o operator.yaml

# 依序部署
kubectl create -f crds.yaml
kubectl create -f common.yaml
kubectl create -f operator.yaml
```

### 2. 准备 LVM 逻辑卷

**每个节点**创建 OSD 存储（注意：`dd` 实际写盘而不是 `fallocate`，避免稀疏文件导致的 LVM 空间计算问题）：

```bash
# node1 / worker-1（有 ~1.7T 空闲）
dd if=/dev/zero of=/var/lib/rook-storage.img bs=1M count=30720
losetup /dev/loop20 /var/lib/rook-storage.img
pvcreate /dev/loop20
vgcreate rook-vg /dev/loop20
lvcreate -l 100%FREE -n rook-lv rook-vg

# worker-2（~103G 空闲）
dd if=/dev/zero of=/var/lib/rook-storage.img bs=1M count=20480
losetup /dev/loop20 /var/lib/rook-storage.img
pvcreate /dev/loop20
vgcreate rook-vg /dev/loop20
lvcreate -l 100%FREE -n rook-lv rook-vg
```

### 3. 部署 CephCluster

创建 `cluster-lvm.yaml`：

```yaml
apiVersion: ceph.rook.io/v1
kind: CephCluster
metadata:
  name: rook-ceph
  namespace: rook-ceph
spec:
  cephVersion:
    image: quay.io/ceph/ceph:v19.2.2
  dataDirHostPath: /var/lib/rook
  mon:
    count: 3
    allowMultiplePerNode: false
  mgr:
    count: 2
    allowMultiplePerNode: false
    modules:
      - name: rook
        enabled: true
  dashboard:
    enabled: true
    ssl: true
  storage:
    useAllNodes: false
    nodes:
    - name: node1
      devices:
      - name: /dev/rook-vg/rook-lv
    - name: worker-1
      devices:
      - name: /dev/rook-vg/rook-lv
    - name: worker-2
      devices:
      - name: /dev/rook-vg/rook-lv
    config:
      storeType: bluestore
```

```bash
kubectl create -f cluster-lvm.yaml
```

### 4. 创建 CephFS

创建 `filesystem.yaml`：

```yaml
apiVersion: ceph.rook.io/v1
kind: CephFilesystem
metadata:
  name: myfs
  namespace: rook-ceph
spec:
  metadataPool:
    replicated:
      size: 2
      requireSafeReplicaSize: false
  dataPools:
    - name: replicated
      failureDomain: host
      replicated:
        size: 2
        requireSafeReplicaSize: false
  metadataServer:
    activeCount: 1
    activeStandby: true
---
apiVersion: ceph.rook.io/v1
kind: CephFilesystemSubVolumeGroup
metadata:
  name: myfs-csi
  namespace: rook-ceph
spec:
  name: csi
  filesystemName: myfs
```

```bash
kubectl create -f filesystem.yaml
```

### 5. 创建 StorageClass

```bash
kubectl apply -f - << 'EOF'
apiVersion: storage.k8s.io/v1
kind: StorageClass
metadata:
  name: cephfs
provisioner: rook-ceph.cephfs.csi.ceph.com
parameters:
  clusterID: rook-ceph
  fsName: myfs
  pool: myfs-replicated
  csi.storage.k8s.io/provisioner-secret-name: rook-csi-cephfs-provisioner
  csi.storage.k8s.io/provisioner-secret-namespace: rook-ceph
  csi.storage.k8s.io/controller-expand-secret-name: rook-csi-cephfs-provisioner
  csi.storage.k8s.io/controller-expand-secret-namespace: rook-ceph
  csi.storage.k8s.io/node-stage-secret-name: rook-csi-cephfs-node
  csi.storage.k8s.io/node-stage-secret-namespace: rook-ceph
reclaimPolicy: Delete
allowVolumeExpansion: true
EOF
```

### 6. 验证

```bash
# 检查集群状态
kubectl -n rook-ceph get cephcluster
# 应输出: Ready Cluster created successfully

# 检查所有 Pod
kubectl -n rook-ceph get pods

# 创建测试 PVC + Pod
kubectl apply -f - << 'EOF'
apiVersion: v1
kind: PersistentVolumeClaim
metadata:
  name: test-cephfs
spec:
  accessModes: [ReadWriteMany]
  resources: { requests: { storage: 1Gi } }
  storageClassName: cephfs
---
apiVersion: v1
kind: Pod
metadata:
  name: test-cephfs
spec:
  containers:
  - image: busybox
    name: test
    command: ["sh", "-c", "echo ok > /mnt/test.txt && cat /mnt/test.txt"]
    volumeMounts:
    - name: data
      mountPath: /mnt
  volumes:
  - name: data
    persistentVolumeClaim:
      claimName: test-cephfs
  restartPolicy: Never
EOF

# 查看结果
kubectl get pvc test-cephfs
kubectl logs test-cephfs
# 应输出: ok
```

---

## 踩坑记录

### 1. Rook 版本与 K8s 版本不兼容

**现象**：部署 Rook v1.20.2 后，CephCluster 报错 `the version does not meet the minimum version "19.2.0-0 squid"`。

**原因**：Rook v1.20 要求 K8s v1.31+，集群是 v1.28.6。并且 v1.20 强制要求 Ceph v19（Squid），但即使换了镜像也会卡在版本检测。

**解决**：改用 Rook v1.17（兼容 K8s v1.28~v1.33）。

**启示**：部署前先查[版本兼容矩阵](/)，不要用最新版。

### 2. Loop 设备在 Pod 内不可见

**现象**：OSD prepare 日志显示 `no devices matched the storage settings`，尽管节点上有 loop 设备。

**原因**：`deviceFilter: "^loop[0-9]+$"` 需要 Rook 的磁盘扫描代码能在容器内发现设备。Loop 设备不是标准块设备，容器运行时不会自动传播到 Pod 的 `/dev/` 中（即使 Pod 有 `privileged: true` 和 host `/dev` 挂载）。

**解决**：改用 LVM 逻辑卷。LVM LV 被 Rook 官方列为支持的存储类型，需要通过 `storage.nodes[].devices[].name` 显式指定（全路径如 `/dev/rook-vg/rook-lv`），不能用 `deviceFilter` 或 `useAllDevices` 发现。

### 3. LVM 设备在特权 Pod 内的可见性问题

**现象**：即使 `privileged: true` + host `/dev` 挂载，LVM 设备文件（`/dev/mapper/` 和 `/dev/dm-*`）在 busybox 测试 Pod 中不可见。

**原因**：容器运行时（containerd/Docker）管理 `/dev/` 的设备节点，device-mapper 目标设备不会自动出现。但 Rook 的 `ceph-volume` 工具通过 LVM 工具链（`/dev/mapper/control`）直接与 kernel device-mapper 通信，可以绕过 `/dev/` 的设备文件缺失问题。所以**测试时用 busybox 看不到设备文件，但 Rook OSD 实际运行时 ceph-volume 可以正常工作**。

### 4. 重建集群时残留数据导致 Mon 启动异常

**现象**：删除 CephCluster 后重新部署，Operator 只创建了 1 个 Mon（而不是配置的 3 个），卡在 `waiting for mon quorum with [a]`。

**原因**：`dataDirHostPath: /var/lib/rook` 在宿主机上保留了旧集群的 Mon 数据（keys、配置等）。新集群启动时读到了残留数据，认为集群已存在，只恢复了 1 个 Mon。

**解决**：删除 CephCluster 后，手动清理所有节点上的 `/var/lib/rook/`：

```bash
rm -rf /var/lib/rook/
```

### 5. 稀疏文件导致 LVM 空间不足

**现象**：`lvcreate -L 30G rook-vg` 失败：`insufficient free space (7679 extents): 7680 required`。

**原因**：`fallocate` 创建稀疏文件，LVM 检测到的物理空间略小于文件大小（metadata 开销占了一些 extent）。更致命的是 `fallocate` 创建稀疏文件时某些场景下 LVM 会错误计算空间。

**解决**：
1. 使用 `dd if=/dev/zero of=...` 替代 `fallocate`（实际写入数据，确保空间真实分配）
2. 使用 `lvcreate -l 100%FREE` 替代 `-L 30G`，用尽 VG 全部空间

### 6. LVM 的 loop 设备持久化问题

**问题**：当前 OSD 基于文件 → loop 设备 → LVM LV，节点重启后 loop 设备不会自动重建，导致 OSD 丢失底层存储。

**尚未解决**：目前需要手动在每节点执行 `losetup /dev/loop20 /var/lib/rook-storage.img` 恢复。后续可考虑：
- 添加 `/etc/rc.local` 或 systemd service 开机自动关联
- 添加物理磁盘替代文件 + loop 方案

---

## 用户使用 CephFS

### 创建 RWX PVC

```yaml
apiVersion: v1
kind: PersistentVolumeClaim
metadata:
  name: my-shared-data
spec:
  accessModes:
    - ReadWriteMany
  storageClassName: cephfs
  resources:
    requests:
      storage: 10Gi
```

### 创建 Deployment 使用 PVC

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: my-app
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
          claimName: my-shared-data
```

### 用户不需要关心的

- MDS 主备切换
- OSD 故障恢复和数据重建
- 副本分布和 CRUSH 算法
- CSI 驱动和挂载细节

---

## 常用命令

### 集群状态

```bash
# 查看 Rook 集群状态
kubectl -n rook-ceph get cephcluster

# 查看所有 Pod
kubectl -n rook-ceph get pods -o wide

# 查看 StorageClass
kubectl get sc | grep -E 'ceph|rbd'

# 查看 CephFilesystem
kubectl -n rook-ceph get cephfilesystem

# 查看 CephBlockPool
kubectl -n rook-ceph get cephblockpool
```

### 调试

```bash
# 查看 Operator 日志
kubectl -n rook-ceph logs -l app=rook-ceph-operator

# 查看 OSD 准备日志（设备发现）
kubectl -n rook-ceph logs job/rook-ceph-osd-prepare-<node>

# 连接 Ceph 工具箱（需要先部署 toolbox）
kubectl -n rook-ceph exec -it deploy/rook-ceph-tools -- ceph status
kubectl -n rook-ceph exec -it deploy/rook-ceph-tools -- ceph osd status
kubectl -n rook-ceph exec -it deploy/rook-ceph-tools -- ceph fs ls
kubectl -n rook-ceph exec -it deploy/rook-ceph-tools -- ceph df

# 查看 Ceph Dashboard
kubectl -n rook-ceph get svc rook-ceph-mgr-dashboard
# 获取密码
kubectl -n rook-ceph get secret rook-ceph-dashboard-password -o jsonpath="{['data']['password']}" | base64 -d
```

### 卷操作

```bash
# 创建 PVC
kubectl apply -f pvc.yaml

# 查看 PVC
kubectl get pvc

# 扩容
kubectl patch pvc <pvc-name> -p '{"spec":{"resources":{"requests":{"storage":"20Gi"}}}}'

# 删除 PVC
kubectl delete pvc <pvc-name>
```

### 验证 RWX

```bash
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
          claimName: test-cephfs
EOF

POD1=$(kubectl get pods -l app=rwx-test -o jsonpath='{.items[0].metadata.name}')
POD2=$(kubectl get pods -l app=rwx-test -o jsonpath='{.items[1].metadata.name}')
kubectl exec $POD1 -- sh -c 'echo "hello from pod1" > /data/test.txt'
kubectl exec $POD2 -- cat /data/test.txt
```

---

## 与 Longhorn 对比

| 项目 | Longhorn | Rook + CephFS |
|---|---|---|
| 部署复杂度 | Helm 一键安装 | 多步（Operator + Cluster + Filesystem） |
| RWX 实现 | Share Manager (NFSv4 单点) | MDS 主备，客户端原生协议 |
| RWX 故障切换 | ~74 秒（Lease 检测+重建） | 秒级（MDS 主备切换） |
| 数据层 | 文件稀疏 .img 副本 | Bluestore 原生 OSD |
| 资源消耗 | 轻量 | OSD 内存占用较高 |
| 管理界面 | Web UI 完善 | Ceph Dashboard |
| 运维复杂度 | 低 | 中（需要理解 Ceph 概念） |
| 裸盘/文件 | 都支持 | 裸盘最佳，文件+Loop+LVM 也可用 |
| 块存储 | 原生 RWO | RBD（CephBlockPool） |
| 对象存储 | 不支持 | RGW（可选） |

---

## 高可用与故障恢复

### MDS 可用性

CephFS 的元数据由 MDS 管理，配置 `activeStandby: true` 时会保持一个热备 MDS。当主 MDS 故障时：

1. Ceph Monitor 检测到 MDS 心跳超时（约 10~15 秒）
2. MDS 状态从 `active` → `failed`
3. 备 MDS 自动升主（秒级）
4. 客户端（内核 cephfs 驱动 / ceph-fuse）自动重连新主 MDS

整个过程通常在 **10~30 秒** 内完成，不需要 Pod 重建。

### OSD 可用性

OSD 使用 Ceph 的复制机制。当 OSD 故障时：
1. Ceph 标记 OSD `down`
2. 如果 300 秒后仍未恢复，标记 `out`
3. Ceph 自动在其他 OSD 上重建 PG 副本
4. 数据不丢失

### 节点宕机

节点宕机时：
1. 该节点的 Pod 被 K8s 驱逐（默认 5 分钟）
2. OSD 被标记 `down`
3. MDS 主备切换（如果有 MDS 在该节点）
4. CSI 插件在该节点不可用，但其他节点的 Pod 不受影响（CephFS 通过 Mon ClusterIP 访问）
---

## RWX 功能测试

验证 CephFS 的原生 ReadWriteMany 能力：两个 Pod 挂载同一 PVC，写入方可追加数据，读入方能实时看到。

### 测试配置

```yaml
---
apiVersion: v1
kind: PersistentVolumeClaim
metadata:
  name: cephfs-rwx-test-pvc
  namespace: default
spec:
  accessModes:
    - ReadWriteMany
  resources:
    requests:
      storage: 1Gi
  storageClassName: cephfs
---
apiVersion: apps/v1
kind: Deployment
metadata:
  name: cephfs-rwx-test
  namespace: default
  labels:
    app: cephfs-rwx-test
spec:
  replicas: 2
  selector:
    matchLabels:
      app: cephfs-rwx-test
  template:
    metadata:
      labels:
        app: cephfs-rwx-test
    spec:
      affinity:
        podAntiAffinity:
          requiredDuringSchedulingIgnoredDuringExecution:
          - labelSelector:
              matchExpressions:
              - key: app
                operator: In
                values:
                - cephfs-rwx-test
            topologyKey: kubernetes.io/hostname
      containers:
      - name: writer
        image: busybox:latest
        command:
        - /bin/sh
        - -c
        - |
          POD_NAME=$(hostname)
          echo "=== Pod $POD_NAME ready on node $(uname -n) ==="
          sleep infinity
        volumeMounts:
        - name: shared-storage
          mountPath: /mnt/shared
      volumes:
      - name: shared-storage
        persistentVolumeClaim:
          claimName: cephfs-rwx-test-pvc
```

### 部署

```bash
kubectl apply -f cephfs-rwx-test.yaml
```

部署后两个 Pod 被 `podAntiAffinity` 强制调度到不同节点（此处场景是 node1 和 worker-1），PVC 自动绑定，挂载路径 `/mnt/shared`。

### 测试步骤

**副本1（写入方）** — 选一个 Pod 持续写入：

```bash
kubectl exec -it cephfs-rwx-test-xxxxx -- /bin/sh

# 每秒追加一条带时间戳的记录
while true; do echo "[$(date -Iseconds)] [副本1] 写入测试" | tee -a /mnt/shared/rwx-test.log; sleep 1; done
```

**副本2（读取方）** — 另开终端，进入另一个 Pod 实时查看写入内容：

```bash
kubectl exec -it cephfs-rwx-test-yyyyy -- /bin/sh

# 实时跟踪文件内容
tail -f /mnt/shared/rwx-test.log
```

预期：副本2 的 `tail -f` 能实时输出副本1 写入的每一行，无需手动刷新。

### 清理

```bash
kubectl delete deploy cephfs-rwx-test
kubectl delete pvc cephfs-rwx-test-pvc
```

> 测试配置文件同时保存在本地: `/tmp/cephfs-rwx-test/cephfs-rwx-test.yaml`
---

## 节点下线测试记录

### 测试场景

在 RWX 测试运行期间（副本1 持续追加写入，副本2 `tail -f` 实时读取），将 worker-1 节点下线，观察影响。

**下线前重要组件分布：**

| 节点 | 关键组件 |
|------|---------|
| node1 | mds-myfs-b (standby), mon-b, osd-0, mgr-b |
| worker-1 | **副本1 (writer)**, **mds-myfs-a (active)**, mon-a, osd-1, mgr-a, operator |
| worker-2 | 副本2 (reader), mon-c, osd-2 |

### 观察结果

| 现象 | 恢复时间 | 原因 |
|------|---------|------|
| 副本1 写入中断 | 不等节点恢复不会重建 | pod 被 K8s 驱逐，需等 node controller 超时 |
| 副本2 hang 住约 8 秒 | 自动恢复 | MDS 主备切换期间的 journal replay |
| mds-myfs-a → worker-2 | ~2 分钟 | Rook Operator 主动重建 |
| mgr-a → worker-2 | ~2 分钟 | Rook Operator 主动重建 |
| operator → node1 | ~30 秒 | K8s tolerationSeconds:5 → ReplicaSet 重建 |
| mon-a 仍显示 Running | 实际已失联 | StatefulSet + 节点亲和性，不迁移 |
| osd-1 仍显示 Running | 实际已失联 | OSD 绑定物理盘，Rook 不会迁 |
| crashcollector-worker-1 Pending | 等 worker-1 回来 | 只能调度到 worker-1 |

### 故障切换时间线

```
T+0s    worker-1 失联
T+~5s   operator pod 因 tolerationSeconds:5 被驱逐，在 node1 重建
T+~8s   mon 检测到 active MDS(mds-a) 心跳超时
        → 指令 mds-b(node1) 升主
        → mds-b 开始 replay journal（从元数据池读出未提交的 journal）
        → 此时客户端写/读都阻塞（session 断裂，capability 失效）
T+~8s   K8s node controller 标记 worker-1 为 Unknown
T+~13s  mds-b journal replay 完成 → session 恢复 → 副本2 读取恢复
T+~2min Rook Operator 在 worker-2 创建新 mds-a（恢复 1 active + 1 standby 拓扑）
```

## MDS 主备切换的 hang 从何而来

### 文件写入时，不是CLIENT和OSD直接通信吗，为什么被MDS影响？

####  1. Client写入前要先从MDS获取写权限

```
client: echo "data" >> /mnt/shared/rwx-test.log
        │
        ├── ① open("/mnt/shared/rwx-test.log", O_APPEND)
        │     └── 找 MDS 获取 inode + write capability + 文件末尾偏移
        │
        ├── ② write(data, offset)
        │     ├── 数据直发 OSD（不经过 MDS）
        │     └── 写完后尝试回写 cap 给 MDS（不阻塞）
        │
        └── ③ close(fd) → 释放 cap 给 MDS
```

MDS **不转发数据**，只管理两件事：
1. **Capability 授权**— 客户端持有 write capability 就可以直接写 OSD
2. **文件元数据同步**— size、mtime 的更新

#### 2. Capability 缓存机制

正常运行时，`write()` **不需要每次都找 MDS**：

```
第一次 write() → 无 cap → 找 MDS → 签发 cap（绑定 session）
第二次 write() → 有 cap → 直写 OSD，不找 MDS
第三次 write() → 有 cap → 直写 OSD，不找 MDS
...cap 有效期内全部直通
```

#### 3. 为什么 MDS 挂了 write 仍然中断，不是缓存了cap了吗

关键点：**capability 不能脱离 session 独立存在。**

```
MDS-a 活着时：
  write(data) ──────→ OSD
       ↑
   本地缓存的 cap（session 正常）

MDS-a 挂掉时：
  缓存中的 cap 还在，但签发它的 MDS 死了
  → session 跟着 MDS 一起断裂
  → cap 全部作废（即使还没过期）
  → 后续 I/O 阻塞 → 等待 reconnect 到新 MDS
  → 新 MDS replay journal 完成 → session 重建 → 重新签发 cap → I/O 恢复
```

**类比：**

> 你拿着一张门禁卡（capability）进办公室（OSD）搬东西（写数据）。
> 门卫（MDS-a）下班走了，新门卫（MDS-b）还没到岗。
> 你手上的卡跟着老门卫的班次一起失效了。
> 必须等新门卫上岗、确认权限、重新发卡，才能继续搬东西。

### MDS既然存在主备，为何切换耗时数秒？

这涉及到 MDS 为了性能引入的组件： Journal。

每一笔元数据操作（create、mkdir、rename、setattr...），MDS 都会先把一条 journal entry 实时、同步地写入 RADOS 元数据池，然后再更新内存、再回包给客户端：

```
  Client: mkdir /a/b/c
           │
           ▼
  MDS 收到请求
           │
           ├── ① 写 journal entry 到 RADOS（同步，等它确认）
           │    "在时间 T，在目录 /a/b 下创建子目录 c"
           │
           ├── ② 更新内存 inode cache
           │
           └── ③ 返回成功给 client
```

这里JOURNAL是 CephFS 的元数据日志，每次都是追加写且结构简单，所以效率很高。而且JOURNAL也是在RADOS pool里，天然具备持久化，副本和高可用，从而保证不会有任何数据丢失。

但是JOURNAL只是操作日志，实际MetaData要记录"目录下有哪些文件、文件 inode 的属性是什么"这类结构，所以需要定期将JOURNAL转换成真正的存储数据：

```
  Journal 写完了（已持久）
      ↓
      ├── 内存中的 inode 标记为脏
      ├── 每隔一定时间 / 攒够一定量
      │      ├── 把脏 inode 刷到元数据池（dir frag / backtrace）
      │      └── 刷成功后，对应的 journal entry 可以删除
      ↓
  Journal 中已确认的条目被裁剪
```

而等 active MDS 崩溃后，standby MDS 接管时需回放 journal，整体流程为：
```
active MDS 失联
  → mon 检测心跳超时（~8s）
  → 通知 standby 接管
  → standby 从元数据池读取未提交 journal
  → ⏳ replay（这段时间文件系统不可用）
  → replay 完成 → session 恢复 → 正常服务
```

注意，这里的 replay 过程是**standby MDS 从 RADOS pool 读取 journal 并重建内存 inode cache**，而不是指把JOURNAL转成真正的存储数据。这里是让standby MDS的内存状态和active MDS崩溃前保持一致‘。

## 多客户端写同一文件

CephFS 可以同时向多个客户端签发同一个文件的 write capability，这正是 RWX 的实现基础：

| 场景 | cap 分配 | 效果 |
|------|---------|------|
| 一写一读 | 写端拿 `FcW`，读端拿 `FcR` | 独立不干扰 |
| 两写追加 | 都拿 `FcW` + `Fcb` | 都可以写，但不保证严格的交错顺序 |
| 两写同一偏移 | 不允许 | MDS 先回收一方 cap，再给另一方 |



## Operator 下线的连锁

Operator 是单副本 Deployment（`tolerationSeconds: 5`），所在节点下线后：

| 事件 | 时间 |
|------|------|
| operator pod 被 K8s 驱逐 | ~5s |
| ReplicaSet 在存活节点重建新 operator | ~5-10s |
| 新 operator 启动完成 | ~30s |

空窗期内 Ceph 控制面和数据面继续工作，但**自愈动作暂停**（OSD 不会自动重建、新 worker 不会自动创建）。Ceph 自身的 standby MDS 切换不受影响，因为那是 mon 发起的操作，不依赖 operator。

### 关键结论

1. 写入中断不是因为数据路径断了——数据直写 OSD，不走 MDS
2. hang 的原因：MDS 下线 → session 断裂 → capability 作废 → 需等待新 MDS replay journal 后重建 session
3. MDS 切换是 Ceph 内部完成的（mon 检测 → standby 升主），Rook Operator 参与的是后续拓扑恢复
4. `O_APPEND` 场景下每次 open 需要 MDS 返回当前文件 size，因此在切换时比持有 fd 持续写更早感受到阻塞
5. Rook Operator 下线只影响自愈能力，不影响正在运行的数据面和服务
---

## 容量管理

### CephFS 的容量模型

CephFS 的容量**不由文件系统自身定义**，而是取决于底层 OSD 集群的总可用空间。新增 OSD → pool 总容量自动增长 → CephFS 直接受益，不需要单独"扩 CephFS"。

### 扩容方式

#### ① 集群级扩容（加 OSD）

增加集群总容量。过程：

```
物理挂载新磁盘到任意节点
    ↓
更新 CephCluster CR，在对应节点下添加新设备
    ↓
Rook Operator 创建新 OSD Pod
    ↓
新 OSD 加入 CRUSH map
    ↓
Ceph 自动 rebalance（不中断服务）
    ↓
pool 可用容量自动增长
```

不需要重启 Ceph，不需要停应用。

#### ② PVC 级扩容（扩单个卷）

增加单个 PVC 的容量上限。前提：StorageClass 已启用 `allowVolumeExpansion: true`（当前 `cephfs` SC 已开启）。

```bash
kubectl edit pvc <pvc-name>
# 修改 spec.resources.requests.storage: 1Gi → 5Gi
```

CSI 自动检测变更，通过 Ceph 管理接口更新 subvolume quota。Pod 不需要重启，mount 不需要 remount。

### PVC 容量约束

默认情况下，CephFS 的 PVC 声明是**软限制**——应用可以写入远超声明值的数据，直到写满所有 OSD 才报错。

如果需要**硬约束**，可在 StorageClass 中启用 quota：

```yaml
apiVersion: storage.k8s.io/v1
kind: StorageClass
metadata:
  name: cephfs-quota
provisioner: rook-ceph.cephfs.csi.ceph.com
parameters:
  clusterID: rook-ceph
  fsName: myfs
  pool: myfs-replicated
  csi.storage.k8s.io/provisioner-secret-name: rook-csi-cephfs-provisioner
  csi.storage.k8s.io/provisioner-secret-namespace: rook-ceph
  csi.storage.k8s.io/controller-expand-secret-name: rook-csi-cephfs-provisioner
  csi.storage.k8s.io/controller-expand-secret-namespace: rook-ceph
  csi.storage.k8s.io/node-stage-secret-name: rook-csi-cephfs-node
  csi.storage.k8s.io/node-stage-secret-namespace: rook-ceph
  quota: "true"            # ← 启用 quota 硬限制
reclaimPolicy: Delete
allowVolumeExpansion: true
volumeBindingMode: Immediate
```

启用后，CephFS 的 CSI 驱动在创建 subvolume 时会设置与 PVC 声明相符的 quota，写超直接报 `Disk quota exceeded`，K8s 层面不负责这个约束。

| 存储类型 | 约束方式 | 是否硬限制 |
|---------|---------|-----------|
| CephFS（默认） | 无 quota | 否（软限制） |
| CephFS（启用 quota） | Ceph subvolume quota | 是 |
| Ceph RBD | 块设备大小固定 | 是 |
| Longhorn | 独立 sparseloop 文件 | 是 |
| NFS | 无 quota | 否 |
| local-path / hostPath | 取决于宿主机 | 否 |

### 在线扩容是否影响应用

| 操作 | 影响 |
|------|------|
| 加 OSD（扩容集群） | 无影响，数据自动 rebalance |
| PVC 扩容量（扩 quota） | 无影响，Pod 不重启，mount 不重挂 |
| 缩容 | **CephFS 不支持缩容** |

缩容（把 5Gi 改回 1Gi）会报错——如果已写入 3Gi 数据，quota 无法降为 1Gi。这是 CephFS CSI 的安全机制。
