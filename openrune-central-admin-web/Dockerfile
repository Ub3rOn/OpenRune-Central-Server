# Admin web: the Vite SPA behind nginx, which also proxies /api/ to Central (CENTRAL_URL).
# Build from this directory: docker build -t openrune-central-admin-web .
FROM node:22-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

FROM nginx:1.27-alpine
ENV CENTRAL_URL=http://dodian-central:8080
RUN rm -f /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html/admin
COPY docker/nginx.conf.template /etc/nginx/templates/default.conf.template
EXPOSE 80
