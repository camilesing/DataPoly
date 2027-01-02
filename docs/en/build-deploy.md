# Build & Deployment

Language: [简体中文](../zh/build-deploy.md) [English](build-deploy.md)

This tool is developed in pure Java, with all dependencies from open-source projects. DataPoly uses Maven for building.

## 1. Build

- Requirements:

  **JDK**: >=25 (JDK 25 LTS recommended)

  **Maven**: >=3.6

  **Docker** (or a local Node): `build.sh` / `docker-maven-build.sh` use Docker to build the built-in UI
  (`datapoly-manager-ui`, a Vue 2 + webpack 5 project built in a `node:24-alpine` container; the build is
  verified on Node 24). UI assets are build artifacts and are not committed to git.

> The Maven repository is hosted overseas by default, which can be slow in China. You can switch to the Alibaba Cloud
> mirror.
>
> Tutorial: [Configure Alibaba Cloud Maven Mirror](https://www.runoob.com/maven/maven-repositories.html)

- Build commands:

**(1) On Windows:**

```
Double-click the build.cmd script to build and package
```

**(2) On Linux/macOS:**

```
git clone https://github.com/camilesing/datapoly.git datapoly
cd datapoly/
sh ./build.sh
# Or debug the integrated environment: ship a debug UI in the jar, then use Vue.js devtools
sh ./build.sh debug
```

**(3) With Docker:**

```
git clone https://github.com/camilesing/datapoly.git datapoly
cd datapoly/
sh ./docker-maven-build.sh
# Or debug the integrated environment: ship a debug UI in the jar, then use Vue.js devtools
sh ./docker-maven-build.sh debug
# Or debug with docker compose: the UI is baked into the manager jar, so rebuild the images
# before recreating the containers (docker compose up -d alone does not rebuild images)
sh build-docker/build_and_push_image.sh debug
# On a macOS dev machine add the override file explicitly (it is not merged automatically);
# see section 5 of build-docker/install/README.md
cd build-docker/install && docker compose up -d
```

> Migration note: the Docker build runs as the host uid:gid, so new files are not owned by root. On Linux,
> a workspace that was built with the older scripts (root inside the container) still has root-owned
> files among its build outputs (the `target/` directories, etc.) and under `~/.m2`: before the first run of
> the new scripts, run `sudo chown -R "$(id -u):$(id -g)" . ~/.m2` once from the repository root (`.` is
> that checkout, entered by the `cd datapoly/` above), or clean and writes to the local repository fail
> with permission errors. Docker Desktop on macOS and fresh CI environments have no such files and are
> not affected.

**(4) Host extension assembly (optional):**

Host-specific extensions can be maintained under the top-level `datapoly-extension/` directory (a standalone
git repository, excluded by .gitignore and never committed to the host repo): `backend/` holds Maven extension
modules and `front/` holds extension UI (bundled into the management UI via the webpack `@extension` alias).

```
# The extension repository is a standalone git repo; clone it under the host root by hand
# (build scripts never pull it automatically — update it yourself via git pull)
git clone <extension-repository-url> datapoly-extension

# Assemble extensions only: build backend modules (host JDK 25 required, below 25 not supported, compile target 25)
# and drop the jars into lib-extra/
sh build-extension.sh

# Or run the regular build: extension assembly runs first, then the UI build and mvn package
sh build.sh
# Build the three images with the extension baked in and retag them :latest
sh build-docker/build_and_push_image.sh
```

The assembly step runs when `datapoly-extension/` already exists: the
extension jars then ship with the release into `lib/common`, on the runtime classpath of manager / executor /
gateway; otherwise the step is skipped and pure OSS builds are unaffected.

The multi-stage root `Dockerfile` (`docker build -t datapoly:latest .`) works the same way: when `datapoly-extension/` is
in the build context, the image runs the same `build-extension.sh` on JDK 25 inside the build stage (no host JDK needed), so
the extension jars come from the same build as the extension UI pages built in the image instead of possibly stale jars from
the host's `lib-extra/`; without the directory in the context it is a pure OSS build.
How an extension plugs into the login page and login sessions is covered in [login-extension.md](login-extension.md).

> Debug builds are for local debugging only and must never be published; rebuild without the argument to restore
> the production UI.

## 2. Installation & Deployment

(1) After building, a packaged file named `datapoly-release-x.x.x.tar.gz` will be generated in the `datapoly/target/`
directory. Copy it to a machine with JRE installed and extract it.

(2) A docker-compose based one-click installation is available for networked Linux environments (x86; for ARM you need
to build the images yourself). See: [build-docker/install/README.md](../../build-docker/install)

> Timezone convention: the deployment uses Beijing time (Asia/Shanghai) everywhere. The compose MySQL starts with
> `--default-time-zone=+08:00`, matching the JDBC `serverTimezone=Asia/Shanghai` and the container `TZ=Asia/Shanghai`.
> Keep the same alignment with a self-managed database (MySQL session timezone `+08:00`); otherwise `TIMESTAMP`
> columns read back with an 8-hour shift.
>
> The values above are the JDBC connection **defaults**. Two MySQL connection settings are decided by the deployment
> environment through environment variables (the three services read the same set):
>
> | Environment variable | Default | Meaning |
> |---|---|---|
> | `MYSQLDB_SERVER_TIMEZONE` | `Asia/Shanghai` | JDBC `serverTimezone`. Set it when deploying in another zone and keep the database session timezone aligned (a compose deployment must also change MySQL's `--default-time-zone`) |
> | `MYSQLDB_USE_SSL` | `false` | JDBC `useSSL`. Keep it off for intranet/demo deployments; set `true` when the database requires TLS |
>
> The JDBC URL no longer carries `allowMultiQueries`: only single statements run against the metadata store (Liquibase and
> MyBatis both send them one by one), so the upgrade is not affected. compose does not forward these two variables by
> default; add them to the services' `environment` in an override file when they really need to change.

> **Management port (actuator, upgrade note)**: each service has a dedicated actuator management port — manager `18090`,
> gateway `18091`, executor `18092` (`management.server.port` in each service's `application.yaml`; the environment variable
> `DATAPOLY_MANAGEMENT_PORT` overrides it per service — on one host the values must differ per service).
>
> - It serves `health` / `info` / `metrics` **without authentication**, for exactly two purposes: the manager topology page
>   reads each node's CPU/memory/disk metrics through it (every service publishes its management port with its Eureka
>   registration), and container / K8s liveness and readiness probes.
> - **It must stay internal**: never publish it through a load balancer, ingress or gateway route. compose publishes only
>   gateway port 8091, and the image's `EXPOSE` does not include the management port.
> - **Upgrade note**: `/actuator/**` moved to the management port as a whole and no longer exists on the service ports
>   (8090/8091/8092). Container / K8s probes and metrics scrapers that used
>   `http://<host>:<service-port>/actuator/health` must target `http://<host>:<management-port>/actuator/health`
>   instead (executor: `18092`).
> - The executor probe no longer needs the `X-DATAPOLY-Gateway-Token` header: the management port is a separate child
>   context that does not pass through `GatewaySourceFilter`, and the probing source need not be in
>   `DATAPOLY_EXECUTOR_GATEWAY_TRUSTED_CIDRS` either.

> **CORS is off by default (manager and gateway, upgrade note)**: the origin whitelist `DATAPOLY_CORS_ALLOWED_ORIGINS`
> defaults to empty, i.e. CORS is disabled — until origins are configured, neither the manager nor the gateway allows any
> origin: preflight requests are rejected (403) and other cross-origin requests carry no `Access-Control-Allow-Origin`
> (on the gateway they are answered with 403 as well), so the browser refuses. Same-origin access (the built-in UI through
> gateway port 8091) is unaffected. The previous default was `*` (any origin allowed): **deployments that relied on it must
> configure origins before upgrading**. For a cross-origin integration (a third-party front end calling DataPoly APIs
> directly) set:
>
> ```
> # comma-separated exact origins (scheme + host + port)
> DATAPOLY_CORS_ALLOWED_ORIGINS=https://console.example.com,https://bi.example.com:8443
> ```
>
> The manager, the gateway and the executor all read this variable and allow the same whitelist once it is set; an explicit
> `*` is what re-enables every origin. Browser cross-origin requests all pass through the gateway, which rejects them while
> no origin is configured — they never reach the executor behind it.

(3) Bare-metal deployment:

- Step 1: Prepare a MySQL 5.7+ or PostgreSQL 11+ database

> When using MySQL, set `DB_TYPE` to `mysql` in `config.ini` and configure the `MYSQLDB_` prefixed parameters;
>
> When using PostgreSQL, set `DB_TYPE` to `postgres` in `config.ini` and configure the `PGDB_` prefixed parameters.
>
> The database session timezone must match the application: set `default-time-zone='+08:00'` on MySQL
> (`timezone = 'Asia/Shanghai'` on PostgreSQL), aligned with the JDBC `serverTimezone=Asia/Shanghai` (the default; change it
> through the environment variable `MYSQLDB_SERVER_TIMEZONE`) as Beijing time.

> **Credentials do not go into config.ini (Linux).** `bin/datapolyctl.sh` exports only the whitelisted keys (ports,
> addresses, `DB_TYPE`, ...); credentials such as `DATAPOLY_ADMIN_PASSWORD`, `DATAPOLY_GATEWAY_TOKEN`,
> `DATAPOLY_REDIS_PASSWORD` and `DATAPOLY_DS_AES_KEY` must be injected by the shell that starts the service
> (`export`, or `env DATAPOLY_ADMIN_PASSWORD=... sh bin/datapolyctl.sh start manager`) — values written into config.ini are not read.
> The Windows `*_startup.cmd` scripts read config.ini in full, so the two platforms differ here.

- Step 2: Modify the `datapoly-release-x.x.x/conf/config.ini` configuration file

```
# Host address of the manager node. If gateway and executor nodes
# are not on the same machine as manager, configure the manager IP here.
MANAGER_HOST=localhost


# Manager port
MANAGER_PORT=8090

# Executor port
EXECUTOR_PORT=8092

# Gateway port
GATEWAY_PORT=8091


# Database type: mysql or postgres
DB_TYPE=mysql

# MySQL host address
MYSQLDB_HOST=192.168.1.100
# MySQL port
MYSQLDB_PORT=3306
# MySQL database name
MYSQLDB_NAME=datapoly
# MySQL username
MYSQLDB_USERNAME=root
# MySQL password
MYSQLDB_PASSWORD=123456

# PostgreSQL host address
PGDB_HOST=192.168.1.100
# PostgreSQL port
PGDB_PORT=5432
# PostgreSQL database name
PGDB_NAME=datapoly
# PostgreSQL username
PGDB_USERNAME=postgres
# PostgreSQL password
PGDB_PASSWORD=123456


# JSON serialization timezone
JSON_TIMEZONE=Asia/Shanghai

# Whether to encrypt datasource credentials at rest
DATAPOLY_DS_ENCRYPT=false

# Externally configured gateway/manager addresses, empty by default
# DATAPOLY_MANAGER_URL=http://www.example.com:8090
# DATAPOLY_GATEWAY_URL=http://www.example.com:8091
# Both addresses (v1.6.0) are also editable at runtime in the UI — System Settings - External URL — which writes
# the gatewayUrl/managerUrl system params; the page setting wins over these two variables, and both win over the
# Nacos-discovered address. A saved change takes effect immediately, no restart needed.

# Login session lifetime in seconds, 604800 = 7 days by default. Login state is persisted (table
# DATAPOLY_LOGIN_TOKEN, migration log-v1.7.0), so restarting the manager no longer logs everyone out; the
# lifetime is absolute — it runs from the moment the session was issued and activity never extends it. Logout,
# a password change and the startup/nightly sweep delete rows, which ends sessions at once.
# DATAPOLY_SECURITY_LOGIN_TOKEN_TTL_SECONDS=604800
```

> DataPoly's cache supports distributed Hazelcast or Redis. In the `application.yml` configuration file under
> `conf/{manager,executor}/`, you can configure Redis caching as follows. The default is Hazelcast (note: the cache
> configuration must be consistent between manager and executor; the gateway context has no cache beans, so
> `conf/gateway/application.yaml` carries no cache settings).

```
datapoly:
  cache:
    hazelcast:
      # Whether to enable Hazelcast caching
      enabled: false
    redis:
      # Whether to enable Redis caching. When enabled, configure the Redis info below
      enabled: true
      # Not needed in sentinel mode
      host: 127.0.0.1
      # Not needed in sentinel mode
      port: 6379
      password: 123456
      database: 0
      pool:
        min-idle: 1
        max-idle: 8
        max-active: 8
        max-wait: -1
        time-between-eviction-runs: -1
      # Remove the entire sentinel node in non-sentinel mode
      sentinel:
        # Configure master in sentinel mode
        master: mymaster
        # Configure nodes in sentinel mode
        nodes: 127.0.0.1:26379,127.0.0.1:26380,127.0.0.1:26381
```

- Step 3: For multi-node deployment, distribute `datapoly-release-x.x.x` to other host nodes. For single-node
  deployment, skip this step.

- Step 4: Start the services

> On Windows, start the services in the following order by double-clicking the scripts:

Start the manager service: `bin/manager_startup.cmd`

Start the executor service: `bin/executor_startup.cmd`

Start the gateway service: `bin/gateway_startup.cmd`

> On Linux/macOS, start the services in the following order:

Start the manager service: `sh bin/datapolyctl.sh start manager`

Start the executor service: `sh bin/datapolyctl.sh start executor`

Start the gateway service: `sh bin/datapolyctl.sh start gateway`

## 3. Access the System

After startup, access the system via `http://<MANAGER_HOST>:<MANAGER_PORT>`.

Login username: ```admin```  Login password: ```DataPoly@123456```

> These are factory demo credentials. Change the admin password after first login, and see
> [SECURITY.md](../../SECURITY.md) before exposing the service to a network.

## 4. JVM options (JAVA_OPTS)

The release launchers (`bin/datapolyctl.sh`, `bin/*_startup.cmd`) and the container launcher ship a default set of JVM
options: a 4G heap with a 1G young generation (`-server -Xms4096m -Xmx4096m -Xmn1024m …`). The environment variable
`JAVA_OPTS` adjusts it to the machine; it has one rule only:

> **When `JAVA_OPTS` is non-empty it REPLACES the built-in default options entirely (it is not appended); when it is unset
> or empty the behavior is exactly what it used to be.**

```
# small host (the default 4G heap does not fit)
JAVA_OPTS="-Xmx512m" sh bin/datapolyctl.sh start manager

# large host (export it first, or put it into Environment= of a systemd unit)
export JAVA_OPTS="-Xmx16g -XX:+UseZGC -Djava.awt.headless=true -Dfile.encoding=UTF-8"
sh bin/datapolyctl.sh start manager
```

- Because it is a replacement, bring the non-memory options of the built-in default (`-XX:+DisableExplicitGC`,
  `-Dfile.encoding=UTF-8`, …) along in `JAVA_OPTS` when you need them; to change only the heap sizes, copy the default line
  and edit the numbers.
- Do not wrap the value in quotes: the launcher splits it on whitespace and passes the pieces to `java` one by one. Quotes are
  not parsed a second time, so **a single option must not contain spaces**.
- Windows: `set JAVA_OPTS=...` in the same command window before starting the `.cmd`, or put it into `conf/config.ini` (the
  `*_startup.cmd` scripts turn every config.ini key into an environment variable).
- compose: put it into `install/.env` (e.g. `JAVA_OPTS=-Xmx2g`); the three application containers share it. To give one service
  its own value, set `environment.JAVA_OPTS` of that service in an override file.
- `JAVA_OPTS` is an environment variable of each service process: on one host where the three services share one shell
  environment, it applies to all of them.

## 5. Client IP of the login lockout (DATAPOLY_TRUSTED_PROXY_CIDRS)

The consecutive-failure lockout of `/user/login` counts per client IP. The peer address the manager sees is whoever connects to
it directly: the gateway when the request came through it, or the proxy when an Nginx / load balancer sits in front. Without
distinguishing them, every browser login shares one lockout key, so one source typing wrong passwords locks everybody out.

The environment variable `DATAPOLY_TRUSTED_PROXY_CIDRS` (comma-separated CIDRs) declares which peers are trusted
gateways / reverse proxies: only when the peer address falls inside these networks does the manager trust the
`X-DATAPOLY-Client-IP` header it wrote and use that client IP as the lockout key; every other source is keyed by its peer
address.

| Deployment | Recommended value |
|---|---|
| compose | Already defaults to the compose subnet `172.28.0.0/24` (the gateway container reaches the manager inside it); override it through `install/.env` only when the subnet was changed (the macOS override file uses `172.32.0.0/24`) or another reverse proxy sits in front |
| bare metal, manager and gateway on one host | `127.0.0.1/32` (plus the real subnets — with several hosts, the network of the gateway) |
| Nginx / SLB in front of the manager | the proxy address or subnet, after making sure the proxy writes the real client IP into `X-DATAPOLY-Client-IP` |

Empty (the default) means the header is never trusted and the peer address is always used. List only the networks of real
gateways / reverse proxies: any source inside a listed network can forge a lockout key through this header.

### The debug event stream (SSE)

The manager pushes the debug trace over SSE (`GET /api/v1/assignment/debug/session/{id}/events/stream`; its authentication is a one-shot ticket in the query, outside the session token's reach). A reverse proxy in front of the manager must **not buffer** that path and must read-timeout beyond the script timeout — nginx: `proxy_buffering off;` (the manager already sends `X-Accel-Buffering: no`), `proxy_read_timeout` above the longest script timeout; the path takes no `Authorization` header.
