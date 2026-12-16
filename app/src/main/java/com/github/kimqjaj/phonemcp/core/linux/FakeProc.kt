package com.github.kimqjaj.phonemcp.core.linux

/**
 * Static stand-ins for /proc files that Android hides from apps (SELinux). Without them Node's
 * os.cpus() comes back empty and tools like npm misbehave, so they are bound over the real paths.
 * Values are plausible and self-consistent, not live.
 */
object FakeProc {
    private const val UPTIME_S = 124
    private const val IDLE_PER_CPU_S = 100
    private const val USER_HZ = 100

    /** guest path → file content. [cpus] is the number of CPU cores, [nowEpochS] the current time. */
    fun files(cpus: Int, nowEpochS: Long): Map<String, String> {
        val n = cpus.coerceAtLeast(1)
        return linkedMapOf(
            "/proc/stat" to stat(n, nowEpochS),
            "/proc/uptime" to "$UPTIME_S.00 ${IDLE_PER_CPU_S * n}.00\n",
            "/proc/loadavg" to "0.12 0.07 0.02 2/165 765\n",
            "/proc/version" to "Linux version 6.6.0-phonemcp (proot) (clang) #1 SMP PREEMPT\n",
            "/proc/vmstat" to VMSTAT,
            "/proc/sys/kernel/cap_last_cap" to "40\n",
            "/proc/sys/fs/inotify/max_user_watches" to "4096\n",
            "/proc/sys/kernel/overflowuid" to "65534\n",
            "/proc/sys/kernel/overflowgid" to "65534\n",
        )
    }

    private fun stat(n: Int, nowEpochS: Long): String {
        // Per CPU: user nice system idle iowait irq softirq steal guest guest_nice (USER_HZ ticks).
        val user = 1500; val nice = 0; val system = 500; val idle = IDLE_PER_CPU_S * USER_HZ
        val row = { name: String, k: Int -> "$name ${user * k} ${nice * k} ${system * k} ${idle * k} 0 0 0 0 0 0" }
        return buildString {
            appendLine(row("cpu ", n))
            for (i in 0 until n) appendLine(row("cpu$i", 1))
            appendLine("intr 0")
            appendLine("ctxt 0")
            appendLine("btime ${nowEpochS - UPTIME_S}")
            appendLine("processes 1")
            appendLine("procs_running 1")
            appendLine("procs_blocked 0")
            appendLine("softirq 0 0 0 0 0 0 0 0 0 0 0")
        }
    }

    private val VMSTAT = listOf(
        "nr_free_pages 136992", "nr_inactive_anon 1", "nr_active_anon 1", "nr_inactive_file 1",
        "nr_active_file 1", "nr_dirty 0", "nr_writeback 0", "pgpgin 0", "pgpgout 0",
        "pswpin 0", "pswpout 0", "pgfault 0", "pgmajfault 0",
    ).joinToString("\n", postfix = "\n")
}
