# lib-extra — 宿主扩展运行投放目录

发行版装配（`datapoly-dist/src/main/assembly/package.xml`）的宿主投放点：构建发行版时，
本目录下所有 `*.jar` 被打进 `lib/common/`，进而进入 manager / executor / gateway 的运行时
classpath（三服务的 `bin/datapolyctl.sh` 均以 `lib/common/*` 通配加载）。

宿主扩展（根目录 `datapoly-extension/`，已被 `.gitignore` 排除，独立 git 仓库）构建后的产物由入库脚本
`build-extension.sh` 自动投放到这里——`build.sh` / `docker-maven-build.sh` 会先调用它：本地已有 `datapoly-extension/`
目录时即构建 backend（宿主机 JDK 25，低于 25 不可用）并投放本目录，脚本不做 git 拉取（仓库由使用者自行克隆/更新），
目录不存在则无操作（纯开源构建零影响）。本地一键入口仍是 `dev-local/dev.sh`（薄包装：注入 env.sh 后转发）。第三方额外 jar 也可手工投放。

- 仅 `*.jar` 参与装配；本文件与 `.gitkeep` 只占位，保证目录在干净 clone 中恒存在。
- 清理口径：`build-extension.sh` 只删除**上次由它投放**的 jar（文件名逐行记在被忽略的 `lib-extra/.deployed.list`，
  每次投放前按清单删除、随后重建清单），手工投放的第三方 jar 不在清单里，原样保留；与本脚本投放物同名时
  会被覆盖并记入清单。
- 手工清理（回归纯开源构建）：`rm -f lib-extra/*.jar lib-extra/.deployed.list`
- 清空后重新 `mvn clean package`（或 `./build.sh`）即为不含投放物的纯开源发行版。