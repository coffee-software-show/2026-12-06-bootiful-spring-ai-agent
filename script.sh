#!/usr/bin/env bash
#
# end-to-end happy path through the adoption agent:
#   intake (incomplete) -> clarify -> intake -> rules -> schedule
#
# needs the assistant on :8080 and the scheduler on :8081
#
set -euo pipefail

BASE=${BASE:-http://localhost:8080}

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

# 1. the applicant leaves out whether they have cats
echo "==> applying"
response=$(http --check-status --ignore-stdin GET "$BASE/adoptions" \
  application=="hi, my name is josh and i'd like to adopt prancer")
echo "$response" | jq .
id=$(echo "$response" | jq -r .id)
question=$(echo "$response" | jq -r '.question // empty')
[[ -n "$question" ]] || fail "expected a clarifying question, got: $response"

# 2. the applicant fills in the gaps
echo "==> answering the clarifying question"
response=$(http --check-status --ignore-stdin GET "$BASE/adoptions/$id/answer" \
  answer=="no cats")
echo "$response" | jq .

# 3. the agent screens, finds no issues, and schedules the pickup
#    (Josh has no cats, so Prancer passes screening — no manager approval needed)
dog_id=$(echo "$response" | jq -r '.application.dogId // empty')
when=$(echo "$response" | jq -r '.application.when // empty')
[[ "$dog_id" == "45" ]] || fail "expected dogId 45 (prancer), got: $dog_id"
[[ -n "$when" ]] || fail "expected a pickup time"

echo "PASS: prancer (dog $dog_id) is scheduled for pickup at $when"