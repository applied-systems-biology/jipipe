# JIPipe application container. The OS + native library layer lives in
# dist/docker/Dockerfile.base (pushed as appsysbiohkijena/jipipe-base by the
# jipipe_base_image CI job); this stage only adds the payload, so a fresh
# publication does not repeat the apt step.
ARG BASE_IMAGE=appsysbiohkijena/jipipe-base:24.04
FROM ${BASE_IMAGE}

ARG PACKAGE_PATH

COPY ${PACKAGE_PATH} /tmp/jipipe.tar.gz
RUN mkdir -p /opt/jipipe && \
    tar -xzf /tmp/jipipe.tar.gz -C /opt/jipipe --strip-components=1 && \
    rm /tmp/jipipe.tar.gz && \
    chmod +x /opt/jipipe/jipipe-linux-x64

ENTRYPOINT ["/opt/jipipe/jipipe-linux-x64"]
