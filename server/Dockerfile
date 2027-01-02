# 2.14: pinned (tag + digest) so a rebuild never silently changes the runtime
FROM oven/bun:1.5.0-alpine@sha256:7e147893b5d516a55e86dddb9e2613c9ff255533f43d88ae870f5fc86e897645
WORKDIR /app
COPY package.json ./
COPY src ./src
ENV PORT=8080 DB_PATH=/data/projectm.db NODE_ENV=production
RUN mkdir -p /data && chown bun:bun /data
VOLUME /data
USER bun
EXPOSE 8080 3478/udp
CMD ["bun", "src/server.ts"]
