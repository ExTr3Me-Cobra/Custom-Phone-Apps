#!/bin/bash
# Starts SearXNG on 127.0.0.1:8888. About once a week it first updates SearXNG;
# if an update fails, the previous working version is kept.
cd /opt/searxng
if [ -z "$(find .last_update -mtime -7 2>/dev/null)" ]; then
    old=$(git -C src rev-parse HEAD)
    if timeout 120 git -C src pull -q --ff-only; then
        if ! timeout 600 venv/bin/pip install -q -r src/requirements.txt -r src/requirements-server.txt \
           || ! timeout 300 venv/bin/pip install -q --no-build-isolation -e src; then
            git -C src reset -q --hard "$old"
            venv/bin/pip install -q -r src/requirements.txt -r src/requirements-server.txt || true
        fi
    fi
    touch .last_update
fi
export SEARXNG_SETTINGS_PATH=/etc/searxng/settings.yml
exec venv/bin/granian --interface wsgi --host 127.0.0.1 --port 8888 --workers 1 searx.webapp:app
