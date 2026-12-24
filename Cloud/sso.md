# SSO 学习笔记：从概念到 Keycloak / MinIO 实例

> 定位：这份文档是 **SSO 与 OIDC 的理论笔记 + 实例索引**。理论部分（第 1~5 节）不绑定任何产品，讲的是"协议为什么要这么设计"；实例部分（第 6~8 节）只讲本项目怎么落地，不重复产品教程。
>
> 延伸阅读：Keycloak 入门 [keycloak.md](keycloak.md)｜MinIO 基础 [minIO.md](minIO.md)｜MinIO 部署 [../deploy/minio/README.md](../deploy/minio/README.md)｜Keycloak 演示 [../demo/keycloak/README.md](../demo/keycloak/README.md)

---

## 1. SSO 是什么

**一句话：一次登录，多处通行。**

没有 SSO 时，每个系统一套账号密码，用户要记 N 套、管理员要维护 N 份用户表。有 SSO 之后，用户在**统一的身份系统**里登录一次，其他系统只负责"验证这张票是真的"，不再自己管密码。

必须先建立一个认知：

> **SSO 是目标，不是协议。** 它是用户能观察到的一种效果（登录一次，各系统都认），不是任何一份标准的名字。实现这个效果的手段主要是 **OIDC** 和 **SAML** 这类身份协议；**LDAP / AD** 只是背后的用户目录，本身提供不了单点登录。

关键角色只有三个（OIDC 里还有第四个，见 3.2）：

| 角色 | 通俗解释 | 职责 |
|---|---|---|
| **IdP**（身份提供方） | 发证机关 | 认证用户、签发身份凭证 |
| **SP / RP**（依赖方） | 验票的场所 | 信任 IdP 的签名，据此放行 |
| **浏览器** | 跑腿送票的 | 在两者之间传递跳转与票据 |

> `SP` = Service Provider，`RP` = Relying Party，**是同一个角色的两套叫法**：SAML 习惯叫 SP，OIDC / OAuth 习惯叫 RP。

---

## 2. SSO 的三个维度

SSO 常被当成一个东西来讨论，其实是三个互不重叠的问题叠在一起。分不清它们，就会问出"用 OIDC 还是 LDAP"这种把两个维度混在一起的问题——OIDC 是协议，LDAP 是数据来源，两者完全可以并存。

| 维度 | 回答什么 | 取值 | 是否必需 |
|---|---|---|---|
| **协议分层** | 一次登录的报文怎么逐层加工 | 传输 → 授权 → 身份 → 效果 | 必需 |
| **数据来源** | 用户存在哪、密码由谁校验 | IdP 内置库 / LDAP·AD / SQL | 功能必需，技术可选 |
| **信任拓扑** | 有几个管理域、彼此凭什么信任 | 单域 SSO / 跨域联邦 | 不必需 |

三个维度各自独立，组合起来才是一套完整方案。

### 2.1 协议分层

| 层 | 内容 | 解决的问题 |
|---|---|---|
| 传输 / 编码 | HTTP、JSON、JWT（JWS / JWK / JWA） | 消息怎么传、怎么签名 |
| 授权框架 | **OAuth 2.0**（RFC 6749） | A 应用能不能替用户访问 B 的资源 |
| **身份协议** | **OpenID Connect**、**SAML 2.0** | 登录的这个"用户"到底是谁 |
| 用户可见效果 | SSO、社交登录、单点登出 | 体验上"一次登录" |

关键在中间两行：OAuth 2.0 **只发 access token**，而 access token 是"一张通行证"，里面没有标准化的用户身份字段——各家自己塞，互不兼容。OIDC 补上的正是这个缺口：它规定必须额外发一个 **ID Token**（固定是 JWT），含 `sub`（用户唯一标识）、`iss`（谁签的）、`aud`（发给谁）、`exp` 等标准字段，且必须能用 JWKS 公钥验签。

### 2.2 数据来源：用户存在哪

| 来源 | 谁去查 | 在登录链路上吗 | 适用 |
|---|---|---|---|
| **IdP 内置库** | IdP 自己 | 否 | 演示与小规模；Keycloak 用 Postgres 存 |
| **LDAP / AD** | 联邦模式下只有 IdP；直连模式下每个应用 | 视方式 | 企业存量目录，不想迁移用户 |
| **SQL / 自定义接口** | IdP | 否 | 用户数据在自有业务库里，通过 SPI 接入 |

LDAP 需要单独说清：它是**目录访问协议**，不是身份协议。应用拿用户名密码去"绑定"（`bind`）目录，绑定成功即视为密码正确——没有跳转、没有票据，所以单靠它做不到真正的单点登录，每个应用都得自己收一遍密码。

它在不在登录链路上，取决于用哪种方式：

| 方式 | 链路上有目录吗 | 谁去 bind |
|---|---|---|
| OIDC 联邦 | 没有 | 只有 IdP |
| 应用直连 LDAP | 有（应用 → 目录） | 每个应用各自 |

MinIO 两种都支持，区别就在这里：OIDC 是协议对接，LDAP 是直连目录。

### 2.3 信任拓扑：有几个域

| 拓扑 | 含义 | 典型场景 |
|---|---|---|
| **单域 SSO** | 一个 IdP 管所有应用，应用只是它的 client | 本项目：Keycloak + MinIO |
| **跨域联邦** | 至少两个互不隶属的管理域，靠注册或元数据建立信任 | 接集团 AD、接政务统一身份、第三方登录 |

"联邦"描述的是谁信谁，不是报文的一层：OIDC 和 SAML 本身就在"身份协议"那一格里。单域场景下不涉及联邦，SSO 照样成立，所以它不是必需项。

---

## 3. OIDC 到底是一份什么东西

**它是"规范集"，不是软件、不是产品、不是单个协议。** 判断标准：规范只规定"消息长什么样、怎么校验"，不规定"用什么语言写、人存哪个数据库"。Keycloak 是这份规范的**实现**，MinIO 是它的**调用方**。

### 3.1 规范集组成

OIDC 不是单个文档，是一族规范。**Core** 是主文档，**Discovery** 是事实必需的配套，其余为可选：

| 规范 | 作用 | 是否必需 |
|---|---|---|
| OpenID Connect Core 1.0 | 角色、流程、令牌、claims | ✅ 必需 |
| OpenID Connect Discovery 1.0 | `/.well-known/openid-configuration` 自动发现 | ✅ 事实必需 |
| Dynamic Client Registration | 客户端自动注册 | 可选 |
| Session Management 1.0 | 浏览器会话检测 | 可选，很少用 |
| Front / Back-Channel Logout | 单点登出 | 可选，实现质量参差 |
| FAPI | 金融级强化（强制 PKCE、强制 mTLS 等） | 特定行业 |

**发现文档出自独立的 OpenID Connect Discovery 1.0，不是 Core 的一章。** 它规定的是"客户端第一次怎么找到 IdP 的所有端点"这块元数据：地址由 issuer 拼出来（`<issuer>/.well-known/openid-configuration`；Keycloak 的 issuer 带 `/realms/sco` 路径，所以是 `…/realms/sco/.well-known/openid-configuration`），内容是 JSON，客户端不认识的字段必须忽略。

规范里它标为可选，工程上是事实必需：RP 只填一个 `config_url` 就能工作，否则要手工填 `/authorize`、`/token`、`/jwks`、`/userinfo` 四个地址，还得自己保证与 IdP 实际路径一致。


### 3.2 四种角色

| 角色 | 全称 | 你环境里的实例 |
|---|---|---|
| End-User | 终端用户 | 浏览器前的人（alice / bob） |
| **OP** | OpenID Provider | Keycloak，或自研管理平台 |
| **RP** | Relying Party（= OAuth 的 Client） | MinIO 控制台 |
| Resource Server | 资源服务 | MinIO 的 S3 接口 |

### 3.3 三种令牌

| 令牌 | 装的是什么 | 谁验证 | 格式约束 |
|---|---|---|---|
| **ID Token** | IdP 签给 RP 的**登录收据**：`iss` 声明"我在 `iat` 时刻认证了用户 `sub`" | RP（MinIO） | **必须是 JWT**，必须签名 |
| **Access Token** | 通行证：允许访问哪些资源、能做哪些操作 | Resource Server（MinIO 的 S3 接口） | 格式不限（可为 JWT 或随机串） |
| **Refresh Token** | 续期凭据 | IdP | 不限，通常不透明 |

三张令牌不是三个步骤：`id_token` 和 `access_token` 在**同一个 `/token` 响应**里一起返回，`refresh_token` 也在其中（条件是 `scope` 含 `offline_access`）。RP 一次全拿到，各用各的——`id_token` 用来认人（建自己的会话），`access_token` 拿去调资源服务，`refresh_token` 留到前两者过期后换新的。

#### ID Token 详解

**ID Token 证明的是一件已经发生的事。** 它像一张收据：有开票方（`iss`）、有被认证的人（`sub`）、有抬头（`aud`）、有失效时间（`exp`）。收据能证明那笔交易发生过，却不能拿去再消费一次——这正是它与 access token 的分界：ID Token 回答"你是谁"，access token 回答"你能做什么"。

下面是本项目 `alice` 在 Keycloak 登录后真实拿到的 ID Token（解码后的 payload，省略 `jti` / `sid`）：

```json
{
  "iss": "http://172.18.3.10:8081/realms/sco",
  "aud": "minio-console",
  "sub": "1dc1b9ae-b94b-4ee4-9ab4-0b0b77ee64cf",
  "iat": 1795677572,
  "exp": 1795677872,
  "typ": "ID",
  "azp": "minio-console",
  "acr": "1",
  "at_hash": "WWOukKP8mxWTXl48XmaGZA",
  "preferred_username": "alice",
  "name": "Alice Demo",
  "email": "alice@example.com",
  "groups": ["photos-rw"]
}
```

| 字段 | 读法与校验 |
|---|---|
| `iss` | 谁签的：这个 realm。必须与发现文档的 `issuer` **完全字符串一致** |
| `aud` | 说给谁听：**等于 `client_id`**，不是域名；对不上说明这张收据不是发给你的 |
| `sub` | 登录的是谁：IdP 分配的主体标识符，**只在 `iss` 范围内唯一**，全局唯一要写成 (`iss`, `sub`) |
| `iat` / `exp` | 签发 / 失效时刻，本例相差 300 秒；过期必须拒绝 |
| `typ` | 固定 `ID`，用来和同批发出的 access token 区分 |
| `azp` | 谁发起了这次认证，多客户端场景要校验 |
| `acr` | 认证强度等级，密码登录时 Keycloak 给 `1` |
| `at_hash` | 同一批 access token 的哈希，把两者绑定，防调包 |
| `nonce` | 防重放，必须与 RP 发起时的一致（本例是密码模式未带，浏览器跳转流程里必有） |
| `groups` | 业务 claim：组名，MinIO 拿它套 policy（本例对应 `photos-rw`） |

`sub` 不是用户名，也不是你业务库里的 `user_id`，而是 IdP 给这个用户分配的标识符。Keycloak 默认用用户表主键 UUID 作为 `sub`。

两个常被误解的地方：

- **ID Token 不发给资源服务。** MinIO 的 S3 接口只认 access token 或 STS 临时凭证，拿 ID Token 去调 S3 会被拒——表里"谁验证"写成 RP 就是这个原因。
- **"必须签名"不是形式要求。** 签名让 RP 能离线判断"这句话确实是 IdP 说的"：验签公钥从 `iss` 对应的 JWKS 取，header 里的 `kid` 指明用哪一把。没有签名，任何人拼一段 JSON 就能冒充任意用户。

### 3.4 五个标准端点

| 端点 | 调用方 | 作用 |
|---|---|---|
| `/.well-known/openid-configuration` | RP | **发现文档**，其余端点地址都从这读 |
| `/authorize` | 浏览器 | 发起授权，返回 302 + `code` |
| `/token` | **RP 服务端** | 用 `code` 换 ID Token |
| `/jwks` | **RP 服务端** | 取验签公钥 |
| `/userinfo` | 可选 | 补充用户信息（`claim_userinfo=on` 时才用） |

另有 `/end_session`（登出）、`/revoke`（撤销）、`/introspect`（内省）等可选端点。

**如果你自己要当 OP，最小实现就是这 5 个**，且建议用成熟库（Node 的 `oidc-provider`、Go 的 `ory/fosite`、Python 的 `authlib`）——**不要手写 JWT 签名和 JWKS**。

### 3.5 scope 与 claim：请求范围、配置对象和最终数据

scope 这个词在本项目里出现了三种不同层次的东西，先分开看：

| 层次 | 出现在哪 | 长什么样 | 回答的问题 |
|---|---|---|---|
| **OIDC 协议的 scope 参数** | `/authorize` 请求、token 响应 | `scope=openid profile email groups` | RP 向 IdP 申请哪几类信息或能力 |
| **Keycloak 的 Client Scope**（配置对象） | Keycloak 管理界面 / Admin API | 名为 `groups` 的一行配置，内部挂着 mapper | 某个 scope 被请求时，用什么规则生成哪些 claim |
| **MinIO 配置里的 `scopes`** | MinIO `identity_openid` 配置 | `scopes="openid,profile,email,groups"` | MinIO 发起授权时带上哪些 scope |

三者名字相同、内容相关，但**不是同一个东西**：协议 scope 是请求/响应里的参数；Keycloak Client Scope 是服务端用来处理这个参数的配置；MinIO `scopes` 是客户端决定请求哪些值的配置。

标准 scope 能带出的信息：

| scope | 带出的信息 |
|---|---|
| `openid` | **必填**，否则不是 OIDC 请求 |
| `profile` | 姓名、昵称、头像等 |
| `email` | 邮箱及是否验证 |
| `address` / `phone` | 地址 / 电话 |
| `offline_access` | 允许发 refresh token |

scope 与 claim 是**请求与响应**的关系：scope 是 RP 声明"我需要哪类信息"，claim 是 IdP 实际写进 token 的字段。以本项目那次登录为例：

1. MinIO 发起授权时带 `scope=openid profile email groups`——这是它声明的需求。
2. Keycloak 逐个解析：`openid` 让这次请求按 OIDC 处理；`groups` 匹配到同名的 **client scope**（已默认挂在 `minio-console` 上）。
3. 对每个命中的 client scope，执行它内部的 mapper。
4. mapper 去用户库里读 alice 的组成员关系，写成 claim `groups: ["photos-rw"]`。
5. MinIO 拿到 token 后按 `claim_name="groups"` 取值，再拿这个值去找同名 policy。

> Keycloak 中可以配置 client 有哪些 scope；scope 里可以配置 mapper；mapper 里可以配置 claim_name。

> **scope 不是角色，也不是 MinIO 的权限策略。** 请求 `groups` scope 只表示"允许把组信息放进 token"；alice 属于哪个组由 Keycloak 用户库决定，`photos-rw` 能操作哪些桶由 MinIO 的 policy 决定。

三个容易搞错的地方：

- **scope 决定"哪一类"，不决定"具体值"。** `groups` scope 只表示"允许把组信息放进来"；alice 属于哪些组来自 Keycloak 的用户库，与 scope 无关。
- **scope 名和 claim 名是两套命名。** 本项目里两者恰好都叫 `groups`，但这是配置出来的巧合：scope 名由 client scope 的名字决定，claim 名由 mapper 的 Token Claim Name 决定，可以完全不同（比如 scope 叫 `minio-groups`，claim 仍叫 `groups`）。
- **请求了不等于一定给。** IdP 可以只返回部分 claim：管理员没配 mapper、mapper 只往 userinfo 写、客户端没被授予该 scope、用户拒绝同意，都会让字段消失。RP 必须把每个可选 claim 当作"可能缺失"来处理。

> **分隔符别照抄。** OAuth 2.0 / OIDC 协议里的 `scope` 参数用**空格**分隔（URL 中编码为 `%20` 或 `+`）；MinIO 配置项 `scopes` 用**逗号**分隔。4.4 里的 authorize 示例是协议参数，不能写成配置里的逗号形式。

与 scope 无关的必带 claim 是 `iss` / `sub` / `aud` / `exp` / `iat`——它们总会出现在 ID Token 里，scope 只管那些可选的身份字段。

---

## 4. 一次登录的完整交互

本节讲 OIDC 的**授权码流程**（authorization code flow）：它是基于 OAuth 2.0 的授权码授权流程，OIDC 在它上面加了 `scope=openid`、`id_token`、`nonce` 和发现机制。它是 OIDC 的主要流程，也是目前唯一推荐使用的（Implicit 已被废弃）。

进入流程前，RP 已经用 `config_url` 拉过发现文档，把 `/authorize`、`/token`、`/jwks`、`/userinfo` 四个地址缓存在本地。登录时直接用缓存，不再重复拉取；`/jwks` 只在遇到未知 `kid`（密钥轮换）时才重新取。

### 4.1 主图

```mermaid
sequenceDiagram
    participant B as 浏览器
    participant M as RP · 如 MinIO 控制台
    participant P as IdP · Keycloak 或自研平台
    B->>M: ① 访问控制台（无会话）
    M-->>B: 登录页 + SSO 按钮
    B->>P: ② 点击按钮 → /authorize（client_id、redirect_uri、state、nonce）
    alt IdP 已有登录态
        P-->>B: ③ 302 回 redirect_uri?code=…&state=…
    else IdP 无登录态
        Note over P: 见「子图 1：IdP 内部登录」
        P-->>B: ③ 302 回 redirect_uri?code=…&state=…
    end
    B->>M: ④ 携带 code 请求回调地址
    M->>P: ⑤ POST /token（code + client_secret）
    P-->>M: id_token + access_token（id_token 为 RS256 签名）
    M->>P: ⑥ GET /jwks 取公钥验签
    P-->>M: 公钥
    M-->>B: ⑦ 建立会话，进入控制台
```

RP 在有效期内自己保存会话，重复访问不会再走 ①~⑦；`/token` 之后 RP 还会校验 `iss` / `aud` / `exp`，失败则回到登录页并提示错误。

### 4.2 子图 1：IdP 内部登录

```mermaid
sequenceDiagram
    participant B as 浏览器
    participant P as IdP
    Note over P: 接自主图：IdP 无登录态
    P-->>B: 显示 IdP 自己的登录页
    B->>P: 提交账号密码
    P-->>B: 设置会话 Cookie，302 继续授权
```

### 4.3 逐条拆解

| 步 | 谁发起 | 做了什么 | 关键点 |
|---|---|---|---|
| 前置 | RP | 启动时用 `config_url` 拉发现文档，缓存四个端点地址 | 只拉一次；登录时不重复拉 |
| ① | 浏览器 | 打开控制台，发现无会话 | 此时**不会自动跳转**，只显示登录页 |
| ② | 浏览器 | 用户点 SSO 按钮 | RP 生成 `state`、`nonce` 并跳转 |
| ③ | IdP | 检查自己的会话 Cookie，决定是否要弹登录框 | 已登录时必须**静默**发 code，否则失去单点体验 |
| ④ | 浏览器 | 带 `code` 和原样 `state` 回到回调地址 | `state` 必须原样返回 |
| ⑤ | **RP 服务端** | 用 `code` + `client_secret` 调 `/token` | 浏览器不参与，**服务端到服务端**；响应里一次拿到 `id_token` 与 `access_token` |
| ⑥ | **RP 服务端** | 拉 `/jwks` 验证签名与 `iss` / `aud` / `exp` | **身份真正被确认的一步** |
| ⑦ | RP | 建立会话 | 之后按 `groups` / `policy` claim 决定能看到什么 |

### 4.4 每一步的报文

**② 浏览器 → IdP 的 authorize**

```
GET https://sso.example.com/authorize
    ?client_id=minio-console
    &response_type=code
    &redirect_uri=https%3A%2F%2Fminio.example.com%2Foauth_callback
    &scope=openid%20profile%20email%20groups
    &state=<随机串>
    &nonce=<随机串>
```

**③ IdP → 浏览器**

```
HTTP/1.1 302 Found
Location: https://minio.example.com/oauth_callback?code=<一次性code>&state=<原样返回>
```

**⑤ RP 服务端 → IdP 的 token**

```
POST https://sso.example.com/token
Content-Type: application/x-www-form-urlencoded

grant_type=authorization_code
&code=<一次性code>
&redirect_uri=https%3A%2F%2Fminio.example.com%2Foauth_callback
&client_id=minio-console
&client_secret=<共享密钥>
```

**⑥ IdP → RP**

```json
{
  "access_token": "...",
  "token_type": "Bearer",
  "expires_in": 3600,
  "id_token": "<RS256 签名的 JWT>"
}
```

`id_token` 解开的 payload 必须包含：`iss`（与发现文档一致）、`aud`（= `client_id`）、`sub`、`iat` / `exp`，业务 claim 如 `groups: ["photos-rw"]`。

### 4.5 为什么回调只带 `code`，不带 token

`code` 不是令牌。它本身没有任何信息，只是 IdP 数据库里的一行记录（"这个 client 刚为这个用户授权过"），且有效期极短——本项目 Keycloak 的 `accessCodeLifespan = 60`，即 60 秒。

根本原因是**回调通道不可信**：③ 只能靠 302 的 `Location` 传递，而 `Location` 只能是 URL，URL 会留在浏览器历史、`Referer` 头、代理与访问日志里。把 `id_token` / `access_token` 放在那里，等于公开发布一张长期有效的 bearer 令牌。

拆成两步后，两条通道各司其职：

| 通道 | 携带什么 | 放在哪 | 泄露后果 |
|---|---|---|---|
| 浏览器（前端通道） | `code` | URL 查询串 | 60 秒内有效，且必须配 `client_secret` 才能兑换 |
| 服务端（后端通道） | `id_token` / `access_token` | POST 响应体 | 不经过浏览器，也没人会写进访问日志 |

由此得到三个性质：

- **令牌从不进入浏览器**，XSS 偷不到；浏览器只是搬运一个无价值的引用。
- **`client_secret` 永不离开服务端**，所以即使 `code` 被截，没有它仍换不出令牌。
- **兑换时可以重新校验上下文**：`redirect_uri` 必须与授权时一致、`code` 只能用一次、必须与 `client_id` 匹配。

作为对照：Implicit 流程就是把令牌直接放进 URL fragment 返回，成了安全反例，OIDC 已不推荐。公共客户端（SPA、CLI）确实没有 `client_secret` 可守，所以才需要 PKCE 补位——让截到 `code` 却没有 `code_verifier` 的人换不出令牌。

### 4.6 发现文档：为什么它是"一张地图"

配置里通常只写一个 `config_url`，因为 RP 启动时先拉一次这份 JSON，从里面读出后面所有要用的地址：

```json
{
  "issuer": "https://sso.example.com",
  "authorization_endpoint": "https://sso.example.com/authorize",
  "token_endpoint": "https://sso.example.com/token",
  "jwks_uri": "https://sso.example.com/jwks",
  "userinfo_endpoint": "https://sso.example.com/userinfo",
  "scopes_supported": ["openid", "profile", "email", "groups"],
  "response_types_supported": ["code"],
  "subject_types_supported": ["public"],
  "id_token_signing_alg_values_supported": ["RS256"]
}
```

| 字段 | RP 用来干什么 |
|---|---|
| `authorization_endpoint` | ② 浏览器跳转的目标 |
| `token_endpoint` | ⑤ 服务端换 `id_token` 的地址 |
| `jwks_uri` | ⑥ 取公钥验签 |
| `userinfo_endpoint` | 仅 `claim_userinfo=on` 时才会调用 |
| `issuer` | 必须与 ID Token 里的 `iss` **完全一致** |

**结论：`/token`、`/jwks` 不是固定路径。** 叫 `/oauth/token`、`/api/auth/token`、`/keys` 都可以，只要发现文档里写对。反过来，**RP 这一侧唯一固定的路径是它自己的回调地址**。

两个运维注意：

1. 这份 JSON 必须能被 **RP 服务端**直接取到（不是浏览器能取到就行），最好不经过 302 跳转，`Content-Type: application/json`。
2. 端点会被缓存，改完通常要重启服务才生效；生产上这个 URL 必须稳定可达。

---

## 5. 安全设计：每个机制防的是什么

理解 OIDC 的关键，是把每个参数对应到一个具体攻击：

| 机制 | 防的攻击 | 如果缺了会怎样 |
|---|---|---|
| **code 一次性 + 服务端换 token** | 授权码被前端截获 | 令牌暴露在浏览器历史 / Referer 里 |
| **`state`** | CSRF（把攻击者的 code 塞给你） | 攻击者能让受害者登录成攻击者的账号 |
| **PKCE**（`code_verifier` / `code_challenge`） | 授权码被中间人截走后冒用 | 公共客户端（SPA、CLI）无 secret 可守 |
| **`redirect_uri` 白名单** | 开放重定向 → code 被送到攻击者域名 | **整套体系的安全根基**，校验不严等于送票 |
| **`client_secret` 只在服务端** | 密钥泄露 | 任何人都能冒充 RP 换 token |
| **JWT 签名 + `iss` / `aud` / `exp` 校验** | 伪造 token、跨 IdP 重放 | 随便造个 JWT 就能登录 |
| **`nonce`** | ID Token 重放 | 旧 token 被复用绕过登录 |

两条红线：

- **`code` 一次性、短有效期、绑定 `client_id` 与 `redirect_uri`**；
- **`client_secret` 只存在于服务端**，永远不进浏览器、不进前端 bundle。

第一行（`code` 一次性、服务端换 token）是整条流程的根基：令牌全程不经过浏览器，浏览器只搬运一个无价值的引用。

---

## 6. 实例 A：Keycloak 作为 IdP

Keycloak 是 OIDC / SAML 的**服务端实现**，把第 3 节那些端点全部产品化了。在 OIDC 视角下，需要在 Keycloak 里配的就是下面这几样：

| OIDC 概念 | Keycloak 里的位置 |
|---|---|
| 租户隔离 | **Realm**（本项目用 `sco`） |
| RP 注册 | **Client**（`minio-console`，confidential） |
| 用户属性传递 | **Client Scope + Mapper**（本项目把 `groups` 映射进 token） |
| 用户与权限 | **User / Group**（`photos-rw`、`photos-ro`） |

`groups` 不是 OIDC 标准 claim——标准 claim 只有 `sub` / `iss` / `aud` / `exp` 这些，以及 `profile`、`email` 这类标准 scope 带出的字段。它之所以出现在 token 里，是因为给 `minio-console` 挂了一个名为 `groups` 的 client scope（已设为默认生效），里面有一个 Group Membership mapper。本项目的实际配置：

| mapper 参数 | 取值 | 作用 |
|---|---|---|
| Mapper Type | `oidc-group-membership-mapper` | 把用户的组成员关系写成 claim |
| Token Claim Name | `groups` | claim 就叫这个名字 |
| full.path | `false` | 只输出组名 `photos-rw`，不输出 `/photos-rw` |
| ID token / access token / userinfo | 三者都开 | 三个地方都能读到 |

这个 `groups` client scope 不是 Keycloak 内置的——内置的默认 scope 只有 `profile`、`email`、`roles`、`web-origins`、`acr`、`basic` 这些（master realm 里就没有 `groups`）。它是本项目用 Admin API 在 realm `sco` 里新建的一行数据，存在 Postgres 里，名字可以任意取，Keycloak 只按名字匹配，不赋予任何语义。而且光创建还不够，还必须分配到 client 的 default 或 optional scope，否则请求它会被判成非法 scope。

所以这个字段由**两侧各配一半**：IdP 决定"发不发、叫什么名字"，MinIO 决定"读哪个名字、把它当成什么"。两边靠同名对上（见 7.2），任何一侧改名都要同步另一侧。

三个本项目踩过的坑，理论对照着看更清楚：

1. **`groups` 必须是"客户端 scope"**，只加 client 级 mapper 不够，否则报 `invalid_scope`。
2. **发现文档里的 hostname 是唯一的**。Keycloak 在 NodePort 下会生成内外不一致的 URL，所以本项目用 `hostNetwork: true` 固定入口。
3. **realm 默认 `sslRequired=external`**，纯 http 环境要显式设 `none`（仅限演示）。

完整配置见 [../demo/keycloak/configure.sh](../demo/keycloak/configure.sh)，概念入门见 [keycloak.md](keycloak.md)。

---

## 7. 实例 B：MinIO 作为 RP

MinIO 支持三种"相信你是谁"的方式：

| 方式 | 原理 | 控制台可用 | 程序可用 |
|---|---|---|---|
| **OIDC** | 用 IdP 公钥**验签** JWT | ✅ | ✅ |
| **Identity Plugin** | 回调你的接口问"这是谁" | ❌ | ✅ |
| **LDAP / AD** | 直接查目录服务 | ✅ | ✅ |

控制台单点登录只能用 OIDC，所以下面只讲它。

### 7.1 MinIO 侧配置

```bash
mc admin config set myminio identity_openid \
  config_url="http://172.18.3.10:8081/realms/sco/.well-known/openid-configuration" \
  client_id="minio-console" \
  client_secret="<共享密钥>" \
  claim_name="groups" \
  scopes="openid,profile,email,groups" \
  display_name="Keycloak 统一登录" \
  redirect_uri_dynamic="on"
mc admin service restart myminio
```

这几个字段的含义：

- `config_url`：让 MinIO 自动发现 authorize、token、jwks 等端点。它**不会自动知道**该用哪个 `client_id`，所以下面这项必须单独写。
- `client_id="minio-console"`：必须与 Keycloak 里 Client 的 **Client ID** 完全一致。它是公开标识，会出现在浏览器跳转 URL 中，不是密钥。
- `client_secret="<共享密钥>"`：Keycloak 为这个 client 维护的**对称共享密钥**。创建 client 时在 Keycloak 里生成（或写入）一份，MinIO 服务端配置同一个值；RP 在 `/token` 请求里用 `client_id + client_secret` 证明“我是 minio-console”。它**不是非对称密钥里的私钥**，也不进浏览器。
- `scopes`：MinIO 发起授权时请求哪些 scope。这里是 MinIO 配置语法，用**逗号**分隔；真正发给 IdP 的协议参数用**空格**分隔（见 3.5）。
- `claim_name="groups"`：MinIO 从 token 的哪个 claim 里读取组名。它必须和 Keycloak mapper 的 Token Claim Name 对上。

> 别混淆两套密钥：`client_secret` 是客户端认证用的对称共享密钥；给 ID/access token 签名的是 Keycloak 自己的**私钥**，RP 用 JWKS 里的**公钥**验签。

控制台外部地址（决定回调地址）用环境变量指定：

```yaml
env:
  - name: MINIO_BROWSER_REDIRECT_URL
    value: "http://172.18.3.10:30901"
```

回调地址 = `MINIO_BROWSER_REDIRECT_URL` + `/oauth_callback`，**MinIO 没有 `redirect_uri` 配置项**。

### 7.2 组名 → 权限的映射

这是最容易被忽略、又最容易配错的一环：

| claim | MinIO 动作 |
|---|---|
| `groups: ["photos-rw"]` | 把每个值当成**同名 policy** 去套 |
| policy 不存在 | 登录成功但权限为空 |
| 用户名本身当作 policy 名（`claim_name=policy`） | 直接按用户名套策略 |

**权限不由 IdP 定义。** 两边的职责是分开的：

| 谁 | 定义什么 | 例子 |
|---|---|---|
| IdP | 身份与归属（事实） | alice 是 `photos-rw` 组的成员 |
| MinIO | 权限语义（策略） | `photos-rw` = 可对 `photos` 桶 Get / Put / Delete |

更具体地说：

- **账户、密码，以及“用户属于哪个组”**存在 Keycloak。`alice → photos-rw` 这条归属关系不在 MinIO 里。
- **“这个组能做什么”的权限规则**存在 MinIO。`photos-rw` 这个 policy 定义了对哪些桶能做哪些操作。
- MinIO 不在本地保存一份“alice 属于 photos-rw”的用户-角色表；它在每次 OIDC 登录时从 token 里读取 `groups`，再按组名查找同名 policy。找不到就跳过，所以任一侧改名都会静默失效。

> 补充：本项目用的是 Keycloak 的 **Group**，不是 Keycloak 的 **Role**。即便改用 Role 并通过 mapper 映射成 claim，MinIO 侧仍然需要同名 policy 才能生效。

IdP 不知道 MinIO 有哪些桶、有没有同名策略，它只签发一个组名字符串；MinIO 也不理解"photos"是什么业务，它只做字符串查表——`groups` 里每个值，去找同名 policy，找不到就跳过。

**两边能对上，靠的是人工约定同名。** 这条隐式契约有三个后果：

- **任一侧改名就静默失效**：Keycloak 把组改成 `photos-rw2`，或 MinIO 里策略没建、被删了，登录仍然成功，只是权限为空，不会有"你少配了个策略"这样的报错。组和策略多起来以后，这类问题很难排查。
- **组名成了攻击面**：若组名能被用户影响（自助注册、属性映射、外部 provider 回传），用户就等于能给自己指定策略名。生产上组必须由管理员维护，策略名与业务权限一一对应，不接受用户可控的组名。
- **应把它当接口来管**：组名清单和 policy 清单放进配置即代码，定期核对两边是否一致。

### 7.3 验证

```bash
# 登录策略应为 redirect（不是 form）
curl -s http://172.18.3.10:30901/api/v1/login | jq .loginStrategy
```

---

## 8. 本机实测备注

环境：MinIO `RELEASE.2024-12-18T13-15-44Z` + Keycloak 26.0，`172.18.3.10`。

- `mc admin config get myminio identity_openid` → 支持 `config_url / claim_name / scopes / vendor / keycloak_realm / keycloak_admin_url` 等；**没有** `redirect_uri` 项。
- `identity_plugin`、`policy_plugin` 同样存在（自定义认证的另一条路）。
- 配好 Keycloak 后，`GET /api/v1/login` 返回 `loginStrategy: "redirect"`，登录页出现「Keycloak 统一登录」按钮。
  （`loginStrategy` 只有 `form` / `redirect` / `service-account` 三种取值，前端按钮文案来自 `display_name`。）
- 控制台响应头 `X-Frame-Options: DENY`：**不能被门户 iframe 嵌入**，只能跳转或新开标签。
- 本项目在 **http** 下跑通了：代价是 Keycloak realm 的 `sslRequired` 设为 `none`。**生产必须 HTTPS**，且 `sslRequired` 恢复 `external`。
- `172.18.3.10` 这个 NodePort 地址只有宿主机浏览器可达，**Pod 与其他节点不可达**。所以 Keycloak 用 `hostNetwork` 暴露在 `:8081`，而不是 NodePort——否则 MinIO 服务端取不到发现文档。

### 已跑通的两套演示

| 演示 | IdP 实现 | 用途 |
|---|---|---|
| [demo/keycloak/](../demo/keycloak/README.md) | Keycloak 26.0 + Postgres | 生产向方案，含组的 scope 映射 |
| [demo/oidc-provider/](../demo/oidc-provider/README.md) | 300 行 Node 零依赖 | 读懂协议的参考实现 |

两者登录效果一致：`alice` 可读写 `photos` 桶，`bob` 只读，错误密码被拒。
