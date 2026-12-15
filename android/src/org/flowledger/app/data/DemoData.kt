package org.flowledger.app.data

import org.flowledger.merge.Leg
import org.flowledger.parse.Channel
import org.flowledger.parse.Direction
import org.flowledger.parse.LegKind
import org.flowledger.parse.TransferSubtype
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.max

/**
 * 示例数据。
 *
 * 仅由用户在「我的 → 数据」确认后生成。
 * 示例数据把界面填满，同时演示三件真本事——多渠道印证、收款与提现区分、退款冲减。
 *
 * 全部用 `demo:` 前缀的 noticeId，一键可清。
 */
object DemoData {

    private val zone: ZoneId = ZoneId.systemDefault()

    private data class Item(
        val dayOffsetIndex: Int,
        val hour: Int,
        val minute: Int,
        val channel: Channel,
        val amountCents: Long,
        val direction: Direction,
        val kind: LegKind,
        val merchant: String?,
        val cardTail: String? = null,
        val subtype: TransferSubtype = TransferSubtype.NONE
    )

    private fun template(): List<Item> = listOf(
        // 收入
        Item(0, 9, 12, Channel.WECHAT, 12_000, Direction.IN, LegKind.INCOME, "收款"),
        Item(5, 9, 2, Channel.BANK, 860_000, Direction.IN, LegKind.INCOME, "工资"),
        // 同一笔的两个渠道：微信支付 + 招行短信
        Item(0, 15, 32, Channel.WECHAT, 3_200, Direction.OUT, LegKind.EXPENSE, "星巴克"),
        Item(0, 15, 32, Channel.BANK, 3_200, Direction.OUT, LegKind.EXPENSE, "星巴克", "1234"),
        Item(2, 12, 5, Channel.WECHAT, 2_850, Direction.OUT, LegKind.EXPENSE, "美团外卖"),
        Item(3, 8, 40, Channel.WECHAT, 2_380, Direction.OUT, LegKind.EXPENSE, "滴滴出行"),
        Item(3, 8, 40, Channel.BANK, 2_380, Direction.OUT, LegKind.EXPENSE, "滴滴出行", "1234"),
        Item(4, 20, 14, Channel.WECHAT, 19_900, Direction.OUT, LegKind.EXPENSE, "京东"),
        Item(6, 10, 0, Channel.ALIPAY, 5_800, Direction.OUT, LegKind.EXPENSE, "中国移动"),
        Item(7, 19, 20, Channel.ALIPAY, 15_630, Direction.OUT, LegKind.EXPENSE, "盒马鲜生超市"),
        Item(9, 8, 30, Channel.BANK, 280_000, Direction.OUT, LegKind.EXPENSE, "链家房租"),
        Item(11, 20, 0, Channel.WECHAT, 8_800, Direction.OUT, LegKind.EXPENSE, "万达影城"),
        Item(13, 12, 10, Channel.WECHAT, 2_200, Direction.OUT, LegKind.EXPENSE, "沙县小吃"),
        Item(13, 18, 40, Channel.WECHAT, 2_200, Direction.OUT, LegKind.EXPENSE, "沙县小吃"),
        Item(15, 8, 0, Channel.WECHAT, 1_990, Direction.OUT, LegKind.EXPENSE, "某视频会员"),
        Item(17, 11, 25, Channel.ALIPAY, 5_000, Direction.OUT, LegKind.EXPENSE, "市第一医院挂号"),
        Item(19, 15, 45, Channel.WECHAT, 1_800, Direction.OUT, LegKind.EXPENSE, "瑞幸咖啡"),
        Item(21, 16, 30, Channel.WECHAT, 120_000, Direction.OUT, LegKind.EXPENSE, "京东"),
        // 退款：指回第 0 天那笔星巴克
        Item(8, 9, 30, Channel.ALIPAY, 3_200, Direction.IN, LegKind.REFUND, "星巴克"),
        // 划转：提现 + 银行到账，方向相反
        Item(10, 10, 0, Channel.ALIPAY, 50_000, Direction.OUT, LegKind.TRANSFER, null, subtype = TransferSubtype.WITHDRAW),
        Item(10, 10, 1, Channel.BANK, 50_000, Direction.IN, LegKind.INCOME, null, "1234"),
        // 待处理：只有金额没有方向
        Item(20, 19, 0, Channel.ALIPAY, 2_000, Direction.UNKNOWN, LegKind.UNKNOWN, null),
        // 待处理：金额方向都清楚，但没有商户名
        Item(18, 13, 20, Channel.WECHAT, 1_200, Direction.OUT, LegKind.EXPENSE, null)
    )

    internal fun build(): List<Leg> {
        val today = LocalDate.now(zone)
        val days = max(1, today.dayOfMonth)
        var seq = 0
        return template().map { item ->
            // 把模板均匀铺在本月已经过去的日子里，保证一定落在「本月」
            val day = 1 + (item.dayOffsetIndex * days / template().size).coerceAtMost(days - 1)
            val date = LocalDate.of(today.year, today.monthValue, day)
            val at = LocalDateTime.of(date, LocalTime.of(item.hour, item.minute))
                .atZone(zone).toInstant()
            Leg(
                noticeId = "demo:${seq++}",
                channel = item.channel,
                amountCents = item.amountCents,
                direction = item.direction,
                kind = item.kind,
                merchant = item.merchant,
                cardTail = item.cardTail,
                occurredAt = at,
                confidence = if (item.kind == LegKind.UNKNOWN) 0.45 else 0.95,
                transferSubtype = item.subtype,
                zone = zone
            )
        }
    }
}
