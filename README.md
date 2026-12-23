# MarineLens

**海洋生物识别与调查资料管理系统**

MarineLens 是一个集水下图片管理、多模型目标检测、结果对比、人工复核与统计导出于一体的 Web 应用。用户可以按调查组织图片，使用不同检测模型识别海洋生物，修正预测结果，并将图片、标注和统计资料保存、查询与导出。

项目采用前端、业务后端和算法服务分离的架构，支持本机 CPU 推理，也可以将算法服务独立部署到 GPU 环境。项目源于《软件工程原理与实践》课程，面向海洋生物图片识别、模型比较和调查资料整理等使用场景。

[快速开始](#快速开始) · [本地开发](#本地开发) · [模型与数据](#模型与数据) · [项目文档](#项目文档)

## 主要功能

| 功能 | 说明 |
| --- | --- |
| 调查与图片管理 | 创建、编辑、删除调查，记录日期、地点和说明；批量上传图片，查看及删除调查影像 |
| 多模型识别 | 选择一个或两个检测模型，按图片与模型创建独立后台任务，查看运行状态、失败原因并重试 |
| 识别结果与对比 | 展示目标框、类别、置信度和处理耗时，支持同一图片的双模型结果并排比较 |
| 人工复核 | 调整检测框、修改类别、删除误检、补充漏检，保存草稿或确认结果，保留原始预测和复核版本 |
| 查询、统计与导出 | 按调查、模型、类别、时间、任务状态等筛选；按原始预测或复核结果统计，导出 CSV、JSON 和标注图片组成的 ZIP |
| 模型库与排行榜 | 查看模型及权重版本、运行状态和评测来源；支持单指标、指定类别 AP 和自定义权重的综合排名 |
| 账号与管理后台 | 邮箱验证注册、登录审批、密码找回、个人资料；管理员管理普通账号、模型信息及权重 |
| 社区与消息 | 动态、博客、评论回复、关注、点赞、收藏及通知；好友申请、私聊、管理员联系与可配置的 AI 助手 |

图片上传支持 **JPEG / PNG**，单张不超过 **10 MB**、不超过 **2500 万像素**。上传时由 WWE-UIE 自动处理并保存为调查影像，后续预览、检测、复核和导出使用这份影像，像素尺寸保持一致。

## 使用流程

1. **注册或登录**：普通用户通过邮箱验证码注册；管理员由部署配置初始化。
2. **建立调查**：填写调查名称，可补充日期、地点和说明。
3. **上传图片**：将水下图片加入调查，等待图片处理完成。
4. **选择模型**：在工作台、模型库或排行榜中选择模型，设置置信度并开始识别。
5. **查看与对比**：在识别记录中查看结果，比较同一图片上不同模型的预测。
6. **人工复核**：检查类别及检测框，保存草稿或确认复核。
7. **统计与导出**：选择原始预测或复核结果，导出调查资料。

调查、图片、任务和复核资料按账号隔离。统计按结果记录累计，同图多个模型会产生多份结果；潜水员默认不计入生物数量，统计时可按需包含。

## 系统结构

```mermaid
flowchart LR
    Browser[浏览器 / Vue] -->|REST API| Backend[业务后端 / Spring Boot]
    Backend --> Database[(MySQL)]
    Backend --> Storage[图片与导出文件]
    Backend -->|HTTP 图片处理与推理| Algorithm[算法服务 / FastAPI]
    Algorithm --> Weights[检测权重 / WWE-UIE 权重]
    Evaluation[离线评测结果] -->|登记与导入| Backend
```

| 部分 | 技术 | 职责 |
| --- | --- | --- |
| 前端 | Vue 3、TypeScript、Vite、Element Plus、ECharts | 图片展示、任务操作、框编辑、模型比较与业务页面 |
| 业务后端 | Java 17、Spring Boot、MySQL、Flyway | 账号权限、调查资料、文件存储、任务调度、复核与评测管理 |
| 算法服务 | Python 3.12、FastAPI、PyTorch、Ultralytics | 图片处理、模型加载、统一推理及权重校验 |
| 部署 | Docker Compose、Nginx；HTTPS 可选 Caddy | 服务编排、静态页面、API 代理与持久化存储 |

浏览器通过业务后端访问系统。算法服务通过 HTTP 接收图片，不要求与后端共享图片目录；模型权重存放在算法服务的权重目录，业务记录保存于 MySQL。

## 快速开始

以下使用仓库提供的 **Docker Compose CPU 部署**。需要安装 Docker Engine、Docker Compose v2 和 Python 3；Python 仅用于运行权重下载脚本。使用已有权重识别图片无需下载训练数据集。

### 1. 获取代码与配置

```bash
git clone https://github.com/marinelens-lab/marinelens.git
cd marinelens
cp deploy/.env.example deploy/.env
```

编辑 `deploy/.env`：

| 配置项 | 用途 |
| --- | --- |
| `MYSQL_ROOT_PASSWORD`、`DB_PASSWORD` | 必填，分别设置数据库 root 和应用账号密码 |
| `ALGORITHM_TOKEN`、`IMPORT_TOKEN` | 必填，分别用于内部算法调用和评测导入，设置独立的随机值 |
| `MARINELENS_ADMIN_USERNAME`、`MARINELENS_ADMIN_PASSWORD` | 需要管理员账号时一并填写；首次启动自动创建，用户名应尚未被普通用户注册 |
| `ML_EMAIL_SMTP_USERNAME`、`ML_EMAIL_SMTP_PASSWORD` | 注册、邮箱验证和密码找回需要；填写发件邮箱与 SMTP 授权码 |
| `ML_EMAIL_SMTP_HOST`、`ML_EMAIL_SMTP_PORT` | SMTP 服务器，默认使用 QQ 邮箱的 SMTPS 连接 |
| `MARINELENS_HTTP_BIND`、`MARINELENS_HTTP_PORT` | 网站监听地址及端口，默认 `0.0.0.0:8088`；仅本机访问时将地址设为 `127.0.0.1` |
| `MARINELENS_WEIGHTS_DIR` | 可选，独立权重目录，建议填写绝对路径；默认使用仓库下的 `weights/` |

系统没有预置的登录账号和密码。管理员初始化配置用于创建账号，已存在账号的密码通过账号管理功能维护。

### 2. 下载模型权重

在仓库根目录运行：

```bash
python3 scripts/download_weights.py --model-dir weights
```

脚本下载三个 RUOD 检测模型、相应元数据、注册表和 WWE-UIE 增强权重，校验文件大小与 SHA256，并复用已有的正确文件。如设置了独立权重目录，下载目录应与 `MARINELENS_WEIGHTS_DIR` 指向同一位置。

增强权重来自作者的公开下载地址，检测权重来自项目的 GitHub Release。下载、离线安装与文件冲突处理见[权重安装说明](docs/模型权重下载.md)。

### 3. 构建并启动

以下命令在同一个 Bash 终端中执行：

```bash
compose() {
  docker compose --env-file deploy/.env -f deploy/compose.yaml "$@"
}

compose config --quiet
compose build
compose run --rm --no-deps --user 0 algorithm chown -R 10002:10002 /weights
compose up -d --wait
compose ps
```

`/weights` 对应上一节准备的宿主机权重目录。算法容器以 `10002:10002` 运行，设置目录权限后才能通过管理后台新增权重。首次启动时，Flyway 自动创建数据库表。

### 4. 登记权重与评测

首次使用新数据库时，在同一终端中导入项目随附的三份评测文件，同时登记对应权重：

```bash
for model in yolov8s yolo11s rtdetr-l; do
  compose exec -T backend sh -c '
    curl -fsS -H "X-Import-Token: $IMPORT_TOKEN" \
      -H "Content-Type: application/json" --data-binary @- \
      http://127.0.0.1:8080/api/import
  ' < "docs/evidence-gpu/partial-results/$model-evaluation.json" || break
done
```

访问 **<http://localhost:8088>**，注册或使用初始化的管理员账号登录，在模型库确认模型状态后即可创建识别任务。权重文件已下载与数据库已登记是两个步骤，两者都完成后模型才能用于识别。

MySQL 数据及调查文件保存在独立 Docker 数据卷中，模型文件保存在挂载的权重目录。查看服务日志或停止服务：

```bash
compose logs --tail=100 backend algorithm
compose down
```

域名、HTTPS、持久化及部署维护说明见 [Docker 部署文档](deploy/README.md)。

## 本地开发

本地开发使用 Java 17、Maven 3.9+、Node.js 20.19+、Python 3.12 和 MySQL 8.4。以下为 Linux / WSL 的基础步骤。

### 安装依赖

在仓库根目录创建 Python 环境，安装 CPU 推理依赖并构建应用：

```bash
python3 -m venv .venv
source .venv/bin/activate
python -m pip install torch==2.6.0 torchvision==0.21.0 --index-url https://download.pytorch.org/whl/cpu
python -m pip install -r algorithm/requirements.txt
npm --prefix frontend ci
npm --prefix frontend run build
mvn -f backend/pom.xml -B package
cp .env.example .env
```

### 配置数据库与路径

在 MySQL 中创建应用数据库和专用账号，示例密码请替换为自己的密码：

```sql
CREATE DATABASE marinelens CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 'marinelens'@'127.0.0.1' IDENTIFIED BY 'replace_with_your_password';
GRANT ALL ON marinelens.* TO 'marinelens'@'127.0.0.1';
```

根目录 `.env` 用于本地开发，`deploy/.env` 用于 Docker 部署。请在根目录 `.env` 中配置：

- `DB_URL`、`DB_USER`、`DB_PASSWORD`：与本机数据库地址、端口和专用账号一致。
- `JAVA_HOME`、`PYTHON`：本机 JDK 17 和 Python 虚拟环境的绝对路径；`PYTHON` 指向刚创建的 `.venv/bin/python`。
- `MODEL_DIR`、`MODEL_MANIFEST`、`STORAGE_DIR`：权重目录、注册表路径及调查文件目录，建议使用绝对路径。
- `ALGORITHM_TOKEN`、`IMPORT_TOKEN` 及 SMTP 配置：作用与 Docker 配置相同；管理员和 AI 助手按需启用。

### 下载权重并运行

```bash
python scripts/download_weights.py
bash scripts/dev.sh
```

脚本启动算法服务、后端和前端，默认访问 **<http://localhost:5173>**。后端默认端口 `8080`，算法服务默认端口 `8000`。在另一个已激活同一 Python 环境的终端中登记权重与评测：

```bash
python scripts/download_weights.py --import-evaluations
```

`Ctrl+C` 停止本次启动的服务。`scripts/start_local.sh` 和 `start.cmd` 适用于已经配置好配套本地 MySQL 工具的开发环境；自行管理数据库时使用 `scripts/dev.sh`。

GPU 推理需要安装与设备及 CUDA 环境匹配的依赖，再配置 `INFERENCE_DEVICE` 和算法服务地址。仓库提供的 Docker 基础配置使用 CPU。环境变量及独立进程启动说明见[运行与配置](docs/运行与配置.md)。

## 模型与数据

### 检测模型

| 模型 | 适配器 | 检测类别 |
| --- | --- | --- |
| YOLOv8s | Ultralytics `YOLO` | RUOD 十类 |
| YOLO11s | Ultralytics `YOLO` | RUOD 十类 |
| RT-DETR-l | Ultralytics `RTDETR` | RUOD 十类 |

检测服务使用在 RUOD 上训练的项目权重。模型库分别展示运行可用状态与评测状态，任务记录实际使用的权重版本与文件指纹。管理员可以通过已有 YOLO / RT-DETR 适配器扩展兼容模型；其他框架需要增加推理适配，并保持系统约定的检测输出格式。

WWE-UIE 是上传流程中的图像增强组件，增强权重与检测模型权重分别管理。

### 类别与数据划分

| ID | 类别 | 英文标注 |
| ---: | --- | --- |
| 0 | 海参 | `holothurian` |
| 1 | 海胆 | `echinus` |
| 2 | 扇贝 | `scallop` |
| 3 | 海星 | `starfish` |
| 4 | 鱼类 | `fish` |
| 5 | 珊瑚 | `corals` |
| 6 | 潜水员 | `diver` |
| 7 | 乌贼 / 墨鱼 | `cuttlefish` |
| 8 | 海龟 | `turtle` |
| 9 | 水母 | `jellyfish` |

项目训练与评测使用清理后固定的 RUOD 划分：训练集 **6822** 张、验证集 **1706** 张、测试集 **4200** 张。数据清理、划分与统一评测规则见[数据与评测](docs/数据与评测.md)。数据集本体不包含在仓库中。

<details>
<summary>查看 RUOD 基线评测结果</summary>

| 模型 | mAP@0.5 | mAP@0.5:0.95 | Precision | Recall | 平均单图耗时 |
| --- | ---: | ---: | ---: | ---: | ---: |
| YOLOv8s | 82.03% | 58.18% | 72.61% | 80.03% | 10.32 ms |
| YOLO11s | 82.65% | 58.73% | 74.65% | 79.89% | 11.48 ms |
| RT-DETR-l | 84.34% | 61.71% | 52.13% | 89.42% | 23.95 ms |

测试条件为同一 RUOD 测试集、640 输入、FP32、batch 1、RTX 4080 SUPER。AP 使用统一 COCO 评测协议；Precision / Recall 在置信度 0.25、匹配 IoU 0.5 的工作点计算。耗时包含预处理、前向推理及后处理，排除上传、排队、读盘和模型加载；结果来自单随机种子训练。

榜单精度来自固定测试集离线评测，上传图片的处理耗时来自实际运行。表中测试条件与网站默认的 CPU 推理及上传增强流程不同，不能直接用该耗时估算网站的整条请求耗时。各类别 AP50–95、训练配置和完整评测元数据见 [YOLOv8s](docs/evidence-gpu/partial-results/yolov8s-evaluation.json)、[YOLO11s](docs/evidence-gpu/partial-results/yolo11s-evaluation.json) 和 [RT-DETR-l](docs/evidence-gpu/partial-results/rtdetr-l-evaluation.json)。

</details>

## 可选配置

### 管理员与账号

管理员账号通过 `MARINELENS_ADMIN_USERNAME` 和 `MARINELENS_ADMIN_PASSWORD` 初始化，可管理普通账号、模型信息、权重及用户会话。普通用户通过邮箱验证码注册，可在个人主页管理资料、邮箱和密码。

同一账号已有活跃会话时，新登录需要由原会话确认；旧会话允许登录后会退出。邮箱验证码、密码找回与换绑邮箱依赖部署时配置的 SMTP 服务。

### AI 助手

AI 助手使用可配置的 OpenAI Chat Completions 兼容服务，在对应启动方式的 `.env` 中设置：

```dotenv
ML_CHAT_AI_BASE_URL=https://api.deepseek.com
ML_CHAT_AI_MODEL=deepseek-chat
ML_CHAT_AI_API_KEY=
```

基础地址不包含 `/chat/completions`，配置后重启后端。AI 助手会将所需的近期对话发送给所配置的服务商，结合随附的[操作手册](backend/src/main/resources/ml-chat-guide.md)回答使用问题；未配置密钥时，其他业务功能仍可运行。

## 目录结构

```text
marinelens/
├── frontend/     # Vue 页面、图片展示与交互
├── backend/      # 业务接口、数据库迁移、权限与任务调度
├── algorithm/    # 图片增强、模型适配、推理与评测
├── configs/      # 模型配方、权重清单与配置示例
├── deploy/       # Docker Compose、镜像构建与网关配置
├── scripts/      # 开发启动、下载、训练、评测和检查工具
└── docs/         # 设计、API、部署说明与测试资料
```

## 开发检查

安装相应开发依赖后，在仓库根目录执行：

```bash
mvn -f backend/pom.xml test
npm --prefix frontend run build
python -m pip install -r algorithm/requirements-dev.txt
python -m pytest -q algorithm/tests
python scripts/test_download_weights.py -v
```

接口与浏览器测试需要单独准备测试数据库和服务环境。测试脚本及环境说明见[测试文档](docs/第一阶段验收.md)。

## 项目文档

- [需求、系统架构与数据库设计](docs/需求与设计.md)
- [REST API 与数据约定](docs/API.md)
- [本地运行与环境配置](docs/运行与配置.md)
- [Docker 与 HTTPS 部署](deploy/README.md)
- [权重下载、校验与登记](docs/模型权重下载.md)
- [数据准备与统一评测](docs/数据与评测.md)
- [训练及权重接入](docs/GPU服务器交接.md)
- [应用操作手册](backend/src/main/resources/ml-chat-guide.md)

## 致谢与资源

- [RUOD](https://github.com/xiaoDetection/RUOD)：水下目标检测数据集。
- [Ultralytics](https://github.com/ultralytics/ultralytics)：YOLO 与 RT-DETR 推理接口。
- [RT-DETR](https://github.com/lyuwenyu/RT-DETR)：实时目标检测方法。
- [WWE-UIE](https://github.com/chingheng0808/WWE-UIE)：水下图像增强实现与预训练权重。
- [COCO](https://cocodataset.org/dataset/detection-eval.htm)：目标检测评测协议。

第三方代码、权重和数据集遵循各自的许可及使用条款。界面摄影与素材署名见[素材来源](docs/task1/设计与素材来源.md)。
