# JIPipe CI base image - one base for everything JIPipe CI.
#
# Built and pushed by the `jipipe_ci_base_image` job in .gitlab-ci.yml when
# this file changes on master. Every CI job runs on this image, so pipelines
# never install packages at runtime and never depend on the Ubuntu or Alpine
# mirrors: a runner DNS outage cannot fail a build.
#
# When changing this file, bump anything version-pinned below deliberately:
# the gh and docker CLI downloads are pinned so a silent upstream change
# cannot break the image build.

FROM maven:3-eclipse-temurin-21-jammy

# Union of the package lists of all former job-specific before_scripts.
# nsis: the distribution packaging scripts build the Win64 installer with
# makensis. git lfs install bakes the LFS filter config for the root user,
# whose HOME the CI jobs inherit.
#
# python3: the distribution packaging's embedding-DB phase parses the bundle
# manifest with it (work item 1410; the 2026-11-27 snapshot 2671 run skipped
# the regeneration because this image had no python3 - the phase's
# precondition WARN was lost to the 4 MB job-log cap, so packages shipped
# without a regenerated DB).
#
# xvfb: the embedding-DB phase's headless-launch fallback (xvfb-run -a); the
# launcher proved to run without any display, but the fallback stays
# functional in case a future boot needs X.
#
# X11/GTK/NSS runtime set: the native libraries of the JCEF (Chromium)
# bundle that the CEF plugin initializes during service registration
# (pipeline 5480, 2026-11-29: without them every surefire fork paid a
# 141 MB JCEF download plus a full UnsatisfiedLinkError stack dump; the
# flood hit the 4 MB job-log cap and hid a later failure). Derived with
# ldd over the extracted jcef-bundle native libraries on the old image:
# the list below resolves every "not found" entry.
#
# archive.ubuntu.com has recurring upstream outages (several in November
# 2026, e.g. 2026-11-11 and again 2026-11-30 on a distribution-files job:
# apt-get update inside a stock ubuntu image died with "At least one
# invalid signature was encountered" on every noble repository while the
# mirrors themselves were intermittently broken). The sources therefore
# point at an official German mirror, and no job installs packages at
# runtime. (An earlier comment attributed this to an institute network
# filter on *.ubuntu.com: that diagnosis was wrong, there is no such
# filter, and the symptom is an upstream archive problem.)
RUN sed -i 's|http://archive.ubuntu.com/ubuntu/|https://mirror.netcologne.de/ubuntu/|g; s|http://security.ubuntu.com/ubuntu/|https://mirror.netcologne.de/ubuntu/|g' /etc/apt/sources.list \
    && apt-get update \
    && apt-get install -y --no-install-recommends \
        nsis git git-lfs zip unzip wget curl jq python3 xvfb \
        libasound2 libatk1.0-0 libatk-bridge2.0-0 libatspi2.0-0 libcairo2 \
        libcups2 libdbus-1-3 libgbm1 libglib2.0-0 libnspr4 libnss3 \
        libpango-1.0-0 libxcomposite1 libxdamage1 libxi6 libxkbcommon0 \
        libxrandr2 libxrender1 libxtst6 \
    && rm -rf /var/lib/apt/lists/* \
    && git lfs install

# GitHub CLI from the official static build. jammy's gh package is too old
# for the `gh release view --json` calls used by the publish jobs.
RUN curl -fsSL https://github.com/cli/cli/releases/download/v2.40.0/gh_2.40.0_linux_amd64.tar.gz \
        | tar xz -C /usr/local --strip 1

# Docker CLI matching the docker:24-dind service used by docker_build_push.
RUN curl -fsSL https://download.docker.com/linux/static/stable/x86_64/docker-24.0.9.tgz \
        | tar xz -C /usr/local/bin --strip 1 docker/docker
