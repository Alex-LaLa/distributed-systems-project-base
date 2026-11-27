FROM mcr.microsoft.com/devcontainers/python:1-3.12-bookworm
RUN rm -f /etc/apt/sources.list.d/yarn.list
COPY .devcontainer/install-common-tools.sh /tmp/install-common-tools.sh
RUN bash /tmp/install-common-tools.sh && rm /tmp/install-common-tools.sh
