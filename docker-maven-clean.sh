#!/bin/sh

# 构建基线为 JDK 25（LTS，与 CI 的 temurin 25 对齐），镜像支持 arm64
set -e

# 同 docker-maven-build.sh：不带 -it（非 TTY 下 -t 会报错），-u 取宿主 uid:gid、HOME=/tmp，
# 避免 Linux 宿主上新建/清理的文件归 root。
# ~/.m2 不存在时 Docker 会以 root:root 代建这个挂载源目录（宿主 uid 写不进、事后也删不掉）：
# 先按当前用户建出来，写法与下方 -v 的挂载源一致（都由 shell 做 ~ 展开）。
mkdir -p ~/.m2

docker run --rm \
	--name my-maven-project \
	-u "$(id -u):$(id -g)" \
	-e HOME=/tmp \
	-v ~/.m2:/opt/maven/localRepository \
	-v "$PWD":/usr/src/mymaven \
	-w /usr/src/mymaven \
	--entrypoint /usr/share/maven/bin/mvn \
  maven:3.9-eclipse-temurin-25 \
  -s /usr/src/mymaven/docker-maven-settings.xml clean

