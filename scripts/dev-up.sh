#!/usr/bin/env bash
#
# P7-T01 · 一键启动（dev-up）
#
# 一条命令把整套本地环境拉起来，顺序按依赖：中间件容器 → Nacos 配置 → 四个 JVM → Vite。
# 幂等：已经起来的环节会被识别并跳过，所以重复执行只会在缺的地方补动作。
#
# 用法（在哪个目录执行都行，脚本自己 cd 到仓库根）：
#   bash scripts/dev-up.sh                 # 容器 + 四个服务 + 前端
#   bash scripts/dev-up.sh --build         # 顺手重新打包（改过 Java 代码时）
#   bash scripts/dev-up.sh --no-frontend   # 只起后端
#
# 停止：bash scripts/dev-down.sh
#
# 为什么不用 spring-boot:run：
#   本机常态是"跑着不动"，jar + java -jar 起得快（省掉 Maven 装配）、内存可控；
#   改代码时用 --build 重打包，或干脆在 IDEA 里跑那一个服务。
#
# 三个环境坑（都在本机踩过，别再踩）：
#   1) 环境里若有 SERVER__PORT / SERVER__HOST，Spring 宽松绑定会把它当 server.port 用，
#      四个服务会一起去抢同一个端口。启动前 unset，并显式传 --server.port。
#   2) HTTP_PROXY 存在时 curl 会把 127.0.0.1 也发给代理，"没监听"被翻译成 502。
#      所有本地探活一律走 NO_PROXY。
#   3) 网关与 place 要 LIFEMAP_JWT_SECRET（≥32 字节），只能从 .env 来，
#      所以 JVM 必须在 source .env 之后的子 shell 里起。

set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO"

export NO_PROXY="127.0.0.1,localhost,${NO_PROXY:-}"
export no_proxy="$NO_PROXY"

BUILD=0
START_FRONTEND=1
for arg in "$@"; do
  case "$arg" in
    --build)        BUILD=1 ;;
    --no-frontend)  START_FRONTEND=0 ;;
    -h|--help)      sed -n '2,26p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *)              echo "未知参数：$arg（可用 --build / --no-frontend）" >&2; exit 2 ;;
  esac
done

LOG_DIR="$REPO/logs"
mkdir -p "$LOG_DIR"

FRONTEND_DIR="${LIFEMAP_FRONTEND_DIR:-$REPO/../MyLittleLifeMap-frontend}"

# 端口与内存上限对齐 dev_doc §8.1
SERVICES=(gateway place media stats)
declare -A MODULE=(  [gateway]=lifemap-gateway          [place]=lifemap-place-service
                     [media]=lifemap-media-service      [stats]=lifemap-stats-service )
declare -A PORT=(    [gateway]=8080                    [place]=8081
                     [media]=8082                      [stats]=8083 )
declare -A XMX=(     [gateway]=384m                    [place]=512m
                     [media]=512m                      [stats]=384m )

START_AT=$(date +%s)
FAIL=0

info() { printf '  \033[36m[ .. ]\033[0m %s\n' "$*"; }
ok()   { printf '  \033[32m[ OK ]\033[0m %s\n' "$*"; }
warn() { printf '  \033[33m[WARN]\033[0m %s\n' "$*"; }
bad()  { printf '  \033[31m[FAIL]\033[0m %s\n' "$*"; FAIL=$((FAIL + 1)); }
step() { printf '\n\033[1m%s\033[0m\n' "$*"; }

die() { bad "$*"; printf '\n启动中止。\n' >&2; exit 1; }

port_listening() {
  netstat -ano 2>/dev/null | awk -v p=":$1" '$2 ~ p"$" && $4 == "LISTENING" {f = 1} END {exit !f}'
}

health_up() {
  curl -fsS "http://127.0.0.1:$1/actuator/health" 2>/dev/null | grep -q '"status":"UP"'
}

http_code() {
  curl -s -o /dev/null -w '%{http_code}' --max-time 3 "http://127.0.0.1:$1$2" 2>/dev/null || echo 000
}

# ---------------------------------------------------------------- 0. 前置
step "0. 前置检查"

[[ -f .env ]] || die "缺少 .env：先 cp .env.example .env 并填好密码（dev_doc §8）"
# shellcheck disable=SC1091
set -a; source .env; set +a

docker info >/dev/null 2>&1 || die "Docker 未运行：先启动 Docker Desktop"
command -v java >/dev/null 2>&1 || die "找不到 java（需要 JDK 21）"
ok "Docker 可用 · Java $(java -version 2>&1 | sed -n 's/.*version "\([^"]*\)".*/\1/p' | head -1)"

# ---------------------------------------------------------------- 1. 中间件
step "1. 中间件容器"
docker compose --env-file .env up -d >/dev/null 2>&1 || die "docker compose up -d 失败，看 docker compose ps"

info "等待 healthcheck（postgres / redis / rustfs / nacos）"
deadline=$(( $(date +%s) + 180 ))
while :; do
  pending=""
  for svc in postgres redis rustfs nacos; do
    health="$(docker compose --env-file .env ps --format '{{.Service}} {{.Health}}' 2>/dev/null \
              | awk -v s="$svc" '$1 == s {print $2}')"
    case "$health" in
      healthy) ;;
      "" )     pending="$pending $svc(未创建)" ;;
      * )      pending="$pending $svc($health)" ;;
    esac
  done
  [[ -z "$pending" ]] && break
  (( $(date +%s) > deadline )) && die "中间件 180s 内未全部 healthy：$pending"
  sleep 3
done
ok "四个容器 healthy"

# ---------------------------------------------------------------- 2. Nacos 配置
step "2. Nacos 配置"
NACOS_PORT="${NACOS_PORT:-8848}"
NACOS_NAMESPACE="${NACOS_NAMESPACE:-lifemap-dev}"
NACOS_BASE="http://127.0.0.1:${NACOS_PORT}/nacos"

ns_count="$(curl -fsS "${NACOS_BASE}/v1/cs/configs?search=accurate&dataId=&group=&pageNo=1&pageSize=200&tenant=${NACOS_NAMESPACE}" 2>/dev/null \
            | grep -o '"dataId"' | wc -l | tr -d ' ')"
if [[ "${ns_count:-0}" -ge 4 ]]; then
  ok "namespace ${NACOS_NAMESPACE} 已有 ${ns_count} 份配置，跳过发布"
else
  info "配置不齐（${ns_count:-0}/4），执行 scripts/nacos-init.sh"
  bash scripts/nacos-init.sh >/dev/null 2>&1 || die "nacos-init.sh 失败，单独跑一次看输出"
  ok "Nacos 配置已发布"
fi

# ---------------------------------------------------------------- 3. 构建

# 重建前必须先停服务：Windows 上 target/*.jar 被运行中的 JVM 锁住，
# spring-boot 的 repackage 要把它改名成 *.jar.original，改不动就整个构建失败：
#   Unable to rename 'xxx.jar' to 'xxx.jar.original'
# 这不是代码问题，但报错信息很像，第一次踩会以为是编译错误。
# 只停四个 JVM，容器不动——容器起来要几十秒，JVM 只要两秒。
stop_running_services() {
  local svc jar pids pid stopped=0
  for svc in "${SERVICES[@]}"; do
    jar="${MODULE[$svc]}-0.0.1-SNAPSHOT.jar"
    pids="$(jps -l 2>/dev/null | grep -F "$jar" | cut -d' ' -f1 || true)"
    for pid in $pids; do
      [[ -z "$pid" ]] && continue
      if command -v taskkill >/dev/null 2>&1; then
        taskkill //PID "$pid" //F //T >/dev/null 2>&1 || true
      else
        kill -9 "$pid" 2>/dev/null || true
      fi
      stopped=$((stopped + 1))
    done
  done
  if [[ $stopped -gt 0 ]]; then
    info "重建前停掉 $stopped 个运行中的服务"
    # 给文件句柄一点释放时间，否则紧接着的 repackage 仍会撞上同一个错
    sleep 2
  fi
}

step "3. 构建产物"
need_build=$BUILD
for svc in "${SERVICES[@]}"; do
  jar="$REPO/${MODULE[$svc]}/target/${MODULE[$svc]}-0.0.1-SNAPSHOT.jar"
  [[ -f "$jar" ]] || { need_build=1; warn "缺少 $(basename "$jar")"; }
done

if [[ $need_build -eq 1 ]]; then
  stop_running_services
  info "mvn -q -DskipTests install（约 20–40s）"
  mvn -q -DskipTests -T 1C install >"$LOG_DIR/build.log" 2>&1 \
    || die "构建失败，看 logs/build.log 末尾：$(tail -5 "$LOG_DIR/build.log" | tr '\n' ' ')"
  ok "构建完成"
else
  ok "四个 jar 都在，跳过构建（改过 Java 代码加 --build）"
fi

# ---------------------------------------------------------------- 4. 四个 JVM
step "4. 后端服务"

start_service() {
  local svc="$1" port="${PORT[$1]}" jar="$REPO/${MODULE[$1]}/target/${MODULE[$1]}-0.0.1-SNAPSHOT.jar"

  if port_listening "$port"; then
    if health_up "$port"; then
      ok "$svc 已在 :$port 运行（跳过）"
    else
      bad "$svc 端口 :$port 被占用但 /actuator/health 不是 UP —— 先 bash scripts/dev-down.sh"
    fi
    return 0
  fi

  : > "$LOG_DIR/$svc.log"
  printf '===== dev-up %s =====\n' "$(date '+%F %T')" >> "$LOG_DIR/$svc.log"
  (
    # 1) 环境变量里的 SERVER__PORT / SERVER__HOST 必须摘掉（宽松绑定会顶掉 --server.port）
    unset SERVER__PORT SERVER__HOST
    nohup java -Dfile.encoding=UTF-8 -Xmx"${XMX[$svc]}" -jar "$jar" \
      --server.port="$port" --server.address=127.0.0.1 \
      >> "$LOG_DIR/$svc.log" 2>&1 &
    echo $! > "$LOG_DIR/$svc.pid"
  )
  info "$svc 启动中（:${port} → logs/${svc}.log）"
}

for svc in "${SERVICES[@]}"; do start_service "$svc"; done

wait_health() {
  local svc="$1" port="${PORT[$1]}" deadline=$(( $(date +%s) + 150 ))
  while :; do
    if health_up "$port"; then ok "$svc 健康（:$port）"; return 0; fi
    (( $(date +%s) > deadline )) && { bad "$svc 150s 内未就绪（:$port）"; return 1; }
    sleep 2
  done
}

for svc in "${SERVICES[@]}"; do
  wait_health "$svc" || {
    printf '\n----- logs/%s.log 末尾 -----\n' "$svc"
    tail -25 "$LOG_DIR/$svc.log"
    printf '%s\n' '---------------------------'
  }
done

[[ $FAIL -gt 0 ]] && die "有服务没起来，见上面的日志末尾"

# ---------------------------------------------------------------- 5. 前端
if [[ $START_FRONTEND -eq 1 ]]; then
  step "5. 前端（Vite）"
  if port_listening 5173; then
    if [[ "$(http_code 5173 /)" == "200" ]]; then
      ok "Vite 已在 :5173 运行（跳过）"
    else
      bad "端口 5173 被占用但页面打不开 —— 先 bash scripts/dev-down.sh"
    fi
  else
    [[ -d "$FRONTEND_DIR" ]] || die "找不到前端目录：$FRONTEND_DIR（可用 LIFEMAP_FRONTEND_DIR 指定）"
    [[ -d "$FRONTEND_DIR/node_modules" ]] || die "前端缺少 node_modules：cd $FRONTEND_DIR && npm install"
    command -v npm >/dev/null 2>&1 || die "找不到 npm"

    : > "$LOG_DIR/vite.log"
    (
      cd "$FRONTEND_DIR" || exit 1
      nohup npm run dev >> "$LOG_DIR/vite.log" 2>&1 &
      echo $! > "$LOG_DIR/vite.pid"
    )
    info "Vite 启动中（:5173 → logs/vite.log）"
    deadline=$(( $(date +%s) + 60 ))
    while :; do
      [[ "$(http_code 5173 /)" == "200" ]] && { ok "Vite 就绪（:5173）"; break; }
      (( $(date +%s) > deadline )) && { bad "Vite 60s 内没起来"; tail -15 "$LOG_DIR/vite.log"; break; }
      sleep 1
    done
  fi
fi

# ---------------------------------------------------------------- 汇总
ELAPSED=$(( $(date +%s) - START_AT ))
printf '\n\033[1m启动完成：%d 分 %d 秒\033[0m\n' $((ELAPSED / 60)) $((ELAPSED % 60))
printf '  网关   http://127.0.0.1:8080/actuator/health\n'
printf '  前端   http://127.0.0.1:5173\n'
printf '  日志   %s/\n' "$LOG_DIR"
printf '  停止   bash scripts/dev-down.sh\n'
[[ $FAIL -gt 0 ]] && exit 1
exit 0
