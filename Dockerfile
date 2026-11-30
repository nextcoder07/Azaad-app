FROM node:20-alpine

WORKDIR /app

COPY web/ ./web/
COPY scaler-teamproj/apk/ ./apk/

ENV PORT=3000
EXPOSE 3000

CMD ["node", "web/server.js"]
