package org.flowledger.app.data

import android.content.ContentValues
import android.content.Context
import org.flowledger.ledger.Alert
import org.flowledger.ledger.AlertDetector
import org.flowledger.ledger.CategoryClassifier
import org.flowledger.ledger.Classification
import org.flowledger.ledger.FlowFilter
import org.flowledger.ledger.categoryTotals
import org.flowledger.ledger.dailyTotals
import org.flowledger.ledger.merchantTotals
import org.flowledger.ledger.StatsCalculator
import org.flowledger.ledger.StatsBasis
import org.flowledger.merge.Flow
import org.flowledger.merge.FlowMerger
import org.flowledger.merge.FlowStatus
import org.flowledger.merge.Leg
import org.flowledger.parse.Channel
import org.flowledger.parse.Direction
import org.flowledger.parse.IgnoreReason
import org.flowledger.parse.LegKind
import org.flowledger.parse.NoticeParser
import org.flowledger.parse.ParseOutcome
import org.flowledger.parse.RawNotice
import org.flowledger.parse.TransferSubtype
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private const val NOTIFICATIONS_CLEARED_AT = "notifications_cleared_at"

sealed interface IngestResult {
    data class Accepted(
        val amountCents: Long,
        val kind: LegKind,
        val isNewFlow: Boolean,
        val status: FlowStatus,
        val inserted: Boolean
    ) : IngestResult

    data class Ignored(val reason: IgnoreReason, val detail: String) : IngestResult
}

data class NotificationReceipt(
    val at: Instant,
    val channel: Channel,
    val sourceApp: String?,
    val result: String
)

/**
 * 账本仓储。所有读写走这里，UI 与采集层都不直接碰数据库。
 *
 * 关键约定：
 *   - 只落库「凭证（leg）」与「用户覆盖」；
 *   - 资金流（flow）每次访问时从凭证重算（派生数据），保证归并规则升级后历史也会跟着变；
 *   - 用户的手动修正以「主凭证哈希」为键保存，重算后仍然生效。
 */
class LedgerRepository private constructor(private val helper: LedgerDb) {

    constructor(context: Context) : this(LedgerDb(context))

    companion object {
        fun <T> withTestLedger(context: Context, block: (LedgerRepository) -> T): T =
            LedgerDb(context, inMemory = true).use { block(LedgerRepository(it)) }
    }
    private val parser by lazy { NoticeParser(ZoneId.systemDefault()) }
    private val merger by lazy { FlowMerger() }
    private val zone: ZoneId = ZoneId.systemDefault()

    @Volatile
    private var flowCache: List<Flow>? = null

    @Volatile
    private var memory: Map<String, String> = emptyMap()

    @Volatile
    private var classifier: CategoryClassifier? = null

    init {
        memory = loadMemory()
        pruneCaptureLog()
    }

    // ——— 采集入口 ———

    @Synchronized
    fun ingest(
        notice: RawNotice,
        sourceApp: String?,
        fromNotification: Boolean = false,
        legacyNoticeId: String? = null,
        recovered: Boolean = false
    ): IngestResult {
        if (recovered && notice.postedAt.toEpochMilli() <=
            (setting(NOTIFICATIONS_CLEARED_AT)?.toLongOrNull() ?: 0L)
        ) {
            return IngestResult.Ignored(IgnoreReason.REMINDER, "通知早于账本清空时间")
        }
        val outcome = parser.parse(notice)
        val result = when (outcome) {
            is ParseOutcome.Ignored -> IngestResult.Ignored(outcome.reason, outcome.detail)

            is ParseOutcome.Accepted -> {
                val parsed = Leg.from(outcome.leg)
                val leg = if (recovered) parsed.copy(
                    kind = LegKind.UNKNOWN, confidence = minOf(parsed.confidence, 0.70)
                ) else parsed
                val before = flows().size
                val prior = if (fromNotification) recordedNotificationHash(notice.id) else null
                val legacy = if (prior == null) legacyNoticeId?.let { leg.copy(noticeId = it) }
                    ?.takeIf(::hasLegacyNotification) else null
                val inserted = prior == null && legacy == null && insertLeg(leg)
                if (inserted) invalidate()
                val after = flows()
                val hash = prior ?: (legacy ?: leg).rawHash
                val flow = after.firstOrNull { it.legs.any { l -> l.rawHash == hash } }
                IngestResult.Accepted(
                    amountCents = leg.amountCents,
                    kind = leg.kind,
                    isNewFlow = after.size > before,
                    status = flow?.status ?: FlowStatus.PENDING,
                    inserted = inserted
                )
            }
        }
        if (fromNotification && (!recovered || (result is IngestResult.Accepted && result.inserted))) {
            val code = when (result) {
                is IngestResult.Ignored -> "IGNORED:${result.reason}"
                is IngestResult.Accepted -> when {
                    !result.inserted -> "DUPLICATE"
                    result.status == FlowStatus.PENDING -> "REVIEW"
                    else -> "ACCEPTED"
                }
            }
            runCatching { recordNotification(notice.copy(sourcePackage = sourceApp), code) }
        }
        return result
    }

    private fun recordedNotificationHash(noticeId: String): String? =
        helper.readableDatabase.rawQuery(
            "SELECT raw_hash FROM legs WHERE notice_id = ? LIMIT 1", arrayOf(noticeId)
        ).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun hasLegacyNotification(leg: Leg): Boolean {
        val args = arrayOf(leg.rawHash, leg.occurredAt.toEpochMilli().toString())
        return helper.readableDatabase.rawQuery(
            "SELECT 1 FROM legs WHERE raw_hash = ? AND occurred_at = ?", args
        ).use { it.moveToFirst() }
    }

    private fun insertLeg(leg: Leg): Boolean {
        val values = ContentValues().apply {
            put("raw_hash", leg.rawHash)
            put("notice_id", leg.noticeId)
            put("channel", leg.channel.name)
            put("amount_cents", leg.amountCents)
            put("direction", leg.direction.name)
            put("kind", leg.kind.name)
            put("merchant", leg.merchant)
            put("card_tail", leg.cardTail)
            put("occurred_at", leg.occurredAt.toEpochMilli())
            put("confidence", leg.confidence)
            put("transfer_subtype", leg.transferSubtype.name)
        }
        val id = helper.writableDatabase.insertWithOnConflict("legs", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        return id != -1L
    }

    /**
     * 手动记一笔。
     *
     * 存在的意义不只是「没开通知时能补」：任何自动采集都有盲区（现金、他人代付、通知被关），
     * 一个只能自动记账的工具，用户第一次遇到盲区就会放弃。
     */
    @Synchronized
    fun addManual(
        amountCents: Long,
        income: Boolean,
        merchant: String?,
        category: String? = null,
        at: Instant = Instant.now()
    ): Long? {
        if (amountCents <= 0) return null
        val leg = Leg(
            noticeId = "manual:${java.util.UUID.randomUUID()}",
            channel = Channel.OTHER,
            amountCents = amountCents,
            direction = if (income) Direction.IN else Direction.OUT,
            kind = if (income) LegKind.INCOME else LegKind.EXPENSE,
            merchant = merchant?.trim()?.takeIf { it.isNotEmpty() },
            cardTail = null,
            occurredAt = at,
            confidence = 1.0,
            zone = zone
        )
        if (!insertLeg(leg)) return null
        invalidate()
        val flow = flows().firstOrNull { f -> f.legs.any { it.rawHash == leg.rawHash } } ?: return null
        if (category != null) {
            overrideFlow(flow, status = "CONFIRMED", category = category)
        } else {
            overrideFlow(flow, status = "CONFIRMED")
        }
        return flow.id
    }

    // ——— 查询 ———

    fun allLegs(): List<Leg> {
        val list = mutableListOf<Leg>()
        helper.readableDatabase.query("legs", null, null, null, null, null, "occurred_at ASC")
            .use { c ->
                while (c.moveToNext()) {
                    list += Leg(
                        noticeId = c.getString(c.getColumnIndexOrThrow("notice_id")),
                        channel = runCatching { Channel.valueOf(c.getString(c.getColumnIndexOrThrow("channel"))) }
                            .getOrDefault(Channel.UNKNOWN),
                        amountCents = c.getLong(c.getColumnIndexOrThrow("amount_cents")),
                        direction = runCatching { Direction.valueOf(c.getString(c.getColumnIndexOrThrow("direction"))) }
                            .getOrDefault(Direction.UNKNOWN),
                        kind = runCatching { LegKind.valueOf(c.getString(c.getColumnIndexOrThrow("kind"))) }
                            .getOrDefault(LegKind.UNKNOWN),
                        merchant = c.getString(c.getColumnIndexOrThrow("merchant")),
                        cardTail = c.getString(c.getColumnIndexOrThrow("card_tail")),
                        occurredAt = Instant.ofEpochMilli(c.getLong(c.getColumnIndexOrThrow("occurred_at"))),
                        confidence = c.getDouble(c.getColumnIndexOrThrow("confidence")),
                        transferSubtype = runCatching {
                            TransferSubtype.valueOf(c.getString(c.getColumnIndexOrThrow("transfer_subtype")))
                        }.getOrDefault(TransferSubtype.NONE),
                        zone = zone
                    )
                }
            }
        return list
    }

    @Synchronized
    fun flows(): List<Flow> {
        flowCache?.let { return it }
        val merged = merger.merge(allLegs())
        val overrides = loadOverrides()
        val result = ArrayList<Flow>(merged.flows.size)
        for (flow in merged.flows) {
            val o = overrides[flow.originLeg.rawHash]
            if (o == null) {
                result += flow
                continue
            }
            if (o.status == "IGNORED") continue
            var f = flow
            if (o.status == "CONFIRMED" && f.status != FlowStatus.CONFIRMED) {
                f = f.copy(status = FlowStatus.CONFIRMED)
            }
            if (o.kind != null) {
                val k = runCatching { LegKind.valueOf(o.kind) }.getOrNull()
                if (k != null) {
                    // 语义决定方向：改了语义就把方向一起改掉，否则详情里方向与金额会对不上
                    val dir = when (k) {
                        LegKind.EXPENSE, LegKind.FEE -> Direction.OUT
                        LegKind.INCOME, LegKind.REFUND -> Direction.IN
                        else -> Direction.UNKNOWN
                    }
                    f = f.copy(kind = k, direction = dir)
                }
            }
            if (!o.merchant.isNullOrBlank()) f = f.copy(merchant = o.merchant)
            result += f
        }
        result.sortByDescending { it.occurredAt }
        flowCache = result
        return result
    }

    fun pending(): List<Flow> = flows().filter { it.status == FlowStatus.PENDING }

    /**
     * 待处理队列。
     *
     * 不只是「待确认」：缺商户名的记录也在这里。缺商户名不影响金额可信度，
     * 所以它照样计入统计，只是需要人补一句「花在哪儿」。
     */
    fun reviewQueue(): List<Pair<Flow, List<org.flowledger.ledger.ReviewReason>>> =
        flows().map { it to org.flowledger.ledger.Review.reasonsOf(it) }
            .filter { it.second.isNotEmpty() }

    fun setMerchant(flow: Flow, merchant: String) {
        overrideFlow(flow, merchant = merchant.trim())
    }

    fun flowsBetween(from: Instant, to: Instant): List<Flow> =
        flows().filter { !it.occurredAt.isBefore(from) && !it.occurredAt.isAfter(to) }

    fun categoryOf(flow: Flow): String {
        overrideCategory(flow)?.let { return it }
        return classifier().classify(flow).category
    }

    private fun overrideCategory(flow: Flow): String? {
        helper.readableDatabase.query(
            "flow_override", arrayOf("category"), "origin_hash=?",
            arrayOf(flow.originLeg.rawHash), null, null, null
        ).use { c -> if (c.moveToFirst()) return c.getString(0)?.takeIf { it.isNotEmpty() } }
        return null
    }

    // ——— 用户修正 ———

    @Synchronized
    fun overrideFlow(
        flow: Flow,
        status: String? = null,
        kind: LegKind? = null,
        category: String? = null,
        note: String? = null,
        merchant: String? = null
    ) {
        val key = flow.originLeg.rawHash
        val existing = loadOverrides()[key]
        val values = ContentValues().apply {
            put("origin_hash", key)
            put("status", status ?: existing?.status)
            put("kind", (kind ?: existing?.kind?.let { runCatching { LegKind.valueOf(it) }.getOrNull() })?.name)
            put("category", category ?: existing?.category)
            put("merchant", merchant ?: existing?.merchant)
            put("note", note ?: existing?.note)
            put("updated_at", System.currentTimeMillis())
        }
        helper.writableDatabase.insertWithOnConflict(
            "flow_override", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )
        invalidate()
    }

    @Synchronized
    fun rememberCategory(merchant: String, category: String) {
        val key = merchant.trim().lowercase()
        if (key.isEmpty()) return
        val values = ContentValues().apply {
            put("merchant_key", key)
            put("category", category)
            put("updated_at", System.currentTimeMillis())
        }
        helper.writableDatabase.insertWithOnConflict(
            "category_memory", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )
        memory = memory + (key to category)
        classifier = null
    }

    private fun loadOverrides(): Map<String, Override> {
        val map = hashMapOf<String, Override>()
        helper.readableDatabase.query("flow_override", null, null, null, null, null, null).use { c ->
            while (c.moveToNext()) {
                map[c.getString(c.getColumnIndexOrThrow("origin_hash"))] = Override(
                    status = c.getString(c.getColumnIndexOrThrow("status")),
                    kind = c.getString(c.getColumnIndexOrThrow("kind")),
                    category = c.getString(c.getColumnIndexOrThrow("category")),
                    merchant = c.getString(c.getColumnIndexOrThrow("merchant")),
                    note = c.getString(c.getColumnIndexOrThrow("note"))
                )
            }
        }
        return map
    }

    private fun loadMemory(): Map<String, String> {
        val map = hashMapOf<String, String>()
        helper.readableDatabase.query("category_memory", null, null, null, null, null, null).use { c ->
            while (c.moveToNext()) {
                map[c.getString(0)] = c.getString(1)
            }
        }
        return map
    }

    private fun classifier(): CategoryClassifier {
        classifier?.let { return it }
        val built = CategoryClassifier(
            memory = memory.mapValues { (_, v) -> Classification(v, "用户记忆", fromMemory = true) }
        )
        classifier = built
        return built
    }

    private fun invalidate() {
        flowCache = null
    }

    // ——— 统计 / 对账 / 提醒 ———

    /** 任意区间的统计，供周/月/年/自定义使用。 */
    fun summary(from: java.time.Instant, to: java.time.Instant, basis: StatsBasis = StatsBasis.CASH_FLOW) =
        StatsCalculator(classifier(), zone).summarize(flows = flows(), from = from, to = to, basis = basis)

    fun dailySeries(from: java.time.Instant, to: java.time.Instant, income: Boolean): List<Pair<java.time.LocalDate, Long>> =
        kotlin.runCatching {
            StatsCalculator(classifier(), zone).dailyTotals(flows(), from, to, income)
        }.getOrDefault(emptyList())

    fun categoryRank(from: java.time.Instant, to: java.time.Instant, income: Boolean): List<org.flowledger.ledger.CategorySlice> =
        kotlin.runCatching {
            StatsCalculator(classifier(), zone).categoryTotals(flows(), from, to, income)
        }.getOrDefault(emptyList())

    fun merchantRank(
        from: java.time.Instant,
        to: java.time.Instant,
        income: Boolean,
        limit: Int = 5
    ): List<org.flowledger.ledger.CategorySlice> =
        kotlin.runCatching {
            StatsCalculator(classifier(), zone).merchantTotals(flows(), from, to, income, limit)
        }.getOrDefault(emptyList())

    fun countInRange(from: java.time.Instant, to: java.time.Instant, income: Boolean): Int =
        kotlin.runCatching {
            FlowFilter.counted(flows(), from, to, income).size
        }.getOrDefault(0)

    fun monthlySummary(year: Int, month: Int, basis: StatsBasis = StatsBasis.CASH_FLOW) =
        StatsCalculator(classifier(), zone).summarize(
            flows = flows(),
            from = LocalDate.of(year, month, 1).atStartOfDay(zone).toInstant(),
            to = LocalDate.of(year, month, 1).plusMonths(1).minusDays(1)
                .atTime(23, 59, 59).atZone(zone).toInstant(),
            basis = basis
        )

    fun alerts(): List<Alert> = AlertDetector().detect(flows())

    // ——— 最近通知的处理状态 ———

    fun recordNotification(notice: RawNotice, result: String) {
        val values = ContentValues().apply {
            put("at", System.currentTimeMillis())
            put("channel", notice.channel.name)
            put("source_app", notice.sourcePackage)
            put("raw_text", "")
            put("result", result)
            put("detail", "notification")
        }
        helper.writableDatabase.insert("capture_log", null, values)
        pruneCaptureLog()
    }

    fun lastNotification(): NotificationReceipt? =
        helper.readableDatabase.query(
            "capture_log", arrayOf("at", "channel", "source_app", "result"),
            "detail = ? AND at >= ?", arrayOf("notification", captureCutoff()),
            null, null, "id DESC", "1"
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            NotificationReceipt(
                at = Instant.ofEpochMilli(c.getLong(0)),
                channel = Channel.valueOf(c.getString(1)),
                sourceApp = c.getString(2),
                result = c.getString(3)
            )
        }

    private fun captureCutoff(): String = (System.currentTimeMillis() - 24 * 3600_000L).toString()

    private fun pruneCaptureLog() {
        helper.writableDatabase.delete(
            "capture_log", "at < ? OR id NOT IN (SELECT id FROM capture_log ORDER BY id DESC LIMIT 50)",
            arrayOf(captureCutoff())
        )
    }

    // ——— 其它 ———

    fun legCount(): Int {
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM legs", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun exportCsv(): String {
        val sb = StringBuilder("时间,方向,类型,金额,商户,渠道,状态,分类\n")
        for (f in flows()) {
            sb.append(isoLocal(f.occurredAt)).append(',')
                .append(f.direction.name).append(',')
                .append(f.kind.name).append(',')
                .append("%.2f".format(f.amountCents / 100.0)).append(',')
                .append(f.merchant ?: "").append(',')
                .append(f.channels.joinToString("/")).append(',')
                .append(f.status.name).append(',')
                .append(categoryOf(f)).append('\n')
        }
        return sb.toString()
    }

    @Synchronized
    fun wipe() {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("legs", null, null)
            db.delete("flow_override", null, null)
            db.delete("snapshots", null, null)
            db.delete("capture_log", null, null)
            db.delete("category_memory", null, null)
            putSetting(NOTIFICATIONS_CLEARED_AT, System.currentTimeMillis().toString())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        memory = emptyMap()
        classifier = null
        invalidate()
    }

    private fun isoLocal(i: Instant): String {
        val z = i.atZone(zone)
        return "%04d-%02d-%02d %02d:%02d".format(z.year, z.monthValue, z.dayOfMonth, z.hour, z.minute)
    }

    // ——— 设置 / 批量导入 ———

    fun setting(key: String): String? {
        helper.readableDatabase.query("settings", arrayOf("value"), "key=?", arrayOf(key), null, null, null)
            .use { c -> return if (c.moveToFirst()) c.getString(0) else null }
    }

    fun putSetting(key: String, value: String) {
        val values = ContentValues().apply {
            put("key", key)
            put("value", value)
        }
        helper.writableDatabase.insertWithOnConflict(
            "settings", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun clearDemoData() {
        helper.writableDatabase.delete("legs", "notice_id LIKE ?", arrayOf("demo:%"))
        invalidate()
    }

    fun hasDemoData(): Boolean = legCount("demo:%") > 0

    /** 仅供手动确认入口调用。重复点击也不替换已有示例。 */
    @Synchronized
    fun generateDemoData(): Int {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            if (hasDemoData()) return 0
            val demo = DemoData.build()
            for (leg in demo) check(insertLeg(leg))
            db.setTransactionSuccessful()
            return demo.size
        } finally {
            db.endTransaction()
            invalidate()
        }
    }
    private fun legCount(like: String): Int {
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM legs WHERE notice_id LIKE ?", arrayOf(like))
            .use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    private data class Override(
        val status: String?,
        val kind: String?,
        val category: String?,
        val merchant: String?,
        val note: String?
    )
}
