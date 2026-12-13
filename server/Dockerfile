FROM oven/bun:1.3-alpine
WORKDIR /app
COPY package.json ./
COPY src ./src
ENV PORT=8080 DB_PATH=/data/projectm.db
RUN mkdir -p /data && chown bun:bun /data
VOLUME /data
USER bun
EXPOSE 8080 3478/udp
CMD ["bun", "src/server.ts"]
