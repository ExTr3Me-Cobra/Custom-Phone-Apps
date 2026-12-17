#!/bin/bash
# Medusa AI Studio search helper (SearXNG). Runs as root inside the private
# "LocalAIStudio-Search" WSL system, once at install time. Safe to run again.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
HOME_DIR=/opt/searxng

# Already set up with these same scripts? Then there is nothing to do; SearXNG
# keeps itself up to date weekly (see run.sh).
STAMP="$HOME_DIR/.setup-stamp"
WANT=$(cat /tmp/ls-search/setup.sh /tmp/ls-search/run.sh | sha256sum | cut -d' ' -f1)
if [ -f "$STAMP" ] && [ "$(cat "$STAMP")" = "$WANT" ] && [ -x "$HOME_DIR/venv/bin/granian" ] && [ -f /etc/searxng/settings.yml ]; then
    echo "SEARCH-ALREADY-SET-UP"
    exit 0
fi

# Lock the system down: no access to Windows drives, cannot start Windows programs.
cat > /etc/wsl.conf <<'CONF'
[automount]
enabled=false
mountFsTab=false
[interop]
enabled=false
appendWindowsPath=false
[user]
default=searxng
CONF

apt-get update -q
apt-get install -y -q --no-install-recommends ca-certificates git python3 python3-venv python3-dev \
    build-essential libxml2-dev libxslt1-dev zlib1g-dev libffi-dev libssl-dev
apt-get clean

id searxng >/dev/null 2>&1 || useradd --system --create-home --home-dir "$HOME_DIR" --shell /bin/bash searxng
install -d -o searxng -g searxng "$HOME_DIR"

install -d /etc/searxng
SECRET=$(sed -n 's/^  secret_key: "\([0-9a-f]*\)"$/\1/p' /etc/searxng/settings.yml 2>/dev/null || true)
[ -n "$SECRET" ] || SECRET=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')
cat > /etc/searxng/settings.yml <<CONF
use_default_settings: true
general:
  instance_name: "Medusa AI Studio search"
  enable_metrics: false
search:
  safe_search: 0
  formats: [html, json]
server:
  bind_address: "127.0.0.1"
  port: 8888
  secret_key: "$SECRET"
  limiter: false
  public_instance: false
  image_proxy: false
outgoing:
  request_timeout: 5.0
  max_request_timeout: 10.0
# Defaults already include Google (public search widget) and DuckDuckGo.
# Also use Bing and Brave's public search page (no accounts, no keys).
engines:
  - name: bing
    disabled: false
  - name: brave
    disabled: false
CONF
chmod 644 /etc/searxng/settings.yml

install -m 755 /tmp/ls-search/run.sh "$HOME_DIR/run.sh"
runuser -u searxng -- bash -euo pipefail -c '
cd /opt/searxng
if [ ! -d src/.git ]; then rm -rf src; git clone -q --depth 50 https://github.com/searxng/searxng.git src; fi
[ -x venv/bin/python ] || python3 -m venv venv
venv/bin/pip install -q -U pip setuptools wheel
venv/bin/pip install -q -r src/requirements.txt -r src/requirements-server.txt
venv/bin/pip install -q --no-build-isolation -e src
touch .last_update
'
echo "$WANT" > "$STAMP"
echo "SEARCH-SETUP-OK"
