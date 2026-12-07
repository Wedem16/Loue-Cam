FROM node:20-alpine

WORKDIR /app
COPY package.json package-lock.json* ./
RUN npm install --omit=dev
COPY server.js ./

ENV NODE_ENV=production
ENV PORT=8080
ENV REQUIRE_HTTPS=true
EXPOSE 8080

USER node
CMD ["node", "server.js"]
