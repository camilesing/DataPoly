#!/bin/bash

set -euo pipefail

curl -sSL https://get.docker.com/ | sh
docker --version
mkdir -p /etc/docker/
if [ -f /etc/docker/daemon.json ]; then
    cp /etc/docker/daemon.json /etc/docker/daemon.json.bak
fi
cat > /etc/docker/daemon.json <<EOF
{
    "registry-mirrors":[
        "https://docker.m.daocloud.io",
        "https://docker.1ms.run",
        "https://docker.xuanyuan.me"
    ],
    "insecure-registries": ["127.0.0.1/8"],
    "max-concurrent-downloads":10,
    "log-driver":"json-file",
    "log-level":"warn",
    "log-opts":{
        "max-size":"10m",
        "max-file":"3"
    },
    "data-root":"/var/lib/docker"
}
EOF
service docker restart

# get.docker.com 安装 docker-ce 时已带 docker compose 插件（up.sh 用的就是 `docker compose`），
# 不再另行下载独立的 docker-compose 二进制（既多余，又绕过了包管理器的校验）；这里只确认插件可用。
docker compose version

