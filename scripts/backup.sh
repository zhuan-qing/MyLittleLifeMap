#!/usr/bin/env bash
#
# P7-T02 · 备份（backup）
#
# 一份能自己站住的备份 = 两个库的逻辑导出 + 对象存储镜像 + Nacos 配置文本。
# 三样少一样，恢复时都会卡住：没有配置连不上库，没有对象记录里的照片全变空图。
#
# 产物落点（默认 D:/lifemap-backup，改 .env 的 LIFEMAP_BACKUP_DIR 即可，compose 读同一个变量）：
#   db/<yyyyMMdd>/place_db.sql.gz      —— pg_dump -Fp 后 gzip，解压就是可读 SQL
#   db/<yyyyMMdd>/media_db.sql.gz
#   rustfs/…                           —— mc mirror local/lifemap，保持桶内目录结构
#   nacos/<GROUP>/<dataId>             —— 线上生效的配置正文（不是 deploy/nacos 里的源文件）
#   logs/backup-<yyyyMMdd>.log         —— 本次运行的完整日志（任务计划里没人看控制台）
#
# 用法：
#   bash scripts/backup.sh                 # 备份 + 清理 30 天前的 db 目录
#   bash scripts/backup.sh --no-mirror     # 只备库和配置（对象存储很大时可跳过）
#   LIFEMAP_BACKUP_KEEP_DAYS=60 bash scripts/backup.sh
#
# 两个刻意的选择（别顺手改成"更聪明"的写法）：
#   1) 用 pg_dump -Fp + gzip，不用 -Fc。理由是"能看"：出事后想确认某条记录还在不在，
#      gunzip -c x.sql.gz | grep 就完事，不用先起一个库再 pg_restore 到临时目录。
#   2) mc mirror 不加 --remove。备份目录要能兜住"误删"——源头删掉的照片，
#      备份里得留着；真要回收空间，删的是整个 <yyyyMMdd> 目录或人工清 rustfs/。

set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO"

export NO_PROXY="127.0.0.1,localhost,${NO_PROXY:-}"
export no_proxy="$NO_PROXY"

[[ -f .env ]] || { echo "[FAIL] 缺少 .env（密码在这里）" >&2; exit 1; }
# shellcheck disable=SC1091
set -a; source .env; set +a

BACKUP_ROOT="${LIFEMAP_BACKUP_DIR:-D:/lifemap-backup}"
KEEP_DAYS="${LIFEMAP_BACKUP_KEEP_DAYS:-30}"
DATE="$(date +%Y%m%d)"
DB_DIR="$BACKUP_ROOT/db/$DATE"
MC_DIR="$BACKUP_ROOT/rustfs"
NACOS_DIR="$BACKUP_ROOT/nacos"
LOG_DIR="$BACKUP_ROOT/logs"

MIRROR=1
for arg in "$@"; do
  case "$arg" in
    --no-mirror) MIRROR=0 ;;
    -h|--help)   sed -n '2,30p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *)           echo "未知参数：$arg（可用 --no-mirror）" >&2; exit 2 ;;
  esac
done

mkdir -p "$DB_DIR" "$MC_DIR" "$NACOS_DIR" "$LOG_DIR"

# 控制台与文件双份：手动跑要看得见，任务计划跑只能看文件
if [[ -z "${BACKUP_TEE:-}" ]]; then
  export BACKUP_TEE=1
  exec > >(tee -a "$LOG_DIR/backup-$DATE.log") 2>&1
fi

POSTGRES_USER="${POSTGRES_USER:-lifemap}"
NACOS_PORT="${NACOS_PORT:-8848}"
NACOS_NAMESPACE="${NACOS_NAMESPACE:-lifemap-dev}"
NACOS_BASE="http://127.0.0.1:${NACOS_PORT}/nacos"

FAIL=0
ok()   { printf '  \033[32m[ OK ]\033[0m %s\n' "$*"; }
info() { printf '  \033[36m[ .. ]\033[0m %s\n' "$*"; }
warn() { printf '  \033[33m[WARN]\033[0m %s\n' "$*"; }
bad()  { printf '  \033[31m[FAIL]\033[0m %s\n' "$*"; FAIL=$((FAIL + 1)); }
step() { printf '\n\033[1m%s\033[0m\n' "$*"; }

human() { du -sh "$1" 2>/dev/null | awk '{print $1}'; }

printf '\033[1m备份开始 %s\033[0m  目标 %s\n' "$(date '+%F %T')" "$BACKUP_ROOT"

# ---------------------------------------------------------------- 0. 前置
step "0. 前置检查"

running="$(docker compose --env-file .env ps --services --status running 2>/dev/null || true)"
for svc in postgres; do
  if printf '%s\n' "$running" | grep -qx "$svc"; then ok "$svc 在运行"; else bad "$svc 没跑（bash scripts/dev-up.sh）"; fi
done
if [[ $MIRROR -eq 1 ]]; then
  if printf '%s\n' "$running" | grep -qx s3cli; then ok "s3cli 在运行（mc 在容器里）"; else bad "s3cli 没跑，无法镜像对象存储"; fi
fi
[[ $FAIL -gt 0 ]] && { printf '\n\033[31m前置不满足，备份中止（没有写出半份产物）。\033[0m\n'; exit 1; }

# 备份目录与容器里的 /backup 必须是同一份：.env 改过 LIFEMAP_BACKUP_DIR 却没重建 s3cli 时，
# mc 会写到旧盘，脚本这边却报"成功"——这是最坑的一种"假成功"，所以先验一次。
if [[ $MIRROR -eq 1 ]]; then
  probe=".probe-$$"
  : > "$BACKUP_ROOT/$probe"
  if docker compose --env-file .env exec -T s3cli sh -c "test -f /backup/$probe" 2>/dev/null; then
    ok "容器 /backup 与 $BACKUP_ROOT 是同一目录"
  else
    bad "容器 /backup 没指向 $BACKUP_ROOT（改过 LIFEMAP_BACKUP_DIR 要 docker compose up -d s3cli）"
  fi
  rm -f "$BACKUP_ROOT/$probe"
  [[ $FAIL -gt 0 ]] && exit 1
fi

# ---------------------------------------------------------------- 1. 数据库
step "1. 数据库（pg_dump → gzip）"
dump_db() {
  local db="$1" out="$DB_DIR/$1.sql.gz" tmp
  tmp="$(mktemp "$DB_DIR/.$db.XXXXXX")" || { bad "$db 建临时文件失败"; return 1; }
  if docker compose --env-file .env exec -T postgres \
       pg_dump -U "$POSTGRES_USER" -d "$db" --no-owner --no-privileges 2>"$DB_DIR/.$db.err" \
       | gzip -6 > "$tmp"; then
    if gzip -t "$tmp" 2>/dev/null; then
      mv -f "$tmp" "$out"
      local tables rows
      tables="$(gunzip -c "$out" | grep -c '^CREATE TABLE' || true)"
      rows="$(gunzip -c "$out" | grep -c '^COPY ' || true)"
      ok "$db → $(basename "$out")  $(human "$out")  ${tables} 张表 / ${rows} 段数据"
    else
      bad "$db 的 gzip 校验失败"
      rm -f "$tmp"
    fi
  else
    bad "$db dump 失败：$(tail -3 "$DB_DIR/.$db.err" 2>/dev/null | tr '\n' ' ')"
    rm -f "$tmp"
  fi
  rm -f "$DB_DIR/.$db.err"
}

for db in place_db media_db; do dump_db "$db"; done

# ---------------------------------------------------------------- 2. 对象存储
step "2. 对象存储（mc mirror）"
if [[ $MIRROR -eq 0 ]]; then
  warn "按要求跳过（--no-mirror）"
else
  bucket_objects="$(docker compose --env-file .env exec -T s3cli mc ls -r local/lifemap 2>/dev/null | grep -c . || true)"
  info "桶内对象 ${bucket_objects:-0} 个"
  # MSYS_NO_PATHCONV=1 必须带：Git Bash 会把参数里的 /backup/rustfs 当成宿主 POSIX 路径，
  # 悄悄改写成 F:/.../Git/backup/rustfs 再交给容器 —— mc 于是把对象写进了容器内的
  # "F:" 目录，宿主这边 0 个文件，脚本还以为成功（第一次就是这样抓到 0 < 1 的）。
  if MSYS_NO_PATHCONV=1 docker compose --env-file .env exec -T s3cli \
       mc mirror --overwrite local/lifemap /backup/rustfs >"$LOG_DIR/mirror-$DATE.log" 2>&1; then
    local_files="$(find "$MC_DIR" -type f 2>/dev/null | wc -l | tr -d ' ')"
    ok "镜像完成：宿主目录 ${local_files} 个文件，$(human "$MC_DIR")"
    if [[ "${bucket_objects:-0}" -gt 0 && "$local_files" -lt "${bucket_objects:-0}" ]]; then
      bad "宿主文件数少于桶内对象数（${local_files} < ${bucket_objects}），镜像不完整"
    elif [[ "$local_files" -gt "${bucket_objects:-0}" ]]; then
      warn "宿主多出 $((local_files - bucket_objects)) 个历史对象（未开 --remove，这是刻意的）"
    fi
  else
    bad "mc mirror 失败，看 $LOG_DIR/mirror-$DATE.log 末尾：$(tail -3 "$LOG_DIR/mirror-$DATE.log" 2>/dev/null | tr '\n' ' ')"
  fi
fi

# ---------------------------------------------------------------- 3. Nacos 配置
step "3. Nacos 配置"
ns_json="$(curl -fsS "${NACOS_BASE}/v1/cs/configs?search=accurate&dataId=&group=&pageNo=1&pageSize=200&tenant=${NACOS_NAMESPACE}" 2>/dev/null)"
if [[ -z "$ns_json" ]]; then
  bad "Nacos 无响应（${NACOS_BASE}）"
else
  printf '%s' "$ns_json" > "$NACOS_DIR/_index-$DATE.json"
  curl -fsS "${NACOS_BASE}/v1/console/namespaces" > "$NACOS_DIR/_namespaces.json" 2>/dev/null || true

  # tr -d '\r' 不是多余的：Windows 上 Python 的 stdout 会把 \n 翻成 \r\n，
  # 变量里每行尾部带 CR，拼进 URL 就是 curl: (3) URL rejected: Malformed input。
  pairs="$(printf '%s' "$ns_json" | python -c "import sys,json;d=json.load(sys.stdin);print('\n'.join(i['group']+'/'+i['dataId'] for i in d.get('pageItems',[])))" 2>/dev/null | tr -d '\r')"

  if [[ -z "$pairs" ]]; then
    # Nacos 里没有（或解析失败）就退回仓库里的源文件：至少有东西可恢复
    warn "线上配置列表为空或解析失败，改存 deploy/nacos 源文件"
    while IFS= read -r f; do
      grp="$(basename "$(dirname "$f")")"; mkdir -p "$NACOS_DIR/$grp"; cp -f "$f" "$NACOS_DIR/$grp/"
    done < <(find deploy/nacos -mindepth 2 -name '*.yaml')
    ok "源文件 $(find "$NACOS_DIR" -mindepth 2 -name '*.yaml' | wc -l | tr -d ' ') 份"
  else
    n=0
    while IFS= read -r pair; do
      [[ -z "$pair" ]] && continue
      grp="${pair%%/*}"; did="${pair#*/}"
      mkdir -p "$NACOS_DIR/$grp"
      if curl -fsS "${NACOS_BASE}/v1/cs/configs?dataId=${did}&group=${grp}&tenant=${NACOS_NAMESPACE}" \
           -o "$NACOS_DIR/$grp/$did" 2>/dev/null && [[ -s "$NACOS_DIR/$grp/$did" ]]; then
        n=$((n + 1))
      else
        bad "取配置失败：$grp/$did"
      fi
    done <<< "$pairs"
    ok "线上配置 ${n} 份（namespace ${NACOS_NAMESPACE}）"
  fi
fi

# ---------------------------------------------------------------- 4. 过期清理
step "4. 过期清理（保留 ${KEEP_DAYS} 天）"
cutoff="$(date -d "${KEEP_DAYS} days ago" +%Y%m%d 2>/dev/null || echo "")"
if [[ -z "$cutoff" ]]; then
  warn "date -d 不可用，跳过清理"
else
  removed=0
  for dir in "$BACKUP_ROOT"/db/*/; do
    [[ -d "$dir" ]] || continue
    name="$(basename "$dir")"
    # 只认 yyyyMMdd 形状的目录，别的一律不碰（防手滑把别的目录删了）
    [[ "$name" =~ ^[0-9]{8}$ ]] || { warn "跳过非日期目录：$name"; continue; }
    if [[ "$name" < "$cutoff" ]]; then
      rm -rf -- "$dir" && removed=$((removed + 1)) && info "删除 $name（早于 $cutoff）"
    fi
  done
  [[ "$removed" -eq 0 ]] && ok "没有超过 ${KEEP_DAYS} 天的目录（最早保留 $cutoff）"
  [[ "$removed" -gt 0 ]] && ok "清理 $removed 个过期目录，当天 ${DATE} 保留"
  [[ -d "$DB_DIR" ]] || bad "当天的目录被误删了：$DB_DIR"
fi

# ---------------------------------------------------------------- 汇总
step "汇总"
printf '  db/%s      %s\n' "$DATE" "$(human "$DB_DIR")"
printf '  rustfs     %s\n' "$(human "$MC_DIR")"
printf '  nacos      %s\n' "$(human "$NACOS_DIR")"
printf '  合计       %s\n' "$(human "$BACKUP_ROOT")"
printf '  日志       %s\n' "$LOG_DIR/backup-$DATE.log"

if [[ $FAIL -gt 0 ]]; then
  printf '\n\033[31m备份有 %d 项失败，别当成功。\033[0m\n' "$FAIL"
  exit 1
fi
printf '\n\033[32m备份完成 %s\033[0m\n' "$(date '+%F %T')"
exit 0
