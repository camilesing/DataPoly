#!/bin/sh
# SPDX-License-Identifier: LicenseRef-MITNC-1.1
# Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE

# compose 一键部署入口：直接执行 docker compose up（只使用 docker-compose.yml）。
# 仓库内的 macOS 本地覆盖不会自动合并，本地调试需显式叠加：
#   docker compose -f docker-compose.yml -f docker-compose.macos.yaml up -d
# （历史上这里曾先经 docker-prefetch-images.sh 预取镜像再 up，但该脚本从未入库，
#   调用一直靠 || 兜底静默跳过；如需内网镜像加速，请在宿主侧自行预取或配置
#   registry mirror，compose 会优先命中本地已有镜像。）
set -e

cd "$(dirname "$0")"

docker compose up "$@"
