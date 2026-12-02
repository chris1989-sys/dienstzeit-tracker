#!/bin/sh
# Baut und startet den Push-Dienst "Freunde im Dienst" als Docker-Container.
#
#   sh deploy.sh <Versionsnummer> [Ordner mit Dockerfile]
#
# Voraussetzung: Die Schluesseldatei des Dienstkontos liegt (nur fuer den Besitzer lesbar) unter
#   $DATA_DIR/serviceaccount.json   (Standard: ~/data/dienstpush)
# Sie wird schreibgeschuetzt in den Container eingehaengt und nie ins Image gebaut.
#
# Einstellbar ueber Umgebungsvariablen: NAME (Name von Container und Abbild), DATA_DIR, NETWORK.
# Der Container braucht nur ausgehendes Internet (Firebase), keine Ports, keine Daten-Ordner.
set -eu

VERSION="${1:?Versionsnummer fehlt, z. B.: sh deploy.sh 1}"
SRC="${2:-$(dirname "$0")}"
NAME="${NAME:-dienstzeit-push}"
DATA_DIR="${DATA_DIR:-$HOME/data/dienstpush}"
KEY="$DATA_DIR/serviceaccount.json"
NETWORK="${NETWORK:-bridge}"

[ -s "$KEY" ] || { echo "FEHLT: $KEY"; exit 1; }
chmod 700 "$DATA_DIR"
chmod 400 "$KEY"

docker build -t "$NAME:$VERSION" "$SRC"

docker rm -f "$NAME" >/dev/null 2>&1 || true
docker run -d --name "$NAME" \
  --restart unless-stopped \
  --network "$NETWORK" \
  --user "$(id -u):$(id -g)" \
  --read-only --tmpfs /tmp:rw,noexec,nosuid,size=1m \
  --cap-drop ALL --security-opt no-new-privileges \
  --memory 300m --pids-limit 100 \
  --log-opt max-size=5m --log-opt max-file=2 \
  -v "$KEY:/secrets/serviceaccount.json:ro" \
  "$NAME:$VERSION"

echo "Gestartet: $NAME:$VERSION (Netz: $NETWORK). Protokoll: docker logs -f $NAME"
