# 编译打包与部署

语言: [简体中文](build-deploy.md) [English](../en/build-deploy.md)

本工具纯Java语言开发，依赖全部来自于开源项目。DataPoly项目采用Maven构建。

## 1、编译打包

- 环境要求:

  **JDK**:>=25（建议用 JDK 25，LTS）

  **maven**:>=3.6

  **Docker**（或本机 Node）：`build.sh` / `docker-maven-build.sh` 会用 Docker 构建内置管理端 UI
  （`datapoly-manager-ui`，Vue 2 + webpack 5 工程，经 `node:24-alpine` 容器构建，Node 24 实测可构建）。
  UI 产物不随仓库提交，打包前由脚本自动生成。

> Maven 仓库默认在国外， 国内使用难免很慢，可以更换为阿里云的仓库。
>
> 参考教程： [配置阿里云的仓库教程](https://www.runoob.com/maven/maven-repositories.html)

- 编译命令:

**(1) windows下：**

```
 双击build.cmd脚本文件即可编译打包
```

**(2) Linux/MacOS下：**

```
git clone https://github.com/camilesing/datapoly.git datapoly
cd datapoly/
sh ./build.sh
# Debug模式
sh ./build.sh debug
```

**(3) Docker下:**

```
git clone https://github.com/camilesing/datapoly.git datapoly
cd datapoly/
sh ./docker-maven-build.sh
# Debug模式
sh ./docker-maven-build.sh debug
# Debug模式 + docker compose 部署：UI 打进 manager jar，须重建镜像再起容器
# （docker compose up -d 本身不重建镜像，否则容器继续跑旧 jar）
sh build-docker/build_and_push_image.sh debug
# macOS 本地运行须显式叠加覆盖文件（它不会被自动合并），见 build-docker/install/README.md 第五节
cd build-docker/install && docker compose up -d
```

> 迁移提示：Docker 构建以宿主 uid:gid 运行，新建的文件不归 root。Linux 上曾用旧版脚本（容器内 root）
> 构建过的环境，工作区里的构建产物（各模块 `target/` 等）与 `~/.m2` 中留有 root 属主的文件，首次使用新版
> 脚本前需先在仓库根目录（即上面 `cd datapoly/` 进入的检出目录，`.` 指它）执行一次
> `sudo chown -R "$(id -u):$(id -g)" . ~/.m2`，否则 clean 与写本地仓库会报权限错误。
> macOS 的 Docker Desktop 与全新的 CI 环境没有这类文件，不受影响。

**(4) 宿主扩展装配（可选）：**

支持在顶层 `datapoly-extension/` 目录维护宿主自有扩展（独立 git 仓库，已被 .gitignore 排除、不随宿主仓库提交），
其中 `backend/` 放 Maven 扩展模块、`front/` 放扩展 UI（webpack `@extension` 别名自动装配进管理端界面）。

```
# 扩展仓库是独立 git 仓库，手动克隆到宿主根目录（构建脚本不做自动拉取，更新亦自行 git pull）
git clone <扩展仓库地址> datapoly-extension

# 单独装配扩展：构建 backend（宿主机 JDK 25，低于 25 不可用，编译目标 25）并投放 jar 到 lib-extra/
sh build-extension.sh

# 或直接走常规打包：先自动装配扩展，再构建 UI、mvn 打包，产出带扩展的发行包
sh build.sh
# 出带扩展的三张镜像并重标 :latest
sh build-docker/build_and_push_image.sh
```

本地已有 `datapoly-extension/` 目录时，`build-extension.sh` 才会构建投放——扩展 jar 随发行版进入
`lib/common`，打进 manager / executor / gateway 的运行时 classpath；两者皆无则跳过，纯开源构建不受影响。

根目录的多阶段 `Dockerfile`（`docker build -t datapoly:latest .`）同理：构建上下文里带 `datapoly-extension/` 时，
镜像内用 JDK 25 执行同一份 `build-extension.sh`（不需要宿主机 JDK），产出的扩展 jar 与镜像内构建的 UI 扩展页
出自同一次构建，而不是沿用宿主机 `lib-extra/` 里可能过期的 jar；目录不在上下文时与纯开源构建一致。
扩展如何接入登录页与登录会话，见 [login-extension.md](login-extension.md)。

> 调试构建仅供本机联调，**勿随发行版发布**；不带参数重新构建即可恢复生产版 UI。

## 2、安装部署

(1) 当编译打包完成后，会在datapoly/target/目录下生成datapoly-release-x.x.x.tar.gz的打包文件，将文件拷贝到已安装JRE的部署机器上解压即可。

(2) 基于docker-compose提供linux联网环境下的一键安装，x86环境可直接使用（arm下需自行制作docker镜像）。

文档详见: [build-docker/install/README.md](../../build-docker/install)

> 时区约定：部署环境统一使用北京时间（Asia/Shanghai）。compose 中的 MySQL 以
> `--default-time-zone=+08:00` 启动，与本应用 JDBC 的 `serverTimezone=Asia/Shanghai` 及容器
> `TZ=Asia/Shanghai` 对齐；使用自建数据库时请保持同样对齐（MySQL 会话时区设为 `+08:00`），
> 否则 `TIMESTAMP` 列读回会偏移 8 小时。
>
> 上面是 JDBC 连接的**缺省值**。MySQL 连接的两个参数由部署环境经环境变量决定（三个服务读同一套变量）：
>
> | 环境变量 | 缺省 | 说明 |
> |---|---|---|
> | `MYSQLDB_SERVER_TIMEZONE` | `Asia/Shanghai` | JDBC `serverTimezone`。部署在其他时区时设置，并让数据库会话时区与之一致（compose 部署还要同步修改 MySQL 的 `--default-time-zone`） |
> | `MYSQLDB_USE_SSL` | `false` | JDBC `useSSL`。内网/演示部署保持关闭；数据库要求 TLS 时设为 `true` |
>
> JDBC URL 不再带 `allowMultiQueries`：元库上只执行单条语句（Liquibase 与 MyBatis 都逐条下发），升级不受影响。
> compose 默认不透传这两个变量，确需修改时在覆盖文件里给服务的 `environment` 加上。

> **管理端口（actuator，升级注意）**：三个服务各有一个独立的 actuator 管理端口——manager `18090`、gateway `18091`、
> executor `18092`（各服务 `application.yaml` 的 `management.server.port`；环境变量 `DATAPOLY_MANAGEMENT_PORT` 可按服务
> 覆盖，同一台机器跑多个服务时各服务的取值必须不同）。
>
> - 它提供 `health` / `info` / `metrics` 且**无鉴权**，用途只有两个：manager 拓扑页经它探测各节点的 CPU/内存/磁盘
>   指标（每个服务把自己的管理端口随 Eureka 实例注册），以及容器 / K8s 的存活与就绪探针。
> - **只应在内网可达**：不要经负载均衡、ingress 或网关路由把它发布出去。compose 只发布 gateway 的 8091，镜像的
>   `EXPOSE` 也不含管理端口。
> - **升级注意**：`/actuator/**` 已整体迁到管理端口，服务端口（8090/8091/8092）上不再存在。原来探测
>   `http://<主机>:<服务端口>/actuator/health` 的容器 / K8s 探针与监控抓取，必须改成
>   `http://<主机>:<管理端口>/actuator/health`（例：executor 为 `18092`）。
> - executor 的探活不再需要 `X-DATAPOLY-Gateway-Token` 请求头：管理端口是独立的子上下文，不经过
>   `GatewaySourceFilter`，探测来源也不必加进 `DATAPOLY_EXECUTOR_GATEWAY_TRUSTED_CIDRS`。

> **CORS 缺省关闭（manager 与 gateway，升级注意）**：来源白名单 `DATAPOLY_CORS_ALLOWED_ORIGINS` 缺省为空，即 CORS 关闭——未配置来源
> 前，manager 与 gateway 都不放行任何来源：预检请求被拒绝（403），其余跨源请求也拿不到 `Access-Control-Allow-Origin`
> （在 gateway 上同样直接 403），浏览器因此拒绝；同源访问（经网关 8091 使用内置管理端）不受影响。此前缺省是 `*`
> （任意来源放行），**依赖该缺省的部署升级前必须先配置来源**。需要跨源集成（第三方页面前端直连 DataPoly 接口）时设置：
>
> ```
> # 逗号分隔的精确 origin（协议 + 主机 + 端口）
> DATAPOLY_CORS_ALLOWED_ORIGINS=https://console.example.com,https://bi.example.com:8443
> ```
>
> manager、gateway 与 executor 都读这个变量，设置后三处按同一份白名单放行；显式配置 `*` 才是放开全部来源。
> 浏览器的跨源请求都经网关：未配置来源时在 gateway 就被拒绝，到不了后面的 executor。

(3) 物理机方式部署

- 步骤1：准备好一个MySQL5.7+或PostgreSQL11+的数据库

> 当使用MySQL数据库时，config.ini里的DB_TYPE配置mysql,并需要配置 MYSQLDB_ 前缀的参数;
>
> 当使用PostgreSQL数据库时，config.ini里的DB_TYPE配置postgres,并需要配置 PGDB_ 前缀的参数
>
> 数据库会话时区需要与应用保持一致：MySQL 设置 `default-time-zone='+08:00'`（PostgreSQL 设置
> `timezone = 'Asia/Shanghai'`），与 JDBC 接口 `serverTimezone=Asia/Shanghai`（缺省值，改它用环境变量
> `MYSQLDB_SERVER_TIMEZONE`）对齐为北京时间。

> **凭据不进 config.ini（Linux）**：`bin/datapolyctl.sh` 只导出白名单内的键（端口、地址、`DB_TYPE` 等）；`DATAPOLY_ADMIN_PASSWORD`、
> `DATAPOLY_GATEWAY_TOKEN`、`DATAPOLY_REDIS_PASSWORD`、`DATAPOLY_DS_AES_KEY` 这类凭据必须由启动它的 shell 环境注入
> （`export` 或 `env DATAPOLY_ADMIN_PASSWORD=... sh bin/datapolyctl.sh start manager`），写进 config.ini 不会被读取。
> Windows 的 `*_startup.cmd` 则把 config.ini 全量读入，两个平台在这一点上行为不同。

- 步骤2：修改datapoly-release-x.x.x/conf/config.ini配置文件

```
# manager节点的host地址，如果gateway与executor节点
# 与manager不在同一台机器时需要配置manager节点的IP地址
MANAGER_HOST=localhost


# manager的端口号
MANAGER_PORT=8090

# executor的端口号
EXECUTOR_PORT=8092

# gateway的端口号
GATEWAY_PORT=8091


# 数据库类型:mysql或postgres
DB_TYPE=mysql

# mysql的host地址
MYSQLDB_HOST=192.168.1.100
# mysql的端口号
MYSQLDB_PORT=3306
# mysql的库名
MYSQLDB_NAME=datapoly
# mysql的账号
MYSQLDB_USERNAME=root
# mysql的密码
MYSQLDB_PASSWORD=123456

# pgsql的host地址
PGDB_HOST=192.168.1.100
# pgsql的端口号
PGDB_PORT=5432
# pgsql的库名
PGDB_NAME=datapoly
# pgsql的账号
PGDB_USERNAME=postgres
# pgsql的密码
PGDB_PASSWORD=123456


# JSON序列化时区设置
JSON_TIMEZONE=Asia/Shanghai

# 数据源账号密码是否加密存储
DATAPOLY_DS_ENCRYPT=false

# 外部配置化网关/管理地址，默认为空
# DATAPOLY_MANAGER_URL=http://www.example.com:8090
# DATAPOLY_GATEWAY_URL=http://www.example.com:8091
# 这两个地址（v1.6.0 起）也可在管理页「系统设置-对外地址」在线修改（写入系统参数 gatewayUrl/managerUrl）：
# 页面设置优先于上面两个环境变量，两者又都优先于 Nacos 注册地址；页面保存后即时生效、无需重启。

# 登录会话有效期（秒），缺省 604800 = 7 天。登录态已落库（DATAPOLY_LOGIN_TOKEN 表，V1_7_0 迁移），
# manager 重启不再把所有人踢下线；绝对过期——从签发时刻算满 TTL 即需重新登录，不随使用延长。
# 退出登录、改口令与启动/每晚的过期清理都是删行即失效。
# DATAPOLY_SECURITY_LOGIN_TOKEN_TTL_SECONDS=604800
```

> datapoly的缓存支持使用分布式的hazelcast或者redis，在conf/{manager,executor}/目录下的application.yml配
> 置文件中，可通过如下调整配置实用redis缓存，默认为使用hazelcast缓存(注意:manager与executor两者的缓存配置要一致；
> gateway的上下文不含缓存bean，conf/gateway/application.yaml没有这组配置)。

```
datapoly:
  cache:
    hazelcast:
      # 是否开启使用hazelcast缓存
      enabled: false
    redis:
      # 是否开启使用redis缓存，开启时需要配置下面对应的redis信息
      enabled: true
      # 哨兵模式下不用配置host
      host: 127.0.0.1
      # 哨兵模式下不用配置port
      port: 6379
      password: 123456
      database: 0
      pool:
        min-idle: 1
        max-idle: 8
        max-active: 8
        max-wait: -1
        time-between-eviction-runs: -1
      # 非哨兵模式下删除掉sentinel整个节点
      sentinel:
        # 哨兵模式下需要配置master
        master: mymaster
        # 哨兵模式下需要配置nodes
        nodes: 127.0.0.1:26379,127.0.0.1:26380,127.0.0.1:26381
```

- 步骤3：如果为多主机节点部署，需要将datapoly-release-x.x.x分发到其他主机节点上；如果为单机（单节点）部署可直接忽略本步骤。

- 步骤4：启动服务

> windows下，需按照如下顺序双击脚本启动对应的服务

启动manager服务：bin/manager_startup.cmd

启动executor服务：bin/executor_startup.cmd

启动gateway服务：bin/gateway_startup.cmd

> linux/macos下，需按照如下顺序执行脚本启动对应的服务

启动manager服务：sh bin/datapolyctl.sh start manager

启动executor服务：sh bin/datapolyctl.sh start executor

启动gateway服务：sh bin/datapolyctl.sh start gateway

## 3、系统访问

启动完成后,通过http://<MANAGER_HOST>:<MANAGER_PORT> 地址即可访问。

登陆账号：```admin```  登陆密码：```DataPoly@123456```

> 以上为出厂演示口令，首次登录后请立即修改admin密码；对外部署前请务必阅读 [SECURITY.md](../../SECURITY.md)。

## 4、JVM 参数（JAVA_OPTS）

发行包启动器（`bin/datapolyctl.sh`、`bin/*_startup.cmd`）与容器启动器内置了一组 JVM 缺省参数：4G 堆、年轻代 1G
（`-server -Xms4096m -Xmx4096m -Xmn1024m …`）。环境变量 `JAVA_OPTS` 用来按机器规格调整它，语义只有一条：

> **`JAVA_OPTS` 非空时，整体替换内置缺省参数（不是追加）；未设置或为空串时，行为与从前完全一致。**

```
# 小内存主机（缺省的 4G 堆起不来）
JAVA_OPTS="-Xmx512m" sh bin/datapolyctl.sh start manager

# 大内存主机（ksh/bash：先 export，或写进 systemd 单元的 Environment=）
export JAVA_OPTS="-Xmx16g -XX:+UseZGC -Djava.awt.headless=true -Dfile.encoding=UTF-8"
sh bin/datapolyctl.sh start manager
```

- 因为是整体替换，内置缺省里的非内存参数（`-XX:+DisableExplicitGC`、`-Dfile.encoding=UTF-8` 等）需要时请在 `JAVA_OPTS` 里
  自己带上；只要调堆大小时，等价写法是把缺省那串抄一遍再改数字。
- 值不加外层引号：启动器按空白分词后逐个传给 `java`。引号不会被二次解析，所以**单个参数自身不能含空格**。
- Windows：在启动 `.cmd` 前的同一个命令行窗口里 `set JAVA_OPTS=...`，或写进 `conf/config.ini`（`manager_startup.cmd` 等
  会把 config.ini 的每个键读成环境变量）。
- compose：写进 `install/.env`（如 `JAVA_OPTS=-Xmx2g`），三个应用容器共用同一组参数；某个服务要单独取值时写进覆盖文件
  对应服务的 `environment.JAVA_OPTS`。
- `JAVA_OPTS` 是每个服务进程各自的环境变量：同一台机器上三个服务共用一份 shell 环境时会一起生效。

## 5、登录锁定的客户端 IP（DATAPOLY_TRUSTED_PROXY_CIDRS）

`/user/login` 的连续失败锁定按客户端 IP 计数。manager 看到的对端地址是直连它的那一方：经网关访问时是网关的地址，前面还有
Nginx/负载均衡时是代理的地址——不区分的话，所有浏览器登录共用一个锁定键，一个来源输错口令就会把所有人锁住。

环境变量 `DATAPOLY_TRUSTED_PROXY_CIDRS`（逗号分隔 CIDR）声明哪些对端是可信的网关/反向代理：仅当对端地址落在这些网段内，
manager 才采信它写入的 `X-DATAPOLY-Client-IP` 头，并用这个客户端 IP 做锁定键；其余来源一律用对端地址。

| 部署形态 | 建议值 |
|---|---|
| compose | 缺省已取 compose 网段 `172.28.0.0/24`（网关容器在该网段内访问 manager），无需配置；改过子网（如 macOS 覆盖文件的 `172.32.0.0/24`）或前面还有反向代理时经 `install/.env` 覆盖 |
| 物理机，manager 与 gateway 同机 | `127.0.0.1/32`（以及各自的真实网段，多机部署时填 gateway 所在网段） |
| manager 前面有 Nginx / SLB | 填代理的地址或网段，并确认代理会把真实客户端 IP 写入 `X-DATAPOLY-Client-IP` |

留空（缺省）即不采信该头、恒用对端地址。只应把真正的网关/反向代理所在网段填进来——网段内的任何来源都能借这个头伪造锁定键。

### 调试事件流（SSE）

manager 的调试轨迹以 SSE 推送（`GET /api/v1/assignment/debug/session/{id}/events/stream`，鉴权是 query 里的一次性票据，不在会话头的范围）。manager 前若有反向代理，须对该路径**关闭缓冲**并把读超时设得比脚本超时长——nginx：`proxy_buffering off;`（manager 已发 `X-Accel-Buffering: no`）、`proxy_read_timeout` 大于最长脚本超时；该路径不需要也不能带 `Authorization` 头。
