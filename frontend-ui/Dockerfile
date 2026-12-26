# ---- build stage: Node only compiles the app ----
FROM node:22-alpine AS builder
WORKDIR /app
RUN apk add --no-cache python3 make g++ bash

COPY package.json package-lock.json ./
RUN npm ci
COPY . .

ARG VITE_API_BASE=""
ENV VITE_API_BASE=${VITE_API_BASE}
ENV NODE_ENV=production
RUN echo "VITE_API_BASE=" > .env
RUN npm run build

# ---- final image: what ships and what Trivy scans ----
FROM nginx:stable-alpine
# Kaniko caches each RUN layer, so a plain "apk upgrade" keeps installing the
# packages from the first time it ran. Jenkins passes a new value every build,
# which makes this step run again and pick up the latest Alpine fixes.
ARG APK_REFRESH=local
RUN echo "apk refresh: ${APK_REFRESH}" && apk upgrade --no-cache
COPY --from=builder /app/dist /usr/share/nginx/html
EXPOSE 80
CMD ["nginx", "-g", "daemon off;"]