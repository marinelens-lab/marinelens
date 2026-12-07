# MarineLens Docker 部署

部署目录包含网站网关、Spring Boot 后端、CPU 算法服务和 MySQL 四个服务。MySQL 数据和调查图片使用独立的 Docker 数据卷。算法从服务器上的权重目录读取三个识别模型和 WWE-UIE。

## 首次启动

把 `deploy/.env.example` 复制为服务器上的 `deploy/.env`，设置文件权限为 `600`，并填入独立生成的 `MYSQL_ROOT_PASSWORD`、`DB_PASSWORD`、`ALGORITHM_TOKEN` 和 `IMPORT_TOKEN`。按需配置管理员、SMTP 和 AI 助手。公网注册和找回密码使用配置的 SMTP 邮箱。

在仓库根目录运行 `python3 scripts/download_weights.py --model-dir weights`，安装三个识别模型及 WWE-UIE 权重。可以把 `--model-dir` 改为独立目录，再将该目录的绝对路径写入部署配置的 `MARINELENS_WEIGHTS_DIR`。算法以 UID/GID `10002:10002` 运行，模型管理功能需要该目录可写。

Docker 的增强输入长边上限默认是 480 像素，可通过 `MARINELENS_WWE_UIE_MAX_SIDE` 在 128–640 之间调整。保存的增强图仍保留原像素尺寸。 [权重与参数](../docs/模型权重下载.md)

在仓库根目录选择启动方式。用于本机验证时，使用基础配置。

```bash
compose() { docker compose --env-file deploy/.env -f deploy/compose.yaml "$@"; }
```

公网部署时，在部署环境文件里设置 `MARINELENS_PUBLIC_HOST` 为公网域名或 IPv4 地址，并放行 TCP 80 和 443。HTTPS 配置使用 Caddy 签发并自动续期短期证书。公网请求通过 Caddy 访问，MySQL、后端和算法服务通过 Docker 网络通信。

```bash
cd /opt/marinelens-public/current
export DOCKER_CONFIG=/opt/marinelens-public/docker-config
compose() {
  docker compose --env-file /opt/marinelens-public/.env \
    -f deploy/compose.yaml -f deploy/compose.https.yaml "$@"
}
```

启动前检查配置并构建服务。权重目录专用于本项目时，可以用容器内的 `chown` 设置其权限。

```bash
compose config --quiet
for service in algorithm backend web; do
  compose build "$service" || exit
done
compose run --rm --no-deps --user 0 algorithm chown -R 10002:10002 /weights
compose up -d --wait
compose ps
```

构建时可通过 `--build-arg` 指定可用镜像源。算法支持 `DEBIAN_APT_MIRROR` 和 `PYTHON_PACKAGE_INDEX`，后端支持 `UBUNTU_APT_MIRROR`。

首次启动时，Flyway 会初始化数据库。正式评测登记通过后端容器本身访问完成。

```bash
for model in yolov8s yolo11s rtdetr-l; do
  compose exec -T backend sh -c '
    curl -fsS -H "X-Import-Token: $IMPORT_TOKEN" \
      -H "Content-Type: application/json" --data-binary @- \
      http://127.0.0.1:8080/api/import
  ' < "docs/evidence-gpu/partial-results/$model-evaluation.json" || exit
done
```

## 访问和维护

基础配置的网关默认监听 `8088`，可以通过 `MARINELENS_HTTP_BIND` 和 `MARINELENS_HTTP_PORT` 修改。HTTPS 配置使用标准的 80 和 443 端口。健康接口为网站地址下的 `/api/health`。

更新应用后执行 `compose up -d --build --wait`。MySQL、调查文件和 Caddy 的证书状态位于独立的 Docker 数据卷，容器重建后会继续使用。可通过 `compose ps` 和 `compose logs --tail=100 backend algorithm` 检查服务状态。
