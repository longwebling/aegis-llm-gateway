# Stage 1: Build React + Vite Dashboard
FROM node:22-alpine AS builder
WORKDIR /app

COPY package.json package-lock.json* ./
RUN npm ci --no-audit --no-fund

COPY . .
RUN npm run build

# Stage 2: Serve with Nginx (envsubst automatically renders /etc/nginx/templates/*.template)
FROM nginx:1.27-alpine
ENV GATEWAY_UPSTREAM=host.docker.internal:8080
ENV NGINX_ENVSUBST_FILTER=^GATEWAY_

COPY --from=builder /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/templates/default.conf.template

EXPOSE 80
