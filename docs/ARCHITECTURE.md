# 架构与取舍

## 模块划分

```
parse-core      纯 JVM，无 Android 依赖
  NoticeParser     编排：归一化 → 判非交易 → 提金额 → 判方向 → 定语义 → 提商户 → 定时间 → 置信度
  MoneyParser      货币锚点 + 上下文护栏 + 多解判定
  DirectionResolver 先拦「不是交易」，再分收支，判不出返回 UNKNOWN
  SemanticClassifier 消费 / 收入 / 划转 / 退款 / 费用
  MerchantExtractor  商户名（拿不到就是 null）
  CardTailExtractor  卡尾号（跨渠道配对的关联键）
  TimeResolver       投递时间优先，正文时间只做 ±3 天修正

merge-core     纯 JVM
  FlowMerger       A 幂等 → B 同渠道短窗 → C 划转反向配对 → D 跨渠道同向 → E 退款关联

ledger-core    纯 JVM
  CategoryClassifier 记忆优先 → 关键词规则 → 兜底
  StatsCalculator    现金流口径 / 消费口径，划转不进收支
  Reconciler         余额快照 vs 流水累计
  AlertDetector      重复扣款 / 大额 / 订阅续费

android-app    只是「用 Kotlin 编译器编译 Android 源码」的容器（非 AGP 模块）
android/       Manifest、资源、采集服务、界面
sim/           端到端回放
```

## 为什么把逻辑全放在纯 JVM 层

三个直接收益：

1. **能在电脑上跑全量回归**。自动记账的失败几乎都在解析和归并，而这两件事不需要真机。
   `samples/` 里丢一条通知就能验证，不必拿真钱去试。
2. **换 UI 不伤业务**。一期用框架 View 直写，将来换 Compose 只动展示层。
3. **可移植**。同一套内核可以给桌面端或 WASM 用。

代价是 Android 层变薄：采集服务只做「取文本、判渠道、交给仓储」，不做任何业务判断。

## 数据流

```
通知 / 读屏 / 手动
      │  RawNotice
      ▼
NoticeParser ──► ParsedLeg ──► Leg（加幂等键、商户规范化名、卡尾号）
      │                            │
      ▼                            ▼
   Ignored                     SQLite legs 表（只存凭证）
                                   │
                                   ▼
                              FlowMerger（每次访问重算）
                                   │
                        ┌──────────┴──────────┐
                        ▼                     ▼
                  flow_override         内存中的 flows
                （用户修正，以主凭证哈希为键）      │
                        └──────────┬──────────┘
                                   ▼
                      统计 / 对账 / 提醒 / 界面
```

### 关键决定：资金流是派生数据，不落库

只持久化「凭证」和「用户覆盖」，资金流每次从凭证重新算。

理由：归并规则会随版本改进。如果把归并结果存库，老用户的历史账会永远停在旧规则上，
而用户不可能接受「升级后重算一遍历史」。派生 + 覆盖的做法，让规则升级对历史同样生效，
同时保住用户的手动修正（以主凭证哈希为键，与归并结果无关）。

代价：每次读都要重算。个人账本量级（万级凭证）下是毫秒级，可接受。

## Android 层

| 组件 | 职责 | 护栏 |
|---|---|---|
| `NoticeListener` | 取通知标题 + 正文 + bigText，判渠道 | 包名白名单；白名单外要求「货币符号 + 交易动词」双命中 |
| `ScreenReader` | 支付完成页补商户名 | 前台闸门（`rootInActiveWindow.packageName` 必须等于事件包名）；必须同时有金额、对手方、完成状态词；同内容 60 秒内不重复处理 |
| `LedgerRepository` | 落库、重算、覆盖、对账、导出 | 单线程写库（`App.io`），`@Synchronized` 保护重算 |
| `MainActivity` | 流水 / 待确认 / 统计 / 我的 | 分类预计算，避免逐行查库 |

### 无障碍的前台闸门为什么必须有

无障碍事件的 `packageName` 表示「这个事件和谁有关」，**不是**「谁在前台」。
下拉通知栏时，事件包名可能是微信，但屏幕上其实是 SystemUI，于是读屏会读回一行行
「WLAN 信号强度满格」「电量剩余 74」。用 `rootInActiveWindow.packageName` 对一次即可。

## 归并为何要区分「同向」和「反向」

- 同向配对（D）：微信付 100 + 银行扣 100 → 同一笔支出，两条凭证。
- 反向配对（C）：提现 100（钱包出）+ 银行到账 100（银行入）→ 一次划转，两侧方向相反。

如果只做同向，银行到账会被并进上一笔「收款」，提现成为孤立划转：
收入数字看着对，账户分布全错。
如果只做反向，普通的「微信支付 + 银行扣款」永远合不上。

所以两条都要，且顺序不能换。

## 测试策略

| 层 | 做法 |
|---|---|
| 解析 | 16 条黄金样本（`samples/`）+ 组件单测（金额锚点、方向、语义各一组） |
| 归并 | 10 组构造用例，覆盖「双渠道同笔」「收款+提现不放大」「同额同商户不误并」「卡尾号不同不合」「超时不合」 |
| 账本 | 10 组：划转不进收支、退款冲减原分类、待确认不计入、对账定位、三类提醒 |
| 端到端 | 22 条通知的一个月剧本，断言条数与金额，并生成可读报告 |

黄金样本的硬规矩：**规则改动后若让任何老样本退化，改规则而不是改样本**。

## 布局实现的两个陷阱（踩过，务必记住）

**1. 裸 `View` 的 `wrap_content` 会被撑满父容器。**
`View.onMeasure` 走 `getDefaultSize`，而它对 `AT_MOST` 直接返回 `specSize`。
所以一个没有重写 `onMeasure` 的 `View`，在垂直 `LinearLayout` 里声明
`layout_height=wrap_content`，实际会吃掉父容器剩下的**全部**高度。

后果：1dp 的分隔线变成占满下半屏的色块（对话框里的按钮被顶到屏幕外）。
规则：**分隔线用 `LinearLayout.rule()`，留白用 `space()` / `hspace()`，
永远显式给尺寸**，不要依赖 `wrap_content`。

**1.5 容器自己也要给尺寸。**
`FrameLayout.addView(child)` 的默认参数是 `MATCH_PARENT / MATCH_PARENT`。
把 `wrap_content` 的内容塞进 `HorizontalScrollView` / `ScrollView` 时，
必须显式传 `FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)`，
否则这个滚动容器会吃掉父容器剩余的全部高度（而且内容还会垂直居中，表现为“东西飘在屏幕中间”）。

**2. 横排容器里不要依赖“默认宽度”。**
辅助函数 `put()` 的默认宽度必须按容器方向推断（竖排 MATCH_PARENT、横排 WRAP_CONTENT），
否则横排里第二个子视图会吃满整行，第一个被挤成 0 宽——表现为“文字不见了”，
既不报错也不崩溃，最难排查。

## 已知的技术债

1. `LedgerRepository.categoryOf` 仍是「每次查一次覆盖表 + 跑一次规则」，量大时该加内存索引。
2. `flows()` 每次全量重算，凭证过万后需要增量归并（按日期分桶）。
3. Android 层没有自动化 UI 测试（缺 instrumented 测试环境）。
4. 账单导入未做，逐笔对账因此只能做到「总额级」。
