# Local-stack frontend image (context: casino/). The hosted image (frontend/Dockerfile) fail-closes
# on anything but an onrender.com backend and an https origin, so it is left untouched.
# Base image pins are the same as frontend/Dockerfile: re-pin together.
FROM node:22.24.0-alpine@sha256:83d923b3c7447fd998cbada9d918d67f64efc7375a104f4ce681f0e8cd496400 AS build
WORKDIR /app
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY frontend ./
RUN npm run build && [ -z "$(find dist -name '*.map')" ]

FROM nginx:1.30.9-alpine@sha256:83cc137be6094da4a311e2882a048eb15d463ff06250f4c05dd611d27468bdce
RUN apk upgrade --no-cache && rm -rf /usr/share/nginx/html/* /etc/nginx/conf.d/default.conf \
 && mkdir -p -m 0755 /etc/nginx/snippets
COPY --from=build /app/dist/ /usr/share/nginx/html/
COPY localstack/nginx.conf /etc/nginx/nginx.conf
COPY frontend/nginx/security-headers.conf /etc/nginx/snippets/security-headers.conf
RUN chmod 0444 /etc/nginx/nginx.conf /etc/nginx/snippets/security-headers.conf \
 && chmod -R a+rX /usr/share/nginx/html
USER 101
EXPOSE 8080
