#!/usr/bin/env bash
# Rehearse 数据库文件/migrations/001-dict-data-deleted-tag.sql on the exact legacy
# schema, inside the isolated docker-compose.dev.yml MySQL (CI smoke / local dev).
#
# Usage: bash scripts/runtime/verify-dict-data-migration.sh   (no arguments)
#
# Contract (see the deployment guide, "dictionary migration 001"):
#   - Talks only to the `mysql` service of docker-compose.dev.yml via
#     `docker compose exec -T`, as root using that container's own
#     MYSQL_ROOT_PASSWORD exported as MYSQL_PWD inside the container (never
#     printed or passed as an argument). There is deliberately no host, port,
#     user or schema option: production databases are out of scope.
#   - Works only in uniquely named temporary schemas it creates itself
#     (CREATE DATABASE without IF NOT EXISTS) and drops only those on exit.
#   - Legacy source is byte-exact `git show LEGACY_COMMIT:数据库文件/basic_framework.sql`
#     (needs full history, e.g. actions/checkout with fetch-depth: 0).
#   - Migration and fresh baseline must be unmodified relative to the verified HEAD.
#   - Raw SQL, row values and MySQL output/errors stay in a private temporary
#     directory removed on exit; stdout carries only fixed proof lines.
set -euo pipefail
umask 077

readonly LEGACY_COMMIT=e5c7e24f0f0302ca1d948e86b49ca5c28ad0b12b
readonly BASELINE=数据库文件/basic_framework.sql
readonly MIGRATION=数据库文件/migrations/001-dict-data-deleted-tag.sql
readonly SCHEMA_RE='^xkj_mig001_tmp_[0-9a-f]{16}$'
readonly SELECT_RE='^QUOTE\(`[a-z_]+`\)(,QUOTE\(`[a-z_]+`\))*$'
readonly REJECT_MSG='mig001: duplicate active dict_type/value rows; no changes made'
readonly OK_MSG='mig001: system_dict_data deleted_tag migration OK'
# Synthetic dictionary rows (type absent from the baseline; ids far above it).
readonly T=xkj_mig001_verify

step=init
work=""
created=()

say() { printf 'dict_migration %s\n' "$1"; }
fail() { exit 1; }

on_exit() {
  local rc=$? s drop=ok
  trap - EXIT
  set +e
  # Drop only schemas this run confirmed it created (CREATE DATABASE succeeded).
  for s in ${created[@]+"${created[@]}"}; do
    [[ $s =~ $SCHEMA_RE ]] && q - "DROP DATABASE \`$s\`" >/dev/null || drop=failed
  done
  (( ${#created[@]} == 0 )) || say "cleanup=$drop"
  if [[ $drop != ok ]]; then
    (( rc != 0 )) || step=cleanup
    rc=1
  fi
  [[ -z $work ]] || rm -rf -- "$work"
  if (( rc == 0 )); then say "result=pass"; else say "result=fail step=$step"; fi
  exit "$rc"
}
trap on_exit EXIT

(( $# == 0 )) || { step=usage; fail; }
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd) || { step=repository; fail; }
work=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/dict-mig-verify.XXXXXX") || { step=workdir; fail; }
errf=$work/mysql.err
compose=(docker compose -f "$root/docker-compose.dev.yml" --env-file "$root/.env.dev")

# run_sql <schema|-> : SQL on stdin, rows on stdout, MySQL diagnostics to the private $errf.
run_sql() {
  local dbarg=()
  [[ $1 == - ]] || dbarg=("--database=$1")
  "${compose[@]}" exec -T mysql sh -c \
    'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot --batch --skip-column-names --default-character-set=utf8mb4 "$@"' \
    sh ${dbarg[@]+"${dbarg[@]}"} 2>>"$errf"
}
q() { printf '%s\n' "$2" | run_sql "$1"; }
# expect <schema|-> <expected> <sql>
expect() { local got; got=$(q "$1" "$3") || fail; [[ $got == "$2" ]] || fail; }
# migrate <schema> <private output file> : run the migration exactly as documented (stdin, no --force).
migrate() {
  "${compose[@]}" exec -T mysql sh -c \
    'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot --default-character-set=utf8mb4 "$1"' \
    sh "--database=$1" <"$root/$MIGRATION" >"$2" 2>&1
}
# Refuse SQL that could leave the target schema or touch accounts.
guard_sql() {
  LC_ALL=C awk '{ u = toupper($0) }
    u ~ /(^|;)[[:space:]]*USE([^A-Z0-9_]|$)/ ||
    u ~ /(CREATE|DROP|ALTER)[[:space:]]+(DATABASE|SCHEMA)([^A-Z0-9_]|$)/ ||
    u ~ /(^|;)[[:space:]]*(GRANT|REVOKE|CREATE[[:space:]]+USER|ALTER[[:space:]]+USER|SET[[:space:]]+PASSWORD)([^A-Z0-9_]|$)/ { bad = 1 }
    END { exit bad ? 3 : 0 }' "$1"
}
create_schema() {
  local name
  name="xkj_mig001_tmp_$(od -An -N8 -tx1 /dev/urandom | tr -d ' \n')"
  [[ $name =~ $SCHEMA_RE ]] || fail
  expect - 0 "SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = '$name'"
  q - "CREATE DATABASE \`$name\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci" >/dev/null || fail
  created+=("$name")
  schema=$name
}
# select_list <schema> <all|legacy> : QUOTE() of every column (legacy = without deleted_tag).
select_list() {
  local f="" out
  [[ $2 == all ]] || f="AND COLUMN_NAME <> 'deleted_tag'"
  out=$(q "$1" "SET SESSION group_concat_max_len = 65536;
SELECT GROUP_CONCAT(CONCAT('QUOTE(\`', COLUMN_NAME, '\`)') ORDER BY ORDINAL_POSITION SEPARATOR ',')
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'system_dict_data' $f") || return 1
  [[ $out =~ $SELECT_RE ]] || return 1
  printf '%s' "$out"
}
rows() { q "$1" "SELECT $2 FROM system_dict_data ORDER BY id" >"$3" || fail; }
ddl() { q "$1" "SHOW CREATE TABLE system_dict_data" >"$2" || fail; }
# meta <schema> <all|legacy> <file> : column and index definitions (legacy = without the new objects).
meta() {
  local cf="" xf=""
  if [[ $2 == legacy ]]; then cf="AND COLUMN_NAME <> 'deleted_tag'"; xf="AND INDEX_NAME <> 'uk_dict_type_value'"; fi
  q "$1" "SELECT 'col', COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, IFNULL(COLUMN_DEFAULT, '<null>'), EXTRA,
       IFNULL(CHARACTER_SET_NAME, '-'), IFNULL(COLLATION_NAME, '-')
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'system_dict_data' $cf ORDER BY ORDINAL_POSITION;
SELECT 'idx', INDEX_NAME, SEQ_IN_INDEX, COLUMN_NAME, NON_UNIQUE, INDEX_TYPE, IFNULL(SUB_PART, '-'),
       IFNULL(COLLATION, '-'), IS_VISIBLE, IFNULL(EXPRESSION, '-')
  FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'system_dict_data' $xf ORDER BY INDEX_NAME, SEQ_IN_INDEX" >"$3" || fail
}
same() { cmp -s -- "$1" "$2" || fail; }
# Read-only operator preflight: number of duplicate ACTIVE (dict_type, value) groups.
readonly DUP_GROUPS="SELECT COUNT(*) FROM (SELECT dict_type, \`value\` FROM system_dict_data
 WHERE deleted = b'0' GROUP BY dict_type, \`value\` HAVING COUNT(*) > 1) d"
readonly SHAPE="SELECT CONCAT_WS(' ',
 (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
     AND TABLE_NAME = 'system_dict_data' AND COLUMN_NAME = 'deleted_tag'),
 (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE()
     AND TABLE_NAME = 'system_dict_data' AND INDEX_NAME = 'uk_dict_type_value'),
 (SELECT COUNT(*) FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA = DATABASE()
     AND ROUTINE_NAME = 'xkj_mig001_dict_data_deleted_tag'))"

# --- 1. Verified source ----------------------------------------------------------
step=head
head=$(git -C "$root" rev-parse --verify 'HEAD^{commit}' 2>/dev/null) || fail
[[ $head =~ ^[0-9a-f]{40}([0-9a-f]{24})?$ ]] || fail
if [[ -n ${EXPECTED_SHA:-} ]]; then
  [[ $head == "$(git -C "$root" rev-parse --verify "$EXPECTED_SHA^{commit}" 2>/dev/null)" ]] || fail
fi
git -C "$root" diff --quiet HEAD -- "$BASELINE" "$MIGRATION" 2>/dev/null || fail
say "head_sha=$head"

step=legacy_source
git -C "$root" cat-file -e "$LEGACY_COMMIT^{commit}" 2>/dev/null || fail
git -C "$root" show "$LEGACY_COMMIT:$BASELINE" >"$work/legacy.sql" 2>>"$errf" || fail
[[ -s $work/legacy.sql ]] || fail
guard_sql "$work/legacy.sql" || fail
guard_sql "$root/$BASELINE" || fail
say "legacy_commit=$LEGACY_COMMIT"

step=compose_mysql
[[ -f $root/.env.dev ]] || fail
expect - 1 "SELECT 1"

# --- 2. Exact legacy schema in a temporary schema ----------------------------------
step=legacy_load
create_schema; db=$schema
run_sql "$db" <"$work/legacy.sql" >/dev/null || fail
expect "$db" "0 0 0" "$SHAPE"
expect "$db" 0 "SELECT COUNT(*) FROM system_dict_data WHERE dict_type = '$T' OR id BETWEEN 990000 AND 990099"
expect "$db" 1 "SELECT COUNT(*) > 0 FROM system_dict_data"
say "legacy_schema=loaded_without_deleted_tag"

# Multiple tombstones (two sharing the active key) plus one synthetic active conflict.
step=synthetic_rows
q "$db" "INSERT INTO system_dict_data (id, label, \`value\`, dict_type, status, create_time, update_time, deleted) VALUES
 (990001, 'syn-active',  'a', '$T', 0, '2001-02-03 04:05:06', '2001-02-03 04:05:06', b'0'),
 (990002, 'syn-tomb-1',  'a', '$T', 0, '2001-02-03 04:05:07', '2001-02-03 04:05:07', b'1'),
 (990003, 'syn-tomb-2',  'a', '$T', 0, '2001-02-03 04:05:08', '2001-02-03 04:05:08', b'1'),
 (990004, 'syn-tomb-3',  'b', '$T', 0, '2001-02-03 04:05:09', '2001-02-03 04:05:09', b'1'),
 (990009, 'syn-conflict','a', '$T', 0, '2001-02-03 04:05:10', '2001-02-03 04:05:10', b'0')" >/dev/null || fail

# --- 3. Preflight + rejection without target-table change --------------------------
step=duplicate_preflight
expect "$db" 1 "$DUP_GROUPS"
say "duplicate_preflight=detected"

step=duplicate_rejection
cols_legacy=$(select_list "$db" legacy) || fail
rows "$db" "$cols_legacy" "$work/r0"; ddl "$db" "$work/d0"
if migrate "$db" "$work/mig-reject.out"; then fail; fi
grep -qF -- "$REJECT_MSG" "$work/mig-reject.out" || fail
rows "$db" "$cols_legacy" "$work/r1"; ddl "$db" "$work/d1"
same "$work/r0" "$work/r1"; same "$work/d0" "$work/d1"
# Helper procedure left behind proves the client stopped at the first error.
expect "$db" "0 0 1" "$SHAPE"
say "duplicate_migration=rejected_target_unchanged"
say "client_stop=first_error"

step=remove_conflict
expect "$db" 1 "DELETE FROM system_dict_data WHERE id = 990009 AND dict_type = '$T' AND \`value\` = 'a' AND deleted = b'0';
SELECT ROW_COUNT()"
expect "$db" 0 "$DUP_GROUPS"
say "synthetic_conflict=removed_only"

# --- 4. Migration on legacy: rows/fields unchanged apart from the new tag -----------
step=migration_apply
rows "$db" "$cols_legacy" "$work/r2"; meta "$db" legacy "$work/m2"
migrate "$db" "$work/mig-apply.out" || fail
grep -qF -- "$OK_MSG" "$work/mig-apply.out" || fail
expect "$db" "1 3 0" "$SHAPE"
say "migration=applied"

step=legacy_rows_fields
rows "$db" "$cols_legacy" "$work/r3"; meta "$db" legacy "$work/m3"
same "$work/r2" "$work/r3"; same "$work/m2" "$work/m3"
say "legacy_rows_fields=unchanged_including_update_time"

step=tombstone_tags
expect "$db" "0 0 3" "SELECT CONCAT_WS(' ',
 (SELECT COUNT(*) FROM system_dict_data WHERE deleted = b'0' AND deleted_tag <> 0),
 (SELECT COUNT(*) FROM system_dict_data WHERE deleted = b'1' AND deleted_tag <> id),
 (SELECT COUNT(*) FROM system_dict_data WHERE dict_type = '$T' AND deleted = b'1' AND deleted_tag = id))"
say "tombstones=tagged_with_own_id"

# --- 5. Runtime semantics: active uniqueness, soft delete then reuse ---------------
step=active_uniqueness
errf=$work/dup.err
if q "$db" "INSERT INTO system_dict_data (id, label, \`value\`, dict_type, status, deleted)
 VALUES (990010, 'syn-dup', 'a', '$T', 0, b'0')" >/dev/null; then fail; fi
errf=$work/mysql.err
grep -qE -- '^ERROR 1062' "$work/dup.err" || fail
expect "$db" 1 "SELECT COUNT(*) FROM system_dict_data WHERE dict_type = '$T' AND \`value\` = 'a' AND deleted = b'0'"
say "active_uniqueness=enforced"

step=soft_delete_reuse
prev=990001
for next in 990011 990012; do
  expect "$db" 1 "UPDATE system_dict_data SET deleted = b'1', deleted_tag = id WHERE id = $prev AND deleted = b'0';
SELECT ROW_COUNT()"
  expect "$db" 1 "INSERT INTO system_dict_data (id, label, \`value\`, dict_type, status, deleted)
 VALUES ($next, 'syn-reuse', 'a', '$T', 0, b'0');
SELECT ROW_COUNT()"
  prev=$next
done
expect "$db" "1 4" "SELECT CONCAT_WS(' ',
 (SELECT COUNT(*) FROM system_dict_data WHERE dict_type = '$T' AND \`value\` = 'a' AND deleted = b'0' AND deleted_tag = 0),
 (SELECT COUNT(*) FROM system_dict_data WHERE dict_type = '$T' AND \`value\` = 'a' AND deleted = b'1' AND deleted_tag = id))"
say "soft_delete_reuse=ok"

# --- 6. Re-run is a no-op ----------------------------------------------------------
step=migration_rerun
cols_all=$(select_list "$db" all) || fail
rows "$db" "$cols_all" "$work/r4"; ddl "$db" "$work/d4"
migrate "$db" "$work/mig-rerun.out" || fail
grep -qF -- "$OK_MSG" "$work/mig-rerun.out" || fail
rows "$db" "$cols_all" "$work/r5"; ddl "$db" "$work/d5"
same "$work/r4" "$work/r5"; same "$work/d4" "$work/d5"
expect "$db" "1 3 0" "$SHAPE"
say "rerun=idempotent"

# --- 7. Fresh baseline: migration is a no-op and shapes match ----------------------
step=fresh_schema
create_schema; fresh=$schema
run_sql "$fresh" <"$root/$BASELINE" >/dev/null || fail
expect "$fresh" "1 3 0" "$SHAPE"
fcols=$(select_list "$fresh" all) || fail
rows "$fresh" "$fcols" "$work/f0"; ddl "$fresh" "$work/fd0"
migrate "$fresh" "$work/mig-fresh.out" || fail
grep -qF -- "$OK_MSG" "$work/mig-fresh.out" || fail
rows "$fresh" "$fcols" "$work/f1"; ddl "$fresh" "$work/fd1"
same "$work/f0" "$work/f1"; same "$work/fd0" "$work/fd1"
meta "$db" all "$work/ma"; meta "$fresh" all "$work/mf"
same "$work/ma" "$work/mf"
say "fresh_schema=compatible"

step=cleanup
