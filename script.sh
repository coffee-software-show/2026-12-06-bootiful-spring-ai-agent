#!/usr/bin/env bash
#
# end-to-end happy path through the adoption agent:
#   intake (incomplete) -> clarify -> intake -> rules -> approval -> schedule
#
# needs the assistant on :8080 and the scheduler on :8081
#
set -euo pipefail

BASE=${BASE:-http://localhost:8080}

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

# 1. the applicant leaves out whether they have cats or wear hats
echo "==> applying"
response=$(http --check-status --ignore-stdin GET "$BASE/adoptions" \
  application=="hi, my name is josh and i'd like to adopt prancer")
echo "$response" | jq .
id=$(echo "$response" | jq -r .id)
question=$(echo "$response" | jq -r '.question // empty')
[[ -n "$question" ]] || fail "expected a clarifying question"

# 2. the applicant fills in the gaps
echo "==> answering the clarifying question"
response=$(http --check-status --ignore-stdin GET "$BASE/adoptions/$id/answer" \
  answer=="no cats, and i don't wear hats")
echo "$response" | jq .
question=$(echo "$response" | jq -r '.question // empty')
[[ "$question" == should* ]] || fail "expected the manager approval question, got: $question"

# 3. the manager signs off in plain english
echo "==> manager approves"
response=$(http --check-status --ignore-stdin --timeout 300 GET "$BASE/adoptions/$id/answer" \
  answer=="yah. josh's approved. good lad.")
echo "$response" | jq .

# 4. we should have a scheduled pickup for prancer
dog_id=$(echo "$response" | jq -r '.application.dogId // empty')
when=$(echo "$response" | jq -r '.application.when // empty')
[[ "$dog_id" == "45" ]] || fail "expected dogId 45 (prancer), got: $dog_id"
[[ -n "$when" ]] || fail "expected a pickup time"

echo "PASS: prancer (dog $dog_id) is scheduled for pickup at $when"
