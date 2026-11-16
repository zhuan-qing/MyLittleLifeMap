#!/usr/bin/env bash
#
# P0 验收脚本：中间件全部可连通。
# 覆盖 dev_doc §9 P0 交付物：PG 三库、Redis、RustFS 桶、Nacos namespace 与四个 group 配置，
# 外加四个业务服务的探活（服务没起时只提示，不算失败，P0 验收目标是"中间件可连通"）。
#
# 用法（在 MyLittleLifeMap-backend 目录下）：
#   ./scripts/smoke-test.sh
#
# 退出码：0 全部通过；1 有必需项失败。

set -uo pipefail

# 本机验收一律绕开系统代理：带 HTTP_PROXY 的机器上，curl 会把 127.0.0.1 也发给代理，
# 结果「端口压根没监听」被代理翻译成 502，脚本会误判成「服务在跑但下游挂了」。
export NO_PROXY="127.0.0.1,localhost,${NO_PROXY:-}"
export no_proxy="${NO_PROXY}"

cd "$(dirname "${BASH_SOURCE[0]}")/.."

if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi

POSTGRES_USER="${POSTGRES_USER:-lifemap}"
POSTGRES_PORT="${POSTGRES_PORT:-5432}"
REDIS_PASSWORD="${REDIS_PASSWORD:-lifemap_dev_2026}"
REDIS_PORT="${REDIS_PORT:-6379}"
RUSTFS_API_PORT="${RUSTFS_API_PORT:-9000}"
RUSTFS_BUCKET="${RUSTFS_BUCKET:-lifemap}"
NACOS_PORT="${NACOS_PORT:-8848}"
NACOS_NAMESPACE="${NACOS_NAMESPACE:-lifemap-dev}"

PASS=0
FAIL=0

ok()   { PASS=$((PASS + 1)); printf '  \033[32m[PASS]\033[0m %s\n' "$*"; }
bad()  { FAIL=$((FAIL + 1)); printf '  \033[31m[FAIL]\033[0m %s\n' "$*"; }
info() { printf '  \033[36m[SKIP]\033[0m %s\n' "$*"; }
# 只提示不判失败：用于「设计上允许短暂不一致」的检查（如 5 分钟缓存窗口）
warn() { printf '  \033[33m[WARN]\033[0m %s\n' "$*"; }

section() { printf '\n\033[1m%s\033[0m\n' "$*"; }

# ---------------------------------------------------------------- 容器状态
section "1. 容器状态"
running="$(docker compose ps --services --status running 2>/dev/null || true)"
for svc in postgres redis rustfs nacos; do
  if printf '%s\n' "${running}" | grep -qx "${svc}"; then
    ok "${svc} 运行中"
  else
    bad "${svc} 未运行（docker compose up -d）"
  fi
done

# ---------------------------------------------------------------- PostgreSQL
section "2. PostgreSQL（一实例三库）"
if docker compose exec -T postgres pg_isready -U "${POSTGRES_USER}" -d postgres >/dev/null 2>&1; then
  ok "pg_isready 通过（127.0.0.1:${POSTGRES_PORT}）"

  dbs="$(docker compose exec -T postgres psql -U "${POSTGRES_USER}" -d postgres -tAc \
        "SELECT datname FROM pg_database WHERE datistemplate = false" 2>/dev/null | tr -d '\r')"
  for db in place_db media_db nacos; do
    if printf '%s\n' "${dbs}" | grep -qx "${db}"; then
      ok "数据库 ${db} 存在"
    else
      bad "数据库 ${db} 缺失（检查 deploy/postgres/init 是否执行过，或数据卷已存在旧结构）"
    fi
  done

  ver="$(docker compose exec -T postgres psql -U "${POSTGRES_USER}" -d postgres -tAc 'SHOW server_version' 2>/dev/null | tr -d '\r ')"
  info "PostgreSQL 版本 ${ver}"
else
  bad "PostgreSQL 不可连接"
fi

# ---------------------------------------------------------------- Redis
section "3. Redis"
if pong="$(docker compose exec -T redis redis-cli -a "${REDIS_PASSWORD}" --no-auth-warning ping 2>/dev/null | tr -d '\r')" \
   && [[ "${pong}" == "PONG" ]]; then
  ok "PING → PONG（127.0.0.1:${REDIS_PORT}，已启用密码与 AOF）"
else
  bad "Redis 不可连接或密码错误"
fi

# ---------------------------------------------------------------- RustFS
section "4. RustFS（S3 兼容对象存储）"
if curl -fsS "http://127.0.0.1:${RUSTFS_API_PORT}/health" >/dev/null 2>&1; then
  ok "健康检查通过（API ${RUSTFS_API_PORT} / 控制台 ${RUSTFS_CONSOLE_PORT:-9001}/rustfs/console/）"
else
  bad "RustFS 健康检查失败"
fi

# 建桶与列桶都走 s3cli（mc 客户端），别名已由 MC_HOST_local 注入
if docker compose exec -T s3cli mc mb --ignore-existing "local/${RUSTFS_BUCKET}" >/dev/null 2>&1 \
   && docker compose exec -T s3cli mc mb --ignore-existing "local/${RUSTFS_BUCKET}-backup" >/dev/null 2>&1; then
  if docker compose exec -T s3cli mc ls local 2>/dev/null | grep -q "${RUSTFS_BUCKET}/"; then
    ok "桶 ${RUSTFS_BUCKET} 就绪（含 ${RUSTFS_BUCKET}-backup）"
  else
    bad "桶 ${RUSTFS_BUCKET} 未创建"
  fi
else
  bad "s3cli 执行失败，无法确认桶"
fi

# ---------------------------------------------------------------- Nacos
section "5. Nacos（namespace + 四个 group）"
NACOS_BASE="http://127.0.0.1:${NACOS_PORT}/nacos"
# readiness 返回正文是 "OK"（不是 actuator 的 "UP"），只判 HTTP 状态码
if curl -fsS -o /dev/null "${NACOS_BASE}/v1/console/health/readiness" 2>/dev/null; then
  ok "readiness → 200（控制台 http://127.0.0.1:${NACOS_PORT}/nacos）"
else
  bad "Nacos 未就绪"
fi

if curl -fsS "${NACOS_BASE}/v1/console/namespaces" 2>/dev/null | grep -q "\"namespace\":\"${NACOS_NAMESPACE}\""; then
  ok "namespace ${NACOS_NAMESPACE} 存在"
else
  bad "namespace ${NACOS_NAMESPACE} 缺失（执行 ./scripts/nacos-init.sh）"
fi

configs="$(curl -fsS "${NACOS_BASE}/v1/cs/configs?search=accurate&dataId=&group=&pageNo=1&pageSize=50&tenant=${NACOS_NAMESPACE}" 2>/dev/null || true)"
for pair in "gateway.yaml:GATEWAY" "place-service.yaml:PLACE" "media-service.yaml:MEDIA" "stats-service.yaml:STATS"; do
  data_id="${pair%%:*}"
  group="${pair##*:}"
  if printf '%s' "${configs}" \
      | tr '}' '\n' \
      | grep -q "\"dataId\":\"${data_id}\"" \
     && printf '%s' "${configs}" | tr '}' '\n' | grep -q "\"group\":\"${group}\""; then
    ok "配置 ${group}/${data_id} 存在"
  else
    bad "配置 ${group}/${data_id} 缺失"
  fi
done

# ---------------------------------------------------------------- 业务服务（可选）
section "6. 业务服务探活（可选，P0 不要求常驻）"
for entry in "gateway:${GATEWAY_PORT:-8080}" "place:${PLACE_PORT:-8081}" \
             "media:${MEDIA_PORT:-8082}" "stats:${STATS_PORT:-8083}"; do
  name="${entry%%:*}"
  port="${entry##*:}"
  if health="$(curl -fsS "http://127.0.0.1:${port}/actuator/health" 2>/dev/null)"; then
    status="$(printf '%s' "${health}" | sed -n 's/.*"status":"\([A-Z]*\)".*/\1/p')"
    ok "${name} :${port} → ${status:-UP}"
  else
    info "${name} :${port} 未启动"
  fi
done

# ---------------------------------------------------------------- media 内部接口
section "7. media 内部接口（可选，media 未启动则跳过）"
MEDIA_BASE="http://127.0.0.1:${MEDIA_PORT:-8082}"
if curl -fsS "${MEDIA_BASE}/actuator/health" >/dev/null 2>&1; then
  # 空 ids 必须直接返回 {}，不发 SQL——这是详情页"这条记录没有照片"的常态
  empty="$(curl -fsS "${MEDIA_BASE}/internal/photos/by-place-ids?ids=" 2>/dev/null || true)"
  if [ "${empty}" = "{}" ]; then
    ok "by-place-ids 空 ids → {}"
  else
    bad "by-place-ids 空 ids 返回 ${empty:-空}"
  fi

  # 内部接口只能读照片前缀，别让它变成任意对象下载器
  code="$(curl -s -o /dev/null -w '%{http_code}' "${MEDIA_BASE}/internal/photos/stream?key=../../etc/passwd" || true)"
  if [ "${code}" = "400" ]; then
    ok "stream 拒绝非法 key（400）"
  else
    bad "stream 非法 key 返回 ${code}"
  fi
else
  info "media :${MEDIA_PORT:-8082} 未启动，跳过内部接口检查"
fi

# ---------------------------------------------------------------- 网关鉴权
section "8. 网关鉴权（可选，gateway 未启动则跳过）"
GW_BASE="http://127.0.0.1:${GATEWAY_PORT:-8080}"
if [[ "$(curl -s -o /dev/null -w '%{http_code}' "${GW_BASE}/api/places" || true)" != "000" ]]; then
  # 无凭证：401 且 body 与业务服务同构（前端靠 code 判跳登录页，不能是浏览器默认白页）
  resp="$(curl -s -w '\n%{http_code}' "${GW_BASE}/api/places" || true)"
  status="$(printf '%s' "${resp}" | tail -n1)"
  body="$(printf '%s' "${resp}" | sed '$d')"
  if [ "${status}" = "401" ] && printf '%s' "${body}" | grep -q '"code":10401'; then
    ok "无凭证访问 /api/places → 401 + code 10401"
  else
    bad "无凭证访问 /api/places → ${status} ${body}"
  fi

  # 白名单：探活不能被鉴权拦住，否则容器健康检查会一直红
  if [[ "$(curl -s -o /dev/null -w '%{http_code}' "${GW_BASE}/actuator/health" || true)" != "401" ]]; then
    ok "白名单 /actuator/health 不需要凭证"
  else
    bad "白名单 /actuator/health 被 401 拦住了"
  fi

  # 内部接口只能内网调：从 8080 打进来必须 404，而不是被顺手转发出去
  if [[ "$(curl -s -o /dev/null -w '%{http_code}' "${GW_BASE}/internal/places/codes" || true)" = "404" ]]; then
    ok "/internal/** 不被网关路由（404）"
  else
    bad "/internal/places/codes 没被挡在网关外"
  fi

  # 登录 → 带 token 访问：验证"有凭证能到下游"
  if [[ -n "${LIFEMAP_INIT_PASSWORD:-}" ]]; then
    token="$(curl -s -X POST "${GW_BASE}/api/login" -H 'Content-Type: application/json' \
      -d "{\"password\":\"${LIFEMAP_INIT_PASSWORD}\"}" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')"
    if [[ -n "${token}" ]]; then
      ok "登录拿到 token"
      if [[ "$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer ${token}" \
        "${GW_BASE}/api/places" || true)" = "200" ]]; then
        ok "带 token 访问 /api/places → 200"
      else
        bad "带 token 访问 /api/places 失败"
      fi
    else
      bad "登录没取到 token（.env 的 LIFEMAP_INIT_PASSWORD 与库里密码可能不一致）"
    fi
  else
    info "未设置 LIFEMAP_INIT_PASSWORD，跳过登录检查"
  fi

  # 每个响应都要有 traceId，否则出问题时四个控制台的日志串不起来
  if curl -s -o /dev/null -D - "${GW_BASE}/api/places" | grep -qi '^x-trace-id:'; then
    ok "响应头带 X-Trace-Id"
  else
    bad "响应头缺 X-Trace-Id"
  fi
else
  info "gateway :${GATEWAY_PORT:-8080} 未启动，跳过鉴权检查"
fi

# ---------------------------------------------------------------- 统计服务
section "9. stats 统计（可选，stats 未启动则跳过）"
STATS_BASE="http://127.0.0.1:${STATS_PORT:-8083}"
if [[ "$(curl -s -o /dev/null -w '%{http_code}' "${STATS_BASE}/actuator/health" || true)" != "000" ]]; then

  # 点亮：省市两级列表都要在，缺一个前端地图就只亮一半
  lightup="$(curl -s "${STATS_BASE}/api/stats/lightup" || true)"
  if printf '%s' "${lightup}" | grep -q '"provinces"' && printf '%s' "${lightup}" | grep -q '"cities"'; then
    ok "GET /api/stats/lightup 返回 provinces/cities"
  else
    bad "lightup 不符合 §6.4 契约: ${lightup}"
  fi

  summary="$(curl -s "${STATS_BASE}/api/stats/summary" || true)"
  province_count="$(printf '%s' "${summary}" | sed -n 's/.*"provinceCount":\([0-9]*\).*/\1/p')"
  city_count="$(printf '%s' "${summary}" | sed -n 's/.*"cityCount":\([0-9]*\).*/\1/p')"
  stats_total="$(printf '%s' "${summary}" | sed -n 's/.*"placeCount":\([0-9]*\).*/\1/p')"
  if [[ -n "${stats_total}" ]]; then
    ok "GET /api/stats/summary 返回三个数（省 ${province_count} / 市 ${city_count} / 地点 ${stats_total}）"
    if [ "${province_count}" -le "${city_count}" ]; then
      ok "省数 ≤ 市数（${province_count} ≤ ${city_count}）"
    else
      bad "省数 ${province_count} 大于市数 ${city_count}"
    fi
  else
    bad "summary 不符合 §6.4 契约: ${summary}"
  fi

  # 与地点列表对账：两者同源，但缓存有 5 分钟窗口，刚写完地点时不一致属正常，只提示
  if [[ "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:${PLACE_PORT:-8081}/api/places?page=1&size=1" || true)" = "200" ]]; then
    places_total="$(curl -s "http://127.0.0.1:${PLACE_PORT:-8081}/api/places?page=1&size=1" \
      | sed -n 's/.*"total":\([0-9]*\).*/\1/p' | head -n1)"
    if [[ -n "${places_total}" && "${places_total}" = "${stats_total}" ]]; then
      ok "placeCount 与 /api/places 的 total 一致（${stats_total}）"
    else
      warn "placeCount=${stats_total} 与 places total=${places_total} 不一致（缓存 5 分钟窗口内属正常）"
    fi
  fi

  # 缓存确实写进去了：TTL 不该超过 300 秒
  ttl="$(docker compose exec -T redis redis-cli -a "${REDIS_PASSWORD}" --no-auth-warning \
        -n 1 TTL lifemap:stats:lightup:v2 2>/dev/null | tr -d '\r')"
  if [[ "${ttl}" =~ ^[0-9]+$ ]] && [ "${ttl}" -le 300 ]; then
    ok "点亮缓存 TTL=${ttl}s（key lifemap:stats:lightup:v2）"
  else
    warn "点亮缓存未命中或不可读（TTL=${ttl}）：可能刚过期，或 Redis 降级中"
  fi
else
  info "stats :${STATS_PORT:-8083} 未启动，跳过统计检查"
fi

# ---------------------------------------------------------------- 打卡全链路
# §10-3/4 的可脚本化部分：建点 → 传 3 张图 → 详情照片（place 编排 media）→ 年份筛选。
# 这一段会真的写数据，收尾在 §12 里删掉并触发对账清理，跑完不留垃圾。
section "10. 打卡全链路（建点 → 传图 → 详情 → 年份筛选）"
PLACE_BASE="http://127.0.0.1:${PLACE_PORT:-8081}"
FIXTURE="scripts/fixtures/smoke.png"
place_id=""
photo_count=0
smoke_name=""

# 后面的检查都要登录。section 8 没跑到（网关没起）或没取到 token 时，这里补一次
if [[ -z "${token:-}" && -n "${LIFEMAP_INIT_PASSWORD:-}" ]]; then
  token="$(curl -s -X POST "${GW_BASE}/api/login" -H 'Content-Type: application/json' \
    -d "{\"password\":\"${LIFEMAP_INIT_PASSWORD}\"}" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')"
fi

if [[ -n "${token:-}" && -f "${FIXTURE}" ]]; then
  smoke_name="smoke-$(date +%s)"
  today="$(date +%Y-%m-%d)"
  created="$(curl -s -X POST "${GW_BASE}/api/places" -H "Authorization: Bearer ${token}" \
    -H 'Content-Type: application/json' \
    -d "{\"name\":\"${smoke_name}\",\"lng\":120.148871,\"lat\":30.247482,\"adcode\":\"330106\",\"province\":\"浙江省\",\"city\":\"杭州市\",\"visitedOn\":\"${today}\",\"rating\":5}")"
  place_id="$(printf '%s' "${created}" | sed -n 's/.*"id":\([0-9]*\).*/\1/p' | head -n1)"

  if [[ -n "${place_id}" ]]; then
    ok "POST /api/places 建点成功（id=${place_id}）"

    # §10-2 的服务端一半：高德代理要能给出候选（界面上的选点交互只能人工验）
    geo="$(curl -s -H "Authorization: Bearer ${token}" \
      "${GW_BASE}/api/geo/search?keywords=%E8%A5%BF%E6%B9%96&page=1")"
    if printf '%s' "${geo}" | grep -q '"adcode"'; then
      ok "高德搜索代理返回候选（keywords=西湖）"
    else
      warn "高德搜索没候选（key 未配或额度用尽）: $(printf '%s' "${geo}" | head -c 120)"
    fi

    # 一次 3 张，正好是单次上限；media 要落 9 个对象（每张 原图/webp/缩略图）
    uploaded="$(curl -s -X POST "${GW_BASE}/api/places/${place_id}/photos" \
      -H "Authorization: Bearer ${token}" \
      -F "files=@${FIXTURE};type=image/png" \
      -F "files=@${FIXTURE};type=image/png" \
      -F "files=@${FIXTURE};type=image/png")"
    photo_count="$(printf '%s' "${uploaded}" | grep -o '"id":' | wc -l | tr -d ' ')"
    if [ "${photo_count}" = "3" ]; then
      ok "上传 3 张 → media 返回 3 条记录"
    else
      bad "上传 3 张只回了 ${photo_count} 条: $(printf '%s' "${uploaded}" | head -c 160)"
    fi

    # 签名地址必须能直接取到字节（桶是私有的，前端不拼路径）
    thumb="$(printf '%s' "${uploaded}" | sed -n 's/.*"thumbUrl":"\([^"]*\)".*/\1/p' | head -n1)"
    if [[ -n "${thumb}" ]] && [ "$(curl -s -o /dev/null -w '%{http_code}' "${thumb}")" = "200" ]; then
      ok "缩略图签名地址可取（200）"
    else
      bad "缩略图签名地址取不到（${thumb:0:60}）"
    fi

    # 详情照片：这条走 place 编排 media 的内部接口，是 §10-3"详情右栏"的服务端一半
    photos="$(curl -s -H "Authorization: Bearer ${token}" "${GW_BASE}/api/places/${place_id}/photos")"
    detail_count="$(printf '%s' "${photos}" | grep -o '"thumbUrl"' | wc -l | tr -d ' ')"
    if [ "${detail_count}" = "3" ]; then
      ok "详情照片接口返回 3 条（place 编排 media）"
    else
      bad "详情照片接口返回 ${detail_count} 条: $(printf '%s' "${photos}" | head -c 160)"
    fi

    # 年份筛选（§10-4）：今天刚建的点，按今年筛必须能看到
    year="$(date +%Y)"
    filtered="$(curl -s -H "Authorization: Bearer ${token}" "${GW_BASE}/api/places?year=${year}&page=1&size=50")"
    if printf '%s' "${filtered}" | grep -q "\"${smoke_name}\""; then
      ok "年份筛选 ${year} 命中刚建的点"
    else
      bad "年份筛选 ${year} 没命中 ${smoke_name}"
    fi
  else
    bad "建点失败: $(printf '%s' "${created}" | head -c 160)"
  fi
else
  info "缺 token 或测试图（${FIXTURE}），跳过打卡链路"
fi

# ---------------------------------------------------------------- 导出 zip
# §10-7：解压后 JSON 可读、原图能打开。这里只看结构与数量——"人眼能看"由人工验收负责。
section "11. 导出 zip（§10-7）"
if [[ -n "${token:-}" ]]; then
  zipfile="$(mktemp)"; headers="$(mktemp)"
  # 先记下导出**之前**的列表总数：单用户库也可能有人同时在界面里打卡，
  # 导出之后再查 total 会把这个窗口里的新增算进来，白白失败一次
  total_before="$(curl -s -H "Authorization: Bearer ${token}" "${GW_BASE}/api/places?page=1&size=1" \
    | sed -n 's/.*"total":\([0-9]*\).*/\1/p' | head -n1)"
  export_code="$(curl -s -D "${headers}" -o "${zipfile}" -w '%{http_code}' \
    -H "Authorization: Bearer ${token}" "${GW_BASE}/api/export")"
  ctype="$(tr -d '\r' < "${headers}" | sed -n 's/^[Cc]ontent-[Tt]ype: *//p' | head -n1)"
  if [ "${export_code}" = "200" ] && printf '%s' "${ctype}" | grep -qi 'application/zip'; then
    ok "GET /api/export → 200 + ${ctype}"
  else
    bad "导出失败：${export_code} ${ctype} $(head -c 160 "${zipfile}" 2>/dev/null)"
  fi

  if command -v unzip >/dev/null 2>&1 && unzip -l "${zipfile}" >/dev/null 2>&1; then
    entries="$(unzip -Z1 "${zipfile}" 2>/dev/null | wc -l | tr -d ' ')"
    manifest="$(unzip -p "${zipfile}" place.json 2>/dev/null || true)"
    if [[ -n "${manifest}" ]]; then
      ok "包里 place.json 可读（${entries} 个条目）"
      # 清单是 Jackson 的默认缩进格式，冒号前有个空格："places" : 3 —— 正则里要留出它
      m_places="$(printf '%s' "${manifest}" | sed -n 's/.*"places" *: *\([0-9]*\).*/\1/p' | head -n1)"
      m_photos="$(printf '%s' "${manifest}" | sed -n 's/.*"photos" *: *\([0-9]*\).*/\1/p' | head -n1)"
      # 用"导出前的 total"做基准、判 >= 而不是 ==：导出到查询之间可能有并发新增，
      # 那种情况下清单只会更全，不该判失败（严格相等的那次比对见 P6-T02 的验收记录）
      if [[ -n "${m_places}" && -n "${total_before}" && "${m_places}" -ge "${total_before}" ]]; then
        ok "清单 places=${m_places} ≥ 导出前列表 total=${total_before}"
      else
        bad "清单 places=${m_places:-空} 少于导出前列表 total=${total_before:-空}"
      fi
      missing="$(printf '%s' "${manifest}" | sed -n 's/.*"missingPhotos" *: *\([0-9]*\).*/\1/p' | head -n1)"
      if [ "${missing:-1}" = "0" ]; then
        ok "清单 missingPhotos=0（每张原图都写进了包）"
      else
        bad "清单 missingPhotos=${missing:-空}，有照片没打进包"
      fi
      # 刚建的那个点必须在清单里：这是"打卡的数据真能带走"的最小证据
      if [[ -n "${smoke_name}" ]] && printf '%s' "${manifest}" | grep -q "\"${smoke_name}\""; then
        ok "清单里能查到刚建的 ${smoke_name}"
      else
        bad "清单里没有刚建的 ${smoke_name:-<未建点>}"
      fi
      if [[ -n "${m_photos}" ]] && [ "${m_photos}" -ge "${photo_count}" ]; then
        ok "清单 photos=${m_photos}（不少于本次上传的 ${photo_count} 张）"
      else
        bad "清单 photos=${m_photos:-空} 少于本次上传的 ${photo_count} 张"
      fi
    else
      bad "包里没有可读的 place.json"
    fi
  else
    bad "导出件不是合法 zip"
  fi
  # 两个临时文件留在 %TEMP% 里由系统清理：直接 rm 会被本机的 safe-delete 拦下（路径带盘符）
else
  info "缺 token，跳过导出"
fi

# ---------------------------------------------------------------- 删除 → 对账
section "12. 删除地点 → 对账清理（§10-6）"
if [[ -n "${token:-}" && -n "${place_id}" ]]; then
  curl -s -o /dev/null -X DELETE "${GW_BASE}/api/places/${place_id}" -H "Authorization: Bearer ${token}"

  pending="$(curl -s "${PLACE_BASE}/internal/place-events/pending?limit=100")"
  if printf '%s' "${pending}" | grep -q "\"placeId\":${place_id}"; then
    ok "删除后 place_event 里出现该地点的待处理事件"
  else
    bad "删除后没有待处理事件: $(printf '%s' "${pending}" | head -c 160)"
  fi

  report="$(curl -s -X POST "${MEDIA_BASE}/internal/reconcile/run")"
  acked="$(printf '%s' "${report}" | sed -n 's/.*"eventsAcked":\([0-9]*\).*/\1/p')"
  failures="$(printf '%s' "${report}" | sed -n 's/.*"failures":\([0-9]*\).*/\1/p')"
  if [[ "${acked:-0}" -ge 1 && "${failures:-1}" = "0" ]]; then
    ok "对账一轮：回执 ${acked} 条事件，失败 0"
  else
    bad "对账结果异常: $(printf '%s' "${report}" | head -c 200)"
  fi

  left="$(docker compose exec -T postgres psql -U "${POSTGRES_USER}" -d media_db -tAc \
    "select count(*) from photo where place_id=${place_id} and deleted_at is null" 2>/dev/null | tr -d '\r ')"
  if [ "${left}" = "0" ]; then
    ok "该地点的照片记录已全部软删"
  else
    bad "该地点仍有 ${left} 行照片未软删"
  fi

  # 对象真的没了：拿一行 object_key 去 mc stat，删掉的应当查不到
  gone_key="$(docker compose exec -T postgres psql -U "${POSTGRES_USER}" -d media_db -tAc \
    "select object_key from photo where place_id=${place_id} limit 1" 2>/dev/null | tr -d '\r ')"
  if [[ -n "${gone_key}" ]] && ! docker compose exec -T s3cli mc stat "local/${RUSTFS_BUCKET}/${gone_key}" >/dev/null 2>&1; then
    ok "对象已从桶里删除（${gone_key}）"
  else
    bad "对象仍在桶里: ${gone_key:-取不到 key}"
  fi

  # 7 天宽限（§10-6 的另一半）：库里没有记录的孤儿对象，刚写进来的不许删
  probe="originals/smoke/orphan-$(date +%s).txt"
  docker compose exec -T s3cli sh -c \
    "printf 'smoke orphan probe' > /tmp/probe && mc cp /tmp/probe local/${RUSTFS_BUCKET}/${probe}" >/dev/null 2>&1
  report2="$(curl -s -X POST "${MEDIA_BASE}/internal/reconcile/run")"
  removed="$(printf '%s' "${report2}" | sed -n 's/.*"orphansRemoved":\([0-9]*\).*/\1/p')"
  if [ "${removed:-x}" = "0" ] && docker compose exec -T s3cli mc stat "local/${RUSTFS_BUCKET}/${probe}" >/dev/null 2>&1; then
    ok "新写入的孤儿对象没被删（7 天宽限期生效）"
  else
    bad "孤儿对象宽限期没生效（orphansRemoved=${removed:-空}）"
  fi
  docker compose exec -T s3cli mc rm "local/${RUSTFS_BUCKET}/${probe}" >/dev/null 2>&1

  # 内部接口不能从网关打进来：/internal/** 不在路由表里
  if [ "$(curl -s -o /dev/null -w '%{http_code}' -X POST "${GW_BASE}/internal/reconcile/run")" = "404" ]; then
    ok "对账入口不被网关路由（/internal/** → 404）"
  else
    bad "/internal/reconcile/run 能从网关打进来"
  fi
else
  info "缺 token 或没有建成的测试地点，跳过对账检查"
fi

# ---------------------------------------------------------------- traceId 贯通
# P6-T04 的可脚本化部分：响应头/响应体是同一个号；三个服务的日志能按这个号搜到。
# 日志那一段只 WARN 不 FAIL：日志落在哪个文件取决于服务怎么起的（IDE 控制台就没有文件）。
section "13. traceId 贯通（§10 全流程的排查前提）"
trace_id="smoke$(date +%s)"
# 带 token 时走正常路径（place 的 ApiResponseAdvice 回填）；没有 token 时 401 也带 traceId
# （网关的 ApiResponseWriter 会把自己的号写进响应体），所以两种都不影响这条断言
if [[ -n "${token:-}" ]]; then
  trace_resp="$(curl -s -H "Authorization: Bearer ${token}" -H "X-Trace-Id: ${trace_id}" \
    "${GW_BASE}/api/places?page=1" 2>/dev/null || true)"
else
  trace_resp="$(curl -s -H "X-Trace-Id: ${trace_id}" "${GW_BASE}/api/places?page=1" 2>/dev/null || true)"
fi
if printf '%s' "${trace_resp}" | grep -q "\"traceId\":\"${trace_id}\""; then
  ok "网关认下客户端带来的 X-Trace-Id，并回填进响应体"
else
  warn "响应体里的 traceId 不是 ${trace_id}: $(printf '%s' "${trace_resp}" | head -c 120)"
fi

if [[ -n "${token:-}" ]]; then
  # 让 place 与 media 各留一行日志：一个故意不合法的请求 + 一次注定被拒的上传
  curl -s -o /dev/null -X POST "${GW_BASE}/api/places" -H "Authorization: Bearer ${token}" \
    -H "X-Trace-Id: ${trace_id}" -H 'Content-Type: application/json' -d '{"name":""}'
  fake="$(mktemp)"; printf 'not an image' > "${fake}"
  curl -s -o /dev/null -X POST "${GW_BASE}/api/places/1/photos" -H "Authorization: Bearer ${token}" \
    -H "X-Trace-Id: ${trace_id}" -F "files=@$(cygpath -m "${fake}" 2>/dev/null || printf '%s' "${fake}");type=image/png"
  # fake 同样留在 %TEMP%，交给系统清理
  sleep 1

  for svc in gateway place media; do
    hits="$(grep -a -h "${trace_id}" logs/${svc}*.log 2>/dev/null | wc -l | tr -d ' ')"
    if [ "${hits}" -gt 0 ]; then
      ok "${svc} 日志里能按 traceId 搜到（${hits} 行）"
    else
      warn "${svc} 日志里没搜到 ${trace_id}（服务可能起在 IDE 控制台，日志不落 logs/）"
    fi
  done
else
  info "缺 token，跳过 traceId 日志检查"
fi

# ---------------------------------------------------------------- 汇总
printf '\n\033[1m结果：%d 通过 / %d 失败\033[0m\n' "${PASS}" "${FAIL}"
[[ "${FAIL}" -eq 0 ]] || exit 1
