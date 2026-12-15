package org.flowledger.parse

import java.io.File

/**
 * 黄金样本库加载器。
 *
 * 样本文件格式（.sample）：
 *
 *   # 任意注释
 *   channel: WECHAT
 *   expect: SUCCESS          # SUCCESS / REVIEW / IGNORED
 *   amountCents: 485
 *   direction: OUT
 *   kind: EXPENSE
 *   merchant:
 *   cardTail:
 *   note: 一句话说明这条样本在守什么
 *   ---TEXT---
 *   通知原文（可以多行）
 *
 * 加样本不需要改任何代码：把文件丢进 samples/<渠道>/ 即可。
 */
data class Sample(
    val path: String,
    val channel: Channel,
    val expect: ParseStatus,
    val reason: IgnoreReason?,
    val amountCents: Long?,
    val direction: Direction?,
    val kind: LegKind?,
    val merchant: String?,
    val cardTail: String?,
    val note: String,
    val text: String
)

object SampleLoader {

    private const val SEPARATOR = "---TEXT---"

    fun loadAll(): List<Sample> {
        val dir = File(System.getProperty("samples.dir") ?: "../samples")
        check(dir.isDirectory) { "样本目录不存在：${dir.absolutePath}（用 -Dsamples.dir 指定）" }
        return dir.walkTopDown()
            .filter { it.isFile && it.extension == "sample" }
            .sortedBy { it.absolutePath }
            .map { parse(it) }
            .toList()
    }

    private fun parse(file: File): Sample {
        val raw = file.readText(Charsets.UTF_8)
        val index = raw.indexOf(SEPARATOR)
        require(index >= 0) { "${file.name} 缺少分隔符 $SEPARATOR" }

        val header = raw.substring(0, index)
        val body = raw.substring(index + SEPARATOR.length).trim()

        val fields = header.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val colon = line.indexOf(':')
                if (colon < 0) null else line.substring(0, colon).trim() to line.substring(colon + 1).trim()
            }
            .toMap()

        fun opt(key: String): String? = fields[key]?.takeIf { it.isNotEmpty() }

        return Sample(
            path = "${file.parentFile.name}/${file.name}",
            channel = Channel.valueOf(fields["channel"] ?: "UNKNOWN"),
            expect = ParseStatus.valueOf(fields["expect"] ?: "SUCCESS"),
            reason = opt("reason")?.let { IgnoreReason.valueOf(it) },
            amountCents = opt("amountCents")?.toLong(),
            direction = opt("direction")?.let { Direction.valueOf(it) },
            kind = opt("kind")?.let { LegKind.valueOf(it) },
            merchant = opt("merchant"),
            cardTail = opt("cardTail"),
            note = fields["note"] ?: "",
            text = body
        )
    }
}
