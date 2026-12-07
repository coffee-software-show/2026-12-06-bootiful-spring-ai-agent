#!/bin/bash
# Exercise the Pooch Palace A2A service with the official a2a CLI.
#
# Flow: identify (skills: why adopt?) -> INPUT_REQUIRED, no dog yet
#       -> identify (rag: neurotic dogs?) -> prancer -> intake -> clarify -> INPUT_REQUIRED (name? cats?)
#       -> answer -> screen -> schedule -> COMPLETED with a scheduled-adoption artifact.
#
# Requires: the assistant running on :8080 and the a2a CLI (brew install a2a).
set -euo pipefail

CARD=${CARD:-http://localhost:8080/.well-known/agent-card.json}
VERSION=${VERSION:-1.0}

j() { python3 -c "import sys,json; print(json.load(sys.stdin)$1)"; }

echo "=== 1. agent card: what does this agent do?"
a2a card get localhost:8080 | head -20

echo
echo "=== 2. ask a general question, answered from the skills (expect INPUT_REQUIRED)"
R=$(a2a send -a "$CARD" --a2a-version "$VERSION" -o json \
  "give me some good reasons to adopt a cat or a dog?")
echo "$R" | j "['task']['status']['state']" | xargs echo "state:"
TID=$(echo "$R" | j "['task']['id']")
CID=$(echo "$R" | j "['task']['contextId']")
echo "agent says: $(echo "$R" | j "['task']['status']['message']['parts'][0]['text']")"
echo "taskId=$TID"

echo
echo "=== 3. search the shelter, found with rag (expect INPUT_REQUIRED, now asking about you)"
R=$(a2a send -a "$CARD" --a2a-version "$VERSION" --task-id "$TID" --context-id "$CID" -o json \
  "do u have any neurotic dogs?")
echo "$R" | j "['task']['status']['state']" | xargs echo "state:"
echo "agent says: $(echo "$R" | j "['task']['status']['message']['parts'][0]['text']")"

echo
echo "=== 4. answer the application questions (expect COMPLETED + artifact)"
R2=$(a2a send -a "$CARD" --a2a-version "$VERSION" --task-id "$TID" --context-id "$CID" -o json \
  "i'm josh, and no cats")
echo "$R2" | j "['task']['status']['state']" | xargs echo "state:"
echo "$R2" | j "['task']['artifacts'][0]['parts'][0]['data']" | xargs echo "artifact:"

echo
echo "Done. For an interactive session, run: a2a chat -a $CARD"
