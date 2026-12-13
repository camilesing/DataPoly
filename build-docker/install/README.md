# DataPoly 基于 docker-compose 的一键部署

**要求**: 已安装 Docker（含 docker compose 插件）的 Linux 系统。

> 部署前请先阅读仓库根目录的 [SECURITY.md](../../SECURITY.md)：默认口令仅为演示用途，
> 生产环境必须通过环境变量覆盖（见下文"安全相关变量"）。

## 一、准备镜像

compose 默认使用 Docker Hub 上的 `camilesing/datapoly-{manager,executor,gateway}` 镜像；命名空间可用环境变量
`IMAGE_NAMESPACE` 覆盖，compose 与下方构建脚本缺省都是 `camilesing`。两者的读取来源不同：compose 取
命令行环境或 `install/.env` 里的值（如 `IMAGE_NAMESPACE=yourname docker compose up -d`，或写进
`install/.env`），只影响拉取/启动的镜像名；构建脚本只读**进程环境变量**，不读 `install/.env`——
只把变量写进 `.env`，构建与推送仍落在 `camilesing/` 下，compose 却会去拉 `yourname/…`。
如镜像不可用或你需要自行构建，在项目根目录执行，并保证两处一致：

```
IMAGE_NAMESPACE=yourname sh build-docker/build_and_push_image.sh   # 命名空间只从进程环境变量读取
```

该脚本会先经 `docker-maven-build.sh` 完成打包（已内置 `build-ui.sh` 前端构建，无需另跑 npm），
再构建三个服务镜像。若只想要本地的 `target/datapoly-release-x.x.x.tar.gz` 发行包（不构建镜像），
执行 `sh build.sh` 即可；`build.sh` 同时会把发行包中的 `lib/`、`drivers/`（含全部 JDBC 驱动 jar）
与 `conf/` 同步到 `build-docker/datapoly/datapoly-release/` 镜像暂存目录，便于本地直接 `docker build`。
（`bin/` 下的容器专用启动器 `datapolyctl.sh` 与发行包裸机启动器刻意不同，入库维护、不随发行包同步。）

## 二、一键启动

```
cd build-docker/install
docker compose up -d
```

上面的命令只使用 `docker-compose.yml`，生产部署即如此；macOS 本地调试需要叠加覆盖文件，见第五节。

compose 会启动 4 个容器（专用 bridge 网络 `datapoly-net`，仅 gateway 对外发布 8091 端口）：

| 容器 | 说明 | 地址 |
|---|---|---|
| datapoly_mysqldb | 元数据库 MySQL 5.7 | 172.28.0.10（仅网络内） |
| datapoly_manager | 管理节点 | 172.28.0.20（仅网络内） |
| datapoly_executor | 执行节点 | 172.28.0.30（仅网络内） |
| datapoly_gateway | 网关节点（唯一入口） | 172.28.0.40，宿主机 8091 |

启动完成后访问 `http://<主机IP>:8091`（经 gateway 代理进入管理页面），
登录账号 `admin`，默认口令 `DataPoly@123456`（出厂演示口令，请立即修改）。

> 时区约定：MySQL 容器以 `--default-time-zone=+08:00` 启动，会话时区与应用的 JDBC
> `serverTimezone=Asia/Shanghai`（及容器 `TZ=Asia/Shanghai`）对齐为北京时间；自建数据库时
> 请做同样对齐，否则 `TIMESTAMP` 列读回会偏移 8 小时。

> 应用侧的这两个 JDBC 参数缺省即 `serverTimezone=Asia/Shanghai`、`useSSL=false`，由环境变量 `MYSQLDB_SERVER_TIMEZONE`、
> `MYSQLDB_USE_SSL` 决定（三个服务读同一套变量）。compose 默认**不透传**它们：确需修改时，在覆盖文件里给三个服务的
> `environment` 加上对应变量；改了时区，MySQL 的 `--default-time-zone=+08:00` 也要同步改成同一时区。

> 管理端口：三个应用容器各有一个 **仅容器网络内可达** 的 actuator 管理端口（manager `18090`、gateway `18091`、
> executor `18092`），提供 `health`/`info`/`metrics` 且**无鉴权**，供 compose 健康检查与拓扑页取节点指标。
> 它没有发布到宿主机（`ports` 只有 gateway 的 8091），也不要经负载均衡/反向代理对外暴露；服务端口
> 8090/8091/8092 上不再有 `/actuator/**`。

## 三、安全相关变量

| 变量 | 默认 | 说明 |
|---|---|---|
| `MYSQL_ROOT_PASSWORD` / `MYSQL_PASSWORD` | 123456 | 元数据库口令（演示默认，必须覆盖） |
| `DATAPOLY_ADMIN_PASSWORD` | 空 | 覆盖种子 admin 口令 |
| `DATAPOLY_GATEWAY_TOKEN` | UNSET | gateway→executor 共享密钥，设置后 executor 侧同值配置 |
| `DATAPOLY_TRUSTED_PROXY_CIDRS` | 172.28.0.0/24 | 登录失败锁定采信 `X-DATAPOLY-Client-IP` 头的来源网段（逗号分隔 CIDR）：对端地址落在网段内（网关/反向代理）才用头里的客户端 IP 做锁定键，否则用对端地址。缺省即 compose 的 `datapoly-net` 网段；改过子网（如 macOS 覆盖文件已改为 `172.32.0.0/24`）或前面还有反向代理/负载均衡时必须同步覆盖 |
| `DATAPOLY_CORS_ALLOWED_ORIGINS` | 空（关闭） | 浏览器跨源集成的来源白名单（逗号分隔的精确 origin），同时注入 manager 与 gateway。**缺省关闭 CORS**：未配置来源时跨源请求在 gateway 即被拒绝（403）；经网关 `8091` 访问内置管理端是同源、不受影响；第三方页面前端直连 DataPoly 接口必须配置 |

## 四、常用操作命令

```
docker compose up -d        # 创建并启动
docker compose down         # 销毁（注意：/data/mysql 数据卷会保留）
docker compose stop         # 停止
docker compose start        # 启动
docker compose restart      # 重启
docker compose logs -f <服务名>   # 查看日志
```

## 五、macOS 本地运行（可选）

`docker-compose.macos.yaml` 是 macOS 本地运行用的覆盖文件：Docker Desktop 不共享 `/data`，MySQL 改用命名卷
`mysql-data`；三个应用服务只用本地镜像（`pull_policy: never`，须先按第一节构建镜像）；子网与静态 IP
整体平移到 `172.32.0.x`。它的文件名不在 compose 自动发现的覆盖名单里，**必须用 `-f` 显式指定才生效**，
生产服务器上不带 `-f` 的 `docker compose up -d` 不会合并它：

```
cd build-docker/install
docker compose -f docker-compose.yml -f docker-compose.macos.yaml up -d
```

同一环境的 `stop` / `restart` / `logs` / `down` 等命令也要带上这两个 `-f`（否则用的是不带覆盖的另一套模型，
例如 `down` 不认识 `mysql-data` 卷）；嫌麻烦可在 `build-docker/install` 下先执行
`export COMPOSE_FILE=docker-compose.yml:docker-compose.macos.yaml`，之后命令照常简写。
显式 `-f`（或设置了 `COMPOSE_FILE`）后，compose 不再自动加载本机私有的 `docker-compose.override.yaml`，
仍需要它时作为第三个 `-f` 追加即可。

## 六、JVM 参数（可选）

镜像内置的 JVM 参数固定 4G 堆（`-Xms4096m -Xmx4096m -Xmn1024m …`）。环境变量 `JAVA_OPTS` **非空时整体替换**
这组内置参数（不是追加），留空即用内置缺省。compose 把 `install/.env` 里的 `JAVA_OPTS` 原样注入三个应用容器
（三个服务共用同一组参数），例如小内存主机：

```
JAVA_OPTS=-server -Xms512m -Xmx512m -XX:+UseZGC -Djava.awt.headless=true -Dfile.encoding=UTF-8
```

替换语义下内存相关的参数要自己写全；需要某个服务单独取值时写进覆盖文件（如 `docker-compose.override.yaml`）
对应服务的 `environment.JAVA_OPTS`。值不加外层引号，启动器按空白分词后逐个传给 `java`；引号不会被二次解析
（写进去会原样传给 `java`），所以**单个参数自身不能含空格**。改后 `docker compose up -d` 重建容器才生效。
