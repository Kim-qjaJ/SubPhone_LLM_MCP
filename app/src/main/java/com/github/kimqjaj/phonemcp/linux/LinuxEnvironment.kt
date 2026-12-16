package com.github.kimqjaj.phonemcp.linux

import android.content.Context
import android.system.Os
import com.github.kimqjaj.phonemcp.core.linux.FakeProc
import com.github.kimqjaj.phonemcp.core.linux.ProotCommand
import com.github.kimqjaj.phonemcp.core.linux.BotSetup
import com.github.kimqjaj.phonemcp.core.linux.RootfsEntries
import com.github.kimqjaj.phonemcp.core.linux.UrlOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest


/**
 * The Ubuntu userland that lives in the app's private storage and runs through the bundled proot.
 * Replaces the separate Termux + proot-distro install.
 */
class LinuxEnvironment(context: Context) {
    private val assets = context.applicationContext.assets
    private val base = File(context.filesDir, "linux")
    val rootfs = File(base, "rootfs")
    private val tmp = File(base, "tmp")
    private val marker = File(base, ".installed")
    private val nativeDir = File(context.applicationInfo.nativeLibraryDir)

    val paths = ProotCommand.Paths(
        proot = File(nativeDir, "libproot.so").path,
        loader = File(nativeDir, "libproot-loader.so").path,
        rootfs = rootfs.path,
        tmp = tmp.path,
    )

    /** proot is only bundled for arm64-v8a. */
    val isSupported: Boolean get() = File(paths.proot).canExecute()
    val isInstalled: Boolean get() = marker.exists()

    private val sysdata = File(base, "sysdata")

    /**
     * Writes the FakeProc files (refreshed each start so btime is current) and returns the
     * host → guest binds for proot.
     */
    fun prepareSysdata(): Map<String, String> {
        sysdata.mkdirs()
        return FakeProc.files(Runtime.getRuntime().availableProcessors(), System.currentTimeMillis() / 1000)
            .entries.associate { (guest, content) ->
                val f = File(sysdata, guest.removePrefix("/").replace('/', '_'))
                f.writeText(content)
                f.path to guest
            }
    }

    /** proot argv for [command] with everything this environment needs bound in. */
    fun prootArgs(command: List<String> = listOf("/bin/bash", "-l")): List<String> {
        ensureShims()
        return ProotCommand.args(paths, command, extraBinds = prepareSysdata())
    }

    sealed interface Progress {
        data class Downloading(val bytes: Long, val total: Long) : Progress
        data class Extracting(val entries: Int) : Progress
        data object Configuring : Progress
    }

    /** Downloads, verifies and unpacks Ubuntu Base. Safe to call again after a failure. */
    suspend fun install(onProgress: (Progress) -> Unit) = withContext(Dispatchers.IO) {
        check(isSupported) { "이 기기(CPU)는 지원하지 않습니다. arm64 기기가 필요합니다." }
        base.mkdirs(); tmp.mkdirs()
        val tarball = File(base, "ubuntu-base.tar.gz")
        if (!tarball.exists() || sha256(tarball) != ROOTFS_SHA256) download(tarball, onProgress)

        marker.delete()
        rootfs.deleteRecursively()
        rootfs.mkdirs()
        extract(tarball, onProgress)

        onProgress(Progress.Configuring)
        configure()
        tarball.delete()
        marker.writeText(ROOTFS_URL)
    }

    /** Deletes the whole Linux environment (rootfs, installed tools, logins). */
    suspend fun uninstall() = withContext(Dispatchers.IO) {
        marker.delete()
        base.deleteRecursively()
    }

    /** Writes a file inside the rootfs (owner-only when [private]). [guestPath] is absolute, e.g. /root/x. */
    fun writeGuestFile(guestPath: String, content: String, private: Boolean = false, executable: Boolean = false) {
        val f = guestFile(guestPath)
        f.parentFile?.mkdirs()
        f.writeText(content)
        Os.chmod(f.path, when {
            private -> if (executable) 0x1C0 /* 0700 */ else 0x180 /* 0600 */
            else -> if (executable) 0x1ED /* 0755 */ else 0x1A4 /* 0644 */
        })
    }

    fun guestFile(guestPath: String) = File(rootfs, guestPath.removePrefix("/"))

    /** Copies the Discord bot bundled in the APK into Ubuntu (its .env, settings and node_modules stay). */
    fun installBotFiles() {
        for (name in BotSetup.FILES) {
            val text = assets.open("${BotSetup.ASSET_DIR}/$name").bufferedReader().use { it.readText() }
            writeGuestFile("${BotSetup.DIR}/$name", text)
        }
    }

    /** Files the app keeps inside Ubuntu (rewritten on every start, so app updates reach old installs). */
    private fun ensureShims() {
        if (!isInstalled) return
        guestFile(UrlOpener.DIR).mkdirs()
        writeGuestFile(UrlOpener.SHIM_PATH, UrlOpener.SHIM, executable = true)
    }

    private suspend fun download(target: File, onProgress: (Progress) -> Unit) {
        val part = File(target.path + ".part")
        val conn = URL(ROOTFS_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        try {
            if (conn.responseCode != 200) error("다운로드 실패 (HTTP ${conn.responseCode})")
            val total = conn.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastReport = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (done - lastReport > 512 * 1024) { lastReport = done; onProgress(Progress.Downloading(done, total)) }
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (hash != ROOTFS_SHA256) { part.delete(); error("받은 파일이 손상되었습니다 (체크섬 불일치). 다시 시도하세요.") }
            if (!part.renameTo(target)) error("파일 저장 실패")
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun extract(tarball: File, onProgress: (Progress) -> Unit) {
        var count = 0
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(FileInputStream(tarball)))).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                currentCoroutineContext().ensureActive()
                val rel = RootfsEntries.safeRelative(e.name) ?: continue
                val out = File(rootfs, rel)
                out.parentFile?.mkdirs()
                when {
                    e.isDirectory -> {
                        out.mkdirs()
                        Os.chmod(out.path, RootfsEntries.hostMode(e.mode, isDirectory = true))
                    }
                    e.isSymbolicLink -> { out.delete(); Os.symlink(e.linkName, out.path) }
                    e.isLink -> {
                        val target = RootfsEntries.hardlinkAsSymlink(e.linkName) ?: continue
                        out.delete(); Os.symlink(target, out.path)
                    }
                    e.isFile -> {
                        out.delete()
                        FileOutputStream(out).use { tar.copyTo(it) }
                        Os.chmod(out.path, RootfsEntries.hostMode(e.mode, isDirectory = false))
                    }
                    else -> Unit // device nodes, fifos: not needed (proot binds /dev)
                }
                if (++count % 500 == 0) onProgress(Progress.Extracting(count))
            }
        }
        onProgress(Progress.Extracting(count))
    }

    private fun configure() {
        // resolv.conf is a symlink to systemd's stub in Ubuntu Base; replace it with a real file.
        File(rootfs, "etc/resolv.conf").delete()
        writeGuestFile("/etc/resolv.conf", "nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
        writeGuestFile("/etc/hosts", "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n")
        File(rootfs, "tmp").apply { mkdirs(); Os.chmod(path, 0x1FF) }
        // apt drops privileges to the _apt user, which fails under proot's fake root.
        writeGuestFile("/etc/apt/apt.conf.d/99phonemcp", "APT::Sandbox::User \"root\";\n")
    }

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val ROOTFS_URL =
            "https://cdimage.ubuntu.com/ubuntu-base/releases/26.04.1/release/ubuntu-base-26.04.1-base-arm64.tar.gz"
        /** From the official SHA256SUMS next to the tarball. */
        const val ROOTFS_SHA256 = "5a1906794ced63a71a8119c3f211ef5f0bbe0a243001b4bbd41fdf80c5b219fd"
    }
}
