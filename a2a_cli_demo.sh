#!/bin/bash
# Exercise the Pooch Palace A2A service with the official a2a CLI.
#
# Flow: intake -> clarify interrupt (INPUT_REQUIRED) -> answer -> screen -> schedule
#       -> COMPLETED with a scheduled-adoption artifact.
#
# Requires: the assistant running on :8080 and the a2a CLI (brew install a2a).
set -euo pipefail

CARD=${CARD:-http://localhost:8080/.well-known/agent-card.json}
VERSION=${VERSION:-1.0}

j() { python3 -c "import sys,json; print(json.load(sys.stdin)$1)"; }

echo "=== 1. agent card: what does this agent do?"
a2a card get localhost:8080 | head -20

echo
echo "=== 2. send an incomplete adoption application (expect INPUT_REQUIRED)"
R=$(a2a send -a "$CARD" --a2a-version "$VERSION" -o json \
  "hi, my name is josh and i'd like to adopt prancer")
echo "$R" | j "['task']['status']['state']" | xargs echo "state:"
TID=$(echo "$R" | j "['task']['id']")
CID=$(echo "$R" | j "['task']['contextId']")
echo "$R" | j "['task']['status']['message']['parts'][0]['text']" | xargs echo "agent asks:"
echo "taskId=$TID"

echo
echo "=== 3. resume the task with the answer (expect COMPLETED + artifact)"
R2=$(a2a send -a "$CARD" --a2a-version "$VERSION" --task-id "$TID" --context-id "$CID" -o json \
  "no cats, i live alone in a house with a big yard")
echo "$R2" | j "['task']['status']['state']" | xargs echo "state:"
echo "$R2" | j "['task']['artifacts'][0]['parts'][0]['data']" | xargs echo "artifact:"

echo
echo "=== 4. the task is terminal now; sending to it again is refused"
a2a send -a "$CARD" --a2a-version "$VERSION" --task-id "$TID" --context-id "$CID" -o json \
  "one more thing" 2>&1 | j "['error']['message']" | xargs echo "error:" || true

echo
echo "Done. For an interactive session, run: a2a chat -a $CARD"