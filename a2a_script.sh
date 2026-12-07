#!/bin/bash
# A2A smoke test: interrupt -> resume -> complete
#
# Flow: intake -> clarify (INPUT_REQUIRED) -> answer -> screen -> schedule (COMPLETED)
# Note: Josh has no cats, so Prancer passes screening — no manager approval needed.
set -e
URL=${URL:-http://localhost:8080/}

send() {
  http --check-status --ignore-stdin --timeout 300 \
    POST "$URL" \
    A2A-Version:1.0 \
    Content-Type:application/json \
    --raw="$1"
}

echo "=== 1. initial application (expect INPUT_REQUIRED)"
R1=$(send '{"jsonrpc":"2.0","id":"1","method":"SendMessage","params":{"message":{"role":"ROLE_USER","messageId":"m1","parts":[{"text":"hi, my name is josh and id like to adopt prancer"}]}}}')
echo "$R1" | jq .

if echo "$R1" | jq -e '.error' > /dev/null 2>&1; then
  echo "FAIL: A2A error in response"
  exit 1
fi

TASK_ID=$(echo "$R1" | jq -r '.result.task.id // empty')
CTX_ID=$(echo "$R1" | jq -r '.result.task.contextId // empty')
STATE1=$(echo "$R1" | jq -r '.result.task.status.state // empty')
echo "taskId=$TASK_ID contextId=$CTX_ID"
echo "STATE1=$STATE1"

if [ -z "$TASK_ID" ]; then
  echo "FAIL: could not extract task ID from response"
  exit 1
fi
[ "$STATE1" = "TASK_STATE_INPUT_REQUIRED" ] || { echo "FAIL: expected TASK_STATE_INPUT_REQUIRED, got $STATE1"; exit 1; }

# Josh has no cats, so after answering "no cats" the agent should screen,
# find no issues, and schedule the pickup — straight to COMPLETED.
echo "=== 2. answer the clarifying question (expect COMPLETED)"
R2=$(send "{\"jsonrpc\":\"2.0\",\"id\":\"2\",\"method\":\"SendMessage\",\"params\":{\"message\":{\"role\":\"ROLE_USER\",\"messageId\":\"m2\",\"taskId\":\"$TASK_ID\",\"contextId\":\"$CTX_ID\",\"parts\":[{\"text\":\"no cats\"}]}}}")
echo "$R2" | jq .
STATE2=$(echo "$R2" | jq -r '.result.task.status.state // empty')
echo "STATE2=$STATE2"

if [ "$STATE2" = "TASK_STATE_INPUT_REQUIRED" ]; then
  echo "=== 3. manager approval (expect COMPLETED)"
  R3=$(send "{\"jsonrpc\":\"2.0\",\"id\":\"3\",\"method\":\"SendMessage\",\"params\":{\"message\":{\"role\":\"ROLE_USER\",\"messageId\":\"m3\",\"taskId\":\"$TASK_ID\",\"contextId\":\"$CTX_ID\",\"parts\":[{\"text\":\"yah. josh is approved. good lad.\"}]}}}")
  echo "$R3" | jq .
  STATE3=$(echo "$R3" | jq -r '.result.task.status.state // empty')
  echo "STATE3=$STATE3"
fi

echo "=== 4. GetTask"
R4=$(send "{\"jsonrpc\":\"2.0\",\"id\":\"4\",\"method\":\"GetTask\",\"params\":{\"id\":\"$TASK_ID\"}}")
echo "$R4" | jq .
STATE4=$(echo "$R4" | jq -r '.result.status.state // empty')
DOG_ID=$(echo "$R4" | jq -r '.result.artifacts[0].parts[0].data.dogId // empty | floor')
WHEN=$(echo "$R4" | jq -r '.result.artifacts[0].parts[0].data.when // empty')
[ "$STATE4" = "TASK_STATE_COMPLETED" ] || { echo "FAIL: expected TASK_STATE_COMPLETED, got $STATE4"; exit 1; }
[ "$DOG_ID" = "45" ] || { echo "FAIL: expected dogId 45 (prancer), got $DOG_ID"; exit 1; }
[ -n "$WHEN" ] || { echo "FAIL: expected a pickup time"; exit 1; }
# the scheduler always books in the future; a past date means the model made it up
[[ "$WHEN" > "$(date -u +%Y-%m-%dT%H:%M:%S)" ]] || { echo "FAIL: pickup time $WHEN is in the past - the scheduler tool was not really called"; exit 1; }
echo "PASS: prancer (dog $DOG_ID) is scheduled for pickup at $WHEN"