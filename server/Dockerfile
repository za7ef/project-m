# 2.14: pinned (tag + digest) so a rebuild never silently changes the runtime
FROM oven/bun:1.3.14-alpine@sha256:5acc90a93e91ff07bf72aa90a7c9f0fa189765aec90b47bdbf2152d2196383c0
WORKDIR /app
COPY package.json ./
COPY src ./src
ENV PORT=8080 DB_PATH=/data/projectm.db NODE_ENV=production
RUN mkdir -p /data && chown bun:bun /data
VOLUME /data
USER bun
EXPOSE 8080 3478/udp
CMD ["bun", "src/server.ts"]
