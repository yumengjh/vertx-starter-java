#!/usr/bin/env bash
# 冒烟测试：对一个已经启动的服务请求所有关键接口，检查状态码和响应内容。
# fat jar 和原生二进制都用它验证，CI 里也会执行。原生二进制缺少反射元数据时，通常会在这里暴露出来。
#
# 用法：
#   scripts/smoke-test.sh                          # 默认 http://127.0.0.1:18080
#   scripts/smoke-test.sh http://127.0.0.1:8080
#
# 跨域检查要求允许 http://localhost:5173 这个来源：dev profile 默认允许；prod profile（如容器镜像）
# 需要设置 CORS_ALLOWED_ORIGINS=http://localhost:5173。
# 新增接口（尤其是新的请求体、响应 DTO）后，在这里补一条检查。
set -euo pipefail

BASE="${1:-http://127.0.0.1:18080}"
API="$BASE/api/v1"
BODY="$(mktemp)"
trap 'rm -f "$BODY"' EXIT

passed=0
failed=0

# check <名称> <期望状态码> <期望响应里包含的文本，空字符串表示不检查> <curl 参数...>
check() {
  local name="$1" expected_status="$2" expected_text="$3"
  shift 3
  local status
  status="$(curl -s -o "$BODY" -w '%{http_code}' "$@" || true)"
  if [[ "$status" == "$expected_status" ]] && { [[ -z "$expected_text" ]] || grep -qF -- "$expected_text" "$BODY"; }; then
    passed=$((passed + 1))
    printf '  ok    %s\n' "$name"
  else
    failed=$((failed + 1))
    printf '  FAIL  %s: expected %s containing %s, got %s %s\n' "$name" "$expected_status" "$expected_text" "$status" "$(head -c 300 "$BODY")"
  fi
}

# 等待服务就绪，最多 30 秒（macOS 首次运行新编译的二进制会慢几秒）。
for _ in $(seq 1 60); do
  curl -sf "$BASE/health/live" > /dev/null 2>&1 && break
  sleep 0.5
done

echo "Smoke testing $BASE"

check "liveness"                 200 '"status":"UP"'                 "$BASE/health/live"
check "readiness"                200 '"greeting-repository"'         "$BASE/health/ready"
check "hello"                    200 'Hello, Smoke!'                 "$API/greetings/hello?name=Smoke"

check "create"                   201 '"times":2'                     -X POST "$API/greetings" -H 'Content-Type: application/json' -d '{"name":"smoke","times":2}'
id="$(grep -o '"id":"[^"]*"' "$BODY" | head -1 | cut -d'"' -f4 || true)"

check "list (paginated)"         200 '"totalPages"'                  "$API/greetings?page=1&size=10"
check "get by id"                200 "\"id\":\"$id\""                "$API/greetings/$id"
check "field validation"         400 '"field":"times"'               -X POST "$API/greetings" -H 'Content-Type: application/json' -d '{"name":" ","times":999}'
check "missing field"            400 '"message":"is required"'       -X POST "$API/greetings" -H 'Content-Type: application/json' -d '{"times":1}'
check "wrong field type"         400 '"must be an integer"'          -X POST "$API/greetings" -H 'Content-Type: application/json' -d '{"name":"x","times":"many"}'
check "malformed json"           400 'INVALID_REQUEST_BODY'          -X POST "$API/greetings" -H 'Content-Type: application/json' -d '{bad'
check "invalid page"             400 '"field":"page"'                "$API/greetings?page=0"
check "delete"                   200 '"code":"OK"'                   -X DELETE "$API/greetings/$id"
check "business error"           404 'GREETING_NOT_FOUND'            "$API/greetings/$id"
check "unknown route"            404 '"code":"NOT_FOUND"'            "$API/nope"
check "cors preflight"           204 ''                              -X OPTIONS "$API/greetings" -H 'Origin: http://localhost:5173' -H 'Access-Control-Request-Method: POST'
check "cors rejected"            403 'CORS_REJECTED'                 "$BASE/health/live" -H 'Origin: https://evil.example.com'
# 指标里要能看到上面请求过的路由（按路由模板），以及 JVM 和 event loop 指标。原生二进制缺少元数据时常在这里暴露。
check "metrics: http requests"   200 'route="/api/v1/greetings/:id"' "$BASE/metrics"
check "metrics: event loop"      200 'vertx_eventloop_delay_seconds' "$BASE/metrics"
check "metrics: jvm memory"      200 'jvm_memory_used_bytes'         "$BASE/metrics"

echo "$passed passed, $failed failed"
[[ "$failed" -eq 0 ]]
