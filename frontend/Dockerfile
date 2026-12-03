# ---- build the Angular app
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npx ng build --configuration production

# ---- serve with nginx; /api is proxied to the Spring Boot container (same origin: no CORS, no tokens in URLs)
FROM nginx:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist/frontend/browser /usr/share/nginx/html
# behind the proxy the app talks to its own origin
RUN printf '{ "apiBase": "" }' > /usr/share/nginx/html/config.json
EXPOSE 80
HEALTHCHECK --interval=30s --timeout=3s CMD wget -qO- http://127.0.0.1/ >/dev/null || exit 1
