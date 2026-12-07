#!/usr/bin/env bash
#
# end-to-end happy path through the adoption agent over plain HTTP.
#
#   identify (skills: why adopt?)  -> no dog yet, refine -> identify again
#   identify (rag: neurotic dogs?) -> exactly one dog in the db: prancer
#   intake -> clarify (name? cats?) -> clarified -> rules -> schedule
#
# needs the assistant on :8080 and the scheduler on :8081
#
set -euo pipefail

BASE=${BASE:-http://localhost:8080}

# made-up "facts" that only exist in the pooch-palace SKILL.md files,
# so seeing one in a reply means the model really loaded a skill
SKILL_FACTS='wi-?fi|router|gnome|sock|furnace|gravity|tuna|stock|insider|horse|demon|possess'

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

ask() {
  http --check-status --ignore-stdin --timeout 300 GET "$BASE/adoptions$1" "$2"
}

# 1. a general question: answered from the skills, but no dog chosen, so we stay in identify
echo "==> asking why we should adopt (skills)"
response=$(ask "" application=="give me some good reasons to adopt a cat or a dog?")
echo "$response" | jq .
id=$(echo "$response" | jq -r .id)
question=$(echo "$response" | jq -r '.question // empty')
[[ -n "$question" ]] || fail "expected the agent to keep searching, got: $response"
grep -qiE "$SKILL_FACTS" <<< "$question" || fail "expected an answer sourced from the skills, got: $question"

# 2. search the shelter: rag over the dogs in the db narrows it to exactly one dog
echo "==> searching for a dog (rag)"
response=$(ask "/$id/answer" answer=="do u have any neurotic dogs?")
echo "$response" | jq .
question=$(echo "$response" | jq -r '.question // empty')
grep -qi "prancer" <<< "$question" || fail "expected rag to find prancer, got: $response"

# 3. the dog is chosen. now the application: who are you, and do you have cats?
#    (Josh has no cats, so Prancer passes screening - no manager approval needed)
echo "==> answering the application questions"
response=$(ask "/$id/answer" answer=="i'm josh, and no cats")
echo "$response" | jq .

dog_id=$(echo "$response" | jq -r '.application.dogId // empty')
when=$(echo "$response" | jq -r '.application.when // empty')
[[ "$dog_id" == "45" ]] || fail "expected dogId 45 (prancer), got: $dog_id"
[[ -n "$when" ]] || fail "expected a pickup time"

echo "PASS: prancer (dog $dog_id) is scheduled for pickup at $when"
