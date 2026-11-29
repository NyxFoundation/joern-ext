# joern-ext: a stock Joern distribution plus the NyxFoundation frontends, overlays and runner.
#
#   sbt runner/stage
#   docker build -f docker/Dockerfile --build-arg JOERN_VERSION=4.0.695 -t ghcr.io/nyxfoundation/joern-ext:dev .
#   docker run --rm -v $PWD/contracts:/src -v $PWD/out:/out ghcr.io/nyxfoundation/joern-ext:dev run --in /src --out /out --export pdg
FROM eclipse-temurin:21-jre-noble

ARG JOERN_VERSION
ARG TARGETARCH

RUN apt-get update && apt-get install -y --no-install-recommends curl unzip ca-certificates git php-cli \
    && rm -rf /var/lib/apt/lists/*

# Pinned upstream Joern distribution (frontends for every language Joern supports, joern-parse, joern-export, ...).
# php-cli is needed by php2cpg, which runs the bundled php-parser.phar with the system PHP interpreter.
RUN set -eux; \
    case "${TARGETARCH:-amd64}" in \
      amd64) ARCH=x86_64 ;; \
      arm64) ARCH=arm64 ;; \
      *) echo "unsupported arch ${TARGETARCH}" && exit 1 ;; \
    esac; \
    curl -fsSL "https://github.com/joernio/joern/releases/download/v${JOERN_VERSION}/joern-cli-linux-${ARCH}.zip" -o /tmp/joern-cli.zip; \
    curl -fsSL "https://github.com/joernio/joern/releases/download/v${JOERN_VERSION}/joern-cli-linux-${ARCH}.zip.sha512" -o /tmp/joern-cli.zip.sha512; \
    cd /tmp && echo "$(cut -d' ' -f1 joern-cli.zip.sha512)  joern-cli.zip" | sha512sum -c -; \
    mkdir -p /opt/joern && unzip -q /tmp/joern-cli.zip -d /opt/joern && rm /tmp/joern-cli.zip*

# The runner distribution staged by sbt (includes solidity2cpg, the overlays and the solidityastgen binaries)
COPY runner/target/universal/stage /opt/joern-ext

ENV JOERN_HOME=/opt/joern/joern-cli \
    PATH="/opt/joern-ext/bin:/opt/joern/joern-cli:${PATH}" \
    JAVA_OPTS="-Xmx4g"

WORKDIR /work
ENTRYPOINT ["/opt/joern-ext/bin/joern-ext"]
CMD ["--help"]
