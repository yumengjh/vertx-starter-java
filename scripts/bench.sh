#!/usr/bin/env bash
#
# 压测：启动应用（fat jar 或原生二进制），用 oha 依次压几个典型接口。每个场景先满负荷预热（JIT 编译），
# 再以固定速率（RATE）压 DURATION，输出：
#
#   user/req  应用进程处理每个请求消耗的用户态 CPU 时间（µs）：业务、JSON、日志、GC、JIT 都算在这里。
#             不受压测端和网络上限影响，最适合做优化前后对比
#   sys/req   每个请求的内核态 CPU 时间（µs），主要是网络读写的系统调用，受操作系统和传输方式影响
#   gc        这段时间里的 young GC 次数（只对 jar 统计，默认固定堆大小），反映每个请求的内存分配量
#   p50/p99   固定速率下的延迟分位
#
# 设置 MAX=1 时再额外满负荷压一轮，输出最大 req/s（注意压测端本身也有上限，同机压测时尤其明显）。
#
#   ./scripts/bench.sh                                       # 压 build/libs/vertx-starter-java-fat.jar
#   ./scripts/bench.sh build/native/nativeCompile/vertx-starter-java
#   DURATION=30s CONNECTIONS=256 ./scripts/bench.sh
#   SCENARIOS="hello get" ./scripts/bench.sh
#
# 需要 oha（brew install oha / cargo install oha）和 jq。
# 应用以 prod profile 运行（JSON 日志、访问日志开启），日志写到 build/bench/app.log，和生产一样有真实的日志 I/O。
# 压测端和应用在同一台机器上时会互相抢 CPU，结果用于前后对比，不代表单独部署时的极限。
# 固定速率要低于本机能压到的上限（先用 MAX=1 看一下），否则延迟会把排队时间算进去。
#
# 环境变量：
#   PORT            应用端口，默认 18080
#   DURATION        每个场景固定速率压测的时长，默认 15s
#   RATE            固定速率（req/s），默认 20000
#   WARMUP          每个场景正式压测前的满负荷预热时长（JIT 编译），默认 5s
#   MAX             设为 1 时额外满负荷压一轮，输出最大 req/s
#   CONNECTIONS     并发连接数，默认 128
#   CLIENT_THREADS  oha 的线程数，默认 4
#   HTTP_INSTANCES  应用的 HTTP 实例数（event loop 数），默认 4
#   SCENARIOS       要跑的场景，默认 "live hello get list create"
#   JAVA_OPTS       运行 jar 时的 JVM 参数，默认 -Xms1g -Xmx1g（固定堆大小，GC 次数才能横向比较）
#   OUT             结果文件（JSON Lines），默认 build/bench/results.jsonl
#   LABEL           这一轮结果的名字，写进结果文件，默认当前 git 提交
#   APP_LOG         应用的输出写到哪里，默认 build/bench/app.log；可以是命名管道，用来模拟慢速的日志采集
# 其他环境变量（如 LOGGING_ACCESS_LOG=false）会原样传给应用，可以对比不同配置。
set -euo pipefail

cd "$(dirname "$0")/.."

TARGET="${1:-build/libs/vertx-starter-java-fat.jar}"
PORT="${PORT:-18080}"
DURATION="${DURATION:-15s}"
RATE="${RATE:-20000}"
MAX="${MAX:-0}"
WARMUP="${WARMUP:-5s}"
CONNECTIONS="${CONNECTIONS:-128}"
CLIENT_THREADS="${CLIENT_THREADS:-4}"
SCENARIOS="${SCENARIOS:-live hello get list create}"
BENCH_DIR="build/bench"
OUT="${OUT:-$BENCH_DIR/results.jsonl}"
BASE="http://127.0.0.1:$PORT"
API="$BASE/api/v1/greetings"

for tool in oha jq curl; do
  command -v "$tool" >/dev/null || { echo "missing tool: $tool" >&2; exit 1; }
done
[[ -f "$TARGET" ]] || { echo "not found: $TARGET (build it first)" >&2; exit 1; }

mkdir -p "$BENCH_DIR"
LOG="${APP_LOG:-$BENCH_DIR/app.log}"

export APP_PROFILE=prod HTTP_HOST=127.0.0.1 HTTP_PORT="$PORT" HTTP_INSTANCES="${HTTP_INSTANCES:-4}"
if [[ "$TARGET" == *.jar ]]; then
  # shellcheck disable=SC2086
  java ${JAVA_OPTS:--Xms1g -Xmx1g} -jar "$TARGET" >"$LOG" 2>&1 &
else
  "$TARGET" >"$LOG" 2>&1 &
fi
APP_PID=$!
trap 'kill "$APP_PID" 2>/dev/null; wait "$APP_PID" 2>/dev/null || true' EXIT

for _ in $(seq 1 100); do
  curl -fs "$BASE/health/ready" >/dev/null 2>&1 && break
  kill -0 "$APP_PID" 2>/dev/null || { echo "app exited, see $LOG" >&2; exit 1; }
  sleep 0.1
done
curl -fs "$BASE/health/ready" >/dev/null || { echo "app not ready, see $LOG" >&2; exit 1; }

# 准备数据：100 条记录，list 场景取一页 20 条，get 场景按 id 查一条。
for i in $(seq 1 100); do
  curl -fs -X POST -H 'Content-Type: application/json' -d "{\"name\":\"user$i\",\"times\":3}" "$API" >/dev/null
done
ID=$(curl -fs "$API?size=1" | jq -r '.data.items[0].id')

scenario_args() {
  case "$1" in
    live)   echo "$BASE/health/live" ;;
    hello)  echo "$API/hello?name=bench" ;;
    get)    echo "$API/$ID" ;;
    list)   echo "$API?page=2&size=20" ;;
    # create 会不断写入内存，时长不宜过长。
    create) echo "-m POST -T application/json -d {\"name\":\"bench\",\"times\":3} $API" ;;
    *) echo "unknown scenario: $1" >&2; exit 1 ;;
  esac
}

run_oha() {
  local duration=$1; shift
  # oha 读不了某些系统的 resolv.conf 时会打印警告，不影响压本机地址。
  oha --no-tui -z "$duration" -c "$CONNECTIONS" --worker-threads "$CLIENT_THREADS" --output-format json "$@" 2> >(grep -v '^DNS:' >&2)
}

# 进程累计的用户态、内核态 CPU 时间（秒），输出 "user sys"。
# 用户态是应用自己的工作（业务、JSON、日志编码、GC、JIT），内核态主要是网络读写的系统调用。
cpu_times() {
  if [[ -r /proc/$APP_PID/stat ]]; then
    # Linux：/proc/<pid>/stat 第 14、15 列，单位是 clock tick。进程名里可能有空格，从最后一个 ")" 之后开始数。
    local tck; tck=$(getconf CLK_TCK)
    sed 's/.*) //' "/proc/$APP_PID/stat" | awk -v tck="$tck" '{ print $12 / tck, $13 / tck }'
  else
    # macOS：ps 的 utime / time 输出 [[DD-]HH:]MM:SS.ss，time 是用户态 + 内核态。
    ps -o utime=,time= -p "$APP_PID" | awk '
      function sec(t,   d, n, p, i, s) {
        d = 0; if (index(t, "-")) { d = substr(t, 1, index(t, "-") - 1); t = substr(t, index(t, "-") + 1) }
        n = split(t, p, ":"); s = 0; for (i = 1; i <= n; i++) s = s * 60 + p[i]; return s + d * 86400
      }
      { u = sec($1); print u, sec($2) - u }'
  fi
}

# young GC 次数，只有 jar 能统计（jstat 随 JDK 提供）。
young_gcs() {
  if [[ "$TARGET" == *.jar ]] && command -v jstat >/dev/null; then
    jstat -gc "$APP_PID" | awk 'NR == 2 { for (i = 1; i <= NF; i++) if (h[i] == "YGC") print $i } NR == 1 { for (i = 1; i <= NF; i++) h[i] = $i }'
  else
    echo 0
  fi
}

LABEL="${LABEL:-$(git rev-parse --short HEAD 2>/dev/null || echo unknown)}"
printf '\n%-8s %9s %9s %6s %9s %9s %9s %8s %10s\n' scenario "user/req" "sys/req" gc p50 p99 p99.9 success "max req/s"
for s in $SCENARIOS; do
  # shellcheck disable=SC2046
  run_oha "$WARMUP" $(scenario_args "$s") >/dev/null

  read -r user_before sys_before < <(cpu_times); gc_before=$(young_gcs)
  # shellcheck disable=SC2046
  result=$(run_oha "$DURATION" -q "$RATE" $(scenario_args "$s"))
  read -r user_after sys_after < <(cpu_times); gc_after=$(young_gcs)

  max_rps=null
  if [[ "$MAX" == 1 ]]; then
    # shellcheck disable=SC2046
    max_rps=$(run_oha "$DURATION" $(scenario_args "$s") | jq '.summary.requestsPerSec | floor')
  fi

  echo "$result" | jq -c \
    --arg label "$LABEL" --arg s "$s" --arg target "$TARGET" --argjson rate "$RATE" --argjson max "$max_rps" \
    --argjson user "$(awk -v a="$user_before" -v b="$user_after" 'BEGIN { print b - a }')" \
    --argjson sys "$(awk -v a="$sys_before" -v b="$sys_after" 'BEGIN { print b - a }')" \
    --argjson gc "$((gc_after - gc_before))" '
    (.statusCodeDistribution | to_entries | map(.value) | add) as $n | {
      label: $label, target: $target, scenario: $s, rate: $rate,
      requests: $n, userUsPerReq: ($user * 1e6 / $n), sysUsPerReq: ($sys * 1e6 / $n), youngGcs: $gc,
      rps: .summary.requestsPerSec, maxRps: $max,
      p50: .latencyPercentiles.p50, p99: .latencyPercentiles.p99, p999: .latencyPercentiles["p99.9"],
      success: .summary.successRate, status: .statusCodeDistribution
    }' | tee -a "$OUT" | jq -r '
    def ms: . * 1000 | . * 100 | round / 100 | tostring + "ms";
    def us: . * 10 | round / 10 | tostring + "µs";
    [ .scenario, (.userUsPerReq | us), (.sysUsPerReq | us), .youngGcs,
      (.p50 | ms), (.p99 | ms), (.p999 | ms), (.success * 1000 | round / 10 | tostring + "%"),
      (.maxRps // "-") ] | map(tostring) | join(" ")' |
    awk '{ printf "%-8s %9s %9s %6s %9s %9s %9s %8s %10s\n", $1, $2, $3, $4, $5, $6, $7, $8, $9 }'
done

RSS_KB=$(ps -o rss= -p "$APP_PID" | tr -d ' ')
echo
LOG_INFO="$LOG"
[[ -f "$LOG" ]] && LOG_INFO="$LOG ($(wc -l <"$LOG" | tr -d ' ') lines)"
echo "rate: $RATE req/s x $DURATION   RSS: $((RSS_KB / 1024)) MB   log: $LOG_INFO   results: $OUT"
