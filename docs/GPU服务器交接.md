# GPU 服务器交接与第二阶段执行

本文件最初是第一阶段交付的操作手册，保留环境准备、训练和接入命令供迁移参考。**2026-11-23更新：三个模型已在新GPU服务器完成正式训练与统一评测。** 实际使用batch8、PyTorch2.8.0+cu128，训练和评测记录以[第二阶段进度](第二阶段进度.md)及其锁定配方为准；下文batch4、torch2.6是原准备方案，不能当作本次实际运行配置。无需重新训练即可使用已核验的正式权重。

凭据不要提交Git；迁移时先检查实际GPU、端口、磁盘和依赖，不把某台实例写死。服务器关机重启后需重新启动算法服务和SSH隧道，完成标记仅表示此前流水线成功，不表示重启后的服务仍存活。

## 资源与预算

建议单卡 24–32GB 显存、8 核以上 CPU、16GB 以上内存，可用磁盘至少 25GB，建议 50GB；三模型顺序训练。RUOD 原始与转换图片采用硬链接，训练缓存禁用。解压时同时保留分卷、合并包与原图占约 10GB；依赖、初始化、检查点与日志还需空间。当前 Linux CPU 训练仅验证 32 张/1 轮/160 输入，不能外推 GPU 正式耗时。

预先锁定首轮正式预算：三个模型相同固定划分、输入 640、batch=4、50 轮、seed=2026，使用各自 `configs/train.yaml` 配方，val best 选权重。YOLO 两个模型 SGD；RT-DETR AdamW。batch 比 Ultralytics 默认 nbs 小，框架会进行相应梯度累计；以实际 args.yaml 和 optimizer 日志为准。显存不足先全部统一 batch=2，并形成新的配置版本；只改变某模型 batch 会改变比较条件，应记录原因，不把差异当模型本质优势。

先各做 1 轮 smoke，再各做 **pilot 子集 5 轮**，据实际每轮时间、验证时间、显存和服务器单价估算完整成本：`总小时≈各模型完整训练估时之和+评测/联调预留`。先检查三模型的 loss 和有效参数更新，不把 smoke 精度当结论。正式训练前检查数据版本与可用预算，保留已确定配方，禁止用测试集挑训练参数。建议之后至少增加 seed=2027/2028 评估方差；首轮单种子结论须标注不确定性。没有稳定差异时不宣传场景互补。

## 代码和持久目录

本地未推送的提交应先同步给服务器。可以由用户自行 push 后在服务器 clone；也可直接 rsync 当前代码，无需推送远端。以下在本地 WSL 执行，先设置实际主机与端口：

```bash
export GPU_HOST='root@实际主机'
export GPU_PORT='实际端口'
ssh -p "$GPU_PORT" "$GPU_HOST" 'mkdir -p /root/MarineLens /root/autodl-tmp/marine'
rsync -av --exclude=.git --exclude=node_modules --exclude=target --exclude=dist \
  --exclude=.env --exclude='*.pt' --exclude=runtime --exclude=__pycache__ \
  -e "ssh -p $GPU_PORT" /mnt/f/marinelens/ "$GPU_HOST:/root/MarineLens/"
# 保留 Git 真实版本与验证脏状态；小体积 bundle 可补充 rsync 不含的 Git 历史。
git -C /mnt/f/marinelens bundle create /tmp/marinelens-code.bundle --all
scp -P "$GPU_PORT" /tmp/marinelens-code.bundle "$GPU_HOST:/root/marinelens-code.bundle"
```

如果需要服务器保留 Git 工作目录，建议从 bundle clone 到空目录后再同步工作树；不要对已有非空目录执行 clone。

```bash
# 服务器执行；路径按租赁平台持久数据盘实际位置调整。
git clone /root/marinelens-code.bundle /root/MarineLens-git
cd /root/MarineLens-git
export MARINE_DATA=/root/autodl-tmp/marine
mkdir -p "$MARINE_DATA"/{raw,weights/init,runs,eval,logs,serving}
df -h "$MARINE_DATA"
nvidia-smi
python3 --version
```

## Python 和 CUDA

建议 Python 3.12；当前锁定 PyTorch 2.6.0 + torchvision 0.21.0，GPU wheel 使用 CUDA 12.4。`nvidia-smi` 显示的是驱动支持的 CUDA 上限，并不要求 wheel 也使用那个版本。先识别具体 GPU 架构；如果新卡不支持此 PyTorch wheel，需要统一升级三个模型的运行环境并记录新评测协议/计时条件，不能混榜。安装前检查平台预装 torch 能否复用，避免占用系统盘。

```bash
python3 -m venv "$MARINE_DATA/venv"
source "$MARINE_DATA/venv/bin/activate"
python -m pip install --upgrade pip
python -m pip install torch==2.6.0 torchvision==0.21.0 --index-url https://download.pytorch.org/whl/cu124
python -m pip install -r algorithm/requirements.txt
python scripts/check_environment.py | tee "$MARINE_DATA/logs/environment.json"
python -m pip freeze > "$MARINE_DATA/logs/pip-freeze.txt"
```

环境检查必须显示 CUDA available=true，矩阵 smoke=32，无不兼容架构错误。不要因为驱动版本字符串较新就认为训练已经兼容。首轮训练三个模型统一 AMP=false（FP32），正式计时也强制 FP32。RT-DETR 关闭严格 deterministic，固定随机种子但不承诺逐位确定；其 CUDA grid_sample 与 AMP 匹配风险见锁定版本源码说明。YOLO 保持 deterministic=true。

## 数据准备：优先复用已核验数据

本地已有完整数据：`/home/shen/marinelens-ruod/ruod10`，固定版 ID `ruod10-4cb504717805aa09`。本地 WSL 可直接传输转换目录，避免再次下载；不包含缓存和旧 pilot 的实验权重。

```bash
# 本地 WSL；传输过程可能耗时，不影响已有原数据。
rsync -av --exclude='*.cache' -e "ssh -p $GPU_PORT" \
  /home/shen/marinelens-ruod/ruod10/ "$GPU_HOST:/root/autodl-tmp/marine/ruod10/"
```

服务器若需从作者源完整获取，使用下列替代路径（不要在已有输出目录再次转换）。下载脚本使用作者 release 两个分卷，curl 支持续传，保存 asset ID、尺寸、SHA256；若平台网络阻断 GitHub，可把已下载分卷或本地转换数据传入，不能改用来源不明的数据。

```bash
# 服务器；仅在未传入 ruod10 时执行。
python scripts/fetch_ruod.py --output "$MARINE_DATA/raw"
python scripts/prepare_ruod.py --raw "$MARINE_DATA/raw/RUOD" --output "$MARINE_DATA/ruod10" --workers 6 \
  | tee "$MARINE_DATA/logs/prepare-data.log"
# 两种数据传输路线都必须进行以下检查。
python scripts/data_manifest.py --data "$MARINE_DATA/ruod10" --full \
  | tee "$MARINE_DATA/logs/dataset-version.json"
python scripts/download_init.py --output "$MARINE_DATA/weights/init" \
  | tee "$MARINE_DATA/logs/initialization.log"
```

确认训练 6822、验证 1706、测试 4200，指纹 `4cb504717805aa0942736de23a1267f5b3b9d213b37023df01066e8f8e7894de`。不一致须先查明转换/下载/文件内容变化；禁止让三个模型使用不同清单。标注中真正拼写为 corals，潜水员为第 6 个内部 ID。

## Smoke、pilot 和正式训练

```bash
set -o pipefail
python scripts/model_smoke.py --init-dir "$MARINE_DATA/weights/init" \
  --image "$MARINE_DATA/ruod10/images/test/000001.jpg" \
  --output "$MARINE_DATA/logs/gpu-model-smoke.json" --device 0

for model in yolov8s yolo11s rtdetr-l; do
  python scripts/train.py --model "$model" --data "$MARINE_DATA/ruod10/ruod10_smoke.yaml" \
    --init-dir "$MARINE_DATA/weights/init" --project "$MARINE_DATA/runs/smoke" \
    --device 0 --smoke 2>&1 | tee "$MARINE_DATA/logs/$model-smoke.log"
done
# shell 中预先执行 set -o pipefail，避免 tee 隐藏训练失败。

for model in yolov8s yolo11s rtdetr-l; do
  python scripts/train.py --model "$model" --data "$MARINE_DATA/ruod10/ruod10_pilot.yaml" \
    --init-dir "$MARINE_DATA/weights/init" --project "$MARINE_DATA/runs/pilot" \
    --device 0 --epochs 5 --name "$model-pilot" \
    2>&1 | tee "$MARINE_DATA/logs/$model-pilot.log"
done
```

pilot 只估资源和检查设置，不产生正式测试榜单。正式命令建议在 tmux 中运行，或通过 nohup 把整个脚本交给后台；单 GPU 不并行三个训练。

```bash
set -o pipefail
for model in yolov8s yolo11s rtdetr-l; do
  python scripts/train.py --model "$model" --data "$MARINE_DATA/ruod10/ruod10.yaml" \
    --init-dir "$MARINE_DATA/weights/init" --project "$MARINE_DATA/runs/formal" \
    --device 0 --name "$model-seed2026" \
    2>&1 | tee "$MARINE_DATA/logs/$model-formal.log" || exit 1
done
```

查看：`tail -f "$MARINE_DATA/logs/yolo11s-formal.log"`、`nvidia-smi`、`runs/formal/*/results.csv`。每个运行目录保存 args.yaml、results.csv、weights/best.pt、weights/last.pt，旁边 `.invocation.json` 保存调用配置、初始化 SHA、源码版本与环境。Ultralytics 完成训练会去掉 checkpoint 中的 optimizer，因此**已完成的最后一轮不需要 resume**；resume 用于中断且仍含 optimizer 的 last.pt，不把追加训练冒充续训。

```bash
python scripts/train.py --model yolo11s --data "$MARINE_DATA/ruod10/ruod10.yaml" --device 0 \
  --resume "$MARINE_DATA/runs/formal/yolo11s-seed2026/weights/last.pt" \
  2>&1 | tee -a "$MARINE_DATA/logs/yolo11s-resume.log"
```

原训练目录存在时新运行会拒绝覆盖，请明确 resume 或换 name。更改 seed 使用新 name，同时保留相同数据/评测协议。

## 训练完成但未评测的状态接入

如需先验证服务，可在正式训练完成后登记权重，网站显示“待评测”，不生成任何指标。初始 COCO、smoke 和 pilot 权重不能走此入口。

```bash
# 推理机器 / GPU 服务器
for model in yolov8s yolo11s rtdetr-l; do
  python scripts/register_weight.py --model "$model" --weight-version ruod-seed2026-v1 \
    --training-metadata "$MARINE_DATA/runs/formal/$model-seed2026.invocation.json" \
    --weights "$MARINE_DATA/runs/formal/$model-seed2026/weights/best.pt" \
    --model-dir "$MARINE_DATA/serving"
done
```

脚本校验类别与指纹、更新registry，同时输出每个权重的 `.weight.json`。把这些小文件传至业务机器，用相同导入凭据登记：

```bash
# 本地 WSL，先设置 GPU_HOST/GPU_PORT 和本地 IMPORT_TOKEN。
mkdir -p /home/shen/marinelens-runtime/pending-weights
scp -P "$GPU_PORT" "$GPU_HOST:/root/autodl-tmp/marine/serving/*.weight.json" \
  /home/shen/marinelens-runtime/pending-weights/
for bundle in /home/shen/marinelens-runtime/pending-weights/*.weight.json; do
  python scripts/import_evaluation.py --bundle "$bundle"
done
```

服务实际加载的版本与SHA匹配时才允许推理；未加载也会保留“待评测”及can_infer=false的明确区分。后续统一评测导入同一权重版本，不重复创建权重，状态转为可用。没有评测记录时不会出现精度或速度排名。

## 统一测试集评测

正式评测前停止训练与其他 GPU 负载，三个模型顺序执行，保持设备、软件、线程数、640/FP32/batch1 相同。预热10次，固定200张计时样本，各3次；完整4200测试图片用于AP/P/R。工作置信度 .25 与 AP 预测 .001 分开。

```bash
for model in yolov8s yolo11s rtdetr-l; do
  python scripts/evaluate.py --model "$model" \
    --weights "$MARINE_DATA/runs/formal/$model-seed2026/weights/best.pt" \
    --weight-version ruod-seed2026-v1 --data "$MARINE_DATA/ruod10" \
    --training-metadata "$MARINE_DATA/runs/formal/$model-seed2026.invocation.json" \
    --output "$MARINE_DATA/eval/$model-seed2026-v1" --run-id "$model-ruod-seed2026-eval1" \
    --device 0 --warmup 10 --timing-samples 200 --repetitions 3 \
    2>&1 | tee "$MARINE_DATA/logs/$model-eval.log" || exit 1
done
```

每个输出目录：evaluation.json（可导入业务）、predictions.coco.json（AP预测）、timing.json（逐样本/重复耗时）、evaluated_images.json（测试清单）。null 指标有 missing_reasons。`--limit` 仅 smoke，禁止生产注册；正式数据不能带此参数。保留源码、训练/评测日志、配置、权重与 SHA256，三个条件不一致会自动进入不同榜单队列。

## 模型服务与网站接入

选择一种部署位置：

1. **留在 GPU 上推理**：注册权重、在 GPU 开服务；本地用 SSH 隧道转发算法端口，后端配置 ALGORITHM_URL。指标 JSON 传回本地导入。
2. **下载本机 CPU 推理**：传回 best.pt 与 evaluation.json，在本机模型目录注册并导入。实时 CPU 任务速度与 GPU 基准速度分别显示；CPU 实时结果不能替换 GPU 排行榜耗时。

```bash
# 在推理服务所在机器，注册生产权重（已校验十类、SHA、真实来源）。
for model in yolov8s yolo11s rtdetr-l; do
  python scripts/register_weight.py \
    --evaluation "$MARINE_DATA/eval/$model-seed2026-v1/evaluation.json" \
    --weights "$MARINE_DATA/runs/formal/$model-seed2026/weights/best.pt" \
    --model-dir "$MARINE_DATA/serving"
done
export MODEL_DIR="$MARINE_DATA/serving"
export INFERENCE_DEVICE=0
# 通过安全交互或已保护的环境文件设置 ALGORITHM_TOKEN；必须与业务后端一致。
python -m uvicorn algorithm.service:app --host 127.0.0.1 --port 8000 --workers 1
```

```bash
# 本地另一个终端，将云端算法端口转发到本机 18000。
ssh -N -L 18000:127.0.0.1:8000 -p "$GPU_PORT" "$GPU_HOST"
# 本地 .env 中 ALGORITHM_URL=http://127.0.0.1:18000，并设置相同 ALGORITHM_TOKEN，然后重启业务后端。
scp -r -P "$GPU_PORT" "$GPU_HOST:/root/autodl-tmp/marine/eval" /home/shen/marinelens-runtime/gpu-eval
# 在本地设置 IMPORT_TOKEN，与本地后端一致；重复导入同内容不会重复创建评测。
for model in yolov8s yolo11s rtdetr-l; do
  python scripts/import_evaluation.py \
    --evaluation "/home/shen/marinelens-runtime/gpu-eval/$model-seed2026-v1/evaluation.json"
done
```

如果选择本机 CPU，再分别 scp 真实 best.pt 到模型目录外的临时路径，并用同一 register_weight.py 验证后注册；不需要重新计算 GPU 精度指标。不要修改 evaluation.json 的硬件字段去伪装 CPU 基准。注册后刷新模型库；权重版本与 SHA 都匹配才 can_infer=true。指标先导入而服务未就绪时，页面应明确“服务或权重未就绪”。

## 第二阶段验收清单

- 三模型同数据指纹、同十类；正式训练结束，best/last/配置/日志可追溯。
- 全测试集统一 COCO AP + 独立工作点 P/R + 同条件计时；不存在跨硬件混榜或 smoke 指标。
- 幂等导入，正式模型状态与真实文件和可调用能力一致。
- 注册/登录→调查→上传→真实榜单切换→三模型真实检测→双模型对比→人工复核→统计变化→ZIP→重新打开持久化。
- 若一个模型在多数指标和样本占优，把它设为默认推荐；保留对比与用户偏好排名。没有充分证据，不增加“按模糊/遮挡自动选模型”的宣传。
- 记录未完成项、失败和重新运行成本；需要进一步验证模型互补性时，先在验证集制定多标签规则，再用独立测试集比较收益、额外耗时和重采样区间。
