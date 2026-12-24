# Casino frontend image (ai-task-board#269/#270, UAT hosted topology step 1). Build context:
# casino/frontend. Both base images are pinned by digest (waiver #247 is NOT extended); the tag is
# informational, the digest governs. The same image digest is promoted; the environment is chosen
# at container start through runtime env vars only (BACKEND_HOST, FOOTBALL_BACKEND_HOST,
# CASINO_ALLOWED_ORIGIN, CASINO_ENVIRONMENT). Run as non-root; works with --read-only --tmpfs /tmp
# --tmpfs /var/cache/nginx.
FROM node:22.24.0-alpine@sha256:83d923b3c7447fd998cbada9d918d67f64efc7375a104f4ce681f0e8cd496400 AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY . .
RUN npm run build \
 && [ "$(grep -oF '<meta name="casino-environment" content="" />' dist/index.html | wc -l | tr -d ' ')" = 1 ] \
 && [ -z "$(find dist -name '*.map')" ] \
 && mkdir -p /out/tpl /out/web \
 && mv dist/index.html /out/tpl/index.html \
 && cp -a dist/. /out/web/

FROM nginx:1.30.9-alpine@sha256:83cc137be6094da4a311e2882a048eb15d463ff06250f4c05dd611d27468bdce
ARG GIT_SHA=unknown
ARG RELEASE_RUN_ID=unknown
# Alpine 3.24 busybox/busybox-binsh/ssl_client HIGH CVEs are fixed in the repo but not in the pinned base: upgrade, as the backend image does.
RUN apk upgrade --no-cache
LABEL org.opencontainers.image.revision="${GIT_SHA}" \
      org.opencontainers.image.source="https://github.com/gnovoab/online-casino" \
      org.opencontainers.image.title="casino-frontend"
ENV NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 \
    NGINX_ENVSUBST_OUTPUT_DIR=/tmp/casino-nginx \
    FOOTBALL_BACKEND_HOST="" \
    NGINX_ENVSUBST_FILTER="^(BACKEND_HOST|FOOTBALL_BACKEND_HOST|CASINO_ALLOWED_ORIGIN|NGINX_LOCAL_RESOLVERS)\$"
RUN rm -rf /usr/share/nginx/html/* /etc/nginx/conf.d/default.conf \
 && case "${GIT_SHA}${RELEASE_RUN_ID}" in *[!A-Za-z0-9._-]*) echo "bad build arg" >&2; exit 1 ;; esac
# COPY --chmod also applies to a destination directory it creates implicitly (a 0444 dir is not
# traversable by uid 101), so every directory the base image lacks is created explicitly first.
RUN mkdir -p -m 0755 /etc/nginx/snippets /etc/nginx/templates /opt/casino
COPY --from=build /out/web/ /usr/share/nginx/html/
COPY --from=build /out/tpl/index.html /opt/casino/index.html
COPY --chmod=0444 nginx/nginx.conf /etc/nginx/nginx.conf
COPY --chmod=0444 nginx/security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY --chmod=0444 nginx/football-proxy.conf /etc/nginx/snippets/football-proxy.conf
COPY --chmod=0444 nginx/casino.conf.template /etc/nginx/templates/casino.conf.template
COPY --chmod=0555 nginx/05-casino-guard.sh /docker-entrypoint.d/05-casino-guard.sh
COPY --chmod=0555 nginx/25-casino-verify.sh /docker-entrypoint.d/25-casino-verify.sh
RUN printf '{"gitSha":"%s","releaseRunId":"%s"}\n' "${GIT_SHA}" "${RELEASE_RUN_ID}" > /usr/share/nginx/html/build-info.json
USER 101
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=3s CMD wget -q -O /dev/null http://127.0.0.1:8080/healthz || exit 1
