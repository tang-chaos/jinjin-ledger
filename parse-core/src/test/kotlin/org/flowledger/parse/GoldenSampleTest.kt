package org.flowledger.parse

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId

/**
 * 黄金样本回归：samples 目录下的每个 .sample 文件跑一遍全链路。
 *
 * 这是整个项目最重要的一条测试。规则改动的唯一验收方式，
 * 就是「原有样本一条都不能退化」。
 */
@DisplayName("黄金样本回归")
class GoldenSampleTest {

    private val parser = NoticeParser(ZoneId.of("Asia/Shanghai"))
    private val postedAt: Instant = Instant.parse("2026-12-08T08:00:00Z") // 北京时间 16:00

    @Test
    fun `全部样本必须与标注一致`() {
        val samples = SampleLoader.loadAll()
        assertTrue(samples.size >= 10, "黄金样本太少（${samples.size} 条），无法构成回归基线")

        val failures = mutableListOf<String>()
        for (sample in samples) {
            val outcome = parser.parse(
                RawNotice(
                    id = sample.path,
                    channel = sample.channel,
                    text = sample.text,
                    postedAt = postedAt
                )
            )
            val problems = compare(sample, outcome)
            if (problems.isNotEmpty()) {
                failures += "✗ ${sample.path}\n    原文：${sample.text}\n    " +
                    problems.joinToString("\n    ") + "\n    备注：${sample.note}"
            }
        }

        assertTrue(
            failures.isEmpty(),
            "有 ${failures.size}/${samples.size} 条样本不符：\n\n" + failures.joinToString("\n\n")
        )
    }

    private fun compare(sample: Sample, outcome: ParseOutcome): List<String> {
        val problems = mutableListOf<String>()

        when (outcome) {
            is ParseOutcome.Ignored -> {
                if (sample.expect != ParseStatus.IGNORED) {
                    problems += "期望 ${sample.expect}，实际 IGNORED(${outcome.reason}: ${outcome.detail})"
                } else if (sample.reason != null && sample.reason != outcome.reason) {
                    problems += "忽略原因：期望 ${sample.reason}，实际 ${outcome.reason}"
                }
            }

            is ParseOutcome.Accepted -> {
                val leg = outcome.leg
                if (sample.expect == ParseStatus.IGNORED) {
                    problems += "期望 IGNORED，实际 ACCEPTED(${leg.amountCents}分)"
                    return problems
                }
                if (leg.status != sample.expect) problems += "状态：期望 ${sample.expect}，实际 ${leg.status}"
                sample.amountCents?.let {
                    if (leg.amountCents != it) problems += "金额：期望 $it 分，实际 ${leg.amountCents} 分"
                }
                sample.direction?.let {
                    if (leg.direction != it) problems += "方向：期望 $it，实际 ${leg.direction}"
                }
                sample.kind?.let {
                    if (leg.kind != it) problems += "语义：期望 $it，实际 ${leg.kind}"
                }
                if (!sample.merchant.isNullOrEmpty() && leg.merchant != sample.merchant) {
                    problems += "商户：期望 ${sample.merchant}，实际 ${leg.merchant}"
                }
                if (!sample.cardTail.isNullOrEmpty() && leg.cardTail != sample.cardTail) {
                    problems += "卡尾号：期望 ${sample.cardTail}，实际 ${leg.cardTail}"
                }
            }
        }
        return problems
    }
}
