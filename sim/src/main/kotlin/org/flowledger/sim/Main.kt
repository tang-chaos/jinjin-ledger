package org.flowledger.sim

import java.io.File
import java.io.PrintStream

fun main() {
    val report = MonthSimulation.run()
    val out = PrintStream(System.out, true, "UTF-8")
    out.print(report.text)

    // 同时落一份报告，方便在文件里看（控制台编码在不同终端下表现不一致）
    runCatching {
        val file = File("build/replay-report.txt")
        file.parentFile?.mkdirs()
        file.writeText(report.text, Charsets.UTF_8)
        out.println()
        out.println("报告已写入: ${file.absolutePath}")
    }
}
