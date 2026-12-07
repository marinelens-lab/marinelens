# REST API 与数据约定

业务入口默认 `http://127.0.0.1:8080/api`，前端由 Vite 同源代理。除注册、登录、忘记密码、健康和独立导入端点外均要求 `Authorization: Bearer <token>`，有效期一天、退出撤销。调查、图片、任务、结果、复核、统计和导出均执行用户归属校验；越权资源返回 404。

错误：`{"error":"中文原因","status":400}`；401 登录失效、403 导入凭据、404 不存在/越权、409 版本/状态冲突、413 上传请求过大。批量上传和任务创建采用逐子项结果，整个批次格式错误才直接返回 400。算法错误会保存在任务 error 中。

| 方法 | 路径 | 主要字段/行为 |
|---|---|---|
| GET | /health | 实际查询 MySQL，返回 status/database |
| POST | /auth/registration-code | 向 `email` 发送 6 位验证码，返回 `retry_after_seconds`。邮箱已有绑定时返回 409，发送过频返回 429 |
| POST | /auth/register | `username`、`password`、`email`、`code`。验证成功后创建账号并绑定邮箱 |
| POST | /auth/login | username,password；返回 token,user_id,username |
| POST | /auth/password-reset-code | 接收 `email`，对启用账号的绑定邮箱发送 6 位密码重置验证码。返回 `retry_after_seconds` |
| POST | /auth/password-reset-verify | 接收 `email` 和 `code`。验证通过后消费验证码并返回 5 分钟内有效的 `reset_token` |
| POST | /auth/reset-password | 接收 `email`、`reset_token` 和新 `password`。更新密码、消费重置凭证并撤销全部会话 |
| POST | /auth/logout | 撤销当前令牌 |
| POST | /auth/change-password | 已登录用户提交 `current_password` 和新 `password`。验证原密码后更新密码，保留当前会话并撤销其他会话 |
| POST | /auth/change-password/email-code、/auth/change-password/email-verify、/auth/change-password/with-email | 编辑资料中使用邮箱修改密码的三个步骤。请求格式与对应的找回密码接口一致，只处理当前登录账号的绑定邮箱 |
| POST | /auth/close-account | 普通用户提交当前 `password` 以注销自己的账户。验证通过后解除邮箱绑定并撤销该用户的所有会话 |
| GET | /classes | 0–9 的 english,chinese,group |
| GET/POST | /surveys | GET 本人列表；POST name,survey_date（YYYY-MM-DD/null）,location,description |
| PUT/DELETE | /surveys/{id} | 更新字段/级联删除关联资料；处理中任务拒绝删除 |
| POST | /surveys/{id}/images | multipart `files` 多文件，每批最多 10。逐张处理并保存后返回 `[{ok,image}/{ok:false,file_name,error}]` |
| GET | /surveys/{id}/images | 图片元数据与 sha256、原名、尺寸、来源 |
| GET | /images/{id}/content | 受保护 PNG 显示副本，读取调查中已保存的图片 |
| DELETE | /images/{id} | 删除本人调查中的指定图片及相关任务、识别结果和复核记录。图片仍有排队或运行中的任务时返回 409 |
| POST | /tasks | image_ids（1–100）、model_ids（1–2）、confidence（默认 .25）。可传 expected_weights，按模型编号指定 version 与 sha256，权重变化时相应子项返回 status=409 |
| GET | /tasks | page≥1,size=1–100；返回 items,total,page,size |
| POST | /tasks/{id}/retry | 仅失败可重试，已固定权重保持一致 |
| GET | /results/{id} | 原始 detections、metadata、parameters、最新 review 与全部 reviews |
| POST | /results/{id}/reviews | base_revision（首次0）,detections,confirmed；返回更新结果 |
| GET | /surveys/{id}/stats | scope=original/reviewed；include_diver=false；含 classes/per_image/tasks/results/confirmed/fixture_results |
| GET | /surveys/{id}/export | scope 同上；可选 result_id 导出单份；下载 ZIP（details.csv、manifest.json、每个结果标注 PNG） |
| GET | /models | 来源、家族、规模、state、can_infer、权重、类别、运行状态 |
| GET | /models/{id} | 加全部 evaluations：数据划分/指纹、协议和运行元数据 |
| GET | /leaderboards | 不可变版本 ID、比较队列、更新时间、数据集名称与模型数 |
| POST | /leaderboards/{id}/rank | weights（metric→非负数），可选 visible_model_ids；返回 items/excluded/weights/bounds/context |
| POST | /weights/import | `X-Import-Token`；schema_version=1,weight（id/model_id/version/sha256/metadata）；仅登记权重，支持待评测状态 |
| POST | /import | `X-Import-Token`；schema_version=1,evaluation；见评测脚本输出，幂等导入 |
| GET | /admin/models/readiness | 管理员查看各模型的上架状态、运行状态、权重与最近一次登记 |
| GET | /admin/models/{id}/registrations | 管理员查看该模型最近的权重登记记录 |
| POST | /admin/models/{id}/weights | 管理员提交 multipart file（可信 .pt 权重）、proof（训练权重元数据或评测 JSON）及 trusted=true。校验通过后登记并启用 |

任务筛选：survey_id、image_id、model_id、class_id、status=QUEUED/RUNNING/COMPLETED/FAILED、review=confirmed/unconfirmed、from/to=`YYYY-MM-DD HH:mm:ss`（UTC）。类别查询使用最新复核（如有），否则原始预测；确认状态以最新复核版本为准。返回 created_at、updated_at、attempts、error、result_id、weight_version、revision、confirmed、provenance 等字段。

排名 key：map50、map50_95、precision、recall、latency_ms、ap_0…ap_9。缺失指标为 null，`metrics.missing_reasons` 保存对应原因；指标类显示百分比，耗时显示毫秒。

## 框和统一推理响应

```json
{
  "request_id": "task-id", "image_id": "image-id", "width": 640, "height": 400,
  "model_id": "yolo11s", "weight_version": "ruod-seed2026-v1", "weight_sha256": "64位SHA256",
  "detections": [{"id":"0","class_id":4,"class_name":"fish","confidence":0.8,"xyxy":[10,20,100,120],"source":"model"}],
  "elapsed_ms": 12.3, "status": "completed", "error": null, "provenance":"real", "metadata": {}
}
```

以上仅为**接口格式示意，不是本项目实测**。人工新增 source=manual，confidence=null。模型原始框和复核框格式相同。对图片尺寸、类别、边界和数值有限性分别校验。

算法入口 `/v1/infer`：multipart 字段 request_id,image_id,model_id,weight_version,confidence,file；`X-Internal-Token` 必需。`/v1/models` 同样保护，返回已验证注册文件是否就绪；`/health` 仅暴露运行设备和测试开关。算法异常使用 FastAPI `detail`，后端转换为任务错误。算法服务与业务令牌不混用。

`POST /v1/enhance` 由后端在保存调查图片前调用。请求包含 `X-Internal-Token`，主体为 JPEG 或 PNG 字节，响应保留输入格式和尺寸。生产模式通过 WWE-UIE 生成此后用于识别与导出的图片。测试模式使用夹具字节验证软件流程。

## 版本与导入

完整示例结构由 `scripts/evaluate.py` 输出：evaluation 内含 id、model_id、weight（id/version/sha256/metadata）、dataset（id/name/fingerprint/metadata）、protocol（id/definition）、metrics、metadata（含 provenance、timing_conditions）。文件、类别、训练配置、源代码 commit、初始化 SHA、训练日志线索和计时样本均可追溯。

同一评测 ID 同样内容重导返回 idempotent=true；同一 ID 不同内容返回 409。已登记数据/协议/权重版本内容冲突亦拒绝。新导入更新该比较队列当前所选评测，生成新榜单快照。导入仅登记指标，不意味着 GPU 服务已经加载权重；`can_infer` 还要求算法服务报告相同 model/version/SHA256 已就绪。

独立权重登记的 metadata 包含 classes 与正式 training 元数据（purpose=formal、数据版本、模型ID、配置）；仅测试环境允许明确 fixture。未经评测的权重不产生指标。register_weight.py 支持 --evaluation 或 --training-metadata 两种登记流程，具体命令见GPU交接。

## 社区互动

社区互动随 V6 迁移启用。V5 保留 ML Chat 的数据表。

| 方法 | 路径 | 主要字段与行为 |
|---|---|---|
| GET | /community/posts/{id} | 返回指定发布及其点赞、收藏、评论和阅读状态，字段与列表中的条目一致 |
| PUT/DELETE | /community/follows/{id} | 关注或取消关注该用户，返回 `following` 和该用户的 `followers` |
| GET | /community/posts/{id}/comments | 返回 items 和 total。一级评论含 replies，删除的评论正文置空 |
| POST | /community/posts/{id}/comments | body 长度为 1–1000 字，可选 parent_id。多级回复显示在一级评论下，通知发送给实际被回复的人 |
| DELETE | /community/comments/{id} | 作者可软删除自己的评论，保留回复和楼层 |
| PUT/DELETE | /community/comments/{id}/like | 返回 liked 和 like_count |
| PUT/DELETE | /community/posts/{id}/favorite | 返回 favorited 和 favorite_count |
| POST | /community/posts/{id}/view | 返回 views。同一账号对同一发布只计一次，作者本人的阅读不计入 |
| GET | /community/me/favorites | 返回本人的收藏列表，支持 page，返回 items 和 has_more |
| GET | /community/me/liked | 返回本人点赞过的发布，支持 page，返回 items 和 has_more |
| GET | /community/users/{id}/posts | 按发布时间倒序返回该用户的发布。支持 kind=all/moment/blog 和 page，返回 items 和 has_more |
| GET | /community/users/{id}/stats | 返回关注数 `following`、粉丝数 `followers`、当前登录者是否已关注 `viewer_follows`，以及 `posts`、`views` 和 `likes_received` |
| GET | /notifications | 支持 type=all/like/reply/mention 和 page。按类型和目标合并后分页，返回 items 和 has_more |
| GET | /notifications/unread-count | 返回未读互动数 unread |
| PUT | /notifications/read | 将 ids 中最多 200 条本人通知标记为已读，返回 updated 和 unread |
| PUT | /notifications/read-all | 标记本人的全部通知为已读，返回 updated 和 unread |

同一人对同一目标重复点赞只产生一条通知。每条评论和回复可各自生成通知。同组通知返回 group_size、group_ids 和 group_actors，组中各条均已读时整组显示为已读。

## 个人资料

| 方法 | 路径 | 主要字段与行为 |
|---|---|---|
| GET | /profile | 返回当前账号的个人资料，含仅本人可读的绑定 `email` 和联系方式 `phone`、`qq`、`wechat`，以及 `gender`、`region` 和 `has_avatar` |
| POST | /profile/email/code | 为新 `email` 发送绑定或换绑验证码，返回 `retry_after_seconds` |
| PUT | /profile/email | `email` 和 `code`，验证通过后更新邮箱绑定并返回个人资料 |
| GET | /profile/users/{id} | 返回可在社区查看的主页资料，包括昵称、签名、简介、性别、地区和头像状态 |
| GET | /community/users/{id}/avatar | 返回该用户已上传的 PNG 头像 |
| PUT | /profile | 接收 JSON 资料。`phone` 为可选联系方式，传空字符串可清空。gender 可设为 `male`、`female`、`other` 或空字符串，region 最多 80 字。省略 phone、gender 或 region 会保留原值 |
| PUT | /profile | 同时修改头像时使用 multipart/form-data。details 为 application/json，avatar 为 JPEG 或 PNG 文件。使用 remove_avatar=true 移除头像。资料与头像在同一事务保存 |
