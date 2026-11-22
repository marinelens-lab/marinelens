# MarineLens · 海洋生物识别与调查资料管理系统

《软件工程原理与实践》本科课程项目。Vue 前端、Spring Boot 业务后端、MySQL 数据库和 FastAPI 算法服务，支持调查图片整理、模型选择、双模型对比、人工复核、统计和可追溯导出。

**当前为第一阶段：软件闭环与训练评测准备。** 正式 YOLOv8s、YOLO11s、RT-DETR-l 尚未完成本项目 RUOD 正式训练和统一评测，页面显示“待训练”，正式榜单不填示例分数。独立测试环境中的接口夹具与示例指标均标明人工来源。

## 当前机器快速启动

```bash
cd /mnt/f/marinelens
bash scripts/start_local.sh
```

访问 http://localhost:5173 ，自行注册账户。Ctrl+C 停止脚本启动的服务。源码保存在 F 盘，Java/MySQL/Python/前端依赖、数据库和日志在 `/home/shen/marinelens-runtime`。首次在新机器安装见[运行与配置](docs/运行与配置.md)；当前机器依赖已准备，不必重新下载模型或数据。

## 文档

- [第一阶段验收与运行证据](docs/第一阶段验收.md)
- [需求、用例、架构、ER图与业务口径](docs/需求与设计.md)
- [REST API、权限、分页、框坐标与导入](docs/API.md)
- [本地启动、依赖与环境变量](docs/运行与配置.md)
- [RUOD固定划分、训练配方与统一评测](docs/数据与评测.md)
- [GPU服务器交接：同步、安装、训练、恢复、评测与接入](docs/GPU服务器交接.md)
- [课程演示与成员分工模板](docs/演示与成员分工.md)
- [任务书](docs/任务书.md)与[实施计划](docs/实施计划.md)

## 仓库

```text
frontend/    Vue3 + TypeScript + Vite + Element Plus + ECharts
backend/     Java17 + Spring Boot + JdbcTemplate + MySQL + Flyway
algorithm/   FastAPI、统一模型适配、COCO AP与工作点P/R、单元测试
scripts/     启动、数据获取/转换/审计、训练/恢复、评测/注册/导入、系统验收
configs/     训练配方、权重注册示例、MySQL容器模板
docs/        设计、接口、测试证据、演示与GPU交接
```

正式模型统一使用 Ultralytics8.3.221。RUOD类别映射按实际标注核验为十类，其中 `corals` 为原始拼写、`diver` 归其他目标。数据集、权重、上传文件、环境密钥与运行日志不进入 Git。指标与权重独立版本化，算法文件实际就绪才允许推理。

## 主要验证命令

```bash
# 后端（先设置 JAVA_HOME 为 Java17）
cd backend && mvn -B package
# 前端
cd ../frontend && npm ci --no-audit --no-fund && npm run build
# Python 单元测试
cd ..
/home/shen/marinelens-runtime/venv/bin/python -m pytest -q algorithm/tests
# HTTP 系统测试前，另一个终端按演示文档启动隔离测试环境。
/home/shen/marinelens-runtime/venv/bin/python scripts/integration_test.py \
  --output /home/shen/marinelens-runtime/integration-results.json
```

完整实际命令、通过项、截图和CPU检查限制见验收文档。PyTorch GPU兼容、640输入显存、正式精度/速度和真实检测联调留待第二阶段，收到服务器环境后继续。

第三方来源： [RUOD](https://github.com/xiaoDetection/RUOD)、[Ultralytics](https://github.com/ultralytics/ultralytics)、[RT-DETR](https://github.com/lyuwenyu/RT-DETR)、[COCO评价](https://cocodataset.org/dataset/detection-eval.htm)。使用各项目相应许可与数据使用条款；本仓库未重新分发这些数据或权重。
