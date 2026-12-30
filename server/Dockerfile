FROM node:24-trixie-slim AS builder
WORKDIR /app
COPY package.json package-lock.json tsconfig.json tsconfig.build.json ./
RUN npm ci --prefer-offline --no-audit --no-fund
COPY src ./src
ENV NODE_OPTIONS=--max_old_space_size=512
RUN npx tsc -p tsconfig.build.json

FROM node:24-trixie-slim
# deploy.sh sets this to the current week so this layer is rebuilt every week
ARG SECURITY_REFRESH=manual
RUN apt-get update \
 && apt-get upgrade -y --no-install-recommends \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY package.json package-lock.json ./
# Production dependencies only; then npm and corepack are removed (not needed, and they carry CVEs)
RUN npm ci --omit=dev --prefer-offline --no-audit --no-fund \
 && npm cache clean --force \
 && rm -rf /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/corepack \
           /usr/local/bin/npm /usr/local/bin/npx /usr/local/bin/corepack /root/.npm
COPY --from=builder /app/dist ./dist
COPY public ./public
RUN mkdir -p /data && chown node:node /data
USER node
ENV NODE_ENV=production DATA_DIR=/data PORT=4001 BIND_ADDRESS=127.0.0.1 TRUST_PROXY=true
EXPOSE 4001
CMD ["node", "dist/index.js"]
