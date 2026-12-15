<p align="center">
  <img src="android/res/drawable-nodpi/jinjin_mascot.png" width="122" alt="举着小票的金币角色斤斤">
</p>

<h1 align="center">斤斤计账</h1>

<p align="center">把付款通知变成账本，花了多少、花在哪儿，打开就能看。</p>

<p align="center">
  <strong>免费 · Apache-2.0 开源 · 无广告 · Android</strong>
  <br>
  <a href="../../releases/tag/v0.15.2">下载 Android Demo</a>
  ·
  <a href="#运行截图">查看运行截图</a>
</p>

## 斤斤计账有什么不同

| 你在意的事 | 斤斤怎么做 |
| --- | --- |
| **免费、开源、无广告** | 应用可免费使用，源码以 Apache-2.0 发布。无需注册账号，账本留在手机里。 |
| **付款后少一步操作** | 授权后，斤斤从受支持的微信、支付宝和银行动账通知中识别金额与收支方向。微信付款和银行卡扣款可能是同一笔，斤斤会尝试把两条凭证归到一笔流水。 |
| **打开就知道钱花在哪儿** | 可按周、月、年或自定义时段查看收入、支出和结余。分类构成、趋势、收支日历和商户排行各有入口，点日期还能查当天的明细。 |

通知内容不完整或交易用途不清楚时，可以到「待处理」核对。现金、代付等没有系统通知的交易，可以点「记一笔」补上。

## 产品功能图

```mermaid
flowchart TD
    notice["微信、支付宝和银行动账通知"] --> parse["自动识别金额和收支方向"]
    parse --> merge["同一笔交易的凭证归并"]
    merge -->|信息清楚| ledger["流水账本"]
    merge -->|需要核对| review["待处理<br/>补商户、改分类、确认收支"]
    review --> ledger
    manual["现金或漏记"] --> entry["手动记一笔"]
    entry --> ledger
    ledger --> stats["收支统计<br/>分类构成、趋势、日历、商户排行"]
    ledger --> export["本地导出 CSV"]
    classDef source fill:#f9edce,stroke:#dfba72,color:#473817
    classDef account fill:#dcefe1,stroke:#428260,color:#153b2c
    classDef output fill:#eef4ec,stroke:#9aaa94,color:#24362b
    class notice,manual source
    class ledger account
    class stats,export output
```

## 运行截图

以下截图来自 Android 模拟器运行的公开 Demo。账目均为应用生成的示例，自动记账测试使用合成通知。

| 流水账本 | 收支统计 |
| :---: | :---: |
| <img src="docs/screenshots/ledger.png" width="260" alt="斤斤计账流水页，展示本月结余和按日分组的示例流水"> | <img src="docs/screenshots/statistics.png" width="260" alt="统计页，展示月份筛选、总收入和分类环图"> |

| 自动记账测试 | 手动记一笔 |
| :---: | :---: |
| <img src="docs/screenshots/auto-capture.png" width="260" alt="自动记账健康中心，展示合成支付通知的测试结果"> | <img src="docs/screenshots/entry.png" width="260" alt="手动记账面板，展示收支切换、分类图标和金额键盘"> |

## 下载与体验

1. [下载 Demo APK](../../releases/tag/v0.15.2) 并安装，支持 Android 8.0 及以上。
2. 打开「我的 → 设置向导」，开启通知使用权。需要时可在「我的」开启后台守护。
3. 进入「我的 → 自动记账健康中心」，点「模拟记账测试」。测试流水写入临时账本。
4. 想看看统计页的样子，可以到「我的 → 数据」生成示例。体验后可单独清除这些示例。

自动记账依赖系统通知。支付服务没有发通知、通知被隐藏或系统限制后台运行时，个别交易可能漏记。

## 构建与测试

需要 JDK 17、Android SDK Platform 36 和 Build Tools 36.0.0。当前打包脚本使用 Windows 上的 Git Bash。

```bash
./gradlew test
./gradlew :sim:run
bash tools/build-apk.sh
```

APK 生成在 `deliver/flowledger-debug.apk`。详见[构建说明](docs/APK-BUILD.md)。

## 数据与许可

应用没有联网权限。账本、采集状态和导出文件保存在设备本地，通知使用权可随时在系统设置中撤销。反馈识别问题时，请使用[合成通知样本](docs/SAMPLES.md)。

项目采用 [Apache-2.0 许可](LICENSE)。
