#!/bin/sh

# 构建基线为 JDK 25（LTS，与 CI 的 temurin 25 对齐），镜像支持 arm64

set -e

# 先装配宿主扩展（build-extension.sh：按本地 datapoly-extension/ 目录构建 + 投放 lib-extra，
# 目录不存在时无操作，脚本不做 git 拉取；容器内 temurin 25 只负责宿主自身的 clean package）；maven 镜像不含 node，不单独跑 npm。
# 传 "debug" 可构建 devtools 可用的调试版 UI（透传给 build-ui.sh），仅限本机联调。
sh "$(dirname "$0")/build-extension.sh"
sh "$(dirname "$0")/build-ui.sh" "$1"

# 不带 -it：CI、`ssh host 'cmd'`、Git Bash/mintty 下 stdin 不是 TTY，-t 会直接报 "input device is not a TTY"。
# -u 取宿主 uid:gid、HOME=/tmp（与 build-ui.sh 同）：Linux 宿主上 target/ 与 ~/.m2 的新文件才不会归 root
# （否则宿主后续 clean/删除报权限错误）。Maven 不依赖容器内 HOME：settings 由下方 -s 显式指定，
# localRepository 固定到挂载的 /opt/maven/localRepository（即宿主 ~/.m2，依赖缓存照旧保留）。
# ~/.m2 不存在时 Docker 会以 root:root 代建这个挂载源目录：以宿主 uid 运行的 Maven 写不进去（首跑即
# 失败），宿主随后也删不掉它。先按当前用户建出来；写法与下方 -v 的挂载源一致（都由 shell 做 ~ 展开），保证是同一个目录。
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
  -s /usr/src/mymaven/docker-maven-settings.xml clean package

