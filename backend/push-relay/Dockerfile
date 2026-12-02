# Push-Dienst "Freunde im Dienst". Die Schluesseldatei des Dienstkontos wird NICHT ins Image
# gebaut, sondern beim Start schreibgeschuetzt eingehaengt (siehe docs/FREUNDE-BACKEND.md).
FROM node:22-alpine
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --omit=dev && npm cache clean --force
COPY relay.js index.js ./
ENV NODE_ENV=production \
    GOOGLE_APPLICATION_CREDENTIALS=/secrets/serviceaccount.json \
    HEARTBEAT_FILE=/tmp/heartbeat
USER node
# "gesund", solange die Verbindung zur Datenbank in den letzten 5 Minuten bestand
HEALTHCHECK --interval=2m --timeout=10s --start-period=1m --retries=2 \
  CMD node -e "const fs=require('fs');const t=Number(fs.readFileSync('/tmp/heartbeat','utf8'));process.exit(Date.now()-t<300000?0:1)"
CMD ["node", "index.js"]
