package org.zell.idea.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration

/** The words of the status bar widget: pure text, no IDE needed. */
class ZellStatusTextTest {
    private fun sample(memory: Long, cpu: Double?, processes: Int = 1) =
        ZellUsage.Sample(pid = 4242, processes = processes, memoryBytes = memory, committedBytes = memory, cpuPercent = cpu, uptime = Duration.ofSeconds(90))

    @Test
    fun `memory is megabytes below a gigabyte and gigabytes above`() {
        assertEquals("0 MB", ZellStatusText.memory(0))
        assertEquals("143 MB", ZellStatusText.memory(143L * 1024 * 1024))
        assertEquals("2.50 GB", ZellStatusText.memory((5L * 1024 * 1024 * 1024) / 2))
    }

    @Test
    fun `committed bytes are shown only when they differ from the working set`() {
        assertEquals("143 MB", ZellStatusText.memoryWithCommitted(143L * 1024 * 1024, 143L * 1024 * 1024))
        assertEquals("143 MB (committed 200 MB)", ZellStatusText.memoryWithCommitted(143L * 1024 * 1024, 200L * 1024 * 1024))
    }

    @Test
    fun `the widget shows whole percents next to the memory`() {
        assertEquals("143 MB · 2%", ZellStatusText.widget(sample(143L * 1024 * 1024, 1.6)))
    }

    @Test
    fun `the first sample has no CPU share yet`() {
        assertEquals("143 MB", ZellStatusText.widget(sample(143L * 1024 * 1024, null)))
        assertEquals(ZellStatusText.MEASURING, ZellStatusText.cpu(null))
    }

    @Test
    fun `without a sample the widget still names the server`() {
        assertEquals("zell-lsp", ZellStatusText.widget(null))
    }

    @Test
    fun `the tooltip tells the numbers and the uptime`() {
        val text = ZellStatusText.tooltip(sample(143L * 1024 * 1024, 1.6), running = true)
        assertTrue(text, text.contains("memory 143 MB"))
        assertTrue(text, text.contains("CPU 1.6 %"))
        assertTrue(text, text.contains("running 1 min"))
    }

    @Test
    fun `uptime is seconds, minutes, then hours and minutes`() {
        assertEquals("45 s", ZellStatusText.uptime(Duration.ofSeconds(45)))
        assertEquals("5 min", ZellStatusText.uptime(Duration.ofSeconds(5 * 60 + 30)))
        assertEquals("2 h 3 min", ZellStatusText.uptime(Duration.ofSeconds(2 * 3600 + 3 * 60)))
    }

    @Test
    fun `a stopped server says so`() {
        assertEquals("zell-lsp not running", ZellStatusText.tooltip(null, running = false))
        assertEquals("zell-lsp, measuring...", ZellStatusText.tooltip(null, running = true))
    }

    @Test
    fun `the process line lists the children of the tree`() {
        assertEquals("PID 4242", ZellStatusText.process(4242, 1, null))
        assertEquals("PID 4242, 3 processes, running 5 min", ZellStatusText.process(4242, 3, Duration.ofSeconds(300)))
    }
}
