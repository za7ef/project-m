FROM oven/bun:1.3-alpine
WORKDIR /app
COPY package.json ./
COPY src ./src
ENV PORT=8080 DB_PATH=/data/projectm.db
VOLUME /data
USER bun
EXPOSE 8080
CMD ["bun", "src/server.ts"]
