#!/usr/bin/env bash
# Mac e Linux: abra o Terminal nesta pasta e rode:  bash abrir-airtouch-pc.sh
set -e
cd "$(dirname "$0")"
if [ ! -x .venv/bin/python ]; then
  echo "Preparando pela primeira vez, pode demorar alguns minutos..."
  python3 -m venv .venv
fi
.venv/bin/python -m pip install --disable-pip-version-check -q -r requirements.txt
exec .venv/bin/python airtouch_pc.py
