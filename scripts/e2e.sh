#!/usr/bin/env bash
# End-to-end check against the running stack:
#   inject fault -> alert -> incident -> AI analysis -> proposal -> human approval
#   -> remediation executed -> alerts resolve -> postmortem drafted.
# Usage: scripts/e2e.sh [bad-deploy|pool-leak|gateway-latency]
set -euo pipefail
cd "$(dirname "$0")/.."

SCENARIO="${1:-bad-deploy}"
API="http://127.0.0.1:8081"
RESP="responder:${RESPONDER_PASSWORD:-responder}"

json() { python3 -c "import json,sys; d=json.load(sys.stdin); print(eval(sys.argv[1], {'d': d}))" "$1"; }
get() { curl -fsS -u "$RESP" "$API$1"; }
now() { date +%s; }

wait_for() { # description, timeout seconds, command...
  local what=$1 timeout=$2; shift 2
  local start; start=$(now)
  until "$@" > /dev/null 2>&1; do
    if (( $(now) - start > timeout )); then echo "TIMEOUT waiting for: $what"; exit 1; fi
    sleep 5
  done
  echo "  ok: $what ($(( $(now) - start ))s)"
}

echo "== reset demo system"
scripts/chaos.sh reset > /dev/null
# The list API returns the 50 newest incidents, so detect the new one by id, not by count.
before=$(get /api/incidents | json "d[0]['id'] if d else ''")
wait_for "no active incidents" 300 bash -c "curl -fsS -u '$RESP' $API/api/incidents | python3 -c \"import json,sys; sys.exit(any(i['status']!='RESOLVED' for i in json.load(sys.stdin)))\""

echo "== inject fault: $SCENARIO"
t0=$(now)
scripts/chaos.sh "$SCENARIO" > /dev/null

latest_id() { get /api/incidents | json "d[0]['id'] if d and d[0]['id'] != '$before' else ''"; }
has_incident() { [[ -n "$(latest_id)" ]]; }
wait_for "incident opened from alert" 240 has_incident
ID=$(latest_id)
echo "  incident $ID"

has_pending() { get "/api/incidents/$ID" | json "[p for p in d['proposals'] if p['status']=='PENDING'][0]['id']"; }
wait_for "AI analysis + remediation proposal" 600 has_pending
t1=$(now)
VIEW=$(get "/api/incidents/$ID")
echo "$VIEW" | json "'  mode: ' + d['analysis']['mode'] + ' (' + str(d['analysis']['model']) + '), tokens: ' + str(d['analysis']['promptTokens'] + d['analysis']['completionTokens'])"
echo "$VIEW" | json "'\n'.join('  hypothesis: %s [%s, %.2f] cites %s' % (h['title'], h['category'], h['confidence'], ','.join(h['evidence'])) for h in d['analysis']['hypotheses'])"
PROPOSAL=$(has_pending)
echo "$VIEW" | json "'  proposal: ' + [p['action'] + ' ' + p['targetService'] + ' ' + str(p['parameter']) for p in d['proposals'] if p['status']=='PENDING'][0]"
echo "  time from fault to proposal: $(( t1 - t0 ))s"

case "$SCENARIO" in
  bad-deploy)          EXPECTED="ROLLBACK payment" ;;
  bad-deploy-checkout) EXPECTED="ROLLBACK checkout" ;;
  pool-leak)           EXPECTED="RESTART inventory" ;;
  gateway-latency)     EXPECTED="SET_FLAG payment" ;;
  *)                   EXPECTED="" ;;
esac
GOT=$(echo "$VIEW" | json "[p['action'] + ' ' + p['targetService'] for p in d['proposals'] if p['status']=='PENDING'][0]")
if [[ -n "$EXPECTED" && "$GOT" != "$EXPECTED" ]]; then
  echo "  FAIL: expected proposal '$EXPECTED', got '$GOT' (not approving; run scripts/chaos.sh reset)"
  exit 1
fi
[[ -n "$EXPECTED" ]] && echo "  ok: proposal targets the faulty service ($EXPECTED)"

echo "== security check: viewer cannot approve"
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "viewer:${VIEWER_PASSWORD:-viewer}" "$API/api/incidents/$ID/proposals/$PROPOSAL/approve")
[[ "$code" == "403" ]] && echo "  ok: viewer got 403" || { echo "  FAIL: viewer got $code"; exit 1; }

echo "== notifications (outbox -> RabbitMQ -> notification-service)"
UI="http://127.0.0.1:8080"
MAILPIT="http://127.0.0.1:8025"
feed_has() { curl -fsS -u "$RESP" "$UI/api/notifications?limit=100" | json "any(i['incidentId']=='$ID' and i['kind']=='$1' for i in d['items'])" | grep -q True; }
mail_has() { curl -fsS "$MAILPIT/api/v1/search?query=$ID" | json "any('$1' in m['Subject'] for m in d['messages'])" | grep -q True; }
wait_for "in-app feed: approval required (Redis)" 60 feed_has approval_required
wait_for "email: approval required (Mailpit)" 60 mail_has "Approval required"
code=$(curl -s -o /dev/null -w '%{http_code}' "$UI/api/notifications")
[[ "$code" == "401" ]] && echo "  ok: feed without credentials got 401 (nginx auth_request)" || { echo "  FAIL: anonymous feed got $code"; exit 1; }

echo "== approve as responder"
curl -fsS -X POST -u "$RESP" "$API/api/incidents/$ID/proposals/$PROPOSAL/approve" | json "'  proposal is now ' + d['status']"

is_resolved() { [[ "$(get "/api/incidents/$ID" | json "d['incident']['status']")" == "RESOLVED" ]]; }
wait_for "alerts resolved -> incident RESOLVED" 420 is_resolved
wait_for "notifications: executed + resolved" 60 bash -c "$(declare -f json feed_has); RESP='$RESP' UI='$UI' ID='$ID'; feed_has executed && feed_has resolved"
mail_has "Resolved" && echo "  ok: resolved email sent" || { echo "  FAIL: no resolved email"; exit 1; }
has_postmortem() { [[ "$(get "/api/incidents/$ID" | json "bool(d['postmortem'])")" == "True" ]]; }
wait_for "postmortem drafted" 600 has_postmortem

echo
echo "E2E PASSED for $SCENARIO in $(( $(now) - t0 ))s  ->  http://localhost:8080/#/incidents/$ID"
