# 个人主页「粉丝 / 关注」名单 · 浏览器实测

环境：本机 MySQL 8.0 + Spring Boot（Flyway 执行 V1–V11）+ Vite dev server + Edge（Playwright 无头驱动）。
测试数据：alice01、bob01、carol01 三个账号，bob 和 carol 关注 alice，alice 关注 bob。

| 文件 | 观察点 |
|---|---|
| 02-followers.png | 在 alice 的个人主页点「粉丝 2」，弹出名单：bob01 显示「已关注」（alice 已关注他），carol01 显示「关注」 |
| 03-following.png | 点「关注 1」，弹出 alice 关注的人：bob01 |

统计区里「粉丝」「关注」两个数字带虚线下划线，表示可点击；其余三个数字（获赞、发布、阅读）不可点。
