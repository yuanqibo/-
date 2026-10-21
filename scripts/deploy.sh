#!/usr/bin/env bash
set -euo pipefail

SERVER="${1:-${DEPLOY_SERVER:-}}"
REMOTE_DIR="${REMOTE_DIR:-/opt/asset-portal}"
REMOTE_USER="${REMOTE_USER:-access}"

if [[ -z "$SERVER" ]]; then
  echo "Usage: scripts/deploy.sh <server-ip-or-host>"
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$PROJECT_DIR"

if [[ -n "$(git status --porcelain --untracked-files=no)" ]]; then
  echo "Refusing to deploy: tracked working-tree changes are present. Commit them first."
  git status --short --untracked-files=no
  exit 1
fi

SHA="$(git rev-parse HEAD)"
JAR="backend/target/access-assets-server-1.0.0.jar"

echo "Verifying commit $SHA"
npm ci
npx playwright install chromium
npm run verify:release
mvn -f pom.xml clean package
test -s "$JAR"

REMOTE_TMP="/tmp/asset-portal-${SHA}.jar"
scp "$JAR" "$REMOTE_USER@$SERVER:$REMOTE_TMP"

ssh "$REMOTE_USER@$SERVER" bash -s -- "$REMOTE_DIR" "$REMOTE_TMP" "$SHA" "$REMOTE_USER" <<'REMOTE_SCRIPT'
set -euo pipefail
remote_dir="$1"
remote_tmp="$2"
sha="$3"
remote_user="$4"
release_dir="$remote_dir/releases/$sha"
current_link="$remote_dir/current.jar"
previous_target="$(readlink -f "$current_link" 2>/dev/null || true)"

rollback() {
  if [[ -n "$previous_target" && -f "$previous_target" ]]; then
    rollback_link="${current_link}.rollback.$$"
    sudo ln -s "$previous_target" "$rollback_link"
    sudo mv -Tf "$rollback_link" "$current_link"
    sudo systemctl restart asset-portal || true
  fi
  sudo rm -f "$remote_tmp"
}
trap rollback ERR

sudo install -d -o "$remote_user" -g "$remote_user" -m 0750 "$remote_dir/releases" "$release_dir"
sudo install -o "$remote_user" -g "$remote_user" -m 0640 "$remote_tmp" "$release_dir/app.jar"
sudo rm -f "$remote_tmp"
next_link="${current_link}.next.$$"
sudo ln -s "$release_dir/app.jar" "$next_link"
sudo mv -Tf "$next_link" "$current_link"
sudo systemctl daemon-reload
sudo systemctl restart asset-portal
for attempt in {1..30}; do
  if curl --fail --silent --show-error http://127.0.0.1:5387/actuator/health >/dev/null; then
    trap - ERR
    echo "Deployed $sha"
    exit 0
  fi
  sleep 2
done
echo "Application did not become healthy after deployment" >&2
exit 1
REMOTE_SCRIPT

echo "Deployed commit $SHA to $SERVER"
