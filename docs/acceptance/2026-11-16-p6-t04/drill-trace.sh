#!/usr/bin/env bash
#
# P6-T04　traceId 排查演练（可复跑）
#
# 做法：先让 place 抛一个未捕获异常拿到 traceId，再用同一个 traceId 触发 media 的拒绝路径与
# media→place 的对账通道，最后到三个服务的日志里各搜一次。串不起来就打印缺哪一段，退出码非 0。
#
# 用法（在 MyLittleLifeMap-backend 目录下，四个服务与中间件已启动）：
#   ./docs/acceptance/2026-11-16-p6-t04/drill-trace.sh
#
# 退出码：0 三段都命中；1 有服务日志里没有这个号。

set -uo pipefail

# 本机一律绕开系统代理，否则 127.0.0.1 会被发给代理，报成 502
export NO_PROXY="127.0.0.1,localhost,${NO_PROXY:-}"
export no_proxy="${NO_PROXY}"

# 脚本在 docs/acceptance/<卡>/ 下，往上三层才是仓库根（.env 与 logs/ 都在那里）
cd "$(dirname "${BASH_SOURCE[0]}")/../../.."

if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi

GW="http://127.0.0.1:${GATEWAY_PORT:-8080}"
MEDIA="http://127.0.0.1:${MEDIA_PORT:-8082}"
MEDIA_LOG_DIR="logs"

bold() { printf '\n\033[1m%s\033[0m\n' "$*"; }

# ---------------------------------------------------------------- 0. 登录
bold "0. 登录"
token="$(curl -s -X POST "${GW}/api/login" -H 'Content-Type: application/json' \
  -d "{\"password\":\"${LIFEMAP_INIT_PASSWORD:-}\"}" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')"
if [[ -z "${token}" ]]; then
  echo "  登录失败：检查 .env 的 LIFEMAP_INIT_PASSWORD 与库里 password_hash 是否一致" >&2
  exit 1
fi
echo "  token 长度 ${#token}"

# ---------------------------------------------------------------- 1. 让 place 抛未捕获异常
bold "1. 故意让 place 抛异常（name 带 NUL 字节，PG 拒绝 0x00）"
# 响应头与响应体各存一份，用来比对"两处是不是同一个号"
curl -s -D /tmp/p6t04.headers -o /tmp/p6t04.body -X POST "${GW}/api/places" \
  -H "Authorization: Bearer ${token}" -H 'Content-Type: application/json' \
  -d '{"name":"drill\u0000name","lng":120.148871,"lat":30.247482,"visitedOn":"2026-11-16"}'

body_trace="$(sed -n 's/.*"traceId":"\([^"]*\)".*/\1/p' /tmp/p6t04.body)"
# curl -D 写出的是 CRLF，先统一去掉 \r，否则 sed 的 $ 永远匹配不上行尾
head_trace="$(tr -d '\r' < /tmp/p6t04.headers | sed -n 's/^[Xx]-[Tt]race-[Ii]d: *//p' | head -n1)"
echo "  响应体: $(head -c 200 /tmp/p6t04.body)"
echo "  响应体 traceId: ${body_trace:-<空>}"
echo "  响应头 traceId: ${head_trace:-<空>}"

if [[ -z "${body_trace}" || "${body_trace}" != "${head_trace}" ]]; then
  echo "  失败：响应体与响应头的 traceId 不一致" >&2
  exit 1
fi
trace="${body_trace}"

# ---------------------------------------------------------------- 2. 用同一个号触发 media
bold "2. 同一个 traceId 走 media：上传一个假图片（media 拒绝）"
# 传给原生 curl.exe 的路径必须是 Windows 形式：Git Bash 的 /tmp 它不认，
# 而 -F "files=@/tmp/x" 这种写法连 MSYS 的路径转译都帮不上忙（@ 前缀让它看不出是路径）
fake="$(cygpath -m /tmp)/p6t04-fake.png"
printf 'this is not an image' > "${fake}"
curl -s -o "$(cygpath -m /tmp)/p6t04-media.body" -X POST "${GW}/api/places/1/photos" \
  -H "Authorization: Bearer ${token}" -H "X-Trace-Id: ${trace}" \
  -F "files=@${fake};type=image/png"
media_body="$(cat /tmp/p6t04-media.body 2>/dev/null || true)"
echo "  响应体: $(printf '%s' "${media_body}" | head -c 200)"
if printf '%s' "${media_body}" | grep -q "\"traceId\":\"${trace}\""; then
  echo "  响应体 traceId 与第 1 步同一个号 ✓"
else
  echo "  失败：media 的响应体里没有这个号" >&2
  exit 1
fi

# ---------------------------------------------------------------- 3. 同一个号走 media→place
bold "3. 同一个 traceId 走对账：media 收下编号后调 place（验证 media→place 透传）"
name="drill-trace-$(date +%s)"
created="$(curl -s -X POST "${GW}/api/places" -H "Authorization: Bearer ${token}" \
  -H 'Content-Type: application/json' \
  -d "{\"name\":\"${name}\",\"lng\":120.148871,\"lat\":30.247482,\"visitedOn\":\"2026-11-16\"}")"
place_id="$(printf '%s' "${created}" | sed -n 's/.*"id":\([0-9]*\).*/\1/p' | head -n1)"
if [[ -z "${place_id}" ]]; then
  echo "  建点失败: ${created}" >&2
  exit 1
fi
# 删掉它 → 写一条 PLACE_DELETED 事件，下一句的对账才会有"待处理事件"可拉
curl -s -o /dev/null -X DELETE "${GW}/api/places/${place_id}" -H "Authorization: Bearer ${token}"
report="$(curl -s -X POST "${MEDIA}/internal/reconcile/run" -H "X-Trace-Id: ${trace}")"
echo "  对账报告: $(printf '%s' "${report}" | head -c 240)"

sleep 1

# ---------------------------------------------------------------- 4. 三个服务日志各搜一次
bold "4. 三个服务的日志里各搜一次（${trace}）"
miss=0
for svc in gateway place media; do
  # 服务名对应的日志文件不固定（gateway.log / place.log / place-service.log 都可能是活的），
  # 所以按通配前缀匹配，命中条数累加。-a 是必须的：多个 JVM 曾往同一个文件追加，
  # 交错写会留下 NUL 字节，grep 会把它当二进制、只回一句 "Binary file matches"
  hits="$(grep -a -h "${trace}" ${MEDIA_LOG_DIR}/${svc}*.log 2>/dev/null | wc -l | tr -d ' ')"
  if [[ "${hits}" -gt 0 ]]; then
    printf '  \033[32m[命中]\033[0m %-8s %s 行\n' "${svc}" "${hits}"
    grep -a -h "${trace}" ${MEDIA_LOG_DIR}/${svc}*.log 2>/dev/null | head -n1 | cut -c1-150 | sed 's/^/         /'
  else
    printf '  \033[31m[缺失]\033[0m %-8s 0 行\n' "${svc}"
    miss=$((miss + 1))
  fi
done

# 堆栈那一条：异常必须能用这个号搜到。窗口给到 20 行——异常首行后面还跟着
# "### Error updating database ..." 那几行 MyBatis 摘要，at 行在更下面
bold "5. 异常堆栈能否按 traceId 搜到"
if grep -a -h -A20 "${trace}" ${MEDIA_LOG_DIR}/place*.log 2>/dev/null | grep -qE '^[[:space:]]+at '; then
  echo "  首行异常：$(grep -a -h -A2 "${trace}" ${MEDIA_LOG_DIR}/place*.log 2>/dev/null | sed -n '2,3p' | tr -d '\r' | head -n2 | cut -c1-130)"
  echo "  首帧调用：$(grep -a -h -A20 "${trace}" ${MEDIA_LOG_DIR}/place*.log 2>/dev/null | grep -E '^[[:space:]]+at ' | head -n1 | cut -c1-130)"
else
  echo "  失败：place 日志里没有这个号对应的堆栈"
  miss=$((miss + 1))
fi

bold "结论"
if [[ "${miss}" -eq 0 ]]; then
  echo "  traceId ${trace} 在 gateway / place / media 三处都能搜到，异常堆栈也在。"
  exit 0
fi
echo "  有 ${miss} 段没串起来，按上面的 [缺失] 去补透传。" >&2
exit 1
