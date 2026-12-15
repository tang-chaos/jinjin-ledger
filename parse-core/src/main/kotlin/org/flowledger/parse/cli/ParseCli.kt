package org.flowledger.parse.cli

import org.flowledger.parse.Channel
import org.flowledger.parse.NoticeParser
import org.flowledger.parse.ParseOutcome
import org.flowledger.parse.ParsedLeg
import org.flowledger.parse.RawNotice
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 解析测试器：把一段通知原文粘进来，立刻看到它被解析成什么。
 *
 * 用法：
 *   ./gradlew :parse-core:run --args="微信支付 | [48条]微信支付：已支付¥4.85"
 *   echo "【招商银行】您账户1234于12月8日在星巴克消费人民币32.00元" | ./gradlew :parse-core:run
 */
fun main(args: Array<String>) {
    var channel = Channel.UNKNOWN
    val words = mutableListOf<String>()
    var i = 0
    while (i < args.size) {
        val arg = args[i]
        if ((arg == "--channel" || arg == "-c") && i + 1 < args.size) {
            channel = runCatching { Channel.valueOf(args[i + 1].uppercase()) }.getOrDefault(Channel.UNKNOWN)
            i += 2
            continue
        }
        words.add(arg)
        i++
    }

    val text = if (words.isNotEmpty()) words.joinToString(" ") else readStdin()
    if (text.isBlank()) {
        println("用法: --channel WECHAT <通知原文>  或把原文通过管道传入")
        return
    }

    val parser = NoticeParser(ZoneId.systemDefault())
    val outcome = parser.parse(RawNotice(id = "cli", channel = channel, text = text, postedAt = java.time.Instant.now()))

    // Windows 控制台默认不是 UTF-8，显式按 UTF-8 输出，避免中文变乱码
    val out = java.io.PrintStream(System.out, true, "UTF-8")
    out.print(render(outcome))
    out.flush()
}

private fun readStdin(): String = System.`in`.readBytes().toString(Charsets.UTF_8).trim()

private val FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

private fun render(outcome: ParseOutcome): String = buildString {
    when (outcome) {
        is ParseOutcome.Ignored -> {
            appendLine("结论    : 不进账 (${outcome.reason})")
            appendLine("原因    : ${outcome.detail}")
            outcome.trace?.let {
                appendLine("归一化  : ${it.normalizedText}")
                appendLine("剥品牌  : ${it.brandStrippedText}")
            }
        }
        is ParseOutcome.Accepted -> append(renderLeg(outcome.leg))
    }
}

private fun renderLeg(leg: ParsedLeg): String = buildString {
    val yuan = "%d.%02d".format(leg.amountCents / 100, leg.amountCents % 100)
    appendLine("结论    : ${leg.status}")
    appendLine("金额    : ¥$yuan  (${leg.amountCents} 分, 锚点=${leg.trace.amountAnchor})")
    appendLine("方向    : ${leg.direction}   规则=${leg.trace.directionRule}")
    appendLine("语义    : ${leg.kind}   规则=${leg.trace.semanticRule}")
    appendLine("商户    : ${leg.merchant ?: "-"}")
    appendLine("卡尾号  : ${leg.cardTail ?: "-"}")
    appendLine("时间    : ${FMT.format(leg.occurredAt.atZone(ZoneId.systemDefault()))}")
    appendLine("置信度  : %.2f".format(leg.confidence))
    if (leg.trace.notes.isNotEmpty()) {
        leg.trace.notes.forEach { appendLine("提示    : $it") }
    }
    appendLine("归一化  : ${leg.trace.normalizedText}")
    append("剥品牌  : ${leg.trace.brandStrippedText}")
}
