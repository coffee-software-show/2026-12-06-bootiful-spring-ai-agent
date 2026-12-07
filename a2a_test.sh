#!/bin/bash
# A2A smoke test: interrupt -> resume -> complete
set -e
URL=http://localhost:8080/
H1="A2A-Version: 1.0"

send() {
  curl -s -X POST $URL -H "Content-Type: application/json" -H "$H1" -d "$1"
}

echo "=== 1. initial application (expect INPUT_REQUIRED)"
R1=$(send '{"jsonrpc":"2.0","id":"1","method":"SendMessage","params":{"message":{"role":"ROLE_USER","messageId":"m1","parts":[{"text":"hi, my name is josh and id like to adopt prancer"}]}}}')
echo "$R1" | python3 -m json.tool | head -25
TASK_ID=$(echo "$R1" | python3 -c "import sys,json; print(json.load(sys.stdin)['result']['task']['id'])")
CTX_ID=$(echo "$R1" | python3 -c "import sys,json; print(json.load(sys.stdin)['result']['task']['contextId'])")
echo "taskId=$TASK_ID contextId=$CTX_ID"
STATE1=$(echo "$R1" | python3 -c "import sys,json; print(json.load(sys.stdin)['result']['task']['status']['state'])")
echo "STATE1=$STATE1"

echo "=== 2. answer the clarifying question (expect next interrupt or completion)"
R2=$(send "{\"jsonrpc\":\"2.0\",\"id\":\"2\",\"method\":\"SendMessage\",\"params\":{\"message\":{\"role\":\"ROLE_USER\",\"messageId\":\"m2\",\"taskId\":\"$TASK_ID\",\"contextId\":\"$CTX_ID\",\"parts\":[{\"text\":\"no cats\"}]}}}")
echo "$R2" | python3 -m json.tool | head -25
STATE2=$(echo "$R2" | python3 -c "import sys,json; print(json.load(sys.stdin)['result']['task']['status']['state'])")
echo "STATE2=$STATE2"

if [ "$STATE2" = "TASK_STATE_INPUT_REQUIRED" ]; then
  echo "=== 3. manager approval (expect COMPLETED)"
  R3=$(send "{\"jsonrpc\":\"2.0\",\"id\":\"3\",\"method\":\"SendMessage\",\"params\":{\"message\":{\"role\":\"ROLE_USER\",\"messageId\":\"m3\",\"taskId\":\"$TASK_ID\",\"contextId\":\"$CTX_ID\",\"parts\":[{\"text\":\"yah. josh is approved. good lad.\"}]}}}")
  echo "$R3" | python3 -m json.tool | head -40
  STATE3=$(echo "$R3" | python3 -c "import sys,json; print(json.load(sys.stdin)['result']['task']['status']['state'])")
  echo "STATE3=$STATE3"
fi

echo "=== 4. GetTask"
send "{\"jsonrpc\":\"2.0\",\"id\":\"4\",\"method\":\"GetTask\",\"params\":{\"id\":\"$TASK_ID\"}}" | python3 -m json.tool | head -30