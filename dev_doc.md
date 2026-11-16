# 个人足迹地图 · 开发实施方案

**文档版本**：v3.3（分步练手版）　**编制日期**：2026 年 11 月 8 日　**最近修订**：2026 年 11 月 11 日　**前置文档**：《个人足迹地图产品调研与 MVP 实施方案》v2.0

**读者与用途**：本文面向开发人员，是开发期间的唯一实施依据。产品层面的"为什么这样取舍"见前置文档，本文只规定"怎么做"。

**本版定位**：产品只在自己电脑上用，数据只入本机数据库，不做公网部署、不做手机端。服务拆分保持不变（四个业务服务锁死），变化的只是访问形态、前端选型、部署拓扑与验收口径。

**怎么找内容**

| 部分      | 章节      | 内容                             | 什么时候看            |
| ------- | ------- | ------------------------------ | ---------------- |
| 前言      | §0      | 文档用法、单卡文件预算、自查方法               | **先看这里，5 分钟**    |
| Part I  | §1–§8   | 约束、范围、技术栈、架构、数据模型、接口契约、规约、本地运行 | 动手前通读一遍，写代码时当字典查 |
| Part II | §9      | 52 张任务卡，逐卡拆解到可动手               | 每天开工看一张          |
| 验收      | §10–§11 | 8 条验收、风险                       | 阶段收尾             |
| 附录      | A–D     | 技术点、命令、报错、文件↔卡片对照              | 排错和回头看           |

---

## 0. 怎么用这份文档

### 0.1 相对 v2.0 改了什么

v2.0 只回答"做成什么样"，粒度停在"P1 place-service / 2 天"。一个阶段一张表，落到键盘上等于没有指导：真实开发时你要自己拆出十几件事、自己判断先做哪个、自己发明验证方式。

上一轮就是按 v2.0 干的——P1 一次性写完，一口气新建 32 个文件，依赖、异常体系、实体、CRUD、坐标转换、高德代理、内部接口七八个关注点挤在同一个工作区。后果有三个，都很难受：

1. **没法审**。32 个文件一起出现，人的注意力撑不过 500 行；看到第 10 个文件时已经放弃理解了，只能"看起来对"就过。
2. **没法回退**。任何一个环节不对，只能整段丢掉，前面能用的部分一起没了。
3. **没法定位**。跑不起来时，32 个文件里任何一个都可能是原因，排查等于重新读一遍。

v3.0 保留 v2.0 的全部架构决策与接口契约（Part I），新增 **Part II 分步实施手册**：把 P1–P7 拆成 52 张任务卡，每张 30–120 分钟、**产出 2–5 个文件**、可独立验证、可独立提交、可单独回退。每张卡都附「文件清单」表，写明这个卡新建了哪些文件、每个文件干什么、按什么顺序读。

### 0.2 两种用法

| 模式           | 怎么读                                                     | 适合           |
| ------------ | ------------------------------------------------------- | ------------ |
| **练手模式**（推荐） | 只读卡的「目标 / 契约 / 实现要点 / 验证 / 自检」，代码全部自己写；写完跑验证命令，对不上再回头读坑 | 想真正掌握这套技术栈的人 |
| **交付模式**     | 按「实现要点」逐条落地，跑通验证即走，不深究                                       | 只想尽快有东西能用的人  |

两种模式下「验证」和「自检」都是硬性的——它们是卡与卡之间的闸门，不是建议。

**文档里不含实现代码，这是刻意的**。卡里只写"必须满足什么"（用什么类型、走哪个分支、事务边界在哪、错误码怎么映射），不写"怎么写成那几行"。代码由你写——写的时候卡在哪儿，才说明哪儿没想清楚。

### 0.3 三条铁律

1. **一次只开一张卡**。当前卡没过自检，不开下一张。卡内有编号，按编号顺序做，跳卡会缺前置。
2. **每张卡必须以"能跑的命令"收尾**。跑不通就是没做完，不许往下走。跑不通还往下走，最后得到的是一个坏掉的全链路，排查成本是现在的十倍。
3. **每张卡一个 commit**。消息格式 `feat(p1): 完成地点列表分页查询`。回退时 `git revert` 单卡即可，不用 `reset --hard`。

> 第 3 条是上一轮最贵的教训。P1 一坨提交，回退只能整段丢。

### 0.4 任务卡的字段含义

| 字段   | 说明                           |
| ---- | ---------------------------- |
| 编号   | `P<阶段>-T<序号>`；编号连续，前置关系在卡头标注 |
| 时长   | 熟练后的中位数；第一次做通常 ×1.5          |
| 依赖   | 必须先完成的卡；`—` 表示只依赖环境          |
| 需求   | **用户视角**：谁在什么时候用它、看到什么、不做会怎样；括号里标对应 §2.1 的需求编号 R0x |
| 职责   | 这个接口/模块负责到哪一步，输入从哪来、输出去哪，以及**明确不负责**什么（防止越界） |
| 契约   | 该卡涉及的接口签名与报文；实现方式自由，报文不许改    |
| 动手   | 步骤清单，含文件路径；练手模式下当检查表用        |
| 实现要点 | 只写约束与取舍：用什么类型、走哪个分支、事务边界在哪、错误码映射；**不含代码** |
| 验证   | 命令 + 期望输出。期望输出写全了，照着比对即可     |
| 自检   | 勾选清单，全勾才算过                   |
| 坑    | 已经踩过的坑，别重复踩                  |
| 加练   | 可选扩展，做完主线再加，不加也能通过验收         |

**读卡顺序建议**：先读「需求」想清楚这件事对用户意味着什么 → 再读「职责」划清边界 → 然后才看文件清单。跳过前两步直接看文件，就会变成"照着清单填空"，做完也不知道自己在做什么。

### 0.5 进度看板

复制到自己的笔记里，每完成一张打勾。

| 阶段               | 卡数 | 内容                            | 状态               |
| ---------------- | -- | ----------------------------- | ---------------- |
| P0 基础设施          | 5  | 多模块骨架、compose、Nacos、Flyway 基线 | ✅ 已完成（`ec90b01`） |
| P1 place-service | 12 | 异常骨架、实体、CRUD、坐标、高德、内部接口       | ☐ 0/12           |
| P2 media-service | 8  | 上传、EXIF 矫正、WebP、RustFS、对账     | ☐ 0/8            |
| P3 gateway       | 6  | 路由、登录、JWT、traceId             | ☐ 0/6            |
| P4 stats-service | 5  | Feign、省市聚合、缓存                 | ☐ 0/5            |
| P5 前端            | 12 | 三栏布局、地图、时间轴、详情、点亮             | ☐ 0/12           |
| P6 联调            | 5  | 全链路、导出、对账、验收脚本                | ☐ 0/5            |
| P7 本地化           | 4  | 一键启停、备份、恢复演练                  | ☐ 0/4            |

### 0.6 单卡文件预算（硬约束）

这张表比"工期"重要得多。它决定了你**能不能看懂自己写的东西**。

| 项             | 上限        | 超了怎么办                     |
| ------------- | --------- | ------------------------- |
| 单卡新建文件数       | **5 个**   | 说明卡还太大，切开；或把"顺手加的优化"推到下一卡 |
| 单卡改动行数（新增+修改） | **300 行** | 同上。300 行是能一次性认真读完的上限      |
| 单卡涉及的关注点      | **1 个**   | "顺便把日志也改了"——不行，另开卡        |
| 单卡 commit 数   | **1 个**   | 需要两个 commit 说明它是两张卡       |

对照上一轮：P1 一次产出 32 个文件、约 1600 行，是预算的 6 倍。反过来说，v3.0 的 52 张卡平均每卡 3 个文件，任何一张卡你都能在 10 分钟内读完，并且说得清"它为什么长这样"。

如果一张卡写着写着超预算了，正确的动作是**停下、拆卡、把已写的部分提交掉**，而不是"快写完了，一起交"。这条没有例外。

### 0.7 怎么审自己写的代码（每卡必做）

每张卡收尾时，按这个顺序过一遍，10 分钟，比事后 debug 三小时划算：

1. **先看文件清单，不看代码**。卡里的表列了本卡新增/修改的文件。先确认数量和职责对得上——多了就是跑题了，少了就是漏了。
2. **按表里的「走读顺序」从上往下读**，不要按 IDE 的字母序。走读顺序是依调用关系排的：常量 → 工具 → 实体 → 仓储 → 服务 → 控制器。跟着调用链读，一屏之内能建立完整心智模型。
3. **对每个文件问三个问题**：
   - 这个文件如果删掉，谁会编译不过？（答不出来 = 它是可有可无的）
   - 它的公开方法里，有没有一个没人调用的？（有 = 提前设计了，删掉）
   - 它有没有一处"看起来能跑但其实没验证过"的分支？（有 = 那正是下张卡要测的）
4. **再跑一次卡里的验证命令**。看输出，不看退出码。

练手模式下还有第 5 步：合上文档，把这个方法重新写一遍（不看自己刚才写的）。写不出来，说明这张卡还没过。

### 0.8 附录 D 是给"回头看"用的

附录 D 有一张 **文件 ↔ 卡片对照表**：仓库里每个 Java 文件对应哪张卡、干什么、大概多少行。它的用途是——三个月后你想改某个行为，先在这张表里查到文件，再翻回那张卡看当初为什么这么写。没有这张表，32 个文件就是一坨黑盒；有了它，每个文件都能溯源到一次 30 分钟的决策。

---

## 1. 全局约束

以下约束贯穿全部开发工作，任何设计决策不得与之冲突。

| 约束项  | 规定                                                                      |
| ---- | ----------------------------------------------------------------------- |
| 服务拆分 | 网关 + 地点 + 媒体 + 统计，共 4 个业务服务，锁死不再增加；新需求一律进 backlog                       |
| 部署形态 | 本地单机：Docker Desktop（WSL2）起 4 个中间件容器，4 个 Java 服务跑宿主机 JVM，前端跑 Vite；一条脚本起停 |
| 访问形态 | 桌面浏览器（Chrome / Edge），最小可用宽度 1280，主用 1440 及以上；**不做手机端适配，不做响应式断点，不做 PWA** |
| 网络暴露 | 所有端口只绑 `127.0.0.1`，不对局域网开放；无 HTTPS、无域名、无反向代理                            |
| 数据归属 | 每个服务只写自己的库，跨服务读数据走 API，禁止跨库 JOIN                                        |
| 鉴权   | JWT 只在网关校验一次，向下游透传 X-User-Id 与 traceId；服务间直连，不重复鉴权，端口不外露                |
| 一致性  | 不引入分布式事务（不用 Seata）；删除走软删 + 事件表，media 定时对账清理孤儿照片，允许分钟级不一致                |
| 点亮口径 | 点亮是查询结果，不是状态，不建点亮表                                                      |
| 数据安全 | 数据只在本机，硬盘坏即全丢。备份是一等功能，不是可选项（见 §8.4）                                     |
| 提交粒度 | 一张任务卡一个 commit；禁止把跨阶段的改动混在一次提交里                                         |
| 可审性  | 单卡 ≤ 5 个新文件、≤ 300 行改动、单关注点；超预算必须先拆卡（§0.6）                               |

## 2. 功能范围

### 2.1 需求清单

| 编号  | 需求                   | 优先级 | MVP |
| --- | -------------------- | --- | --- |
| R01 | 搜索地点添加，自动带出坐标与行政区    | P0  | 包含  |
| R02 | 地图单击选点添加（右键取消选点）     | P0  | 包含  |
| R03 | 填写到访日期、1–5 星评分、一句话笔记 | P0  | 包含  |
| R04 | 单条记录上传多张照片           | P0  | 包含  |
| R05 | 省 / 市两级点亮视图，按到访数着色   | P0  | 包含  |
| R06 | 统计卡：已点亮省份、城市、地点总数    | P0  | 包含  |
| R07 | 地点列表，按时间倒序，支持年份筛选    | P0  | 包含  |
| R08 | 详情页：照片大图与切换、笔记、地图定位  | P0  | 包含  |
| R09 | 单用户登录（JWT）           | P0  | 包含  |
| R10 | 全量导出：JSON + 原图打包     | P0  | 包含  |
| R11 | 批量导入相册（EXIF 自动定位）    | P1  | 缓做  |
| R12 | 足迹海报生成               | P1  | 缓做  |
| R13 | 按省份聚合浏览 + 关键词搜索      | P1  | 缓做  |
| R14 | 轨迹线记录与回放             | P2  | 不做  |
| R15 | 同行人、心愿清单             | P2  | 不做  |

### 2.2 范围说明

- **MVP 包含**：R01–R10，覆盖打卡、照片、点评、点亮、列表详情、登录、导出的完整闭环。
- **明确不做**：手机端适配、响应式布局、PWA、轨迹线、批量导入、分享海报、评论点赞、多用户、区县级点亮、原生 App、离线地图、公网部署与 HTTPS。
- **R11 缓做理由**：批量导入依赖 EXIF 解析、批量逆地理编码、草稿审核三个子系统，等于再造半个产品；先用"手动补 10 条"验证交互，再决定是否投入。

### 2.3 桌面端交互基线

只做一套布局，不做断点。界面固定三栏，最小窗口 1280×800，横向空间不足时优先压缩侧栏而不是隐藏。

| 区域       | 内容                               | 快捷键                       |
| -------- | -------------------------------- | ------------------------- |
| 左栏 320px | 年份筛选 + 时间轴列表（缩略图 + 名称 + 日期 + 星级） | `↑` `↓` 移动选中，`Enter` 打开详情 |
| 中栏 自适应   | 高德地图，标记点聚合，点击标记选中                | `+` `-` 缩放，`Esc` 关闭详情     |
| 右栏 420px | 详情：照片大图 + 缩略条、笔记、评分、坐标、编辑 / 删除   | `←` `→` 切换照片，`Ctrl+S` 保存  |

新增记录走右栏的表单态，不弹模态框——弹窗在桌面端会挡住地图，选点时要同时看着地图和表单。

## 3. 技术栈

### 3.1 选型

| 层次    | 选型                                      | 说明                                       |
| ----- | --------------------------------------- | ---------------------------------------- |
| 运行时   | JDK 21 + Maven 3.9                      | Spring Boot 3.3 基线；构建用系统 Maven 或 Wrapper |
| 微服务框架 | Spring Boot 3.3 + Spring Cloud 2023.0.x | Gateway / OpenFeign / LoadBalancer       |
| 注册与配置 | Nacos 2.3                               | 注册中心与配置中心同一实例；本地单 namespace，group 按服务拆分  |
| 持久层   | MyBatis-Plus 3.5                        | BaseMapper 免写单表 CRUD，聚合用注解 SQL           |
| 数据库   | PostgreSQL 18，一实例三库                     | 每个服务独立 database                          |
| 缓存    | Redis 7                                 | 统计结果缓存、登录态                               |
| 对象存储  | RustFS 1.0（S3 兼容，Apache 2.0）            | 照片与缩略图，按 年/月 分前缀；MinIO 停维护后的替代       |
| 数据迁移  | Flyway                                  | 每个服务管理自己的 migration                      |
| 前端    | Vue 3 + Vite + Element Plus + Pinia     | 单体 SPA，桌面三栏布局，直接调网关，不做 BFF               |
| 地图与图表 | 高德 JS API 2.0 + ECharts 5               | 底图自带审图号，点亮版图用行政区 GeoJSON                 |
| 运行方式  | Docker Compose（仅中间件）+ 宿主机 JVM + Vite    | 中间件容器化，业务代码热重启                           |

### 3.2 版本锚点

P0 已实跑验证的版本（改动前先看这里）：

| 组件                   | 版本         | 备注                                                                        |
| -------------------- | ---------- | ------------------------------------------------------------------------- |
| Spring Boot          | 3.3.5      | 父 POM 锁定                                                                  |
| Spring Cloud         | 2023.0.3   |                                                                           |
| Spring Cloud Alibaba | 2023.0.3.2 |                                                                           |
| PostgreSQL           | 18.6       | 卷挂 `/var/lib/postgresql`，PG18 起 PGDATA 变成 `/var/lib/postgresql/18/docker` |
| Redis                | 7.4-alpine |                                                                           |
| Nacos                | v2.3.2     | readiness 正文是 `OK` 不是 `UP`                                                |
| MyBatis-Plus         | **3.5.16** | v2.0 里写的 3.5.9 在 P1 实测需要额外处理分页插件，见 P1-T01                                 |

首次引入时再取当时的 patch 版本，**不要一次升级两个大版本**：

| 组件                        | 引入阶段 | 建议坐标                                                                  |
| ------------------------- | ---- | --------------------------------------------------------------------- |
| MyBatis-Plus starter      | P1   | `mybatis-plus-spring-boot3-starter`（Boot 3 只能用这个，名字里带 `spring-boot3`） |
| MyBatis-Plus 分页解析器        | P1   | `mybatis-plus-jsqlparser`（3.5.9 起分页插件被拆到这个独立模块）                       |
| Lombok                    | P1   | `optional`，父 POM 的 boot 插件已把它从 fat jar 排除                             |
| metadata-extractor        | P2   | `com.drewnoakes:metadata-extractor:2.19.0`，读 EXIF 方向与拍摄时间             |
| webp-imageio              | P2   | `com.github.usefulness:webp-imageio:0.9.0`，JDK 原生不支持 WebP 编码          |
| RustFS 服务端               | P2   | `rustfs/rustfs:1.0.0`（Docker 镜像，Apache 2.0）                                 |
| AWS SDK v2（S3）            | P2   | `software.amazon.awssdk:s3`，父 POM 声明 `awssdk.version`，引入时取当时最新 2.x          |
| JJWT                      | P3   | `io.jsonwebtoken:jjwt-api/jjwt-impl/jjwt-jackson:0.12.6`              |
| OpenFeign                 | P4   | `spring-cloud-starter-openfeign`                                      |
| Element Plus / Vue / Vite | P5   | `element-plus@^2.8`、`vue@^3.5`、`vite@^5.4`                            |
| ECharts                   | P5   | `echarts@^5.5`                                                        |

### 3.3 三个"为什么不"

**为什么不把 Java 服务也放进容器跑**：改一行代码要重新打镜像、重启容器、等 20 秒，一天几十次开发循环扛不住。中间件稳定、业务多变，所以只把稳定的那部分容器化。

**为什么不用 MinIO**：MinIO 社区版已停止维护——源码与镜像不再跟进安全修复，继续押在上面，哪天出个 CVE 就只能自己打补丁。RustFS 是它的直接替代：Apache 2.0、Rust 实现、S3 API 兼容，`mc`、AWS SDK、rclone 都能直连。换掉的成本只有一处：Java 侧从 `io.minio` 换成 AWS SDK v2 的 `S3Client` / `S3Presigner`，而业务侧四个方法（put / 预签名 / 删 / 查存在）的签名不变。

**为什么去掉 Caddy**：v1.0 用它是为了公网 HTTPS 和静态资源托管。本地访问 `localhost` 本身就在浏览器安全上下文里（高德 JS API、剪贴板、地理位置都能用），不需要证书；静态资源由 Vite 托管。申请高德 Key 时，白名单填 `localhost` 即可。

## 4. 服务架构

### 4.1 服务清单

| 服务            | 职责                                   | 端口   | 数据归属                |
| ------------- | ------------------------------------ | ---- | ------------------- |
| gateway       | 路由、JWT 校验、限流、统一日志入口、生成 traceId       | 8080 | 无（Redis 存 token 状态） |
| place-service | 地点 CRUD、时间轴、导出、高德 POI 与逆地理代理、坐标转换、登录 | 8081 | place_db            |
| media-service | 照片上传、方向纠正、WebP 与缩略图生成、对象存储读写    | 8082 | media_db + RustFS   |
| stats-service | 省市点亮聚合、统计卡、缓存                        | 8083 | 无库，Redis 缓存         |

**拆分依据**：按"谁拥有数据"拆服务，四个服务对上四类数据——地点、照片、统计、入口。高德代理与坐标转换不单独拆服务（只有 place 调用，多拆只是多一次网络跳转）；待 media 的批量导入也要用时，再抽成 geo-service。

### 4.2 请求链路

| 路径                                       | 链路                                                                            |
| ---------------------------------------- | ----------------------------------------------------------------------------- |
| 入口                                       | 浏览器（localhost:5173）→ Vite dev server proxy → gateway（JWT 校验，生成 traceId）       |
| /api/login                               | gateway 白名单放行 → place-service（密码哈希在 place_db）→ 返回 JWT                         |
| /api/places/\*\*                         | gateway → place-service → PostgreSQL(place_db)；地理接口 → 高德 Web 服务（POI / 逆地理）    |
| /api/places/{id}/photos、/api/photos/\*\* | gateway → media-service → RustFS（S3 API）+ PostgreSQL(media_db)              |
| /api/stats/\*\*                          | gateway → stats-service →（OpenFeign）→ place-service 内部接口 → Redis（统计结果缓存 5 分钟） |
| /internal/\*\*                           | **不经过网关**，只允许服务间直连；网关不配这条路由                                                   |
| 服务注册                                     | 所有服务启动时向 Nacos 注册，网关按服务名负载均衡                                                  |

Vite 里只需一条代理规则：`/api` → `http://127.0.0.1:8080`。生产态（`vite preview`）同样适用，因此前后端不存在跨域问题，也不需要配 CORS。

**登录接口归属澄清（v3.0 修订）**：v2.0 §6.1 把 `POST /api/login` 记在 gateway 名下，但密码哈希存在 `place_db.app_setting`——网关没有库，真要自己校验就得反查 place 的内部接口，多一跳还多一份缓存要维护。因此改为：**拦截逻辑在 place-service 实现，gateway 只做白名单放行**，两边共享同一个 HMAC 密钥签验 JWT。数据归属原则不打折。

### 4.3 编码硬约定

1. **数据归属**：stats 需要 adcode 时调 place 的内部接口，不直连 place_db。
2. **鉴权与链路**：JWT 仅网关校验；网关为每个请求生成 traceId 并全链路透传，日志按 traceId 聚合。
3. **一致性**：删除地点用软删 + 事件表；media 的定时对账任务清理孤儿照片；单用户场景不做分布式事务。
4. **端口绑定**：所有服务 `server.address=127.0.0.1`，RustFS / PG / Redis / Nacos 的宿主端口同样只绑回环地址，避免同一个 Wi-Fi 下的其他设备摸进来。
5. **错误口径**：业务错误一律 HTTP 200 + 业务码（`code != 0`），只有框架级未捕获异常才 500。理由：前端只需判 `code`，不用同时处理两套语义。

## 5. 数据模型

三张表分属两个库。坐标与时间字段类型必须一次定对。

### 5.1 表结构

**place（place_db）**

| 字段                      | 类型            | 说明               |
| ----------------------- | ------------- | ---------------- |
| id                      | BIGSERIAL     | 主键               |
| name                    | VARCHAR(200)  | 地点名称             |
| lng / lat               | NUMERIC(10,6) | 坐标，存 GCJ-02      |
| lng_wgs / lat_wgs       | NUMERIC(10,6) | WGS-84 原始坐标，换底图用 |
| adcode                  | CHAR(6)       | 行政区划代码           |
| province / city         | VARCHAR       | 省、市              |
| visited_on              | DATE          | 到访日期             |
| rating                  | SMALLINT      | 评分 1–5           |
| note                    | TEXT          | 一句话笔记            |
| created_at / updated_at | TIMESTAMPTZ   | 写入与更新时间          |
| deleted_at              | TIMESTAMPTZ   | 软删时间，NULL 为有效    |

**photo（media_db）**

| 字段             | 类型          | 说明                    |
| -------------- | ----------- | --------------------- |
| id             | BIGSERIAL   | 主键                    |
| place_id       | BIGINT      | 所属地点                  |
| object_key     | VARCHAR     | 对象存储原图 key            |
| webp_key       | VARCHAR     | 详情大图 key（2048px WebP） |
| thumb_key      | VARCHAR     | 对象存储缩略图 key（480px）    |
| width / height | INT         | 尺寸                    |
| bytes          | BIGINT      | 文件大小                  |
| taken_at       | TIMESTAMPTZ | 拍摄时间                  |
| created_at     | TIMESTAMPTZ | 入库时间                  |
| deleted_at     | TIMESTAMPTZ | 软删时间，NULL 为有效         |


**place_event（place_db）**

| 字段                        | 类型          | 说明                     |
| ------------------------- | ----------- | ---------------------- |
| id                        | BIGSERIAL   | 主键                     |
| place_id                  | BIGINT      | 关联地点                   |
| event_type                | VARCHAR     | 事件类型，当前仅 PLACE_DELETED |
| payload                   | JSONB       | 附加信息，默认 `{}`，**应用侧不写** |
| status                    | SMALLINT    | 0 待处理 / 1 已处理 / 2 失败   |
| created_at / processed_at | TIMESTAMPTZ | 写入与处理时间                |

**app_setting（place_db）**

| 字段         | 类型             | 说明                                    |
| ---------- | -------------- | ------------------------------------- |
| key        | VARCHAR(50) PK | 配置键（`password_hash`、`amap_web_key` 等） |
| value      | TEXT           | 配置值                                   |
| updated_at | TIMESTAMPTZ    | 更新时间                                  |

### 5.2 索引设计

仅两个索引：`place(visited_on desc)` 支撑时间轴翻页；`place(adcode)` 支撑点亮聚合。不建"点亮表"——点亮是查询结果，不是状态。照片侧一个 `photo(place_id)`，详情页与对账都要。

### 5.3 本地库位

单实例三库：`place_db`、`media_db`、`nacos`（第三个仅预留，本地跑 derby 用不上）。数据落在 Docker 命名卷里，路径在 `\\wsl$\docker-desktop-data\...`，不要手动去改；要备份走 §8.4 的脚本。

### 5.4 字段与 Java 类型的映射（P1 必须一次定对）

| 库类型             | Java 类型                | 理由                                                     |
| --------------- | ---------------------- | ------------------------------------------------------ |
| `NUMERIC(10,6)` | `BigDecimal`           | 用 `double` 会丢末位，坐标差 0.000001 度约 0.1 米，看着无所谓，聚合和去重时会出问题 |
| `DATE`          | `LocalDate`            | 到访日期无时区概念                                              |
| `TIMESTAMPTZ`   | `OffsetDateTime`       | 带时区，与 PG 语义一致；`LocalDateTime` 会让 JDBC 时区转换漂 8 小时       |
| `JSONB`         | **不映射**                | 见 P1-T03 的坑：应用写 jsonb 会因为 PG 类型不匹配报错，本阶段也读不到它          |
| `BIGSERIAL`     | `Long` + `IdType.AUTO` | 不要用雪花 ID，本地单机没有分库需求                                    |
| `SMALLINT`      | `Integer`              | JDBC 驱动对 `Short` 的支持不稳                                 |

---

## 6. 接口契约

### 6.1 接口清单

| 服务    | 接口                                  | 卡号              | 说明                   |
| ----- | ----------------------------------- | --------------- | -------------------- |
| place | GET /api/places                     | P1-T04          | 列表（分页、年份筛选）          |
| place | POST /api/places                    | P1-T05          | 新增                   |
| place | GET / PUT / DELETE /api/places/{id} | P1-T08 / P1-T09 | 详情、修改、软删             |
| place | GET /api/geo/search                 | P1-T10          | 高德 POI 搜索代理          |
| place | GET /api/geo/regeo                  | P1-T11          | 逆地理代理                |
| place | GET /internal/places/codes          | P1-T12          | 供 stats 拉 adcode，仅内网 |
| place | GET /internal/places/regions        | P4-T02          | 供 stats 聚合：逐条、带省市名，仅内网 |
| place | POST /api/login                     | P3-T03          | 密码换 JWT              |
| media | POST /api/places/{id}/photos        | P2-T02          | 多文件上传                |
| media | DELETE /api/photos/{id}             | P2-T06          | 软删记录 + 删对象           |
| media | GET /internal/photos/by-place-ids   | P2-T07          | 供 place 详情与导出的内部接口   |
| stats | GET /api/stats/lightup              | P4-T02          | 省市点亮列表与计数            |
| stats | GET /api/stats/summary              | P4-T04          | 统计卡三个数               |
| place | GET /api/export                     | P6-T02          | 打包 JSON 与全部原图        |

### 6.2 通用约定

- 时间统一 ISO-8601（`visitedOn` 用 `2026-10-03`，时间戳用带偏移的 `2026-10-03T21:04:00+08:00`）。
- 列表接口统一分页参数 `page`（从 1 开始）/ `size`（默认 20，上限 100），返回体带 `total`。桌面端左栏要靠它显示"共 N 条"并做滚动加载。
- 图片地址一律返回可直接渲染的 URL（media 生成带签名的临时地址），前端不拼对象存储路径。
- 业务错误 HTTP 200 + `code != 0`；只有未捕获异常才 500。
- 所有响应带 `traceId`，前端控制台出错时直接报这个值，后端按它 grep 日志。

**统一响应体**

```json
{
  "code": 0,
  "message": "ok",
  "data": {},
  "traceId": "9f2c4e1a8b7d4c3e",
  "timestamp": "2026-11-08T19:04:52Z"
}
```

**错误码**（唯一真源 `lifemap-common/ErrorCode`，禁止各服务私自扩展字符串）

| code          | 语义           | 典型场景                      |
| ------------- | ------------ | ------------------------- |
| 0             | 成功           |                           |
| 10400         | 参数不合法        | 坐标越界、评分给 9、日期格式错          |
| 10401         | 未登录 / 过期     | 网关无 token 或验签失败           |
| 10404         | 资源不存在        | 改一个已软删的 id                |
| 10413 / 10415 | 文件过大 / 类型不支持 | 照片 > 20MB、上传 pdf          |
| 20500         | 高德调用失败       | Key 未配、QPS 超限、status != 1 |
| 20501         | 对象存储失败       | RustFS 不可达 / 桶不存在        |
| 50000         | 服务内部错误       | 未捕获异常                     |

### 6.3 place 接口详规

**GET /api/places?page=1\&size=20\&year=2026**

```json
{
  "code": 0,
  "data": {
    "list": [
      {
        "id": 12,
        "name": "西湖",
        "lng": 120.148871, "lat": 30.247482,
        "adcode": "330106", "province": "浙江省", "city": "杭州市",
        "visitedOn": "2026-10-03",
        "rating": 5,
        "note": "断桥人太多，绕到北山街才安静",
        "thumbUrl": null
      }
    ],
    "total": 37, "page": 1, "size": 20, "pages": 2
  }
}
```

`year` 省略时返回全部年份。`thumbUrl` 在 P2 之后才有值，P1 固定返回 `null`（前端要能容忍）。

**POST /api/places**

```json
{
  "name": "西湖",
  "lng": 120.148871, "lat": 30.247482,
  "lngWgs": 120.144521, "latWgs": 30.245103,
  "adcode": "330106", "province": "浙江省", "city": "杭州市",
  "visitedOn": "2026-10-03",
  "rating": 5,
  "note": "断桥人太多，绕到北山街才安静"
}
```

| 字段              | 必填 | 校验                                                |
| --------------- | -- | ------------------------------------------------- |
| name            | 是  | 1–200 字，去首尾空格后非空                                  |
| lng / lat       | 是  | 经度 −180–180、纬度 −90–90；按 **GCJ-02** 解释             |
| lngWgs / latWgs | 否  | 传了就以它为 WGS-84 真值，`lng/lat` 由它正算；没传就由 `lng/lat` 反解 |
| adcode          | 否  | 6 位数字；缺失时允许为 null（前端可后补）                          |
| visitedOn       | 是  | `yyyy-MM-dd`，不晚于今天                                |
| rating          | 否  | 1–5 整数                                            |
| note            | 否  | ≤ 500 字                                           |

成功返回 `data` 为完整地点对象（含 `id`、`createdAt`）。

**PUT /api/places/{id}**：只改 `name / visitedOn / rating / note / adcode / province / city / 坐标`；不传的字段视为不改（局部更新）。`id` 不存在或已软删 → 10404。

**DELETE /api/places/{id}**：软删 + 写 `place_event(PLACE_DELETED, status=0)`，幂等（重复删返回成功）。

**GET /api/geo/search?keywords=西湖\&city=杭州\&page=1**

```json
{
  "code": 0,
  "data": [
    {
      "name": "西湖风景名胜区",
      "address": "西湖区龙井路1号",
      "lng": 120.148871, "lat": 30.247482,
      "adcode": "330106", "province": "浙江省", "city": "杭州市"
    }
  ]
}
```

**GET /api/geo/regeo?lng=120.148871\&lat=30.247482**

```json
{ "code": 0, "data": { "adcode": "330106", "province": "浙江省", "city": "杭州市", "address": "浙江省杭州市西湖区北山街道" } }
```

**GET /internal/places/codes?page=1\&size=2000** → `data: { "codes": ["330106","110108"], "total": 2 }`（去重后的有效 adcode 列表，供 stats 聚合）

**GET /internal/places/regions?page=1\&size=2000** → `data: { "regions": [ { "adcode": "330106", "province": "浙江省", "city": "杭州市" } ], "total": 4 }`

> 与 codes 的差别是**口径**，不是实现细节：codes 去重（回答「去过哪些区」），regions 逐条（回答「去了几个地方」，含 adcode 为 null 的记录）。点亮计数与统计卡的 `placeCount` 都以 regions 为准；省/市**名称也只有这里有**——stats 不维护行政区字典，否则区划一调整就得跟着改一份几百行的常量。

### 6.4 media / stats 契约（对应阶段展开，此处只定形状）

```json
// POST /api/places/12/photos  → multipart，字段名 files，1–9 张
{ "code": 0, "data": [ { "id": 88, "thumbUrl": "http://127.0.0.1:9000/...&X-Amz-Signature=...", "webpUrl": "...", "width": 3024, "height": 4032 } ] }

// GET /api/stats/lightup
{ "code": 0, "data": {
    "provinces": [ { "adcode": "330000", "name": "浙江省", "count": 6 } ],
    "cities":    [ { "adcode": "330100", "name": "杭州市", "count": 4 } ] } }

// GET /api/stats/summary
{ "code": 0, "data": { "provinceCount": 7, "cityCount": 12, "placeCount": 37 } }
```

## 7. 关键实现规约

**① 坐标转换（收在 place-service）**：照片 EXIF 是 WGS-84，高德底图是 GCJ-02，国内相差 300–800 米。入库前统一转 GCJ-02，同时保留 WGS-84 原值以便换底图。

|                                                                   |   |                              |   |                                                 |
| ----------------------------------------------------------------- | - | ---------------------------- | - | ----------------------------------------------- |
| **② 点亮不落库（stats-service）**：从 place 拉 adcode 列表，用 \`left(adcode,2) |   | '0000'` 聚合省份、`left(adcode,4) |   | '00'\` 聚合城市，结果放 Redis 缓存 5 分钟。改判定口径只改聚合 SQL 一处。 |

**③ 图片管线一次做对（media-service）**：校验类型与大小 → 按 EXIF 纠正方向 → 生成 2048px WebP（详情大图）与 480px 缩略图（时间轴与网格）→ 原图按 `年/月/uuid` 存入 RustFS。原图永不修改。

尺寸口径由桌面布局反推：右栏详情区约 780×560 逻辑像素，2 倍屏需要 1560px，取 2048 留余量给全屏看图；左栏缩略图 72×72、点亮网格 240px 宽，2 倍屏取 480。手机上 1600/400 够用，桌面不够。

**④ 软删与对账**：删除地点写软删标记 + 事件表；media 每日对账任务清理孤儿照片，孤儿对象超过 7 天自动删除。

**⑤ 地图交互（前端）**：桌面鼠标语义与触摸不同，禁止照搬手势——单击选点、右键弹"在此添加"，拖拽移动地图，滚轮缩放。标记点超过 200 个时开高德聚合（`MarkerClusterer`），否则 1440 宽屏上会糊成一片。

**⑥ 大图查看（前端）**：详情页照片主图用 `object-fit: contain`，点击进 `el-image-viewer` 全屏并支持方向键切换。不要做成移动端那种左右滑动轮播——鼠标拖拽轮播的体验很差。

**⑦ 一卡一提交（v3.0 新增）**：每张任务卡一次 commit，消息模板 `feat(p1): 完成地点列表分页查询`。这条不是为了好看，是为了让 `git revert` 的作用域等于一张卡——上一轮 32 个文件挤在一起，回退一次等于丢掉两天。

## 8. 本地运行

### 8.1 进程与资源

| 进程            | 形态       | 端口          | 内存上限  |
| ------------- | -------- | ----------- | ----- |
| postgres      | 容器       | 5432        | 768MB |
| redis         | 容器       | 6379        | 128MB |
| rustfs        | 容器       | 9000 / 9001 | 384MB |
| nacos         | 容器       | 8848 / 9848 | 512MB |
| gateway       | 宿主机 JVM  | 8080        | 384MB |
| place-service | 宿主机 JVM  | 8081        | 512MB |
| media-service | 宿主机 JVM  | 8082        | 512MB |
| stats-service | 宿主机 JVM  | 8083        | 384MB |
| vite          | 宿主机 Node | 5173        | 300MB |

另有一个 `s3cli` 容器（`minio/mc` 镜像，无端口，仅用于命令行查桶），与 RustFS 同一网络。

常驻约 3.8GB。中间件用 compose 起，全部配 healthcheck；应用侧用 Nacos 服务名做依赖，不靠启动顺序硬凑——某个服务晚起几秒，网关重试一次就恢复。

**WSL2 内存必须限**：`C:\Users\<用户名>\.wslconfig` 写 `memory=6GB`，否则 WSL 默认吃掉宿主一半内存，IDEA 会跟着卡。（本机已配：6GB / 8 核 / swap 2GB。）

### 8.2 Nacos 配置规约

单机模式即可。服务注册到同一 namespace（`lifemap-dev`）；配置按 group 拆分（GATEWAY / PLACE / MEDIA / STATS），改数据库连接串不用重新打镜像。配置源文件放 `deploy/nacos/<GROUP>/*.yaml`，由 `scripts/nacos-init.sh` 幂等发布。配置变更走 Nacos 控制台，服务侧加 `@RefreshScope` 热更新。

本地只有一个环境，**不要建多 namespace**——`lifemap-dev` 一个就够，多建只会让自己在控制台里点错。

### 8.3 启动顺序

```bash
# 1. 中间件
docker compose --env-file .env up -d
./scripts/nacos-init.sh          # 首次执行一次

# 2. 首次拉代码后先装父工程与 common，否则 -pl 单模块跑会找不到依赖
mvn -DskipTests install          # 或 ./mvnw

# 3. 后端四服务（各自一个终端，或 IDEA 里一起跑）
mvn -pl lifemap-gateway        spring-boot:run
mvn -pl lifemap-place-service  spring-boot:run
mvn -pl lifemap-media-service  spring-boot:run
mvn -pl lifemap-stats-service  spring-boot:run

# 4. 前端
cd MyLittleLifeMap-frontend && npm run dev

# 5. 自检
./scripts/smoke-test.sh
```

P7 把上面这些步骤收进 `scripts/dev-up.sh`（Windows 用 `.cmd`），开机只跑一条命令。

### 8.4 备份

本地没有异地存储，备份靠外接硬盘。Windows 任务计划每日 03:00 执行：

1. `pg_dump` 导出 `place_db` 与 `media_db`，`gzip` 后落到 `D:\lifemap-backup\db\yyyyMMdd\`
2. `mc mirror` 把 RustFS 的 `lifemap` 桶同步到 `D:\lifemap-backup\rustfs\`（宿主机装 mc，或在 `s3cli` 容器里跑并把备份目录挂进去）
3. 导出 Nacos 配置到同名目录
4. 保留 30 天，超期自动删；每月把 `D:\lifemap-backup` 整目录拷一次到移动硬盘

每月在测试库跑一次 `pg_restore` 恢复演练——没验证过的备份等于没有备份。

### 8.5 当前基线（P0 已完成，别重做）

下面是 `ec90b01` 之后的真实状态，动手前先对一遍，别把已有的东西又写一遍：

| 已存在           | 位置                                              | 说明                                                |
| ------------- | ----------------------------------------------- | ------------------------------------------------- |
| 父 POM + 5 个模块 | 根 `pom.xml`                                     | Boot 3.3.5 / SC 2023.0.3 / SCA 2023.0.3.2，Java 21 |
| 统一响应体与错误码     | `lifemap-common/.../api/`                       | `ApiResponse`、`ErrorCode` 已就绪，**直接用，不要重写**        |
| 透传头常量         | `lifemap-common/.../constant/HeaderConstants`   | `X-User-Id` / `X-Trace-Id` / MDC key              |
| 中间件编排         | `docker-compose.yml` + `.env`                   | 4 容器全部绑 `127.0.0.1`，healthcheck 已配                |
| 库表基线          | 各服务 `src/main/resources/db/migration/V1__*.sql` | place 三表 + 3 索引、photo 一表 + 1 索引                   |
| Nacos 配置源     | `deploy/nacos/<GROUP>/*.yaml`                   | 由 `scripts/nacos-init.sh` 发布                      |
| 验收脚本          | `scripts/smoke-test.sh`                         | 17 项，P0 实跑全 PASS                                  |
| 四个启动类         | 各模块 `*Application`                              | 仅空壳，place 尚未引 MyBatis-Plus                        |

**P1 的起点就是这张表**：`place-service` 里目前只有一个 `PlaceServiceApplication`，其余 31 个文件都要在本阶段按卡逐步建出来。

### 8.6 启动类问题速查（本地环境特有）

| 现象                             | 原因                                           | 处理                                               |
| ------------------------------ | -------------------------------------------- | ------------------------------------------------ |
| 端口不是 8081                      | 环境变量里有 `SERVER__PORT`（宽松绑定会顶掉 `server.port`） | 启动加 `--server.port=8081`，或 `env -u SERVER__PORT` |
| 启动即报连不上 Nacos                  | Docker Desktop 没起                            | `docker compose up -d`，等 healthcheck 转 healthy   |
| Flyway 报 checksum mismatch     | 改了已执行过的 `V1__` 脚本                            | 本地库直接 `docker compose down -v` 重建（数据可丢）          |
| `-pl` 单模块跑找不到 `lifemap-common` | 没 install 到本地仓库                              | `mvn -DskipTests install`                        |
| 控制台中文乱码                        | Windows 终端编码                                 | `chcp 65001`，或 IDEA 里 `-Dfile.encoding=UTF-8`    |

---

# Part II　分步实施手册

## 9. 阶段总览

| 阶段               | 任务卡  | 粒度         | 交付物          | 累计文件（估） |
| ---------------- | ---- | ---------- | ------------ | ------- |
| P0 基础设施          | 已完成  | —          | 中间件可连通       | 20      |
| P1 place-service | 12 张 | 30–90 min  | 地点能增删改查、能搜高德 | +28     |
| P2 media-service | 8 张  | 45–120 min | 照片能传能看       | +18     |
| P3 gateway       | 6 张  | 30–60 min  | 统一入口、能登录     | +12     |
| P4 stats-service | 5 张  | 30–60 min  | 点亮数据能出       | +9      |
| P5 前端            | 12 张 | 60–150 min | 浏览器里能走完整流程   | +40     |
| P6 联调            | 5 张  | 45–90 min  | 主流程无阻塞、能导出   | +6      |
| P7 本地化           | 4 张  | 30–60 min  | 一条命令起停、备份可用  | +5      |

**P1 为什么是 12 张而不是 1 张**：上一轮 P1 产出 32 个文件，正好是 12 张卡 × 平均 2.7 个文件。拆开之后每张卡的产出你都能在 10 分钟内读完并说清意图。12 张卡的实际顺序不是按"技术分层"，而是按"依赖 + 可验证性"排的：先让服务能回一个结构化错误，再让表能读，再让数据能写，最后才接外部依赖。


**P1 卡的依赖链**（横着看，不是竖着）：

```text
T01 依赖与配置
 └─T02 错误与 traceId 骨架 ─┬─T03 实体与 Mapper ─┬─T04 列表
                            │                    ├─T05 新增
                            │                    └─T08 详情/修改
                            ├─T06 坐标转换(纯工具,可并行)
                            └─T10 高德客户端(可并行)

T05 ─T07 坐标接入新增   T05 ─T09 软删+事件   T10 ─T11 逆地理   T04/T08 ─T12 内部接口
```

T06、T10 是纯工具/外部客户端，不依赖数据库，可以在等 T03/T04 的时候并行做——这也是为什么它们被拆成独立的卡：可以先写、先测，不阻塞主线。

## 9.1 P1　place-service（12 张卡）

**阶段目标**：地点能增、能查、能改、能软删；能搜高德拿候选；能给 stats 提供 adcode。

**包结构**（本阶段结束时的样子，26 个主代码文件 + 3 个测试类）

```text
com.hc.lifemap.place
├── config/      MybatisPlusConfig, AmapProperties
├── entity/      Place, PlaceEvent
├── mapper/      PlaceMapper, PlaceEventMapper
├── dto/         PlaceCreateRequest, PlaceUpdateRequest, PlaceVO, PlaceListItemVO, PageResult
├── client/      AmapClient, AmapPoi
├── service/     PlaceQueryService, PlaceCommandService, GeoService
├── controller/  PlaceController, GeoController, InternalController
├── util/        CoordinateConverter
├── web/         TraceIdFilter, ApiResponseAdvice
├── exception/   BizException, GlobalExceptionHandler
└── constant/    PlaceEventType
```

---

### P1-T01　依赖与 MyBatis-Plus 装配

`30 min`　`依赖 环境`　`新建 1 · 修改 3`

**需求**：项目要能读写真库里的地点数据。打卡记录存在 PostgreSQL 的 place 表，Java 侧要有一个能增删改查、能分页、能把数据库字段正确映射成对象的持久层，否则后面所有业务接口都无从落地。

**职责**：把 MyBatis-Plus 接到 `place_db` 上并让分页插件生效。**不负责**建表（P0 的 Flyway 已建）、不写任何业务规则。

**文件清单**

| # | 文件                                  | 行   | 职责                                    |
| - | ----------------------------------- | --- | ------------------------------------- |
| 1 | `config/MybatisPlusConfig.java`     | 25  | 注册 `MybatisPlusInterceptor` + 分页内层拦截器 |
| 2 | *改* 根 `pom.xml`                     | ±3  | `mybatis-plus.version` 3.5.9 → 3.5.16 |
| 3 | *改* `lifemap-place-service/pom.xml` | +20 | MP starter、jsqlparser、lombok          |
| 4 | *改* `application.yaml`              | +8  | MP 日志与全局 id 策略                        |

**为什么升到 3.5.16**：3.5.9 起分页插件被拆到独立模块 `mybatis-plus-jsqlparser`，只引 starter 时 `PaginationInnerInterceptor` 不在类路径上，启动报 `ClassNotFound`；3.5.16 的分页器对 PG 方言处理也更稳。父 POM 里有 `<mybatis-plus.version>`，改一处即可。

**动手**

- 根 `pom.xml` 把 `mybatis-plus.version` 改成 3.5.16。
- `lifemap-place-service/pom.xml` 加三个依赖，坐标见 §3.2，都不写 `<version>`（父 POM 管）：

| 依赖 | 关键点 |
| --- | --- |
| `mybatis-plus-spring-boot3-starter` | Boot 3 只能用这个，名字里必须有 `spring-boot3` |
| `mybatis-plus-jsqlparser` | 分页插件本体，缺了启动就报 `ClassNotFound` |
| `lombok` | 要 `<optional>true</optional>`，父 POM 的 boot 插件已把它排除出 fat jar |

- 写 `config/MybatisPlusConfig`：一个 `@Bean`，返回 `MybatisPlusInterceptor`，往里 `addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL))`。没有这个 Bean，`selectPage` 会退化成全表查。
- `application.yaml` 补三项（与 `spring` 同级，注意缩进）：`map-underscore-to-camel-case` 打开、`log-impl` 用 StdOut（练手阶段要看真实 SQL）、`global-config.db-config.id-type: auto`。

**验证**

```bash
mvn -pl lifemap-place-service -am -q dependency:tree -Dincludes=com.baomidou
```

期望：`mybatis-plus-spring-boot3-starter:3.5.16` 与 `mybatis-plus-jsqlparser:3.5.16` 都在树上；启动服务后控制台无 `No qualifying bean of type 'PlaceMapper'` 之外的 MP 报错。

**自检**

- [ ] 版本号只在根 POM 里出现一次，子模块没有硬编码版本
- [ ] 启动日志里能看到 Hikari 连上 `place_db`
- [ ] `log-impl` 打开了，后面每张卡都能看到实际 SQL

**坑**

- 别引 `mybatis-plus-boot-starter`（那是 Boot 2 的），引了会报 `FactoryBean` 冲突。
- `log-impl` 只在开发开，P7 记得关掉，否则日志几百兆。

---

### P1-T02　错误体系与 traceId 骨架

`60 min`　`依赖 P1-T01`　`新建 5 · 修改 0`

**需求**：前端出错时要能给用户一句人话（比如"到访日期不能晚于今天"），而不是一片空白或一串英文堆栈；同时要给出一个编号，让人能拿着它去日志里找到这一次请求。

**职责**：统一定义全服务的错误出口：业务错误 → HTTP 200 + 业务码；traceId 从请求头进、进日志、回填到响应体。**不负责**任何具体业务校验。

**文件清单**

| # | 文件                                      | 行  | 职责                        |
| - | --------------------------------------- | -- | ------------------------- |
| 1 | `exception/BizException.java`           | 22 | 业务异常，携带 `ErrorCode`       |
| 2 | `exception/GlobalExceptionHandler.java` | 50 | 三类异常 → 统一响应               |
| 3 | `web/TraceIdFilter.java`                | 40 | 入站取/生成 traceId，写 MDC 与响应头 |
| 4 | `web/ApiResponseAdvice.java`            | 30 | 把 MDC 里的 traceId 回填进响应体   |
| 5 | `controller/PingController.java`        | 20 | 临时探针，验证完可以留作 health 用     |

**为什么单独成卡**：后面每张卡都要靠它验证"参数错了返回什么"。先把错误口径立起来，后面 10 张卡的验证命令才有统一的期望输出。这是典型的"基础设施先行"，但它只有 5 个文件、完全不依赖 DB，所以不亏。

**实现要点**

| 类 | 必须做到 |
| --- | --- |
| `BizException` | 携带 `ErrorCode`；两个构造器（只给码 / 码 + 自定义文案）；对外暴露 `errorCode()` |
| `GlobalExceptionHandler` | 三类异常各一个处理方法：`BizException` → 对应码与原 message；`MethodArgumentNotValidException` → 10400，message 拼成 `字段 提示; 字段 提示`；`Exception` → 50000，同时打 error 日志 |
| `TraceIdFilter` | 继承 `OncePerRequestFilter`；取 `X-Trace-Id`，为空则生成 16 位；写 MDC 与响应头；`finally` 清 MDC，避免线程复用串号 |
| `ApiResponseAdvice` | 实现 `ResponseBodyAdvice<Object>`；`supports()` 只认 `ApiResponse`；`beforeBodyWrite()` 把 MDC 的 traceId 回填 |

`ApiResponse` 是 record，`withTraceId` 返回新实例——回填要用它的返回值，改原对象无效。

**验证**

```bash
curl -s "http://127.0.0.1:8081/api/ping" | python -m json.tool
# 期望：{"code":0,"message":"ok","data":"pong","traceId":"<16位>","timestamp":"..."}

curl -s "http://127.0.0.1:8081/api/ping?fail=1" | python -m json.tool
# 期望：{"code":10400,"message":"演示用参数错误","data":null,"traceId":"<16位>",...}

curl -si "http://127.0.0.1:8081/api/ping" | grep -i x-trace-id
# 期望：响应头里有 X-Trace-Id，且与响应体里的 traceId 一致
```

**自检**

- [ ] 两个 curl 的 HTTP 状态码都是 200（业务错误不是 500、不是 400）
- [ ] 响应体的 `traceId` 与响应头 `X-Trace-Id` 相同
- [ ] 日志行里带 `[traceId=9f2c...]`（`application.yaml` 的 log pattern 已配）
- [ ] `GlobalExceptionHandler` 限定在 `controller` 包，没有把 actuator 的响应也包掉

**坑**

- `@RestControllerAdvice` 不限包时，`/actuator/health` 也会被 advice 处理，返回的结构变成 `ApiResponse`，`smoke-test.sh` 会判失败。加 `basePackages`。
- `ApiResponse` 是 `record`，`withTraceId` 返回新实例，别指望改原对象。
- MDC 是 ThreadLocal，异步/线程池里会丢；本阶段全是同步处理，先不管，P6 再说。

---

### P1-T03　实体、Mapper 与一条只读查询

`60 min`　`依赖 P1-T01/T02`　`新建 5 · 修改 0`

**需求**：一条打卡记录最终落在 place 表里，如果 Java 对象和表字段对不上，存进去的坐标会丢末位、时间会漂 8 小时——这种错要等到点亮算错才会被发现，所以必须先把映射定死。

**职责**：建立两张表（place / place_event）与 Java 类的映射，并验证"能连上、能读、类型对"。**不负责**查询条件和业务逻辑。

**文件清单**

| # | 文件                                     | 行  | 职责                          |
| - | -------------------------------------- | -- | --------------------------- |
| 1 | `entity/Place.java`                    | 45 | 表映射，13 个字段                  |
| 2 | `entity/PlaceEvent.java`               | 32 | 事件映射，**不含 payload**         |
| 3 | `mapper/PlaceMapper.java`              | 10 | `extends BaseMapper<Place>` |
| 4 | `mapper/PlaceEventMapper.java`         | 10 | 同上                          |
| 5 | `test/.../mapper/PlaceMapperTest.java` | 35 | 只验证"能连、能读、类型对"              |

**字段映射要求**

| 字段 | Java 类型 | 注解 / 注意 |
| --- | --- | --- |
| `id` | `Long` | `@TableId(type = IdType.AUTO)` |
| `name` / `adcode` / `province` / `city` / `note` | `String` | 驼峰与下划线靠 `map-underscore-to-camel-case` 自动映射 |
| `lng` / `lat` / `lngWgs` / `latWgs` | `BigDecimal` | 用 double 会丢末位 |
| `visitedOn` | `LocalDate` | |
| `rating` | `Integer` | |
| `createdAt` / `updatedAt` | `OffsetDateTime` | 标 `insertStrategy = FieldStrategy.NEVER`，让 PG 默认值 `now()` 生效 |
| `deletedAt` | `OffsetDateTime` | 普通字段，null 表示有效 |
| `payload` | —— | **不映射**，见坑 |

**验证**

```bash
mvn -pl lifemap-place-service -am test -Dtest=PlaceMapperTest
```

期望：`Tests run: 1, Failures: 0`，且控制台能看到 `select count(*) from place` 的真实 SQL。

**自检**

- [ ] `PlaceEvent` 里**没有** `payload` 字段
- [ ] `createdAt` 标了 `insertStrategy = NEVER`（让 PG 默认值 `now()` 生效）
- [ ] 测试类里断言的是 `selectCount(null) == 0`，不是"不抛异常"
- [ ] `@MapperScan("com.hc.lifemap.place.mapper")` 加在启动类上，或两个 Mapper 各自标 `@Mapper`

**坑**

- **`payload` 是 jsonb**。实体里映射了它、插入时又给 null，PG 会报 `column "payload" is of type jsonb but expression is of type character varying`。本阶段用不到它，直接不映射。
- `OffsetDateTime` 与 PG 的 `TIMESTAMPTZ` 是官方推荐搭配；换成 `LocalDateTime` 会漂 8 小时，且 Flyway 建的表带时区，反序列化时最容易出这个错。
- `NUMERIC(10,6)` 用 `BigDecimal`，别用 `double`——P1-T06 的坐标断言会因此飘。

---

### P1-T04　列表查询 `GET /api/places`

`60 min`　`依赖 P1-T03`　`新建 4 · 修改 0`

**需求**：打开应用，左栏要按时间倒序列出所有去过的地方，最近去的在最上面；往下滚能继续加载；切换年份只看那一年。用户靠它找"去年秋天去的那个湖"（R07）。

**职责**：提供分页 + 年份筛选的读取接口，并返回总数供"共 N 条"和"还能不能继续滚"使用。**不负责**关键词搜索、不负责聚合统计。

**文件清单**

| # | 文件                                | 行  | 职责                                     |
| - | --------------------------------- | -- | -------------------------------------- |
| 1 | `dto/PageResult.java`             | 28 | 分页壳：list / total / page / size / pages |
| 2 | `dto/PlaceListItemVO.java`        | 30 | 左栏一行所需字段 + `thumbUrl`（本阶段恒 null）       |
| 3 | `service/PlaceQueryService.java`  | 45 | 拼 wrapper、调分页、转 VO                     |
| 4 | `controller/PlaceController.java` | 35 | `@RequestParam` + 入参范围校验               |

**实现要点**

- 条件构造三件事：`deleted_at IS NULL`、`visited_on DESC`、`id DESC`（同一天多条时顺序才稳定）。
- 年份筛选走区间：`>= 当年 1 月 1 日` 且 `< 次年 1 月 1 日`，不要用 `EXTRACT(YEAR ...)`。
- `page` 小于 1 抛 10400；`size` 进来先夹到 100 上限。
- 分页用 `Page<Place>` + `selectPage`（依赖 T01 的拦截器），转 VO 时 `thumbUrl` 固定 null。

**验证**

```bash
curl -s "http://127.0.0.1:8081/api/places?page=1&size=5" | python -m json.tool
```


期望：`code=0`，`data.list=[]`，`data.total=0`，`data.page=1`，`data.pages=0`。

```bash
curl -s "http://127.0.0.1:8081/api/places?page=0" | python -m json.tool
```

期望：`code=10400`（page 从 1 开始），而不是抛 500。

**自检**

- [ ] 空结果返回 200 + 空数组，不是 404
- [ ] `size` 传 500 时被夹到 100（打日志或看 SQL 的 limit）
- [ ] `isNull(deletedAt)` 没有漏
- [ ] SQL 日志里是 `ORDER BY visited_on DESC, id DESC`，且带 `LIMIT`

**加练**：加 `sort` 参数（`visitedOn` / `createdAt` / `rating`），白名单校验后再拼 order by。

---

### P1-T05　新增 `POST /api/places`

`75 min`　`依赖 P1-T04`　`新建 3 · 修改 1`

**需求**：用户在表单里填完一个地点、点保存，这条记录要进库并立刻出现在列表和地图上；同时前端需要拿回数据库生成的 id，因为接下来传照片要用它（R01 / R02 / R03）。

**职责**：接收表单数据 → 校验 → 落库 → 返回带 id 的完整对象。**不负责**选点（T10/T11）与照片（P2）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `dto/PlaceCreateRequest.java` | 55 | 入参 + Jakarta Validation 注解 |
| 2 | `dto/PlaceVO.java` | 40 | 出参（详情与新增共用） |
| 3 | `service/PlaceCommandService.java` | 55 | 参数 → 实体 → 落库 |
| 4 | *改* `PlaceController` | +15 | 加 POST 方法 |

**关键点**

- 校验注解：`@NotBlank` + `@Size(max=200)`（name）、`@NotNull @DecimalMin("-180") @DecimalMax("180")`（lng）、`@NotNull @PastOrPresent`（visitedOn）、`@Min(1) @Max(5)`（rating）、`@Size(max=500)`（note）。
- 控制器方法参数加 `@Valid @RequestBody`，漏了 `@Valid` 所有注解都不生效——这是最常见的"校验没起作用"。
- `visitedOn` 用 `LocalDate` 接，Jackson 需要 `spring.jackson.serialization.write-dates-as-timestamps: false`（Boot 默认已是 false），并在 DTO 上标 `@JsonFormat(pattern = "yyyy-MM-dd")` 更稳。
- 入库前把 `name` 做 `trim()`，全空格判为非法。

**验证**

```bash
curl -s -X POST "http://127.0.0.1:8081/api/places" \
  -H "Content-Type: application/json" \
  -d '{"name":"西湖","lng":120.148871,"lat":30.247482,"adcode":"330106","province":"浙江省","city":"杭州市","visitedOn":"2026-10-03","rating":5,"note":"断桥人太多"}' \
  | python -m json.tool
```

期望：`code=0`，`data.id=1`。

```bash
curl -s -X POST "http://127.0.0.1:8081/api/places" -H "Content-Type: application/json" \
  -d '{"name":"  ","lng":200,"lat":30,"visitedOn":"2099-01-01"}' | python -m json.tool
```

期望：`code=10400`，`message` 里同时列出三个字段的问题。

**自检**

- [ ] 非法请求返回 10400 且 message 能定位到字段，不是 500
- [ ] 落库后 `lng` 在 psql 里是 `120.148871`，末位没被截断
- [ ] 再跑一次 T04 的列表命令，`total=1`
- [ ] 返回体里的 `createdAt` 带时区偏移

**坑**：`@Valid` 加在 `@RequestBody` 前面的参数上；加在类上无效。字段错误聚合用 `getFieldErrors()`，不是 `getAllErrors()`（后者会混入对象级错误，message 对不上字段名）。

---

### P1-T06　坐标转换工具（纯函数，可并行）

`90 min`　`依赖 —`　`新建 2 · 修改 0`

**需求**：手机照片的 EXIF 坐标、地图原始点位都是 WGS-84，而高德底图吃 GCJ-02，国内两者差 300–800 米。不换算，你点的是西湖，标记会落到隔壁街区（R02 / R11 的前置）。

**职责**：提供 WGS-84 ⇄ GCJ-02 的双向换算与可验证的误差。**不负责**存取库、不联网，纯函数。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `util/CoordinateConverter.java` | 120 | 正算 + 迭代反解 + 出国判断 |
| 2 | `test/.../util/CoordinateConverterTest.java` | 70 | 性质测试 + 范围测试 |

**为什么必须做**：照片 EXIF、手动点击取点给的都是 WGS-84，高德底图吃 GCJ-02，国内两者差 300–800 米。不转的话，你点的是西湖，标记落到隔壁小区。

**算法口径**（克拉索夫斯基椭球，公开算法，不必自己推）

| 参数 | 值 | 含义 |
| --- | --- | --- |
| 长半轴 `a` | 6378245.0 | 克拉索夫斯基椭球 |
| 偏心率平方 `ee` | 0.00669342162296594323 | 同上 |

- **正算**：先判是否在国内（粗略矩形即可），境外原样返回；否则算出经纬两个方向的偏移量（公开的 `transformLat` / `transformLng` 公式），再按子午圈与卯酉圈曲率半径换算成度后加到原坐标——这一步是"米 → 度"的量纲换算，`π` 漏了结果就是错的但不会报错。
- **反解**：没有解析解，用不动点迭代——以 GCJ 坐标为初值，每轮正算一次、按差值回退，15 轮或误差 < 1e-9 即收敛。
- 两个方法统一返回 `double[2]`（lng, lat）；`outOfChina` 单独成私有方法，因为测试要单独覆盖它。

**验证**（先写测试，再改实现——红绿灯）

三个断言，缺一不可：

1. **往返一致**：杭州、北京、乌鲁木齐三点 `wgs → gcj → wgs`，与原值差 < 1e-6 度。
2. **偏移量合理**：北京点正算后位移落在 100–1000 米之间。
3. **境外不偏移**：伦敦坐标原样返回。

```bash
mvn -pl lifemap-place-service -am test -Dtest=CoordinateConverterTest
```

**自检**

- [ ] 三个测试先红后绿（先写测试跑一次，看到失败再写实现）
- [ ] 往返误差 < 1e-6 度（约 0.1 米）
- [ ] 伦敦坐标原样返回（`outOfChina` 生效）
- [ ] 反解最多迭代 15 次就有 `break`，不是死循环（故意把阈值调到 1e-15 试试会不会挂）

**坑**

- 反解的初值必须用 GCJ 值本身，不能用 0——否则前几次迭代会跑很远。
- `Math.cos(radLat)` 在极区会趋零，导致 dLng 爆炸；`outOfChina` 已经兜住中国以外，但单测里加个漠河的点会更安心。
- 别去网上抄"加固定偏移量"的简化版，那个只在极小范围近似成立。

**加练**：把 `outOfChina` 的矩形范围改成按省份白名单，避免边境地区被跳掉。

---

### P1-T07　把坐标口径接进入库

`45 min`　`依赖 P1-T05/T06`　`新建 0 · 修改 3`

**需求**：同一个地点，坐标可能来自两个地方：用户在地图上点（GCJ-02）或照片 EXIF（WGS-84）。无论从哪来，库里都必须两套坐标齐全，将来换底图不用重新采集（R02）。

**职责**：判定以哪套坐标为真值，并算出另一套存进对应字段。**不负责**改表结构（表里已有四个坐标字段）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | *改* `PlaceCommandService` | +25 | 判定口径分支 |
| 2 | *改* `PlaceCreateRequest` | +4 | 补 `lngWgs/latWgs` 两个可选字段 |
| 3 | *改* `PlaceServiceTest` | +30 | 两条分支各一个用例 |

**判定规则**（写死在注释里，别改）

```text
传了 lngWgs/latWgs  → 以它为 WGS-84 真值，正算得到 GCJ 存 lng/lat
没传                → 把 lng/lat 当 GCJ 真值，反解得到 WGS 存 lng_wgs/lat_wgs
两者都传但互相矛盾   → 以 WGS 为准（EXIF 是原始数据，GCJ 是派生数据）
```

**验证**

```bash
# 只给 GCJ，期望库里自动补出 WGS
curl -s -X POST "http://127.0.0.1:8081/api/places" -H "Content-Type: application/json" \
  -d '{"name":"测试A","lng":120.148871,"lat":30.247482,"visitedOn":"2026-10-01"}' >/dev/null
docker compose exec -T postgres psql -U lifemap -d place_db \
  -c "select name,lng,lat,lng_wgs,lat_wgs from place order by id desc limit 1;"
```

期望：`lng_wgs` 比 `lng` 小约 0.004 度（杭州约 400 米），且不为 null。

```bash
# 给 WGS，期望 lng/lat 被正算成 GCJ
curl -s -X POST "http://127.0.0.1:8081/api/places" -H "Content-Type: application/json" \
  -d '{"name":"测试B","lng":0,"lat":0,"lngWgs":120.144521,"latWgs":30.245103,"visitedOn":"2026-10-01"}' >/dev/null
```

期望：库里 `lng≈120.1489`、`lat≈30.2474`，而不是 0。

**自检**

- [ ] 两条分支各一个测试，都断言了四个坐标字段
- [ ] `lng_wgs/lat_wgs` 在库里绝不为 null
- [ ] 矛盾输入的取舍在代码注释里写清楚，且测试覆盖

**坑**：`lngWgs` 为 0 是合法值（赤道/本初子午线），判断"有没有传"必须用 `!= null`，不能用 `!= 0`。

---

### P1-T08　详情与修改 `GET / PUT /api/places/{id}`

`60 min`　`依赖 P1-T05`　`新建 1 · 修改 3`

**需求**：点开一条记录能看到当时的全部信息（照片、笔记、评分、坐标）；事后想补一句笔记或改评分，要能存回去，而且没动过的字段不能被清空（R08）。

**职责**：读单条详情 + 局部更新可编辑字段。**不负责**删除（T09）、不负责照片（P2）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `dto/PlaceUpdateRequest.java` | 40 | 全字段可空，null 表示不改 |
| 2 | *改* `PlaceQueryService` | +12 | 详情查询，过滤软删 |
| 3 | *改* `PlaceCommandService` | +30 | 局部更新 + `updatedAt` |
| 4 | *改* `PlaceController` | +25 | 两个新方法 |

**关键点**

- 详情查询条件必须带 `isNull(deletedAt)`，否则删掉的地点还能查到。
- 局部更新用 `UpdateWrapper` 或"先查后改"，不要用 MP 的 `updateById` 直接传请求对象——它会把你没传的字段一起写成 null。
- `updatedAt` 手动赋 `OffsetDateTime.now()`，表里没有触发器。

**验证**

```bash
curl -s "http://127.0.0.1:8081/api/places/1" | python -m json.tool
# 期望 code=0 且字段齐全

curl -s -X PUT "http://127.0.0.1:8081/api/places/1" -H "Content-Type: application/json" \
  -d '{"rating":4,"note":"改了笔记"}' | python -m json.tool

curl -s -X PUT "http://127.0.0.1:8081/api/places/9999" -H "Content-Type: application/json" \
  -d '{"rating":4}' | python -m json.tool
# 期望 code=10404，HTTP 200
```

**自检**

- [ ] 只传 `rating` 时 `name` 没被改成 null（去 psql 看一眼）
- [ ] `updatedAt` 变了，`createdAt` 没变
- [ ] id 不存在返回 10404，不是 500 也不是空 body

---

### P1-T09　软删与删除事件

`45 min`　`依赖 P1-T08`　`新建 1 · 修改 2`

**需求**：用户误删了一条记录时，不希望照片文件立刻消失；而照片归 media 服务管，place 删不到它。所以 place 只打删除标记，并留一条"这个地点被删了"的事件，交给 media 后续对账清理。

**职责**：软删 + 写删除事件 + 幂等。**不负责**删照片（P6-T03 的对账任务负责）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `constant/PlaceEventType.java` | 12 | 枚举，当前只有 `PLACE_DELETED` |
| 2 | *改* `PlaceCommandService` | +35 | 事务内软删 + 写事件 |
| 3 | *改* `PlaceController` | +10 | DELETE 方法 |

**实现要点**

- 方法标 `@Transactional`，两步写在同一事务：先置 `deleted_at`，再插一条事件。
- 幂等：查不到、或 `deletedAt` 已非空，直接返回（不报错、不重复写事件）。
- 事件只写三列：`place_id`、`event_type`（`PLACE_DELETED`）、`status = 0`；`payload` 不写，交给列默认值。
- 返回 `void`，控制器包成 `ApiResponse.ok()`。

**验证**

```bash
curl -s -X DELETE "http://127.0.0.1:8081/api/places/1" | python -m json.tool
curl -s -X DELETE "http://127.0.0.1:8081/api/places/1" | python -m json.tool   # 幂等

curl -s "http://127.0.0.1:8081/api/places/1" | python -m json.tool              # 期望 10404
curl -s "http://127.0.0.1:8081/api/places?page=1&size=10" | python -m json.tool  # 期望 total 减 1

docker compose exec -T postgres psql -U lifemap -d place_db \
  -c "select count(*) from place; select place_id,event_type,status from place_event;"
```

**自检**

- [ ] `place` 表行数没减少（只多了 `deleted_at`）
- [ ] `place_event` 有且只有一条 `PLACE_DELETED / status=0`（重复删不重复写）
- [ ] 事务生效：故意让写事件抛异常，软删能回滚

**坑**：`place_event.payload` 是 jsonb 且 `NOT NULL DEFAULT '{}'`。实体里没有这个字段 → 插入时不带该列 → 默认值生效。如果哪天映射了它又给 null，会报类型不匹配（见 T03）。

---

### P1-T10　高德客户端与 POI 搜索

`90 min`　`依赖 P1-T02`　`新建 5 · 修改 1`

**需求**：用户只记得"西湖"，不想手输经纬度。输入关键词要能出候选列表，选中后名称、坐标、省市区、adcode 一起填进表单——adcode 决定点亮算到哪个省（R01）。

**职责**：代理高德 Web 服务，把高德报文转成前端可直接使用的结构。**不负责**逆地理（T11）、不负责缓存。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `config/AmapProperties.java` | 25 | `@ConfigurationProperties("lifemap.geo.amap")` |
| 2 | `client/AmapPoi.java` | 20 | record，映射单个 POI |
| 3 | `client/AmapClient.java` | 90 | 发请求、判 `status`、错误映射 |
| 4 | `service/GeoService.java` | 45 | 编排：关键词 → 候选 |
| 5 | `controller/GeoController.java` | 30 | 两个 GET |
| 6 | *改* 启动类 | +1 | `@ConfigurationPropertiesScan` |

**高德返回长这样**（`GET https://restapi.amap.com/v3/place/text?key=..&keywords=西湖&city=杭州&offset=20&page=1`）

```json
{"status":"1","info":"OK","infocode":"10000","count":"1",
 "pois":[{"id":"B0FFH8","name":"西湖风景名胜区","location":"120.148871,30.247482",
          "pname":"浙江省","cityname":"杭州市","adcode":"330106","address":"龙井路1号"}]}
```

**关键点**

- `location` 是 `"lng,lat"` 一个字符串，要 split 后转 `BigDecimal`。
- `status` 是字符串 `"1"` 才成功，`"0"` 是失败，失败原因看 `info` / `infocode`。
- 请求超时 3 秒（Nacos 里 `lifemap.geo.amap.timeout: 3s`），用 `RestClient` + `SimpleClientHttpRequestFactory` 设 `connectTimeout/readTimeout`。
- Key 为空时**不要发请求**，直接 `throw new BizException(GEO_PROVIDER_ERROR, "未配置高德 Web 服务 Key")`。
- 直辖市（北京/上海/天津/重庆）的 `cityname` 可能是空数组 `[]`，反序列化成 String 会炸——用 `String` 接时加 `@JsonFormat(with = ACCEPT_EMPTY_ARRAY_AS_NULL)` 或用 `JsonNode` 兜。


**验证**

```bash
# 未配 Key
curl -s "http://127.0.0.1:8081/api/geo/search?keywords=西湖" | python -m json.tool
# 期望 code=20500，message 说明未配 Key

# 配了 Key（环境变量 AMAP_WEB_KEY 或 Nacos）
export AMAP_WEB_KEY=你的key
curl -s "http://127.0.0.1:8081/api/geo/search?keywords=西湖&city=杭州" | python -m json.tool
# 期望 code=0，data[0].lng 约 120.1，data[0].adcode 六位
```

**自检**

- [ ] 无 Key、Key 错、QPS 超限三种失败都映射成 20500，不泄漏高德原始报文
- [ ] 超时设了 3 秒，且断网时 3 秒内返回（不是无限挂住）
- [ ] `keywords` 为空白字符时返回 10400，不发请求
- [ ] Key 不出现在日志、异常 message 和响应体里

**坑**

- `RestClient` 默认没有超时，等于无限等；必须显式建 `ClientHttpRequestFactory`。
- 高德 Key 分「Web 服务」和「Web 端(JS)」两种，用错类型会返回 `INVALID_USER_SCODE`。搜 POI 用 Web 服务 Key。
- 抓包/日志里打印完整请求 URL 会把 Key 打出去，打日志时只打 path + 参数名。

**加练**：给搜索结果加 5 分钟本地缓存（`ConcurrentHashMap` + TTL 就够，别上 Redis）。

---

### P1-T11　逆地理 `GET /api/geo/regeo`

`45 min`　`依赖 P1-T10`　`新建 0 · 修改 3`

**需求**：用户在地图上随手点一个点，他不可能知道那是什么区。点完要自动填出省市区和 adcode，否则这条记录无法参与省份点亮（R02）。

**职责**：坐标 → 行政区（省/市/adcode/格式化地址）。**不负责** POI 搜索（T10）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | *改* `AmapClient` | +40 | `regeo()` 方法 + 响应映射 |
| 2 | *改* `GeoService` | +25 | 组装返回 |
| 3 | *改* `GeoController` | +12 | 新端点 |

**高德返回**（`/v3/geocode/regeo?location=120.148871,30.247482`）

```json
{"status":"1","regeocode":{"formatted_address":"浙江省杭州市西湖区北山街道",
 "addressComponent":{"province":"浙江省","city":"杭州市","citycode":"0571","adcode":"330106"}}}
```

**验证**

```bash
curl -s "http://127.0.0.1:8081/api/geo/regeo?lng=120.148871&lat=30.247482" | python -m json.tool
# 期望 data.adcode=330106, province=浙江省, city=杭州市

curl -s "http://127.0.0.1:8081/api/geo/regeo?lng=0&lat=0" | python -m json.tool
# 期望 code=0 但 city 为 null（境外无国内行政区），或 20500，二选一并在注释里写明
```

**自检**

- [ ] 直辖市坐标（如 `116.397428,39.90923`）返回 `city=北京市` 而不是 null
- [ ] `location` 参数顺序是 `lng,lat`，不是 `lat,lng`（反了会落到南极）
- [ ] 坐标越界返回 10400

**坑**：直辖市与部分县级市 `city` 返回空数组，需要 fallback 到 `province`。这个坑在北京市区测最容易复现，别只测杭州。

---

### P1-T12　内部接口与阶段收尾

`60 min`　`依赖 P1-T04/T08`　`新建 1 · 修改 2`

**需求**：点亮和统计要按 adcode 聚合，但 adcode 存在 place 库里，而 stats 服务按规矩不能直连别人的库。所以要有一个只对内网的接口，把 adcode 稳定地递出去（R05 / R06）。

**职责**：提供去重后的有效 adcode 列表给 stats。**不负责**聚合本身（P4 做），也不经过网关。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `controller/InternalController.java` | 35 | 分页返回去重 adcode |
| 2 | *改* `PlaceMapper` | +8 | `@Select` 写去重查询 |
| 3 | *改* `application.yaml` | +4 | 关掉 actuator 之外的暴露（可选） |

**查询口径**：`DISTINCT adcode`，条件 `deleted_at IS NULL AND adcode IS NOT NULL`，`LIMIT / OFFSET` 分页；写在 Mapper 的注解 SQL 上即可，不为一条查询建 XML。

**验证**

```bash
curl -s "http://127.0.0.1:8081/internal/places/codes?page=1&size=2000" | python -m json.tool
# 期望 data.codes 里无重复、无 null

mvn -pl lifemap-place-service -am test     # 期望全绿，13+ 个用例
./scripts/smoke-test.sh                    # 期望 PASS 数不低于 P0 的 17
```

**自检**

- [ ] 网关路由里没有 `/internal/**`（P3 会再检查一次）
- [ ] 全部测试绿，没有 `@Disabled`
- [ ] 阶段文件总数 ≤ 30，逐个对照 §9.1 的包结构，多的文件要么删要么说明
- [ ] 提交信息：`feat(p1): place-service 地点 CRUD、坐标转换与高德代理`

**P1 阶段 DoD**（全勾才进 P2）

- [ ] 能用 curl 完成「新增 → 列表 → 详情 → 修改 → 删除」全流程
- [ ] 库里两套坐标齐全且自洽（误差 < 500 米）
- [ ] 搜西湖能拿到候选，坐标落在西湖范围内
- [ ] 所有错误都走 `code != 0` + HTTP 200
- [ ] `mvn test` 全绿；`smoke-test.sh` 不退步
- [ ] `git log` 里有 12 个（或合并后的少数）独立 commit，每个对应一张卡

## 9.2 P2　media-service（8 张卡）

**阶段目标**：照片能传、能自动转正、能出两种尺寸、能返回可渲染的 URL；删照片不立刻删对象。

**关键取舍**：先把"能传能看"跑通，再做转码。T02 只存原图，T03/T04 才加矫正与 WebP——这样上传链路的问题和图像编码的问题不会混在一起，出错时不用猜是哪一半。

**对象存储换成了 RustFS（v3.3）**：本文 v3.2 之前写的是 MinIO，但 MinIO 社区版已停止维护。RustFS 是 Apache 2.0、Rust 实现、S3 API 兼容的替代品，`mc`、AWS SDK、rclone 都能直连。影响面收在一处：客户端从 `io.minio` SDK 换成 AWS SDK v2，四个方法（put / 预签名 / 删 / 查存在）的签名与语义完全不变，后面 T02–T08 只是在用它们。

### P2-T01　S3 客户端与桶（RustFS）

`100 min`　`依赖 环境`　`新建 3 · 修改 8`

**需求**：照片文件不能存进数据库——几十 GB 二进制会把库撑爆、备份变慢十倍。文件放对象存储，但桶是私有的，前端不能自己拼 RustFS 路径，必须由后端给出带签名的临时地址。

**职责**：把 Compose 里的对象存储换成 RustFS、建好 S3 客户端、确保桶存在，并提供存 / 取预签名地址 / 删 / 查存在四件事。**不负责**图片内容处理。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `config/S3Properties.java` | 35 | endpoint / accessKey / secretKey / bucket / presignTtl |
| 2 | `config/S3Config.java` | 55 | `S3Client` + `S3Presigner` 两个 Bean；启动时确保桶存在；注册健康检查 |
| 3 | `storage/S3Storage.java` | 110 | put / presignedGet / remove / exists 四个方法 |
| 4 | *改* `docker-compose.yml` | ±35 | `minio` 换 `rustfs`，加一个 `s3cli` 工具容器 |
| 5 | *改* `.env`、`.env.example` | ±15 | `MINIO_*` 换 `RUSTFS_*` |
| 6 | *改* 根 `pom.xml`、`lifemap-media-service/pom.xml` | ±12 | `io.minio` 换 `software.amazon.awssdk:s3` |
| 7 | *改* `application.yaml`、`deploy/nacos/MEDIA/media-service.yaml` | ±10 | 前缀 `lifemap.storage.minio` → `lifemap.storage.s3` |
| 8 | *改* `MediaServiceApplication` | +1 | `@ConfigurationPropertiesScan` |

**动手**

1. `docker-compose.yml`：删掉 `minio` 与 `minio-init`，换成 `rustfs`——`rustfs/rustfs:1.0.0`（锁定版本，别用 `latest`），命令只需 `/data`，端口仍绑 `127.0.0.1:${RUSTFS_API_PORT:-9000}` 与 `:9001`，数据挂命名卷 `rustfsdata:/data`，healthcheck 用 `curl -f http://127.0.0.1:9000/health`；再加一个 `s3cli`（`minio/mc`，`entrypoint: sleep infinity`，环境变量 `MC_HOST_local=http://<key>:<secret>@rustfs:9000`）。
2. `.env` 换变量：`RUSTFS_IMAGE` / `RUSTFS_ACCESS_KEY` / `RUSTFS_SECRET_KEY` / `RUSTFS_API_PORT` / `RUSTFS_CONSOLE_PORT` / `RUSTFS_BUCKET`。
3. 两个 POM：根 POM 把 `minio.version` 换成 `awssdk.version`，media 模块把 `io.minio:minio` 换成 `software.amazon.awssdk:s3`（不写版本）。
4. 三个类按「实现要点」写；`application.yaml` 与 Nacos 的 `MEDIA` 配置同步改前缀——**两边都要改**，否则 Nacos 里那份 `bucket` 不生效，程序用的是 yaml 默认值，看上去"配了却没反应"。
5. 起容器 → 起服务 → 按「验证」四条命令逐条对。

**实现要点**

| 项 | 约束 |
| --- | --- |
| endpoint | 必须是 `http://127.0.0.1:9000`——带协议、不带尾斜杠。AWS SDK 默认走 HTTPS，写成 `127.0.0.1:9000` 会直接连不上 |
| 寻址方式 | `forcePathStyle(true)`。RustFS 默认路径式（`http://host/bucket/key`），虚拟主机式要 DNS 泛解析，本地凑不齐 |
| region | 固定 `Region.US_EAST_1`。RustFS 不校验区域，但 SigV4 签名必须带一个 |
| 预签名 | `S3Presigner` 与 `S3Client` 用同一套 endpoint / 凭证，并且**单独**设 `pathStyleAccessEnabled(true)`；只给客户端设，签出来的是虚拟主机式地址，RustFS 直接 301 |
| 有效期 | `signatureDuration` 取配置 `presign-ttl`，兜底 1 小时，上限 7 天（S3 硬限制） |
| 桶初始化 | 启动时 `headBucket` → 不存在再 `createBucket`；失败只记 error 不拦启动（否则连 `/actuator/health` 都进不去），与 P0 的取舍一致 |
| 健康检查 | `HealthIndicator` 里做 `headBucket`：桶在 = UP，连不上 / 桶不在 = DOWN，并带上 endpoint 与桶名 |

**验证**

```bash
docker compose --env-file .env up -d rustfs s3cli    # s3cli 是 mc 工具容器，后面查桶要它
curl -f -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:9000/health   # 期望 200
mvn -pl lifemap-media-service spring-boot:run       # 另开一个终端起服务
curl -s http://127.0.0.1:8082/actuator/health | python -m json.tool        # 期望 components.s3.status = UP
docker compose exec -T s3cli mc ls local                                   # 期望只有 lifemap/（启动时自动建）
# 控制台 http://127.0.0.1:9001/rustfs/console/ 用 .env 里的 Access/Secret 登录，能看到 lifemap 桶
```

**自检**

- [ ] 端点、凭证、桶名全部来自配置，代码里没有 `lifemap`、`rustfsadmin` 这类字面量
- [ ] 预签名地址是路径式（`http://127.0.0.1:9000/lifemap/...`）且有效期 1 小时
- [ ] 把签名参数去掉后访问返回 403（桶确实私有）
- [ ] `exists()` 在对象不存在时返回 false 而不是抛异常；桶不存在时抛 20501
- [ ] RustFS 停掉后服务仍能启动，`s3` 组件变 DOWN，日志里有一条明确的 error

**坑**

- **301 Moved Permanently**：八成是没开路径式寻址，或 endpoint 少了 `http://`。AWS SDK 默认是 `https://` + 虚拟主机式，两处都要改。
- **预签名地址 403**：`S3Presigner` 漏设 `pathStyleAccessEnabled`，签出来的是 `bucket.127.0.0.1` 这种主机名。两个客户端必须配置一致。
- **容器起不来，日志 permission denied**：RustFS 以 uid `10001` 运行，挂宿主机目录要先 `chown -R 10001:10001`；用命名卷没这个问题。
- **控制台 404**：RustFS 控制台路径带前缀 `/rustfs/console/`，不是根路径。
- **别用 `rustfsadmin` 当口令**：那是官方镜像的示例值，等于把桶对外开放；`.env` 里自己定一个。
- **`mc` 还能用**：RustFS 官方支持沿用 MinIO 的 `mc` 工作流（它只是 S3 客户端，与服务端无关），所以 `s3cli` 用 `minio/mc` 镜像；介意的话换 `rclone`，命令等价。
- **环境变量名对不上**：网上不少文章写 `RUSTFS_ROOT_USER` / `RUSTFS_ROOT_PASSWORD`，那是别的版本/别处的写法；1.0 官方镜像认的是 `RUSTFS_ACCESS_KEY` / `RUSTFS_SECRET_KEY`，配错了的表现是"用默认口令能进控制台，自己设的口令反而 403"，以官方文档为准。

### P2-T02　上传接口骨架（只存原图）

`75 min`　`依赖 P2-T01`　`新建 3 · 修改 2`

**需求**：一条打卡记录可以配多张照片。用户拖 3 张进去要都能存下来，并且马上能在详情里看到缩略图，而不是传完了什么都没有（R04）。

**职责**：接收 multipart 多文件 → 校验类型/大小/数量 → 原图进 RustFS → 返回可渲染 URL。**本卡不做转码**（T03/T04 才加）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `controller/PhotoController.java` | 45 | `POST /api/places/{id}/photos`，`MultipartFile[]` |
| 2 | `service/PhotoUploadService.java` | 70 | 校验 → 生成 key → 上传 → 返回 URL |
| 3 | `dto/PhotoVO.java` | 25 | id / thumbUrl / webpUrl / width / height |

|  |  |  |
| --- | --- | --- |
**校验口径**：只允许 `image/jpeg|png|heic`；单文件 ≤ 20MB；单次 ≤ 9 张；超出分别返回 10415 / 10413 / 10400。

**key 规划**：`originals/yyyy/MM/{uuid}.{ext}`，WebP 与缩略图分别落 `webp/`、`thumbs/` 同层级。

**验证**：`curl -F "files=@a.jpg" -F "files=@b.jpg" http://127.0.0.1:8082/api/places/1/photos` 返回两个对象，`thumbUrl` 能在浏览器直接打开。

**坑**：`MultipartFile.getContentType()` 由客户端给，可伪造；必须再用 `ImageIO.read()` 能否解出图来判断，解不出就拒。

**自检**

- [ ] 10 张一次上传返回 10400、30MB 返回 10413、pdf 返回 10415——三个错都要真打一次
- [ ] 把 .txt 改名成 .jpg 上传，被 `ImageIO` 判死而不是靠后缀糊过去
- [ ] 返回的 `thumbUrl` 浏览器能直接打开，URL 里带签名参数

### P2-T03　EXIF 方向矫正

`75 min`　`依赖 P2-T02`　`新建 2 · 修改 1`

**需求**：手机竖着拍的照片，在电脑上打开是横躺着的——因为方向记在 EXIF 里，浏览器不认这个字段。用户会以为是你把照片弄坏了（R04）。

**职责**：读出 EXIF 的方向与拍摄时间，供后续派生图使用。**不负责**修改原图（原图永远不动）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `image/ExifMeta.java` | 30 | record：orientation、takenAt、宽高 |
| 2 | `image/ExifReader.java` | 55 | `metadata-extractor` 读 1–8 方向 |

**要点**：手机竖拍常是 `Orientation=6`（顺时针 90°），不转的话照片躺着。转换在生成 WebP/缩略图时做一次，**原图不动**。

**验证**：用一张竖拍手机照片，上传后 `webpUrl` 的高度 > 宽度。

**自检**：8 个 orientation 值都有分支（1/2/3/4 翻转、5/6/7/8 旋转）；EXIF 缺失时按 1 处理不报错；`takenAt` 缺失时回落为上传时间。

**坑**：`metadata-extractor` 只能读不能写；要"写回"原图得用 `commons-imaging`，本项目不需要——我们只转派生图。

### P2-T04　WebP 与缩略图

`90 min`　`依赖 P2-T03`　`新建 2 · 修改 1`

**需求**：一张原图 4–8MB，时间轴一屏要显示几十张缩略图，直接加载会卡到没法用；而详情看大图又不需要原始像素。所以要两档尺寸（R04）。

**职责**：从原图生成 2048px WebP（详情大图）与 480px 缩略图（时间轴/网格）。**不负责**上传与落库。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `image/ImagePipeline.java` | 110 | 缩放 + 质量 + 编码，两条产线 |
| 2 | `test/.../ImagePipelineTest.java` | 45 | 尺寸与体积断言 |

**口径**：详情大图 2048px（长边）、WebP q=0.82；缩略图 480px（长边）、q=0.78。等比缩放，不裁剪。

**验证**：4MB 的 4000×3000 原图 → `webp` < 800KB、`thumb` < 80KB，长边分别是 2048 / 480。

**坑**：JDK 原生不支持 WebP 编码，必须加 `com.github.usefulness:webp-imageio`。如果 ImageIO 返回 null，说明插件没注册成功——`ImageIO.getImageWritersByFormatName("webp")` 要为非空，P2-T01 的启动日志里打一行自检。降级方案：编码失败就存 JPEG（q=0.85），字段名仍叫 `webp_key` 但内容按 Content-Type 判断，别让整个上传因为编码器挂掉而失败。

**自检**

- [ ] `ImageIO.getImageWritersByFormatName("webp")` 非空（启动日志里打一行自检）
- [ ] 横图竖图各测一张：长边缩到目标值，短边按比例，不裁切
- [ ] 编码器故意写错时降级为 JPEG，上传仍成功

### P2-T05　落库与预签名 URL

`60 min`　`依赖 P2-T04`　`新建 3 · 修改 1`

**需求**：照片要能按地点查回来，并且带上尺寸、文件大小、拍摄时间；前端拿到的地址必须能直接塞进 `<img>`，签名过期后自动失效（R04 / R08）。

**职责**：写 photo 表 + 把对象 key 解析成带签名的可访问 URL。**不负责**图片处理（T03/T04）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `entity/Photo.java` | 45 | media_db 映射 |
| 2 | `mapper/PhotoMapper.java` | 10 | BaseMapper |
| 3 | `storage/PhotoUrlResolver.java` | 40 | key → 预签名 URL（缓存到过期前 5 分钟） |

**验证**：`psql -d media_db -c "select id,place_id,width,height,bytes,thumb_key from photo"` 有行；把 `thumbUrl` 贴到浏览器能出图。

**自检**：`bytes` 是原图大小不是派生图；`taken_at` 来自 EXIF；URL 里带签名且 1 小时后失效（改系统时间验证更省事）。

### P2-T06　删除照片

`45 min`　`依赖 P2-T05`　`新建 1 · 修改 2`

**需求**：用户传错一张照片，要能单独删掉这一张，不影响同一条记录下的其他照片（R04）。

**职责**：软删记录 + 删除三个对象（原图/WebP/缩略图）。**不负责**删除地点。

**要点**：先软删记录，再删对象存储三个对象；删对象失败只记日志不回滚（对象可以后面对账清）。

**验证**：`DELETE /api/photos/{id}` 两次都返回成功；`media_db` 里 `deleted_at` 有值；RustFS 里对象已消失。

**自检**：重复删幂等；不存在的 id 返回成功而非 10404（幂等语义与 P1-T09 保持一致）。

### P2-T07　内部批量查询（供 place 详情与导出）

`45 min`　`依赖 P2-T05`　`新建 1 · 修改 1`

**需求**：打开一条记录的详情时，place 需要一次性拿到这条记录的全部照片；导出时还要拿到图片字节流来打包。这两个动作都不该由前端拼多次请求完成（R08）。

**职责**：按 place_id 批量查照片 + 按 key 流式读字节。只对内网，**不负责**签权。

**契约**：`GET /internal/photos/by-place-ids?ids=1,2,3` → `{ "1": [PhotoVO...], "2": [...] }`；`GET /internal/photos/stream?key=...` → 二进制流（导出用）。

**验证**：`curl "http://127.0.0.1:8082/internal/photos/by-place-ids?ids=1"` 返回该地点的照片数组。

**自检**：单次 ids 上限 200；空 ids 返回空 map 不发 SQL。

### P2-T08　阶段收尾

`45 min`　`依赖 全部 P2`　`新建 0 · 修改 1`

**需求**：照片这条链路的最后一关：确认"传得进、转得正、看得见、删得掉"四件事同时成立，而不是各卡单独跑通、合起来就散。

**职责**：收拢 P2 阶段的验证与提交。**不新增功能**。

**P2 阶段 DoD**

- [ ] 上传 3 张照片，三处对象（原图/WebP/缩略图）都在 RustFS，库里一行
- [ ] 竖拍照片不躺倒
- [ ] 缩略图在 1 秒内能出（本地 RustFS，超过就是预签名或下载慢）
- [ ] 删照片后库里软删、对象已删
- [ ] 单次 10 张返回 10400，30MB 文件返回 10413，pdf 返回 10415
- [ ] 提交：`feat(p2): 照片上传、EXIF 矫正与 WebP 派生`

**验证**：P2 阶段 DoD 六条逐条跑一遍，每条的实际输出记进验收表，失败项标红不跳过

**自检**：见上方阶段 DoD，逐条勾选——留一项没勾就不算过。

---

## 9.3 P3　gateway（6 张卡）

**阶段目标**：浏览器只认 `http://127.0.0.1:8080`，无 token 一律 401，有 token 能打到下游且下游知道是谁。

### P3-T01　路由表

`30 min`　`依赖 P1/P2 至少一个服务可用`　`新建 0 · 修改 2`

**需求**：前端只应该知道一个地址（8080），不该关心后端有几个服务、各自监听什么端口。将来某个服务换端口或加实例，前端一行都不用改。

**职责**：按路径把请求转发到对应服务并做负载均衡。**不负责**鉴权（T04）、不转发 `/internal/**`。

**路由**：`/api/places/**`、`/api/geo/**`、`/api/login`、`/api/export` → `lb://place-service`；`/api/places/*/photos`、`/api/photos/**` → `lb://media-service`；`/api/stats/**` → `lb://stats-service`。

**注意**：`/api/places/{id}/photos` 和 `/api/places/**` 有前缀重叠，**顺序在前面的先匹配**，photos 那条必须写在 places 那条上面，或者用更精确的 `Path` 断言（`/api/places/*/photos`）。

**验证**：`curl -s http://127.0.0.1:8080/api/places` 返回的数据与直连 8081 一致。

**坑**：`lb://` 依赖 Nacos 里已注册的服务名；服务没注册时报 `503 Service Unavailable`，先查 Nacos 控制台再看网关。

**自检**

- [ ] photos 路由命中 `/api/places/1/photos` 而不是被 places 那条吃掉
- [ ] 停掉 place-service 后返回 503 而不是 500，能一眼看出是下游没起来
- [ ] `/internal/**` 不被网关路由

### P3-T02　traceId 全局过滤器

`45 min`　`依赖 P3-T01`　`新建 1 · 修改 0`

**需求**：一次点击会穿过网关和两三个服务。出问题时，你要在四个控制台里找到"这一次请求"的全部日志，而不是靠时间戳猜。

**职责**：在入口生成或透传 traceId，写进响应头与下游请求头。**不负责**写 MDC（各服务自己的过滤器负责）。

**要点**：WebFlux 的 `GlobalFilter`（不是 Servlet Filter）；取 `X-Trace-Id`，没有就生成 16 位；写回响应头 + 透传到下游请求头；日志用 `ServerWebExchange` 的 attributes 携带。

|  |  |
| --- | --- |
**验证**：`curl -si http://127.0.0.1:8080/api/places | grep -i trace-id` 有值；同一次请求在 place 的日志里能按这个值搜到。

**坑**：WebFlux 没有 MDC 的天然支持，直接 `MDC.put` 在下游线程里读不到。要么用 Reactor 的 `contextWrite`，要么只做头透传、由各服务自己的 `TraceIdFilter`（P1-T02）写 MDC——本项目用后者，简单可靠。

**自检**

- [ ] 客户端自带 `X-Trace-Id` 时，下游用的是传来的值而不是新生成的
- [ ] 同一次请求的 traceId 在网关响应头与 place 日志里一致
- [ ] 网关侧没有依赖 MDC（WebFlux 里读不到）

### P3-T03　登录（实现在 place-service）

`75 min`　`依赖 P1-T12`　`新建 3 · 修改 2`

**需求**：虽是自用，但同一 Wi-Fi 下别人打开你的 localhost 不该直接看到你所有足迹。需要一个密码入口，换成有时效的凭证（R09）。

**职责**：校验密码、签发 JWT，并把哈希存进 `app_setting`（哈希在 place_db，所以实现在 place 侧）。**不负责**请求拦截（T04）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `service/AuthService.java` | 60 | 校验密码、签 JWT |
| 2 | `controller/LoginController.java` | 35 | `POST /api/login` |
| 3 | `config/JwtProperties.java` | 25 | secret / ttl |

**契约**：请求 `{"password":"..."}` → 响应 `{"code":0,"data":{"token":"eyJ...","expiresIn":604800}}`；密码错 → 10401。

**要点**：密码哈希存 `app_setting` 的 `password_hash`（BCrypt）；首次启动时若没有该行，读环境变量 `LIFEMAP_INIT_PASSWORD` 写入，避免明文进库。

**验证**：错密码 10401；对密码拿到 token；`jwt.io` 里解出 `sub=owner`、`exp` 七天。

**坑**：secret 必须 ≥ 32 字节，HS256 会直接拒绝短密钥；secret 不要提交进仓库，走环境变量/Nacos。

**自检**

- [ ] 库里 `password_hash` 是 BCrypt 串，不是明文也不是 MD5
- [ ] secret ≥ 32 字节，且不在仓库任何文件里
- [ ] token 的 `exp` 与配置的 ttl 一致（差不超过 5 秒）

### P3-T04　JWT 校验与白名单

`60 min`　`依赖 P3-T03`　`新建 2 · 修改 1`

**需求**：除登录外的所有请求都必须带有效凭证才能到达业务服务；同时下游要能知道"这是谁"，但不能每个服务都重复验一次签名（R09）。

**职责**：网关统一验签、注入 `X-User-Id`、剥掉 `Authorization`，并放行白名单。**不负责**权限模型（单用户没有角色）。

**要点**：`GlobalFilter` 里判白名单（`/api/login`、`/actuator/**`），其余取 `Authorization: Bearer`，验签 + 过期；通过后向下游注入 `X-User-Id`，并**剥掉** `Authorization`（下游不需要）。

**验证**：无 token 401；有 token 200；token 改一个字符 401；过期 token 401（把 ttl 改成 10 秒测）。

**自检**：白名单只放 login 和 actuator；`X-User-Id` 由网关写入，客户端传的必须被覆盖（防止伪造）。

### P3-T05　统一 401 响应体

`30 min`　`依赖 P3-T04`　`新建 1 · 修改 1`

**需求**：token 过期时，用户应该看到一句"登录已过期，请重新登录"并自动跳回登录页，而不是浏览器默认的空白 401 页面——那个页面连发生了什么都看不出来。

**职责**：让网关的错误响应与业务服务同构（同样的 `ApiResponse` 结构）。**不负责**业务错误码。

**要点**：网关是 WebFlux，不能复用 P1 的 `GlobalExceptionHandler`；手写 `DataBuffer` 输出 `{"code":10401,...}`，`Content-Type: application/json;charset=UTF-8`。

**验证**：`curl -si http://127.0.0.1:8080/api/places` 状态 401，body 是标准 `ApiResponse` 结构。

**坑**：WebFlux 直接写 body 时必须先 `response.setComplete()` 前的 `bufferFactory().wrap(bytes)`，且 `Content-Length` 要设，否则前端 axios 会解析失败。

**自检**

- [ ] 401 的 body 是标准 `ApiResponse` 结构，`code=10401`
- [ ] 响应头有 `Content-Length`，前端 axios 能直接解析
- [ ] 中文 message 不乱码（charset 写对了）

### P3-T06　阶段收尾

`45 min`　`依赖 全部 P3`　`新建 0 · 修改 1`

**需求**：确认"一个入口 + 一套鉴权"真的成立：不开 8081 也能用、没凭证进不来、有凭证能到下游、日志能串起来。

**职责**：收拢 P3 阶段的验证与提交。**不新增功能**。

**P3 阶段 DoD**

- [ ] 只开 8080 一个端口就能访问全部接口
- [ ] 无 token 一律 401 且 body 是统一结构
- [ ] 同一次请求的 traceId 在网关与 place 两侧日志里一致
- [ ] `/internal/**` 网关不路由（`curl 8080/internal/places/codes` 应 404）
- [ ] 提交：`feat(p3): 网关路由、JWT 校验与 traceId 透传`

**验证**：`curl -si` 打一遍六个端点，确认 401/200 与 §6 的契约一致

**自检**：见上方阶段 DoD，逐条勾选——留一项没勾就不算过。

---

## 9.4 P4　stats-service（5 张卡）

**阶段目标**：一次请求返回省市两级的点亮数量与三个统计数，5 分钟内重复请求不打库。

### P4-T01　Feign 拉 adcode

`45 min`　`依赖 P1-T12`　`新建 3 · 修改 1`

**需求**：统计要知道"我去过哪些行政区"，但这个数据只有 place 知道；stats 没有库，必须实时问。

**职责**：用声明式客户端调 place 的内部接口，配好超时与错误可见。**不负责**聚合计算（T02）。

**文件清单**

| # | 文件 | 行 | 职责 |
| --- | --- | --- | --- |
| 1 | `client/PlaceClient.java` | 25 | `@FeignClient("place-service")` |
| 2 | `config/FeignConfig.java` | 30 | 超时 1s/3s、错误解码器 |
| 3 | `dto/CodesResponse.java` | 20 | 映射 `/internal/places/codes` |


**验证**：启动后调 `/api/stats/lightup` 能在日志里看到 Feign 请求成功。

**坑**：Feign 默认没有超时，一个慢查询能拖死 stats；必须显式配。`@EnableFeignClients` 加在启动类。

**自检**

- [ ] 超时生效：给 place 加 5 秒 sleep，stats 3 秒内返回错误而不是挂着
- [ ] place 不可用时 message 可读，不吞异常也不抛栈
- [ ] `@EnableFeignClients` 已加，服务名与 Nacos 注册名一致

### P4-T02　省市聚合

`60 min`　`依赖 P4-T01`　`新建 2 · 修改 2`

**需求**：地图上省份和城市要亮起来，颜色深浅代表那里去了几个地方；用户一眼能看出"江南去得多、西北还没去"（R05）。

**职责**：把 adcode 列表聚成省、市两级计数。**不落库**——点亮是查询结果，不是状态。

**口径**：省 = `left(adcode,2) || '0000'`，市 = `left(adcode,4) || '00'`；用 `HashMap<String,Integer>` 计数，一次遍历同时出两级。

**数据来源与计数单位**：走 `GET /internal/places/regions`（逐条、带省市名），不是 `/codes`。计数单位是**地点条数**——「杭州 3」指去了 3 个地方，同城不同区算三笔；`total` 直接就是 T04 要的 `placeCount`，因此「三个数同源」与「与 `GET /api/places` 的 total 相等」两条要求同时成立。adcode 为 null 的记录跳过聚合，但仍计入 placeCount。

**契约**：见 §6.4 `GET /api/stats/lightup`。

**验证**：造 3 条杭州 + 1 条宁波的数据 → 浙江省 count=4、杭州市 count=3、宁波市 count=1。

**自检**：adcode 为 null 的记录跳过而不是 NPE；同城不同区（330106/330108）能归到同一个市。

### P4-T03　Redis 缓存

`45 min`　`依赖 P4-T02`　`新建 2 · 修改 1`

**需求**：每次打开首页都重算一遍点亮没有意义，5 分钟内的结果完全可以复用；但 Redis 挂了也不能让首页打不开（R06）。

**职责**：给聚合结果加 5 分钟缓存，并在缓存不可用时降级直连。**不负责**主动失效（单用户能接受 5 分钟延迟）。

**要点**：key `lifemap:stats:lightup:v1`，TTL 300 秒；写地点/删地点时不需要主动失效（单用户，5 分钟延迟可接受），但要在 code 注释里写明这个取舍。

**验证**：连调两次，第二次日志里没有 Feign 调用；`redis-cli TTL` 在 300 以内。

**坑**：Redis 没起时不能让接口 500——降级为直连 place 拉数据，日志 warn 一次。

**自检**

- [ ] 第二次请求日志里没有 Feign 调用，`TTL` 在 300 以内
- [ ] key 带版本号 `v1`，口径变了换 key 而不是干等过期
- [ ] 停掉 Redis 后接口仍可用（降级走直连）

### P4-T04　统计卡

`45 min`　`依赖 P4-T02`　`新建 1 · 修改 1`

**需求**：首页要三个数字：去过几个省、几个市、几条记录。这三个数必须和点亮视图、左栏列表对得上，否则用户会怀疑数据错了（R06）。

**职责**：提供省/市/地点三个计数，且与点亮视图共用同一份聚合结果。**不负责**明细列表。

**契约**：`GET /api/stats/summary` → `{provinceCount, cityCount, placeCount}`；三个数都从同一份聚合结果里取，保证和点亮视图自洽。

**验证**：`placeCount` 与 `GET /api/places` 的 `total` 相等（用同一条 curl 对比两次）。

**自检**

- [ ] `placeCount` 与 `GET /api/places` 的 `total` 相等
- [ ] `provinceCount` ≤ `cityCount`（省不会多于市）
- [ ] 三个数来自同一次聚合，没有重复拉数据

### P4-T05　阶段收尾

`45 min`　`依赖 全部 P4`　`新建 0 · 修改 1`

**需求**：确认点亮与统计自洽、缓存真的生效、Redis 挂了还能用——这三件事在单机环境里很容易"看起来对"。

**职责**：收拢 P4 阶段的验证与提交。**不新增功能**。

**P4 阶段 DoD**

- [ ] 点亮数据与地点总数自洽
- [ ] 二次请求命中缓存（日志可证）
- [ ] Redis 挂掉时接口仍可用（`docker compose stop redis` 后测一次）
- [ ] 提交：`feat(p4): 省市点亮聚合与 Redis 缓存`

**验证**：按 §6.4 的两个契约各打一次，输出贴进验收表

**自检**：见上方阶段 DoD，逐条勾选——留一项没勾就不算过。

---

## 9.5 P5　前端（12 张卡）

**阶段目标**：`http://localhost:5173` 打开就是三栏，能登录、能打卡、能传图、能看点亮。

**目录约定**（`MyLittleLifeMap-frontend/src`）

```text
api/        request.ts(axios 实例) place.ts photo.ts stats.ts auth.ts
stores/     auth.ts  place.ts  ui.ts
views/      HomeView.vue  LoginView.vue
components/ TimelinePanel.vue  MapCanvas.vue  DetailPanel.vue  PlaceForm.vue
            PhotoStrip.vue  LightupPanel.vue  StatCards.vue
map/        kernel/(projection camera cluster layout).ts  render/svg.ts
composables/ useCamera.ts  useTheme.ts  useHotkeys.ts
styles/     tokens.css  layout.css  pages.css
```

**P5 前置约定**（不计卡，开工前先读，与 12 张卡同等约束）

三条硬判断：

| 判断 | 理由 | 落法 |
| --- | --- | --- |
| 地图不进组件树 | `buildPins` 一次生成数百个 `<g>`，缩放停下即整体重排；拆成每个点一个组件会多一个数量级开销 | Vue 只给 `MapCanvas` 容器与数据，SVG 命令式生成 + 事件委托；只有面板、表单、列表用组件 |
| 点亮视图不叠高德底图 | 两套坐标系（GCJ-02 / WGS-84），且 zoom→k 是非线性映射 | 点亮视图单独渲染，不叠在 T04 的高德底图上；选点才用 AMap。出图用 `lng_wgs`，入库用 `lng/lat` |
| 层级 = 路由 | demo 的 `?prov=&city=` 深链已证明状态可序列化 | `/map/:prov?/:city?`，Esc 与浏览器返回走同一条链路；不留组件内 `level` |

红线：

- **点亮渲染二选一，开工时定死并写进 T10**：复用 demo 的 SVG 内核（色阶、簇、标签避让都已有），或走 ECharts `registerMap`（visualMap 省事，但簇与避让要重写、canvas 吃不到 CSS 变量主题色）。两条不要混用。
- 用户文本（name / note）不得裸插值进 `innerHTML`——demo 里是 mock 数据没事，真实数据即 XSS。
- 相机每帧数值不进 Pinia、不用 `reactive`，用 `shallowRef`；面板宽度用 ResizeObserver 实测，不硬编码。
- `--nav-*` 必须在 `body` 声明（`color-mix` 在 `:root` 会算死）；Element Plus 用 CSS 变量覆盖，不用 SCSS 变量。
- 首屏不拉全量几何：省级一次给，市级按省动态 import 并缓存。

易踩三点：

| 点 | 说明 |
| --- | --- |
| 令牌搬迁 | demo 两套令牌进 `tokens.css`，`lm-theme` 键沿用并保留旧值归一化 |
| 性能 | `relaxNodes` 是 O(n²)，图钉上百放 rAF 空闲或 Worker；`vector-effect` 不能丢 |
| 视觉护栏 | 无 git，每一步用 Playwright 对 demo 9 页 × 2 主题截图比对，1px 容差 |

### P5-T01　脚手架与代理

`60 min`　`依赖 P3-T01`　`新建 8 · 修改 0`

**需求**：要有一个能跑起来的前端工程，并且开发时调后端不用配 CORS——不然每次改后端都要处理跨域报错。

**职责**：搭 Vue3 + Vite + Element Plus + Pinia + 路由骨架，配好 `/api` 代理。**不负责**界面。

**动手**

`npm create vite@latest . -- --template vue-ts` → 装 `element-plus pinia vue-router axios`；`vite.config.ts` 配 `server.proxy['/api'] = 'http://127.0.0.1:8080'`。

**验证**：`npm run dev` 后 `curl localhost:5173/api/places` 能返回数据（说明代理通）。

**自检**：端口 5173；未登录时路由跳 `/login`；Element Plus 全量引入即可（本地应用不纠结体积）。

### P5-T02　三栏骨架

`90 min`　`依赖 P5-T01`　`新建 4 · 修改 2`

**需求**：桌面上要一屏同时看到"列表、地图、详情"，看中哪条点哪条，不用来回跳页面——这是整个产品形态的地基。

**职责**：搭三栏布局与既定尺寸（左 320 / 中自适应 / 右 420），守住最小宽度 1280。**不负责**业务。

**动手**

左 320px（`flex: 0 0 320px`）/ 中 `flex: 1` / 右 420px；`<html,body,#app>` 高度 100%；`min-width: 1280px`。

**验证**：1280 与 1440 两个宽度下都无横向滚动条；`resize` 到 1000 时出现横向滚动而非塌陷。

**坑**：`el-container` 默认 `flex-direction: row` 但子项会被内容撑开，左右栏必须写死 `flex-basis` 且 `overflow: hidden`，否则地图一放大就把侧栏挤没。

**自检**

- [ ] 1280×800 下三栏都在，无横向滚动条
- [ ] 窗口变窄时中栏先缩，左 320 / 右 420 不变
- [ ] 窗口缩到 1000 时出现横向滚动条，而不是三栏挤成一团

### P5-T03　登录与请求拦截

`60 min`　`依赖 P5-T02`　`新建 3 · 修改 2`

**需求**：打开应用先登录；token 过期后自动回登录页，而不是每个操作都弹一次"未登录"。

**职责**：登录页、token 持久化、axios 拦截器（加头、判业务码、401 跳转）。**不负责**后端签发。

**动手**

axios 实例：请求拦截加 `Authorization`，响应拦截判 `code != 0`（统一 `ElMessage` 提示），401 跳登录。

**验证**：token 手动改坏 → 页面跳回登录并提示；正确密码 → 进首页。

**自检**

- [ ] token 持久化，刷新页面仍保持登录
- [ ] `code != 0` 有统一提示；401 自动清 token 并跳登录
- [ ] 主动退出后 token 被清空，回退键拿不到旧页面

### P5-T04　高德地图接入

`90 min`　`依赖 P5-T02`　`新建 2 · 修改 1`

**需求**：中间的画布要是真地图：能缩放、能拖动、能打点。没有它，这个产品就退化成一张表格。

**职责**：接入高德 JS API 2.0（含安全密钥），保证铺满中栏且 resize 不变形。**不负责**标记与交互（T05/T08）。

**要点**：JS API 2.0 需要 `window._AMapSecurityConfig = { securityJsCode: '...' }` 且**在加载脚本之前**赋值；Key 用 Web 端(JS)类型，白名单填 `localhost`。

**验证**：地图铺满中栏，滚轮缩放、拖拽都正常。

**坑**：`securityJsCode` 写错时地图只出灰底不报错，F12 里才有 `INVALID_USER_SCODE`；Key 与安全密钥是两个不同的值，别填反。

**自检**

- [ ] `_AMapSecurityConfig` 在脚本加载之前赋值
- [ ] 地图铺满中栏，窗口 resize 后不变形
- [ ] Key 类型是「Web 端(JS)」，白名单里有 `localhost`

### P5-T05　时间轴列表

`90 min`　`依赖 P5-T03/T04`　`新建 2 · 修改 2`

**需求**：左栏是主要导航：按时间倒序列出所有打卡，带缩略图、地点名、日期、星级；切年份只看那一年，滚到底继续加载（R07）。

**职责**：时间轴列表 + 年份筛选 + 滚动分页 + 选中联动。**不负责**详情内容（T06）。

**动手**

左栏：年份下拉（全部 / 2026 / 2025…，从数据里聚合）+ 列表项（72×72 缩略图、名称、日期、星级）；滚动到底加载下一页；点击项 → 中栏定位 + 右栏详情。

**验证**：切换年份列表即时变化且总数正确；滚到底自动加载；空数据给空态文案。

**坑**：切换年份要重置 `page=1` 并清空列表，否则会串数据。

**自检**

- [ ] 切年份时重置到第 1 页并清空旧列表，没有串数据
- [ ] 滚到底只触发一次加载（防重复请求）
- [ ] 空数据有空态文案，不是白板

### P5-T06　详情态

`75 min`　`依赖 P5-T05`　`新建 1 · 修改 2`

**需求**：选中一条记录后，右边要能看全：大图、缩略条、笔记、评分、坐标，以及编辑/删除入口（R08）。

**职责**：右栏详情态与全屏看图。**不负责**编辑表单（T07）。

**动手**

右栏：主图 `object-fit: contain` + 缩略条、笔记、星级、坐标、编辑/删除按钮；点主图进 `el-image-viewer` 全屏，方向键切图。

**验证**：3 张照片能左右切；全屏后 `←/→` 生效；删除有二次确认。

**自检**

- [ ] 主图 `object-fit: contain`，不变形不裁切
- [ ] 全屏查看器方向键切图，Esc 能关
- [ ] 删除有二次确认

### P5-T07　表单态与搜索选点

`120 min`　`依赖 P5-T06`　`新建 1 · 修改 2`

**需求**：新增记录时，用户先搜地点（或在地图上点），再填日期、评分、笔记。搜到候选选中后，坐标和省市区要自动填好，不该让人手抄经纬度（R01 / R03）。

**职责**：右栏表单态 + 搜索选点 + 保存。**不负责**照片上传（T09）。

**动手**

右栏切换为表单：搜索框（`el-autocomplete` 调 `/api/geo/search`）→ 选中后自动填坐标/省市区；日期、星级、笔记。

**验证**：搜"西湖"出候选，选中后坐标填入且地图打点；`Ctrl+S` 保存成功。

**坑**：`el-autocomplete` 的 `fetch-suggestions` 要防抖 300ms，否则每敲一个字符打一次高德，QPS 立刻超限。

**自检**

- [ ] 搜索输入防抖 300ms，敲字不刷高德
- [ ] 选中候选后坐标与省市区同时填入，不是只填一半
- [ ] 必填缺失时保存被拦下并有字段级提示

### P5-T08　单击选点与右键

`60 min`　`依赖 P5-T07`　`新建 0 · 修改 2`

**需求**：地图上随手一点就能标记"我去过这儿"，点错了右键或 Esc 能取消——桌面鼠标的语义和手机触摸完全不同，不能照搬手势（R02）。

**职责**：单击选点、右键菜单、取消选点、临时标记只保留一个。**不负责**表单字段。

**动手**

单击地图 → 临时标记 + 调 `/api/geo/regeo` 填行政区；右键 → 菜单"在此添加"/"取消选点"；`Esc` 取消。

**验证**：单击任意点后表单里的省市区自动变；右键取消后临时标记消失。

**自检**

- [ ] 连续单击多处，临时标记只有一个（后点替换前点）
- [ ] 右键菜单与 Esc 都能取消选点
- [ ] 取消后表单里的坐标、省市区一并清空

### P5-T09　照片上传

`75 min`　`依赖 P5-T07/P2-T02`　`新建 1 · 修改 1`

**需求**：保存记录时把选好的照片一起传上去；部分失败要能重试，不能因为一张挂了整条记录都白填（R04）。

**职责**：先建地点拿 id → 并发上传（限流 3）→ 刷新缩略条。**不负责**图片处理（P2）。

**动手**

`el-upload` 手动上传（`auto-upload=false`），保存时先建地点拿 id，再并发传照片（并发 3，别一次 9 个）。

**验证**：传 3 张，缩略条出现，刷新后仍在；失败的那张给出可重试提示。

**自检**

- [ ] 先建地点拿 id 再传照片，库里不出现 `place_id` 为空的照片
- [ ] 并发 3，传 9 张时是排队而不是同时打 9 个请求
- [ ] 部分失败时可重试，成功的那几张仍保留

### P5-T10　点亮视图

`120 min`　`依赖 P5-T05`　`新建 2 · 修改 2`

**需求**：点亮视图是这个产品的高光时刻：中国地图上，去过的省和市被点亮，颜色越深去得越多，点省份还能下钻看市（R05）。

**职责**：ECharts 地图 + GeoJSON + visualMap 着色 + 下钻（渲染选型见「P5 前置约定」，若裁定复用 SVG 内核，则 visualMap 换成自绘色阶）。**不负责**统计数字（T11）。

**验证**：点亮的省颜色与计数一致；点击浙江下钻后显示杭州、宁波。

**坑**：高德底图与 ECharts 行政区 GeoJSON 是两套坐标系（GCJ-02 vs 标准经纬度），点亮视图单独用 GeoJSON 时不用偏移，但**不要**把它叠加到高德地图上，会错位。

**自检**

- [ ] 挑两个省核对：颜色与计数一致
- [ ] 下钻后能回到全国视图
- [ ] 未点亮的省份不着色或只用最浅色

### P5-T11　统计卡

`45 min`　`依赖 P4-T04/P5-T10`　`新建 1 · 修改 1`

**需求**：首页三个数字一眼看到"7 省 12 市 37 个地方"，并且和点亮视图、左栏总数一致（R06）。

**职责**：统计卡组件与三处数据对齐。**不负责**聚合计算（P4）。

**验证**：新增一条后统计卡与列表 total 同步变化（刷新后）。

**自检**

- [ ] 三个数与点亮视图、左栏总数一致
- [ ] 加载中显示占位，不闪 0

### P5-T12　快捷键与状态收尾

`60 min`　`依赖 全部 P5`　`新建 0 · 修改 4`

**需求**：高频操作用键盘完成：上下选记录、回车打开、Esc 关详情、左右切图、Ctrl+S 保存；同时补齐加载/空/错误三态，避免白屏（§2.3 交互基线）。

**职责**：快捷键绑定与状态兜底。**不新增业务**。

**动手**

`↑↓` 移动选中、`Enter` 打开、`Esc` 关详情、`←→` 切图、`Ctrl+S` 保存；补加载态、空态、错误态三套。

**P5 阶段 DoD**

- [ ] 1280 宽三栏不塌，无横向滚动条
- [ ] 从登录到打卡到看照片到点亮，全程只用鼠标能走完
- [ ] 所有接口失败都有提示，不出现白屏或静默失败
- [ ] 提交：`feat(p5): 桌面三栏界面与完整打卡流程`

**验证**：按 P5 阶段 DoD 四条逐条跑，全程只用鼠标走一遍完整流程

**自检**：见上方阶段 DoD，逐条勾选——留一项没勾就不算过。

---

## 9.6 P6　联调（5 张卡）

### P6-T01　全链路打卡走通

`60 min`　`依赖 P1–P5`

**需求**：四个服务第一次真正连起来跑一条完整链路：登录 → 打卡 → 传图 → 看到点亮。这是 M1 里程碑的判定动作。

**职责**：按 §10 验收 1–5 逐条执行并记录结果。**不写新功能**，只暴露问题。

**动手**

按 §10 的验收 1–5 逐条跑一遍，把每条的实际输出记在验收表里。任何一条不通，先定位到具体服务，不要在网关层瞎试。

**验证**：按 §10 的验收 1–5 逐条执行，每条记录实际输出（命令、响应、截图路径）

**自检**

- [ ] 五条验收的实际输出都贴进验收表，不是"点了能跑"
- [ ] 每条失败都能定位到具体服务，而不是停在"网关不对"
- [ ] 全程没跳过任何一条



### P6-T02　导出 zip

`75 min`　`依赖 P2-T07`　`新建 2 · 修改 2`

**需求**：用户要能把自己的数据带走——一份可读的 JSON 加全部原图，解压就能看，不依赖这个应用还活着。数据只在本机，导出就是最后一道保险（R10）。

**职责**：place 编排导出：JSON 清单 + 原图打包成 zip，流式写出。**不负责**照片转码（用原图）。

**动手**

`GET /api/export` → `place.json` + `originals/...`；place 编排：拉全部地点 → 调 media 内部接口拿 key → 逐个流式写入 `ZipOutputStream`。

**验证**：解压后 JSON 可读、图片能打开、数量与库一致。

**坑**：一次把 500 张图读进内存会 OOM；必须边读边写，`zipOutputStream.putNextEntry` 之后直接 `transferTo`。文件名要处理中文（zip 默认 UTF-8，Windows 资源管理器用 GBK 解会乱码，用 `Zip4j` 或接受乱码并说明）。

**自检**

- [ ] 500 张时峰值内存平稳，不飙到 GB（导出时看任务管理器）
- [ ] 解压后 JSON 行数、图片张数与库一致
- [ ] 中文文件名解压不乱码，或已在文档里写明限制

### P6-T03　孤儿照片对账

`60 min`　`依赖 P1-T09/P2-T06`　`新建 1 · 修改 2`

**需求**：删掉地点后，它名下的照片记录被软删了，但 RustFS 里的文件还在，时间一长会悄悄吃掉几十 GB。需要一个每日对账把孤儿清掉（R10 的数据安全面）。

**职责**：定时对账：事件表 → 确认地点已删 → 删对象 → 事件置已处理；孤儿超 7 天才删。**不负责**删有效照片。

**动手**

每日 03:00 跑一次：查 `place_event` 待处理 → 调 place 确认地点是否已删 → 删对应照片对象 → 事件置 1。孤儿对象（库里无记录）超 7 天才删。

**验证**：删一个地点后手动触发任务，照片消失、事件 `status=1`、`processed_at` 有值。

**自检**

- [ ] 待处理事件全部落到 `status=1`，`processed_at` 有值
- [ ] 7 天内的孤儿对象还在，超过 7 天才删
- [ ] 任务重跑幂等，不会重复删同一批

### P6-T04　traceId 排查演练

`30 min`　`依赖 P3-T02`

**需求**：验证排查手段真的可用：出事时能不能只凭前端给的一个编号，就在三个服务里还原这一次请求。

**职责**：做一次故障演练，确认 traceId 能串起来。**不改业务代码**（串不起来就回去补透传）。

**动手**

故意让 place 抛异常，从前端控制台的 traceId 出发，在三个服务的日志里各搜一次，确认能串起来。串不起来就回去补透传。

**验证**：从前端控制台拿一个 traceId，在三个服务日志里各搜一次，三次都能命中

**自检**

- [ ] 响应体、响应头、三个服务日志里是同一个 traceId
- [ ] 故意制造的异常在日志里有堆栈，且能被 traceId 搜到
- [ ] 网关侧没有依赖 MDC（WebFlux 里读不到）



### P6-T05　验收脚本扩展

`45 min`　`依赖 全部 P6`

**需求**：把人工验收固化成一条命令，以后每次改完跑一遍就知道有没有改坏，而不是靠记忆逐条点。

**职责**：扩展 `smoke-test.sh` 覆盖可脚本化的验收项。**不替代**人工看界面。

**动手**

把 §10 的 8 条验收里能脚本化的部分加进 `scripts/smoke-test.sh`，退出码 0 才算通过。

**验证**：`./scripts/smoke-test.sh` 退出码为 0，PASS 数不低于 P5 结束时

**自检**：见上方阶段 DoD，逐条勾选——留一项没勾就不算过。

---

## 9.7 P7　本地化（4 张卡）

### P7-T01　一键启停

`60 min`　`新建 2 · 修改 1`

**需求**：每次开机不要手敲五条命令、开五个终端；一条命令起来，一条命令停掉，重启电脑后能照着做。

**职责**：写 `dev-up` / `dev-down`（含 Windows `.cmd`），保证幂等。**不负责**改业务配置。

**动手**

`scripts/dev-up.sh`：起容器 → 等 healthy → 后台起四个 JVM（日志落 `logs/<service>.log`）→ 起 Vite；`dev-down.sh` 反向。Windows 提供 `.cmd` 版本。

**验证**：关机 → 开机 → 跑一条命令 → 三栏可用，全程计时 ≤ 2 分钟；连跑两次不报错。

**自检**：从关机状态到三栏可用 ≤ 2 分钟；重复执行不报错（幂等）。

### P7-T02　备份脚本

`60 min`　`新建 1 · 修改 1`

**需求**：数据只在本机，硬盘坏了就全丢。每天自动把两个库和照片镜像到备份目录，保留 30 天。

**职责**：实现备份脚本：`pg_dump` + `mc mirror` + Nacos 配置导出 + 过期清理。**不负责**异地存储（靠月末手动拷移动硬盘）。

**动手**

按 §8.4 实现 `scripts/backup.sh`：`pg_dump` 两库 + `mc mirror`（`docker compose exec -T s3cli mc mirror local/lifemap ...`，或宿主机 mc）+ Nacos 配置导出 + 30 天清理。

**验证**：跑一次，`D://lifemap-backup//db//<今天>` 与 `D://lifemap-backup//rustfs` 都有产物，且能算出大小

**自检**

- [ ] 当天产物四件齐全：两库 dump、rustfs 镜像、nacos 配置
- [ ] 30 天前的目录被清掉，没误删当天的
- [ ] 重复跑不报错、不互相覆盖



### P7-T03　恢复演练

`45 min`　`依赖 P7-T02`

**需求**：没验证过的备份等于没有备份。要真的从备份恢复一次，确认数据能回来、图能打开。

**职责**：在临时库上做一次恢复演练并比对结果。**不碰**生产库。

**动手**

在临时库 `place_db_restore` 上恢复一次，比对行数与最新 `visited_on`。没演练过的备份不算备份。

**验证**：恢复后的临时库行数与源库一致，最新 `visited_on` 一致，随机抽一张原图能打开

**自检**

- [ ] 恢复库行数与源库一致，`place` / `photo` 两张表都比过
- [ ] 抽 1 张原图能从恢复出的目录打开，不是 0 字节
- [ ] 步骤写进 README，别人照着能跑通



### P7-T04　任务计划与收尾

`30 min`

**需求**：备份不能靠人记得。挂到 Windows 任务计划每天自动跑，并且把"换电脑怎么恢复"写下来——三个月后你自己也会忘。

**职责**：配置任务计划 + 补 README 恢复章节。**不新增代码**。

**动手**

Windows 任务计划每日 03:00 调 `backup.cmd`；README 补一节"重装系统后怎么恢复"。

**验证**：任务计划里能看到任务、上次运行结果为 0x0；README 的恢复步骤能被别人照着做通

**自检**：见上方阶段 DoD，逐条勾选——留一项没勾就不算过。

---

## 10. 验收标准

| 序号 | 验收项 | 对应卡 |
| --- | --- | --- |
| 1 | 桌面 Chrome / Edge 打开 `http://localhost:5173`，1280 宽下三栏不塌、无横向滚动条，登录后进入地图首页 | P5 |
| 2 | 搜索"西湖"出现候选，选中后坐标与行政区自动填充；地图上单击也能选点，右键可取消 | P5-T07/T08 |
| 3 | 上传 3 张照片，详情右栏可点开全屏大图并用方向键切换，时间轴缩略图 1 秒内出现 | P2 / P5-T06/T09 |
| 4 | 保存后地图立即出现标记点，刷新后仍在；切换年份筛选列表即时变化且总数正确 | P1-T04 / P5-T05 |
| 5 | 点亮视图正确显示省市，颜色随记录数变化，统计数与左栏列表总数一致 | P4 / P5-T10 |
| 6 | 删除地点后，照片对象在 7 天内被对账任务清理 | P6-T03 |
| 7 | 导出 zip 解压后 JSON 可读、原图可打开 | P6-T02 |
| 8 | 重启电脑后按 §8.3 一条命令拉起，四个服务全绿，数据无丢失；备份目录当天有产物 | P7 |

## 11. 风险与规避

| 风险 | 影响 | 应对 |
| --- | --- | --- |
| 服务多、启动慢、依赖顺序错 | 首屏 500，排查耗时 | 中间件配 healthcheck；服务间用 Nacos 服务名 + 网关重试，不依赖启动顺序 |
| **一次改动太大，审不动** | 代码看不懂、错了只能整段回退 | §0.6 单卡文件预算硬约束；一卡一提交 |
| 跨服务删除产生孤儿照片 | 存储缓慢膨胀 | 软删 + 每日对账任务，孤儿对象超 7 天清理 |
| 链路长、日志分散 | 定位问题靠猜 | traceId 全链路透传，四个控制台按 traceId 搜 |
| 数据只在本机，硬盘故障即全丢 | 几年的记录一次性消失 | 每日 pg_dump + mc mirror（RustFS）到本地盘与移动硬盘，月度恢复演练 |
| 范围膨胀（想再拆服务） | 永远上不了线 | 锁死四个服务，新需求先进 backlog |
| 顺手去适配手机 | 布局双份维护 | 明确不做；窗口 < 1280 时给一句提示 |

---

## 附录 A　每个阶段练到的技术点

| 阶段 | 练什么 |
| --- | --- |
| P1 | MyBatis-Plus 分页与条件构造、`@RestControllerAdvice` 统一异常、MDC 链路追踪、Bean Validation、BigDecimal 精度、坐标算法与性质测试、RestClient 超时与错误映射 |
| P2 | S3 兼容存储接入（路径式寻址、预签名、桶初始化）、流式上传、EXIF 解析、ImageIO 插件机制、缩略图口径、幂等删除 |
| P3 | Spring Cloud Gateway 断言与顺序、WebFlux 全局过滤器、JWT 签发校验、网关侧降级响应 |
| P4 | OpenFeign 声明式调用与超时、聚合口径设计、Redis 缓存与降级 |
| P5 | Vue 3 组合式 API、Element Plus 布局、高德 JS API 安全配置、ECharts 地图、键盘交互、状态三态 |
| P6 | 分布式数据一致性（事件表 + 对账）、流式打包、端到端排障 |
| P7 | 本地运维：进程编排、备份恢复、可重复性 |

## 附录 B　命令速查

```bash
# 起中间件 / 看状态
docker compose --env-file .env up -d
docker compose ps

# 编译（先装 common）
mvn -DskipTests install
mvn -pl lifemap-place-service -am -q compile

# 跑单个服务（加端口兜底，防环境变量覆盖）
mvn -pl lifemap-place-service spring-boot:run -Dspring-boot.run.arguments=--server.port=8081

# 跑测试
mvn -pl lifemap-place-service -am test
mvn -pl lifemap-place-service -am test -Dtest=CoordinateConverterTest

# 查库
docker compose exec -T postgres psql -U lifemap -d place_db -c "\dt"
docker compose exec -T postgres psql -U lifemap -d place_db -c "select id,name,lng,lat,deleted_at from place order by id desc limit 5;"

# 查 Redis
docker compose exec -T redis redis-cli -a "$REDIS_PASSWORD" keys 'lifemap:*'

# 查 RustFS（s3cli 里已用 MC_HOST_local 配好别名）
docker compose exec -T s3cli mc ls -r local/lifemap/originals/2026/11

# 冒烟
./scripts/smoke-test.sh
```

|  |  |
| --- | --- |
Windows 下没有 `jq` 时，用 `python -m json.tool` 或 PowerShell `| ConvertFrom-Json` 代替。

## 附录 C　报错速查

| 报错 | 原因 | 处理 |
| --- | --- | --- |
| `ClassNotFoundException: PaginationInnerInterceptor` | 只引了 MP starter，没引 jsqlparser | 见 P1-T01 |
| `column "payload" is of type jsonb but expression is of type character varying` | 实体映射了 jsonb 字段 | 见 P1-T03，不映射 |
| `No qualifying bean of type 'PlaceMapper'` | 没 `@MapperScan` 也没 `@Mapper` | 见 P1-T03 |
| 校验注解不生效 | 少了 `@Valid` | 见 P1-T05 |
| 时间字段差 8 小时 | 用了 `LocalDateTime` | 换 `OffsetDateTime` |
| 列表查询走全表扫描 | 年份用 `EXTRACT(YEAR ...)` | 改区间查询，见 P1-T04 |
| `301 Moved Permanently`（S3 请求） | 没开路径式寻址，或 endpoint 写了 https | `forcePathStyle(true)`，端点用 `http://`，见 P2-T01 |
| `SignatureDoesNotMatch` | 预签名器与客户端配置不一致（寻址方式 / region） | 两个客户端同一套配置，region 固定 `us-east-1` |
| RustFS 容器启动即退出，日志 permission denied | 挂载目录属主不是容器用户 10001 | 用命名卷，或 `chown -R 10001:10001` |
| 图片躺倒 | 没读 EXIF orientation | 见 P2-T03 |
| `NoClassDefFoundError: webp` | 没引 webp-imageio | 见 P2-T04 |
| 网关 503 | 服务没注册到 Nacos | 看 Nacos 控制台，再看服务日志 |
| 地图灰底无报错 | `securityJsCode` 缺失或错 | 见 P5-T04 |
| 前端 axios 解析失败 | 网关手写响应没设 `Content-Length` | 见 P3-T05 |

## 附录 D　文件 ↔ 卡片对照表（回头看用）

P1 的 26 个主代码文件（3 个测试类见各卡的文件清单）：

| 文件 | 卡 | 一句话 |
| --- | --- | --- |
| `config/MybatisPlusConfig` | T01 | 分页插件 |
| `exception/BizException` | T02 | 业务异常载体 |
| `exception/GlobalExceptionHandler` | T02 | 三类异常转统一体 |
| `web/TraceIdFilter` | T02 | traceId 入 MDC |
| `web/ApiResponseAdvice` | T02 | traceId 回填响应体 |
| `controller/PingController` | T02 | 探针，验证完可删 |
| `entity/Place` | T03 | 表映射 |
| `entity/PlaceEvent` | T03 | 事件映射（无 payload） |
| `mapper/PlaceMapper` | T03 | BaseMapper + 去重 adcode |
| `mapper/PlaceEventMapper` | T03 | BaseMapper |
| `dto/PageResult` | T04 | 分页壳 |
| `dto/PlaceListItemVO` | T04 | 左栏行 |
| `service/PlaceQueryService` | T04 | 列表与详情查询 |
| `controller/PlaceController` | T04 | 地点 REST 入口 |
| `dto/PlaceCreateRequest` | T05 | 新增入参 + 校验 |
| `dto/PlaceVO` | T05 | 详情出参 |
| `service/PlaceCommandService` | T05 | 写操作总入口 |
| `util/CoordinateConverter` | T06 | WGS⇄GCJ |
| `dto/PlaceUpdateRequest` | T08 | 局部更新入参 |
| `constant/PlaceEventType` | T09 | 事件枚举 |
| `config/AmapProperties` | T10 | 高德配置 |
| `client/AmapPoi` | T10 | POI 映射 |
| `client/AmapClient` | T10 | 高德 HTTP 客户端 |
| `service/GeoService` | T10 | 地理编排 |
| `controller/GeoController` | T10 | 地理入口 |
| `controller/InternalController` | T12 | 内部 adcode 接口 |

P2–P7 的文件各自在对应卡内列出，做完一张就往这张表追加一行——**这张表的完整性，就是"项目还能不能被人接手"的判据**。文件在表里查不到，说明它是某次"顺手加的"，应该合并或删掉。

---

**变更记录**

| 版本 | 日期 | 变更 |
| --- | --- | --- |
| v1.0 | 2026-11-06 | 初版，公网部署 + 手机端 |
| v2.0 | 2026-11-07 | 改本地桌面版：Element Plus、三栏布局、去 Caddy、Java 跑宿主机 |
| v3.0 | 2026-11-08 | 新增 Part II 分步实施手册（52 张任务卡）；立单卡文件预算（≤5 新文件 / ≤300 行）；补文件↔卡片对照表；登录接口归属改到 place-service |
| v3.1 | 2026-11-08 | 移除全部实现代码（10 个 Java 段、1 个 pom 段、1 个 yaml 段、1 个 SQL 段），改为「实现要点」约束表；52 张卡补齐「验证 + 自检」双闸门 |
| v3.2 | 2026-11-08 | 每张卡的「目标」改为用户视角的「需求」（含 R01–R10 编号）+ 划边界的「职责」；散落描述统一归入「动手」 |
| v3.3 | 2026-11-11 | 对象存储由 MinIO 换成 RustFS（MinIO 社区版已停止维护）：compose / .env 换镜像与环境变量，Java 侧由 `io.minio` 换成 AWS SDK v2（`S3Client` + `S3Presigner`，强制路径式寻址），P2 全阶段文案、命令与错误码口径同步；P2-T01 从「MinIO 客户端与桶」改为「S3 客户端与桶（RustFS）」 |



