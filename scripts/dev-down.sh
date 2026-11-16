#!/usr/bin/env bash
#
# P7-T01 · 一键停止（dev-down）
#
# dev-up.sh 的反向操作：前端 → 四个 JVM → 中间件容器。
# 幂等：什么都没起时也返回 0，只打印"无运行实例"。
#
# 用法：
#   bash scripts/dev-down.sh                # 全停（容器也 stop，数据卷保留）
#   bash scripts/dev-down.sh --keep-docker  # 只停应用，容器继续跑
#
# 为什么默认连容器一起停：
#   关机前跑一条命令是为了把 3.8GB 常驻内存还给系统；容器 volume 不删，
#   下次 dev-up 的 `docker compose up -d` 会把它们原样拉起来，数据不丢。
#
# 杀进程的两条路：
#   1) logs/<svc>.pid 里记的 pid（dev-up 起的，最快）；
#   2) 兜底按命令行特征扫（jar 名 / vite 路径）—— 手工起过、pid 文件丢了也能停干净。
#   只按特征扫，不会碰 IDEA 里跑的 spring-boot:run（那条命令行里没有 jar 名）。

set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO"

LOG_DIR="$REPO/logs"
KEEP_DOCKER=0
for arg in "$@"; do
  case "$arg" in
    --keep-docker) KEEP_DOCKER=1 ;;
    -h|--help)     sed -n '2,20p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *)             echo "未知参数：$arg（可用 --keep-docker）" >&2; exit 2 ;;
  esac
done

FRONTEND_DIR="${LIFEMAP_FRONTEND_DIR:-$REPO/../MyLittleLifeMap-frontend}"

SERVICES=(gateway place media stats)
declare -A MODULE=( [gateway]=lifemap-gateway       [place]=lifemap-place-service
                    [media]=lifemap-media-service   [stats]=lifemap-stats-service )

ok()   { printf '  \033[32m[ OK ]\033[0m %s\n' "$*"; }
info() { printf '  \033[36m[ .. ]\033[0m %s\n' "$*"; }
warn() { printf '  \033[33m[WARN]\033[0m %s\n' "$*"; }
step() { printf '\n\033[1m%s\033[0m\n' "$*"; }

port_listening() {
  netstat -ano 2>/dev/null | awk -v p=":$1" '$2 ~ p"$" && $4 == "LISTENING" {f = 1} END {exit !f}'
}

# pid|命令行 逐行列出（只取 java/node，别把 shell 自己卷进来）
list_procs() {
  powershell -NoProfile -NonInteractive -Command \
    "Get-CimInstance Win32_Process | Where-Object { \$_.Name -in @('java.exe','node.exe') } | ForEach-Object { '{0}|{1}' -f \$_.ProcessId, \$_.CommandLine }" \
    2>/dev/null | tr -d '\r'
}

kill_pid() {
  local pid="$1"
  if command -v taskkill >/dev/null 2>&1; then
    taskkill //PID "$pid" //F //T >/dev/null 2>&1 && return 0
  fi
  kill -9 "$pid" 2>/dev/null
}

# 先按 pid 文件杀，再按特征扫一遍兜底（手工起过、pid 文件丢了也能停干净）
stop_pattern() {
  local label="$1" pattern="$2" file="$3" pid
  if [[ -f "$file" ]]; then
    pid="$(tr -dc '0-9' < "$file")"
    if [[ -n "$pid" ]] && kill_pid "$pid"; then
      ok "已停止 $label（pid $pid，来自 $(basename "$file")）"
    fi
    rm -f "$file"
  fi
  while read -r pid; do
    [[ -z "$pid" ]] && continue
    kill_pid "$pid" && ok "已停止 $label（pid $pid，按命令行特征扫到）"
  done < <(list_procs | grep -F "$pattern" | cut -d'|' -f1)
}

step "1. 前端"
if port_listening 5173 || [[ -f "$LOG_DIR/vite.pid" ]]; then
  # Vite 的命令行长这样：...\node_modules\.bin\..\vite\bin\vite.js
  # 只匹配 node_modules + vite，避免误伤别的 node 进程
  if [[ -f "$LOG_DIR/vite.pid" ]]; then
    pid="$(tr -dc '0-9' < "$LOG_DIR/vite.pid")"
    if [[ -n "$pid" ]] && kill_pid "$pid"; then ok "已停止 Vite（pid $pid，来自 vite.pid）"; fi
    rm -f "$LOG_DIR/vite.pid"
  fi
  while read -r pid; do
    [[ -z "$pid" ]] && continue
    kill_pid "$pid" && ok "已停止 Vite（pid $pid，按命令行特征扫到）"
  done < <(list_procs | grep -F "vite" | grep -F "node_modules" | cut -d'|' -f1)
  for _ in $(seq 1 10); do port_listening 5173 || break; sleep 1; done
  if port_listening 5173; then warn "5173 仍被占用（可能是别的项目）"; else ok "Vite 已停（5173 释放）"; fi
else
  ok "Vite 本来就没跑"
fi

step "2. 后端服务"
for svc in "${SERVICES[@]}"; do
  stop_pattern "$svc" "${MODULE[$svc]}-0.0.1-SNAPSHOT.jar" "$LOG_DIR/$svc.pid"
done
for _ in $(seq 1 15); do
  busy=""
  for port in 8080 8081 8082 8083; do port_listening "$port" && busy="$busy $port"; done
  [[ -z "$busy" ]] && break
  sleep 1
done
busy=""
for port in 8080 8081 8082 8083; do port_listening "$port" && busy="$busy $port"; done
[[ -z "$busy" ]] && ok "四个端口已释放（8080–8083）" || warn "仍有端口在监听：$busy（不是本项目进程就是没杀干净）"

step "3. 中间件容器"
if [[ $KEEP_DOCKER -eq 1 ]]; then
  ok "按要求保留容器（--keep-docker）"
else
  if docker info >/dev/null 2>&1; then
    docker compose --env-file .env stop >/dev/null 2>&1 && ok "容器已停止（数据卷保留）" || warn "docker compose stop 失败"
  else
    warn "Docker 未运行，跳过"
  fi
fi

printf '\n\033[1m已停止。\033[0m重新启动：bash scripts/dev-up.sh\n'
exit 0
