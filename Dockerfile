# SPDX-License-Identifier: LicenseRef-MITNC-1.1
# Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE

# ============================================================================
# 单 Dockerfile 全自动构建(多阶段):UI(node:24) → 宿主扩展后端(可选,temurin 25) → Maven 打包(temurin 25) → 运行时(temurin 25 JRE)
# 产物与 build.sh / docker-maven-build.sh / build_and_push_image.sh 一致,两条链路并行可用。
#
# 用法(在仓库根目录):
#   docker build -t datapoly:latest .
#   docker build -t datapoly:latest --build-arg MAVEN_ARGS=-Dmaven.test.skip=true .  # CI 跳过测试
#
# 产出为通用镜像(含发行包完整 conf/lib/drivers),K8s 中三服务共用同一镜像,以 args 区分:
#   manager  → args: ["manager"]  (CMD 默认值)
#   executor → args: ["executor"]
#   gateway  → args: ["gateway"]
# 以 args 切到 executor / gateway 时须同步设置环境变量 DATAPOLY_HEALTH_PORT(18092 / 18091),
# 否则镜像自带的 HEALTHCHECK 仍探活 18090(见文件末尾;K8s 不使用镜像 HEALTHCHECK,不受影响)。
# 运行时依赖(DB 连接、MANAGER_HOST/MANAGER_PORT、admin 口令、网关 token 等)仍由部署环境
# 经环境变量注入,镜像内不打包任何凭据(见 SECURITY.md)。
#
# 依赖 BuildKit(RUN --mount=type=cache,Docker ≥ 23 / compose v2 默认开启);首次构建经
# npmmirror / 阿里云镜像下载 npm 与 Maven 依赖,之后由层缓存与 cache mount 加速。
# ============================================================================

# ---- Stage 1: 构建内置管理端 UI(Vue2 + webpack5,与 build-ui.sh 同为 node:24) ----
# 基镜像钉 digest（tag 可被上游覆盖，digest 不可变）；升级基镜像时须同步刷新
FROM node:24-alpine@sha256:a34e14ef1df25b58258956049ab5a71ea7f0d498e41d0b514f4b8de09af09456 AS ui
WORKDIR /opt/app
# 拷贝整个仓库(与 build-ui.sh 挂载仓库根一致):webpack 的 @extension 别名会探测
# 仓库根下 datapoly-extension/front/src,缺省回退 stub;仅生产构建,debug 变体仍走 build-ui.sh
COPY . /opt/app
WORKDIR /opt/app/datapoly-manager-ui
RUN npm config set registry https://registry.npmmirror.com \
 && npm ci --no-audit --no-fund --legacy-peer-deps \
 && npm run build

# ---- Stage 1.5: 宿主扩展后端(可选;构建上下文里带 datapoly-extension/ 才有产物) ----
# 与宿主机 build.sh 走同一份 build-extension.sh,只是搬进镜像、用 temurin 25 执行:此前镜像的后端只能带上
# 宿主 lib-extra/ 里已有的 jar(可能是上次构建的过期产物),与已经在镜像内构建的 UI 扩展页(Stage 1)对不上。
# 目录不在上下文时脚本自己跳过,纯开源构建零影响;脚本不做任何 git 拉取,扩展目录由使用者自行克隆到仓库根
# (.gitignore 已排除、永不入库;.dockerignore 不排除它,但其 front/node_modules、backend target 仍被排除)。
# 产物落在 /src/lib-extra/,由 Stage 2 取用。
# 基镜像钉 digest（tag 可被上游覆盖，digest 不可变）；升级基镜像时须同步刷新
FROM maven:3.9-eclipse-temurin-25@sha256:0e3f1c4394674505f73525188b8005f521ef3c786c651cb61432b2db3517087b AS extension
WORKDIR /src
COPY . /src
# 脚本内部的 mvn 不带 -s:把同一份 settings 放到用户 settings 位置,它的本地仓库才落在下方缓存挂载点、central 才走镜像
COPY docker-maven-settings.xml /root/.m2/settings.xml
RUN --mount=type=cache,target=/opt/maven/localRepository \
    if [ -d datapoly-extension ]; then sh build-extension.sh; \
    else echo "[docker] datapoly-extension/ is not in the build context, extension assembly skipped"; fi \
    && mkdir -p /src/lib-extra

# ---- Stage 2: Maven 打包(与 docker-maven-build.sh 同为 temurin 25,支持 arm64) ----
# 基镜像钉 digest（tag 可被上游覆盖，digest 不可变）；升级基镜像时须同步刷新
FROM maven:3.9-eclipse-temurin-25@sha256:0e3f1c4394674505f73525188b8005f521ef3c786c651cb61432b2db3517087b AS build
# CI 可传 MAVEN_ARGS=-Dmaven.test.skip=true 加速;默认与 docker-maven-build.sh 一致(跑测试)
ARG MAVEN_ARGS=""
WORKDIR /src
COPY . /src
# 宿主扩展 jar 以 extension 阶段的 lib-extra/ 为准(该阶段在镜像内跑过同一份 build-extension.sh,即"本次构建"的
# 装配结果;未带 datapoly-extension/ 时它没被改动,与直接拷进来的宿主目录相同)。先整体移除上面随仓库拷进来的
# 宿主副本再覆盖:否则宿主 lib-extra/ 里上次构建遗留、已被脚本清单清掉的过期 jar 会重新混进发行版
RUN rm -rf /src/lib-extra
COPY --from=extension /src/lib-extra /src/lib-extra
# UI 产物注入 manager resources(.dockerignore 已排除本地旧产物,等效 build-ui.sh 的先清后拷)
COPY --from=ui /opt/app/datapoly-manager-ui/dist/static /src/datapoly-manager/src/main/resources/static
COPY --from=ui /opt/app/datapoly-manager-ui/dist/index.html /src/datapoly-manager/src/main/resources/index.html
# 复用 docker-maven-settings.xml:localRepository=/opt/maven/localRepository 恰为 cache mount
# 落点,central 走阿里云镜像;cache 跨构建保留依赖,免重复下载
RUN --mount=type=cache,target=/opt/maven/localRepository \
    mvn -s /src/docker-maven-settings.xml clean package ${MAVEN_ARGS} \
 && mkdir -p /release \
 && tar -xzf /src/target/datapoly-release-*.tar.gz -C /release \
 && mv /release/datapoly-release-* /release/datapoly-release

# ---- Stage 3: 运行时镜像(与 build-docker/datapoly/Dockerfile-* 同基线) ----
# 基镜像钉 digest（tag 可被上游覆盖，digest 不可变）；升级基镜像时须同步刷新
FROM eclipse-temurin:25-jre-jammy@sha256:20a695e74d47fb29cda1cbad5d9ee6cfad4ac6e88a8e048ed6265cede1e71f5e
ENV TZ=Asia/Shanghai
# 非 root 运行(K8s 安全上下文友好)；用户需在 COPY --chown 前存在；
# curl 仅供 HEALTHCHECK 使用
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone \
 && apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && useradd -r -u 1001 -d /datapoly-release datapoly

# --chown 在拷贝层内直接赋权,避免 chown -R 把整个发行目录复制成第二个层
COPY --chown=datapoly:datapoly --from=build /release/datapoly-release /datapoly-release
# bin 用容器专用单模块启动器(与 sync_release_dir.sh 同语义:发行包内为裸机两段式启动器,不用)
COPY --chown=datapoly:datapoly build-docker/datapoly/datapoly-release/bin/datapolyctl.sh /datapoly-release/bin/datapolyctl.sh

# run/ 放 pid 与启动日志(logs/ 随发行 tar 已由 --chown 归属 datapoly);run/ 新建后归 datapoly,否则非 root 无法写入
RUN chmod u+x /datapoly-release/bin/datapolyctl.sh \
 && mkdir -p /datapoly-release/run \
 && chown datapoly:datapoly /datapoly-release/run

WORKDIR /datapoly-release
USER datapoly

EXPOSE 8090 8091 8092

# 探活打的是 actuator 管理端口：/actuator/** 已整体迁到该端口（management.server.port），服务端口 8090/8091/8092
# 上不再存在。端口跟随实际启动的服务，由环境变量 DATAPOLY_HEALTH_PORT 指定。写法必须是不带中括号的
# shell 形式 CMD：Docker 把整条命令原样存进镜像（构建期不展开变量），由容器里的 /bin/sh 在
# 运行期展开 ${VAR:-默认值}（可嵌套）。不要写成 CMD-SHELL 关键字（本仓库的 Docker 构建器不认，直接构建失败），
# 也不要把 $ 写成两个连续的 $（在 shell 里那是进程号）。取值顺序：DATAPOLY_HEALTH_PORT >
# DATAPOLY_MANAGEMENT_PORT（JVM 的管理端口，见各服务 application.yaml；改了它探活自动跟随）> 18090。
# 18090 是 CMD 默认的 manager；切到 executor / gateway（以 args 切换）时须同步设为 18092 / 18091，
# 否则探活恒打 18090、容器恒为 unhealthy。管理端口只在内网探活，不得对外发布：故不加进 EXPOSE
# （docker run -P 会把 EXPOSE 的端口全部发布到宿主）。
# HEALTHCHECK 是独立进程，读不到 ENTRYPOINT 的 args，故只能经环境变量关联服务切换参数；
# K8s 不使用镜像的 HEALTHCHECK，由自身的 liveness / readiness 探针负责。
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=10 \
  CMD curl -fsS http://localhost:${DATAPOLY_HEALTH_PORT:-${DATAPOLY_MANAGEMENT_PORT:-18090}}/actuator/health || exit 1

ENTRYPOINT ["/datapoly-release/bin/datapolyctl.sh"]
CMD ["manager"]