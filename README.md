# 个人足迹地图 · 后端

Spring Boot 微服务后端，四个业务服务 + 中间件全部跑单机 Docker Compose。
实施口径以 [dev_doc.md](dev_doc.md) 为唯一依据。

当前进度：**P0–P7 全部完成**。P7 补上的是本地运维那一层——一条命令启停（§8）、
每日备份与恢复演练（§9）。业务代码 P1–P6 的验收记录在 `docs/acceptance/`。

产品定位是**本机自用、桌面浏览器访问**：全部端口只绑 `127.0.0.1`，不做手机端适配、不做 HTTPS、不上公网（dev_doc v2.0）。

---

## 1. 环境决策：Docker Desktop，不开虚拟机

结论：**宿主机直接装 Docker Desktop（WSL2 后端）**，不要另起 VMware/VirtualBox/Hyper-V 虚拟机。

| 维度 | Docker Desktop | 虚拟机内 Docker |
| --- | --- | --- |
| 内存 | 共用 WSL2 一个轻量 VM，可精确限到 6GB | 宿主 8GB 起，同时跑 IDE 必炸 |
| 与宿主联通 | 容器端口直接映射到 `127.0.0.1`，IDEA 里的服务连 `localhost:5432` 就行 | NAT/桥接，容器 IP 每次重启漂移 |
| 文件挂载 | WSL2 本地 ext4，构建快 | 共享目录走 9p/vboxsf，Maven 构建慢 5–10 倍 |
| 与生产一致性 | 本地就是最终形态，不需要再迁 | 多一层虚拟化差异，出问题难定位 |

只有当公司安全策略禁止 Hyper-V/WSL2，或需要验证 systemd、iptables、真实多机网络时，才值得上虚拟机。

### 给 WSL2 限内存（必做）

中间件四容器 + 四个业务服务 JVM + Vite 常驻约 3.8GB（dev_doc §8.1）。在 `C:\Users\<你的用户名>\.wslconfig` 写入：

```ini
[wsl2]
memory=6GB
processors=4
swap=2GB
```

改完执行 `wsl --shutdown` 再启动 Docker Desktop 生效。不限的话 WSL2 默认会吃掉宿主一半内存，IDEA 会跟着卡。

---

## 2. 启动中间件

```bash
cp .env.example .env          # 首次；密码都在这里改
docker compose --env-file .env up -d
docker compose ps             # 等到 postgres / redis / rustfs / nacos 都是 healthy
./scripts/nacos-init.sh       # 建 namespace 与四个 group 的配置
./scripts/smoke-test.sh       # P0 验收
```

**更省事的做法**：中间件 + 四个服务 + 前端一条命令拉起（开机就这么用），见 §8。

```bash
bash scripts/dev-up.sh        # Windows: scripts\dev-up.cmd
```

停止与清理：

```bash
docker compose down           # 停容器，保数据
docker compose down -v        # 连数据卷一起删 —— 会丢全部数据
```

## 3. 端口与凭据

| 组件 | 宿主端口 | 账号 / 密码 | 说明 |
| --- | --- | --- | --- |
| PostgreSQL | 5432 | `lifemap` / `lifemap_dev_2026` | 库：`place_db`、`media_db`、`nacos` |
| Redis | 6379 | 密码同上 | AOF 开启，maxmemory 96MB |
| RustFS S3 API | 9000 | `lifemap` / `lifemap_dev_2026` | 桶：`lifemap`、`lifemap-backup`（S3 兼容，`api` 路径式寻址） |
| RustFS 控制台 | 9001 | 同上 | http://127.0.0.1:9001/rustfs/console/ |
| Nacos | 8848 / 9848 | 开发环境关鉴权 | http://127.0.0.1:8848/nacos |

四个业务服务（宿主直跑时）：gateway 8080、place 8081、media 8082、stats 8083；前端 Vite 5173，`/api` 代理到 8080。

所有端口都绑在 `127.0.0.1`（含 compose 里的中间件），同一个 Wi-Fi 下的其他设备访问不到。

> `.env` 已进 `.gitignore`。dev_doc §8.2 要求按环境变化的配置走 Nacos、密码不进代码库。

## 4. 结构

```
pom.xml                     聚合父 POM，统一版本
lifemap-common/             统一响应体 ApiResponse、错误码、链路头常量（无第三方依赖）
lifemap-gateway/            8080 路由与鉴权，反应式栈
lifemap-place-service/      8081 地点与地理编码，独占 place_db
lifemap-media-service/      8082 图片管线，独占 media_db + RustFS
lifemap-stats-service/      8083 省市点亮聚合，无库，结果进 Redis
docker-compose.yml          P0 中间件编排（业务服务跑宿主机 JVM，不打镜像）
deploy/postgres/init/       首次启动建三库，幂等
deploy/nacos/<GROUP>/       Nacos 配置源文件，改完重跑 nacos-init.sh
scripts/nacos-init.sh       namespace + 四组配置，幂等
scripts/smoke-test.sh       验收脚本（13 段 56 项）
scripts/dev-up.sh           一键启动：容器 → Nacos 配置 → 四个 JVM → Vite（§8）
scripts/dev-down.sh         一键停止，反向操作
scripts/backup.sh           备份：pg_dump 两库 + mc mirror + Nacos 配置 + 30 天清理（§9）
scripts/restore-drill.sh    恢复演练：临时库恢复并比到行级别（§9）
scripts/_bash.cmd           .cmd → Git Bash 的接缝，三个 Windows 入口都走它
scripts/*.cmd               dev-up / dev-down / backup / install-backup-task 的 Windows 入口
```

### 数据归属（硬约束）

- `place_db`：`place`、`place_event`、`app_setting`，只有 place-service 能写
- `media_db`：`photo`，只有 media-service 能写
- `stats` 无自有库——点亮是查询结果不是状态，不建点亮表（dev_doc §1）
- 跨服务取数一律走 API，禁止跨库 JOIN。stats 要 adcode 就调 `GET /internal/places/codes`
- 反向的失效同理：place 新增/修改/软删成功后调 `DELETE /internal/stats/lightup` 清点亮快照。
  不这么做的话，删掉记录后省份色块会亮到 TTL 到期（5 分钟）；调用失败只退化回 TTL，不影响写入

### Nacos 命名

- namespace：本地只有一个环境，统一用 `lifemap-dev`，不要多建（多建只会在控制台里点错）
- group 按服务：`GATEWAY` / `PLACE` / `MEDIA` / `STATS`
- dataId：`gateway.yaml`、`place-service.yaml`、`media-service.yaml`、`stats-service.yaml`

服务端用 `spring.config.import: optional:nacos:<dataId>?group=<GROUP>` 拉配置。本地 `application.yaml` 只放启动必需的兜底默认值，凡按环境变化的项放 Nacos——改配置不用重新打镜像。

## 5. P0 验收口径

`./scripts/smoke-test.sh` 全绿即通过，逐项对应 dev_doc §9 的 P0 交付物：

1. 五个容器运行且 healthy
2. PostgreSQL 可连接，`place_db` / `media_db` / `nacos` 三库存在
3. Redis `PING` 返回 `PONG`
4. RustFS 健康检查通过，`lifemap` 桶存在且禁止匿名访问
5. Nacos readiness 为 UP，`lifemap-dev` namespace 下四组配置齐全
6. 四个业务服务探活（可选，服务没起只提示不算失败）

---

## 6. 常见坑

**PG 数据目录**：compose 把卷挂到 `/var/lib/postgresql` 而不是 `.../data`。因为 PG 18 起官方镜像把 `PGDATA` 挪到了 `/var/lib/postgresql/18/docker`，挂父目录 17/18 通用，不会出现"升级镜像后数据消失"。

**三库没建出来**：`deploy/postgres/init/*.sh` 只在数据卷为空的首次启动执行。已经 `up` 过又改了初始化脚本，得 `docker compose down -v` 重来。

**Nacos 连不上**：除了 8848，2.x 还要 9848（gRPC，端口号 = 8848 + 1000）。宿主防火墙放开这两个，否则服务注册一直转圈。

**镜像拉不下来**：国内直连 Docker Hub 大部分镜像被拦，实测 `docker.xuanyuan.me` / `docker.1ms.run` 对 `minio/*` 直接返回 403。所以镜像地址全放在 `.env` 的 `*_IMAGE` 变量里：postgres / nacos 走轩辕（需 `docker login docker.xuanyuan.run`），`mc` 走 1Panel，`rustfs/rustfs:1.0.0` 实测可直连 Docker Hub。哪天某个源挂了，只改 `.env` 里对应一行，compose 文件不用动。

**端口被占**：`.env` 里改 `POSTGRES_PORT` / `REDIS_PORT` / `NACOS_PORT` 等，服务端配置读的是同一批环境变量。

**Nacos 配置持久化**：当前 standalone 用内嵌 Derby + 数据卷，重启不丢，但不支持集群。第三个库 `nacos` 是给"切外部数据源"预留的，P0 不用；真要切得引 PostgreSQL 数据源插件，属额外改造，不在 MVP 范围内。

## 7. 日常怎么用

| 场景 | 命令 |
| --- | --- |
| 开机后拉起整套环境 | `bash scripts/dev-up.sh`（Windows：`scripts\dev-up.cmd`）→ §8 |
| 关机前释放内存 | `bash scripts/dev-down.sh`（Windows：`scripts\dev-down.cmd`）→ §8 |
| 备份一次 | `bash scripts/backup.sh`（Windows：`scripts\backup.cmd`）→ §9 |
| 验证备份能不能恢复 | `bash scripts/restore-drill.sh` → §9 |
| 改完代码跑验收 | `bash scripts/smoke-test.sh`（13 段 56 项） |
| 换电脑 / 重装系统 | §9.4 |

高德 Web 服务 Key 填在 `.env` 的 `AMAP_WEB_KEY` 或 Nacos 的 `PLACE/place-service.yaml`。

---

## 8. 一键启停

```bash
bash scripts/dev-up.sh              # 容器 + Nacos 配置 + 四个 JVM + Vite
bash scripts/dev-up.sh --build      # 顺手 mvn package（改过 Java 代码时）
bash scripts/dev-up.sh --no-frontend
bash scripts/dev-down.sh            # 全停（容器也 stop，数据卷保留）
bash scripts/dev-down.sh --keep-docker
```

Windows 上等价入口：`scripts\dev-up.cmd`、`scripts\dev-down.cmd`（可双击）。
`.cmd` 只是一层壳——找到 Git Bash 后把参数原样转给 `.sh`，编排逻辑只有一份。

### 它按什么顺序做

1. **前置检查**：`.env` 在不在、Docker 起没起、Java 有没有。缺 `.env` 直接停下并提示 `cp .env.example .env`。
2. **中间件**：`docker compose up -d`，然后轮询 healthcheck 直到 postgres / redis / rustfs / nacos 全部 healthy（上限 180s）。
3. **Nacos 配置**：数 namespace 下的配置份数，够 4 份就跳过，不齐才跑 `nacos-init.sh`。
4. **构建**：四个 jar 都在就跳过；缺 jar 或带 `--build` 才 `mvn -q -DskipTests -T 1C install`。
5. **四个 JVM**：并行起，日志写 `logs/<svc>.log`，pid 写 `logs/<svc>.pid`，再逐个等 `/actuator/health` 出 `UP`（上限 150s）。起不来就打印该服务日志末尾 25 行。
6. **前端**：`npm run dev`，等 `:5173` 返回 200。

**幂等**：容器已在跑就等 healthy，服务端口已在监听且健康就跳过，Vite 活着就跳过。
所以"起两次"不会报错，也不会起出第二份进程；`dev-down.sh` 同样——什么都没跑时返回 0。

### 实测

| 场景 | 耗时 |
| --- | --- |
| 冷启动（容器先 stop，再一条命令到三栏可用） | **41 秒** |
| 全绿状态下再跑一次（全部跳过） | 6 秒 |
| `dev-down.sh` 全停（含容器 stop） | 19 秒 |

### 三个必须知道的点

- **不要用 `mvn spring-boot:run` 代替它**：那个方式改代码方便，但启动慢（每次装配）且占用 Maven 进程；
  日常"跑着不动"用 jar。真要热调试，在 IDEA 里单跑某一个服务即可——`dev-down.sh` 只按 jar 名杀进程，不会误杀 IDEA 起的。
- **环境变量里的 `SERVER__PORT` / `SERVER__HOST` 会被 Spring 宽松绑定当成 `server.port`**，四个服务会一起抢同一个端口。
  脚本启动前 `unset` 并显式传 `--server.port`，所以 `dev-up.sh` 起的服务端口永远正确。
- **`HTTP_PROXY` 存在时 curl 连 `127.0.0.1` 也会走代理**，"端口没监听"会被翻译成 502。
  所有脚本都导出了 `NO_PROXY=127.0.0.1,localhost`。

---

## 9. 备份与恢复

数据只在本机，硬盘坏了就全丢，所以这一节不是可选项。

### 9.1 备份

```bash
bash scripts/backup.sh              # 全量：两库 + 对象存储 + Nacos 配置
bash scripts/backup.sh --no-mirror  # 跳过对象存储（照片很大时）
LIFEMAP_BACKUP_KEEP_DAYS=60 bash scripts/backup.sh   # 改保留天数（默认 30）
```

产物（默认 `D:\lifemap-backup`，改 `.env` 的 `LIFEMAP_BACKUP_DIR`）：

| 路径 | 内容 | 为什么需要 |
| --- | --- | --- |
| `db/<yyyyMMdd>/place_db.sql.gz` | `pg_dump -Fp` 后 gzip | 解压就是可读 SQL，`gunzip -c … \| grep` 就能查某条记录还在不在 |
| `db/<yyyyMMdd>/media_db.sql.gz` | 同上 | photo 表 + Flyway 记录 |
| `rustfs/…` | `mc mirror local/lifemap` | 记录里的照片，缺了详情页全是空图 |
| `nacos/<GROUP>/<dataId>` | 线上生效的配置正文 | 没有它恢复出来连不上库（库名/密码/地址都在这里） |
| `logs/backup-<yyyyMMdd>.log` | 本次运行日志 | 任务计划跑的时候没人看控制台 |

三个设计选择，别"优化"掉：

- **`-Fp` + gzip，不用 `-Fc`**：出事后第一反应是"这条记录还在不在"，纯文本 SQL 能直接 grep。
- **`mc mirror` 不加 `--remove`**：备份要能兜住误删——源头删掉的照片，备份里得留着。
  代价是 `rustfs/` 会缓慢变大，要回收就人工清。
- **不会删当天的目录**：清理只删 `db/` 下形如 `yyyyMMdd` 且早于 30 天的目录，非日期目录一律跳过。

两个前置条件：

- s3cli 容器把宿主备份目录挂成容器内的 `/backup`（`docker-compose.yml` 里 `LIFEMAP_BACKUP_DIR` 那一行）。
  脚本每次会写一个探针文件验证"容器里的 /backup 就是宿主这个目录"，**改过备份盘要 `docker compose up -d s3cli` 重建容器**，
  否则 mc 会写到旧盘，脚本却报成功——这是最坑的一种假成功。
- 需要 `python`（解析 Nacos 配置列表的 JSON）。没有 jq 的机器就靠它。

### 9.2 恢复演练

```bash
bash scripts/restore-drill.sh                  # 用最新一期备份
bash scripts/restore-drill.sh --date 20261116  # 指定某天
bash scripts/restore-drill.sh --keep           # 保留临时库，手工翻完再删
bash scripts/restore-drill.sh --from E:/other-backup
```

做法：在同一个 PG 实例里建 `place_db_restore` / `media_db_restore` 两个临时库，把 dump 灌进去，然后比：

- `place_db` / `media_db` 的**表清单**必须完全一致（少一张表说明 dump 不完整）
- `place` 全部行数、有效行数，`place_event` 行数，`photo` 全部与有效行数
- `max(visited_on)` 必须一致——比行数更能证明"内容对上了"
- 从 `rustfs/` 里随机抽一张原图：不是 0 字节、文件头是有效图片（PNG/JPEG/GIF/WEBP）、大小与桶内对象一致

**判定口径**：恢复库 = 源库 → 通过；恢复库 < 源库 → WARN（备份之后源库新增过记录，属预期）；
恢复库 > 源库 → 失败（两边不是同一份数据）。
演练结束默认 `DROP` 掉临时库，不碰 `place_db` / `media_db` 本体。

若备份本身坏了（gzip 校验不过、缺文件），脚本在**建库之前**就停下，退出码 1。

### 9.3 每天自动备份（Windows 任务计划）

```bat
scripts\install-backup-task.cmd            :: 注册/覆盖：每日 03:00 执行 backup.cmd
scripts\install-backup-task.cmd /run       :: 注册后立刻跑一次
scripts\install-backup-task.cmd /delete    :: 删除任务
```

等价的手工命令：

```bat
schtasks /Create /TN "LifeMap Backup" /TR "\"E:\code4Java\MyLittleLifeMap\MyLittleLifeMap-backend\scripts\backup.cmd\"" /SC DAILY /ST 03:00 /F
schtasks /Query /TN "LifeMap Backup" /V /FO LIST | findstr /I "Last Result"
```

- 用**普通权限**即可（任务跑在当前用户名下，"仅当用户登录时运行"）。提示拒绝访问就用管理员命令行重跑。
- 03:00 机器在睡眠时任务会被跳过。要补跑：任务计划程序 → 该任务 → 属性 → 设置/条件 →
  勾选「如果错过计划的开始时间，尽快启动任务」与「唤醒计算机运行此任务」。
- 任务没有控制台，输出在 `logs\backup.log`，以及 `D:\lifemap-backup\logs\backup-<日期>.log`。
- 验收标准：`schtasks /Query … /V` 里 `Last Result` 为 `0`，且 `D:\lifemap-backup\db\<今天>` 有产物。

### 9.4 换电脑 / 重装系统后怎么恢复

前提：`.env` **不在备份里**（里面有密码，不该进备份盘），要按 `.env.example` 重新填一遍。
`.env` 里的关键项：`POSTGRES_PASSWORD`、`REDIS_PASSWORD`、`RUSTFS_ACCESS_KEY/SECRET_KEY`、
`LIFEMAP_JWT_SECRET`（≥32 字节）、`LIFEMAP_INIT_PASSWORD`、`AMAP_WEB_KEY`。
**换密码不会影响恢复**：库和对象里都不存密码。

1. 装齐 Docker Desktop、JDK 21、Maven、Node 20+、Git for Windows；`C:\Users\<你>\.wslconfig` 按 §1 限内存。
2. `git clone` 本仓库与 `MyLittleLifeMap-frontend`，把备份盘内容拷到 `D:\lifemap-backup`
   （或改 `.env` 的 `LIFEMAP_BACKUP_DIR` 指向新位置）。
3. `cp .env.example .env`，把上面列的几项关键值填好。
4. 只起中间件：`docker compose --env-file .env up -d`，等四个容器 healthy。
5. 恢复两个库（**顺序不能反：先建空库，再灌 dump**）：

```bash
docker compose --env-file .env exec -T postgres psql -U lifemap -d postgres \
  -c "DROP DATABASE IF EXISTS place_db" -c "CREATE DATABASE place_db" \
  -c "DROP DATABASE IF EXISTS media_db" -c "CREATE DATABASE media_db"

gunzip -c "D:/lifemap-backup/db/20261116/place_db.sql.gz" | \
  docker compose --env-file .env exec -T postgres psql -U lifemap -d place_db -v ON_ERROR_STOP=1 -q
gunzip -c "D:/lifemap-backup/db/20261116/media_db.sql.gz" | \
  docker compose --env-file .env exec -T postgres psql -U lifemap -d media_db -v ON_ERROR_STOP=1 -q
```

> 不要用 `dropdb` 直接删库再让 Flyway 重建：Flyway 的 `V1__` 会跟 dump 里的
> `flyway_schema_history` 打架（checksum 不一致直接拒启）。上面"先灌 dump"的顺序才是对的。

6. 恢复照片（备份目录 → 桶）。`MSYS_NO_PATHCONV=1` 必须带，否则 Git Bash 会把容器的
   `/backup` 改写成宿主路径：

```bash
MSYS_NO_PATHCONV=1 docker compose --env-file .env exec -T s3cli \
  mc mirror --overwrite /backup/rustfs local/lifemap
```

7. 恢复 Nacos 配置：用 `D:\lifemap-backup\nacos\<GROUP>\<dataId>` 覆盖仓库里的
   `deploy/nacos/<GROUP>/<dataId>`，再 `bash scripts/nacos-init.sh` 发布（也可以直接在控制台粘贴）。
   想省事：`bash scripts/nacos-init.sh` 用的是仓库里的源文件，只要没改过配置，它发布的就是对的。
8. 一条命令拉起并验收：

```bash
bash scripts/dev-up.sh --build     # 首次要重新打包
bash scripts/smoke-test.sh         # 13 段 56 项，退出码 0 才算恢复成功
```

9. 恢复后自检三件事：
   - 打开 `http://127.0.0.1:5173` 能用密码登录（密码是 `.env` 里的 `LIFEMAP_INIT_PASSWORD`）
   - 详情页能看到历史照片（说明 photo 行 + 对象都回来了；只有空图说明第 6 步没做）
   - 地图上的点亮数与统计页一致（stats 首次查询会重建 5 分钟缓存，刚恢复时短暂不一致属正常）

真出过大事故（库和对象都丢）时，先用 `docs/acceptance/` 里的记录确认当年版本，
再按上面流程恢复**最近一期**可用备份；`restore-drill.sh --date` 可以逐期验证哪一期是好的。
