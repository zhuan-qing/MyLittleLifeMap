#!/usr/bin/env bash
#
# P7-T03 · 恢复演练（restore-drill）
#
# 没验证过的备份等于没有备份。这个脚本把备份真的恢复一遍，并且比对到行级别。
#
# 做法：在同一个 PG 实例里建两个临时库（place_db_restore / media_db_restore），
# 把 dump 灌进去，逐表比行数、比最新 visited_on，再从备份目录里随机抽一张原图验证能打开。
# 演练结束默认删掉临时库；--keep 留着方便手工翻。
#
# 为什么临时库建在同一个实例里而不是"另起一个 PG"：
#   本地只有一个 PG 实例，另起容器要动 compose（演练不该改生产编排）。
#   同一实例里换库名足够了 —— 恢复动作、SQL 兼容性、字符集全都真跑一遍，
#   唯一没覆盖到的是"实例整体重建"，那属于换机流程（README §9）。
#
# 用法：
#   bash scripts/restore-drill.sh                 # 用最新一期备份
#   bash scripts/restore-drill.sh --date 20261116 # 指定某一天
#   bash scripts/restore-drill.sh --keep          # 保留临时库
#
# 退出码：0 全部通过；1 有断言失败（备份不可用）。
#
# 注意：这个脚本不碰 place_db / media_db 本体，只 DROP/CREATE 名字带 _restore 的库。

set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO"

export NO_PROXY="127.0.0.1,localhost,${NO_PROXY:-}"
export no_proxy="$NO_PROXY"

[[ -f .env ]] || { echo "[FAIL] 缺少 .env" >&2; exit 1; }
# shellcheck disable=SC1091
set -a; source .env; set +a

BACKUP_ROOT="${LIFEMAP_BACKUP_DIR:-D:/lifemap-backup}"
MC_DIR="$BACKUP_ROOT/rustfs"
POSTGRES_USER="${POSTGRES_USER:-lifemap}"
DRILL_DATE=""
KEEP=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --date) DRILL_DATE="${2:-}"; shift 2 ;;
    --from) BACKUP_ROOT="${2:-}"; MC_DIR="$BACKUP_ROOT/rustfs"; shift 2 ;;
    --keep) KEEP=1; shift ;;
    -h|--help) sed -n '2,29p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "未知参数：$1（可用 --date / --from / --keep）" >&2; exit 2 ;;
  esac
done

PASS=0
FAIL=0
ok()   { PASS=$((PASS + 1)); printf '  \033[32m[PASS]\033[0m %s\n' "$*"; }
bad()  { FAIL=$((FAIL + 1)); printf '  \033[31m[FAIL]\033[0m %s\n' "$*"; }
warn() { printf '  \033[33m[WARN]\033[0m %s\n' "$*"; }
info() { printf '  \033[36m[ .. ]\033[0m %s\n' "$*"; }
step() { printf '\n\033[1m%s\033[0m\n' "$*"; }

sql()  { docker compose --env-file .env exec -T postgres psql -U "$POSTGRES_USER" -d "$1" -tAc "$2" 2>/dev/null | tr -d '\r'; }
sqlq() { sql "$1" "$2" | tr -d ' '; }

# ---------------------------------------------------------------- 0. 定位备份
step "0. 定位备份"
if [[ -z "$DRILL_DATE" ]]; then
  DRILL_DATE="$(ls -1 "$BACKUP_ROOT/db" 2>/dev/null | grep -E '^[0-9]{8}$' | sort | tail -1)"
  [[ -n "$DRILL_DATE" ]] || { bad "在 $BACKUP_ROOT/db 下找不到任何 yyyyMMdd 备份目录（先跑 scripts/backup.sh）"; exit 1; }
  info "未指定日期，用最新一期：$DRILL_DATE"
fi

DB_DIR="$BACKUP_ROOT/db/$DRILL_DATE"
[[ -d "$DB_DIR" ]] || { bad "备份目录不存在：$DB_DIR"; exit 1; }
ok "备份目录 $DB_DIR（$(du -sh "$DB_DIR" 2>/dev/null | awk '{print $1}')）"

for db in place_db media_db; do
  f="$DB_DIR/$db.sql.gz"
  if [[ ! -f "$f" ]]; then bad "缺少 $db 的 dump"; continue; fi
  if gzip -t "$f" 2>/dev/null; then ok "$db.sql.gz 完整（$(du -h "$f" | awk '{print $1}')）"; else bad "$db.sql.gz 校验失败（文件坏了）"; fi
done

docker compose --env-file .env ps --services --status running 2>/dev/null | grep -qx postgres \
  || { bad "postgres 没跑"; exit 1; }

[[ $FAIL -eq 0 ]] || { printf '\n\033[31m备份本身不完整，演练中止。\033[0m\n'; exit 1; }

# ---------------------------------------------------------------- 1. 建临时库
step "1. 建临时库"
for db in place_db media_db; do
  sql postgres "DROP DATABASE IF EXISTS ${db}_restore" >/dev/null 2>&1
  if [[ "$(sqlq postgres "SELECT 1 FROM pg_database WHERE datname='${db}_restore'")" == "1" ]]; then
    bad "旧库 ${db}_restore 删不掉（是不是有连接没断）"
    continue
  fi
  sql postgres "CREATE DATABASE ${db}_restore" >/dev/null 2>&1
  [[ "$(sqlq postgres "SELECT 1 FROM pg_database WHERE datname='${db}_restore'")" == "1" ]] \
    && ok "${db}_restore 已创建" || bad "${db}_restore 建库失败"
done

# ---------------------------------------------------------------- 2. 恢复
step "2. 灌数据（gunzip | psql）"
for db in place_db media_db; do
  f="$DB_DIR/$db.sql.gz"
  # 不落临时文件：mktemp 的产物在 %TEMP% 下带盘符，本机的 safe-delete 会拦 rm，
  # 于是每次演练都刷两行 safe-delete 报错（无害但看着像失败）。直接把输出收进变量。
  if out="$(gunzip -c "$f" | docker compose --env-file .env exec -T postgres \
       psql -U "$POSTGRES_USER" -d "${db}_restore" -v ON_ERROR_STOP=1 -q 2>&1)"; then
    ok "$db 恢复完成"
  else
    bad "$db 恢复报错：$(printf '%s' "$out" | tail -3 | tr '\n' ' ')"
  fi
done

# ---------------------------------------------------------------- 3. 比对
step "3. 比对源库与恢复库"

diff_count() {  # db_restore 表 SQL-条件 标签
  local db="$1" table="$2" where="$3" label="$4"
  local live restored
  live="$(sqlq "$db" "SELECT count(*) FROM ${table} ${where}")"
  restored="$(sqlq "${db}_restore" "SELECT count(*) FROM ${table} ${where}")"
  if [[ "$live" == "$restored" ]]; then
    ok "${label}：${restored} 行（一致）"
  elif [[ -n "$restored" && "$restored" -gt "${live:-0}" ]]; then
    bad "${label}：恢复库 ${restored} > 源库 ${live}（两边不是同一份数据）"
  else
    warn "${label}：恢复库 ${restored} < 源库 ${live}（备份之后源库有新增，属预期）"
  fi
}

# 表清单必须一模一样：少一张表说明 dump 不完整
cmp_tables() {
  local db="$1"
  local q="SELECT table_name FROM information_schema.tables WHERE table_schema='public' ORDER BY 1"
  local live restored
  live="$(sqlq "$db" "$q" | tr '\n' ' ')"
  restored="$(sqlq "${db}_restore" "$q" | tr '\n' ' ')"
  if [[ "$live" == "$restored" ]]; then
    ok "$db 表清单一致（${live// /}）"
  else
    bad "$db 表清单不一致：源库 [${live}] ≠ 恢复库 [${restored}]"
  fi
}

cmp_tables place_db
cmp_tables media_db

diff_count place_db place "" "place 全部（含软删）"
diff_count place_db place "WHERE deleted_at IS NULL" "place 有效记录"
diff_count place_db place_event "" "place_event 全部"
diff_count media_db photo "" "photo 全部"
diff_count media_db photo "WHERE deleted_at IS NULL" "photo 有效记录"

# 最新到访日：比行数更能证明"内容"而不是"数量"对上了
live_last="$(sqlq place_db "SELECT coalesce(max(visited_on)::text,'-') FROM place")"
restored_last="$(sqlq place_db_restore "SELECT coalesce(max(visited_on)::text,'-') FROM place")"
if [[ "$live_last" == "$restored_last" ]]; then
  ok "最新 visited_on 一致（${restored_last}）"
else
  warn "最新 visited_on 不一致：源库 ${live_last} / 恢复库 ${restored_last}（备份后新增过记录则可接受）"
fi

# ---------------------------------------------------------------- 4. 抽一张原图
step "4. 抽一张原图"
if [[ ! -d "$MC_DIR" ]]; then
  warn "备份里没有对象存储镜像（$MC_DIR），图片这一项跳过"
else
  pick="$(find "$MC_DIR" -type f 2>/dev/null | awk '{a[NR]=$0} END{if (NR>0) {srand(); print a[int(rand()*NR)+1]}}')"
  if [[ -z "$pick" ]]; then
    warn "镜像目录是空的（桶里本来就没有对象），图片这一项跳过"
  else
    size="$(wc -c < "$pick" | tr -d ' ')"
    magic="$(head -c 12 "$pick" | od -An -tx1 | tr -d ' \n')"
    type=""
    case "$magic" in
      89504e470d0a1a0a*)                     type="PNG" ;;
      ffd8ff*)                               type="JPEG" ;;
      47494638*)                             type="GIF" ;;
      52494646*57454250*)                    type="WEBP" ;;
      *)                                     type="未知" ;;
    esac
    info "抽到 ${pick#"$MC_DIR"/}（${size} 字节）"
    if [[ "$size" -gt 0 ]]; then ok "文件不是 0 字节"; else bad "文件是 0 字节"; fi
    if [[ "$type" != "未知" ]]; then ok "文件头是有效图片（${type}）"; else bad "文件头不是图片（magic=${magic}）"; fi
    # 再验一次大小一致：宿主镜像大小应等于桶内对象大小
    obj="${pick#"$MC_DIR"/}"
    remote="$(MSYS_NO_PATHCONV=1 docker compose --env-file .env exec -T s3cli \
             mc stat --json "local/lifemap/$obj" 2>/dev/null | tr -d '\r' \
             | python -c "import sys,json;print(json.load(sys.stdin).get('size',''))" 2>/dev/null)"
    if [[ -n "$remote" ]]; then
      if [[ "$remote" == "$size" ]]; then ok "镜像大小与桶内对象一致（${size} 字节）"; else bad "镜像 ${size} ≠ 桶内 ${remote}"; fi
    else
      warn "桶里查不到该对象（源对象已删，属备份保留历史的情况）"
    fi
  fi
fi

# ---------------------------------------------------------------- 5. 收尾
step "5. 收尾"
if [[ $KEEP -eq 1 ]]; then
  info "按要求保留临时库：place_db_restore / media_db_restore"
else
  for db in place_db media_db; do
    sql postgres "DROP DATABASE IF EXISTS ${db}_restore" >/dev/null 2>&1
    if [[ "$(sqlq postgres "SELECT 1 FROM pg_database WHERE datname='${db}_restore'")" == "1" ]]; then
      bad "${db}_restore 删不掉"
    else
      ok "${db}_restore 已删除"
    fi
  done
fi

printf '\n\033[1m演练结果：%d 通过 / %d 失败\033[0m（备份 %s）\n' "$PASS" "$FAIL" "$DRILL_DATE"
if [[ $FAIL -gt 0 ]]; then
  printf '\033[31m这份备份不能用来恢复。\033[0m\n'
  exit 1
fi
printf '\033[32m这份备份可以恢复。\033[0m\n'
exit 0
