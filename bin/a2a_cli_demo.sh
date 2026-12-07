#!/bin/bash
# Exercise the Pooch Palace A2A service with the official a2a CLI.
#
# Flow: identify (skills: why adopt?) -> INPUT_REQUIRED, no dog yet
#       -> identify (rag: neurotic dogs?) -> prancer -> schedule -> COMPLETED with a scheduled-adoption artifact.
#
# Requires: the assistant running on :8080 and the a2a CLI (brew install a2a).
set -euo pipefail

CARD=${CARD:-http://localhost:8080/.well-known/agent-card.json}
VERSION=${VERSION:-1.0}

j() { python3 -c "import sys,json; print(json.load(sys.stdin)$1)"; }

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

# local LLM calls can take a minute; the CLI gives up after 30s by default
send() {
  a2a send -a "$CARD" --a2a-version "$VERSION" --timeout 300s -o json "$@"
}

# the task state, or fail with whatever the CLI said
state() {
  local s
  s=$(echo "$1" | j "['task']['status']['state']" 2>/dev/null) || fail "no task in response: $1"
  echo "state: $s"
  grep -qiE "$2" <<< "$s" || fail "expected state $2, got: $s"
}

echo "=== 1. agent card: what does this agent do?"
a2a card get "$CARD" | head -20

echo
echo "=== 2. ask a general question, answered from the skills (expect INPUT_REQUIRED)"
R=$(send "give me some good reasons to adopt a cat or a dog?")
state "$R" 'input.required'
TID=$(echo "$R" | j "['task']['id']")
CID=$(echo "$R" | j "['task']['contextId']")
echo "agent says: $(echo "$R" | j "['task']['status']['message']['parts'][0]['text']")"
echo "taskId=$TID"

echo
echo "=== 3. search the shelter, found with rag and scheduled (expect COMPLETED + artifact)"
R=$(send --task-id "$TID" --context-id "$CID" "do u have any neurotic dogs?")
state "$R" 'completed'
echo "$R" | j "['task']['artifacts'][0]['parts'][0]['data']" | xargs echo "artifact:"
DOG_ID=$(echo "$R" | j "['task']['artifacts'][0]['parts'][0]['data']['dogId']")
[[ "$DOG_ID" == "45" ]] || fail "expected dogId 45 (prancer), got: $DOG_ID"

echo
echo "Done. For an interactive session, run: a2a chat -a $CARD"
