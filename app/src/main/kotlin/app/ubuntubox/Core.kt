package app.ubuntubox

import android.content.Context
import android.os.Build
import android.system.Os
import kotlinx.coroutines.flow.MutableStateFlow
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class ModeChoice { AUTO, ROOT, NOROOT }
enum class BackendType { CHROOT, PROOT }
enum class UiType { TERMINAL, XFCE }

data class Inst(val backend: BackendType, val release: String, val ui: UiType) {
    val key get() = "${backend.name}|$release"
    fun encode() = "${backend.name}|$release|${ui.name}"
    fun title() = "Ubuntu $release · ${if (ui == UiType.XFCE) "XFCE" else "Terminal"} · " +
        if (backend == BackendType.CHROOT) "chroot (root)" else "proot (no-root)"

    companion object {
        fun decode(s: String): Inst? = runCatching {
            val p = s.split("|")
            Inst(BackendType.valueOf(p[0]), p[1], UiType.valueOf(p[2]))
        }.getOrNull()
    }
}

/** POSIX single-quote escaping. */
fun shq(s: String) = "'" + s.replace("'", "'\\''") + "'"

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("ubuntubox", Context.MODE_PRIVATE)

    var mode: ModeChoice
        get() = runCatching { ModeChoice.valueOf(sp.getString("mode", "AUTO")!!) }.getOrDefault(ModeChoice.AUTO)
        set(v) { sp.edit().putString("mode", v.name).apply() }

    /** Default OFF: sharing phone storage with Ubuntu lets Ubuntu commands touch your photos/files. */
    var shareStorage: Boolean
        get() = sp.getBoolean("storage", false)
        set(v) { sp.edit().putBoolean("storage", v).apply() }

    private fun raw(): MutableSet<String> = (sp.getStringSet("installs", emptySet()) ?: emptySet()).toMutableSet()

    fun installs(): List<Inst> = raw().mapNotNull { Inst.decode(it) }.sortedBy { it.encode() }

    fun addInstall(i: Inst) {
        val s = raw().filterNot { Inst.decode(it)?.key == i.key }.toMutableSet()
        s += i.encode()
        sp.edit().putStringSet("installs", s).apply()
    }

    fun removeInstall(i: Inst) {
        val s = raw().filterNot { Inst.decode(it)?.key == i.key }.toMutableSet()
        sp.edit().putStringSet("installs", s).apply()
    }
}

object RootUtil {
    /** Runs `su -c id -u`. This triggers the Magisk / KernelSU / APatch grant prompt. */
    fun request(timeoutSec: Long = 40): Boolean = try {
        val p = ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start()
        var out = ""
        val t = thread { out = runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("") }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            p.destroy()
            false
        } else {
            t.join(2000)
            out.trim() == "0"
        }
    } catch (e: Exception) {
        false
    }
}

class Engine(private val ctx: Context) {
    val prefs = Prefs(ctx)
    private val script = File(ctx.filesDir, "ubuntu-chroot.sh")
    private val nativeDir = ctx.applicationInfo.nativeLibraryDir
    private val prootBin = File(nativeDir, "libproot.so")
    private val prootLoader = File(nativeDir, "libproot-loader.so")
    val prootReady get() = prootBin.exists()

    init {
        ctx.assets.open("ubuntu-chroot.sh").use { i -> script.outputStream().use { o -> i.copyTo(o) } }
        script.setReadable(true, false)
    }

    fun rootfs(i: Inst): File =
        if (i.backend == BackendType.CHROOT) File("/data/local/ubuntu-box/${i.release}")
        else File(ctx.filesDir, "rootfs/${i.release}")

    /** Starts [argv] inside the Ubuntu rootfs (stdin/stdout piped). */
    fun process(i: Inst, argv: List<String>): Process {
        val r = rootfs(i).path
        val pb = if (i.backend == BackendType.CHROOT) {
            val pre = if (prefs.shareStorage) "UB_STORAGE=1 " else ""
            ProcessBuilder(
                "su", "-c",
                pre + "sh " + shq(script.path) + " " + shq(r) + " run " + argv.joinToString(" ") { shq(it) }
            )
        } else {
            val a = mutableListOf(
                prootBin.path, "--link2symlink", "-0", "--kill-on-exit",
                "-r", r, "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root"
            )
            if (prefs.shareStorage) a += listOf("-b", "/storage/emulated/0:/sdcard")
            a += listOf("/usr/bin/env", "-i", "HOME=/root", "TERM=xterm-256color", "LANG=C.UTF-8", "PATH=$PATHV")
            a += argv
            ProcessBuilder(a).also {
                it.environment()["PROOT_TMP_DIR"] = File(ctx.cacheDir, "proot").apply { mkdirs() }.path
                it.environment()["PROOT_LOADER"] = prootLoader.path
            }
        }
        return pb.redirectErrorStream(true).start()
    }

    private fun stream(p: Process, onLine: (String) -> Unit): Int {
        p.outputStream.close()
        p.inputStream.bufferedReader().forEachLine(onLine)
        return p.waitFor()
    }

    fun exec(i: Inst, sh: String, onLine: (String) -> Unit): Int =
        stream(process(i, listOf("/bin/sh", "-c", sh)), onLine)

    /** Calls a root-helper action (chroot only). */
    fun rootAction(i: Inst, action: String, vararg extra: String, onLine: (String) -> Unit = {}): Int {
        val cmd = "sh " + shq(script.path) + " " + shq(rootfs(i).path) + " " + action +
            extra.joinToString("") { " " + shq(it) }
        return stream(ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start(), onLine)
    }

    fun unmount(i: Inst) {
        if (i.backend == BackendType.CHROOT) rootAction(i, "umount")
    }

    fun wipe(i: Inst, onLine: (String) -> Unit): Int =
        if (i.backend == BackendType.CHROOT) rootAction(i, "wipe", onLine = onLine)
        else { safeDelete(rootfs(i)); 0 }

    // ------------------------------------------------------------------ install

    fun ubuntuArch(): String = when (Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> "arm64"
        "armeabi-v7a" -> "armhf"
        "x86_64" -> "amd64"
        else -> error("Unsupported CPU: ${Build.SUPPORTED_ABIS.joinToString()}")
    }

    fun install(i: Inst, vncPass: String?, log: (String) -> Unit) {
        if (i.backend == BackendType.PROOT && !prootReady) {
            error("proot বাইনারি APK-তে নেই। README দেখে scripts/fetch-proot.sh চালিয়ে আবার বিল্ড করুন।")
        }
        val arch = ubuntuArch()
        val base = "https://cdimage.ubuntu.com/ubuntu-base/releases/${i.release}/release/"
        log("Ubuntu ${i.release} ($arch) ইমেজ খোঁজা হচ্ছে…")
        val listing = httpText(base)
        val name = Regex("ubuntu-base-[0-9][0-9.]*-base-$arch\\.tar\\.gz").findAll(listing)
            .map { it.value }.distinct().maxOrNull() ?: error("ইমেজ পাওয়া যায়নি")
        val sums = httpText(base + "SHA256SUMS")
        val want = sums.lineSequence().firstOrNull { it.contains(name) }
            ?.trim()?.split(Regex("\\s+"))?.firstOrNull() ?: error("SHA256 পাওয়া যায়নি")

        val dl = File(ctx.filesDir, "dl").apply { mkdirs() }
        val tar = File(dl, name)
        if (tar.exists() && sha256(tar) == want) {
            log("আগের ডাউনলোড করা ইমেজ ব্যবহার হচ্ছে (SHA256 ঠিক আছে)")
        } else {
            log("ডাউনলোড: $name")
            download(base + name, tar, log)
            if (sha256(tar) != want) {
                tar.delete()
                error("SHA256 মেলেনি — ডাউনলোড বাতিল")
            }
            log("SHA256 যাচাই ঠিক আছে")
        }

        if (i.backend == BackendType.CHROOT) {
            log("root দিয়ে extract হচ্ছে (/data/local/ubuntu-box)…")
            val rc = rootAction(i, "extract", tar.path, onLine = log)
            check(rc == 0) { "extract ব্যর্থ (code $rc)" }
        } else {
            log("extract হচ্ছে (no-root)…")
            extractTarGz(tar, rootfs(i), log)
        }

        log("কনফিগার হচ্ছে…")
        check(exec(i, CONFIG, log) == 0) { "কনফিগার ব্যর্থ" }

        val pkgs = StringBuilder("ca-certificates nano curl wget less locales")
        if (i.ui == UiType.XFCE) {
            pkgs.append(" xfce4 xfce4-terminal dbus-x11 tigervnc-standalone-server tigervnc-common fonts-dejavu-core xterm")
        }
        log("প্যাকেজ ইনস্টল হচ্ছে (সময় লাগতে পারে)…")
        val apt = "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y --no-install-recommends $pkgs"
        check(exec(i, apt, log) == 0) { "apt ব্যর্থ — ইন্টারনেট চেক করে আবার ইনস্টল চাপুন (ডাউনলোড ক্যাশ থাকবে)" }

        if (i.ui == UiType.XFCE) {
            log("VNC সেটআপ হচ্ছে…")
            val vnc = """
                mkdir -p /root/.vnc
                printf '%s\n' ${shq(vncPass ?: "ubuntu")} | vncpasswd -f > /root/.vnc/passwd
                chmod 600 /root/.vnc/passwd
                printf '#!/bin/sh\nunset SESSION_MANAGER\nunset DBUS_SESSION_BUS_ADDRESS\nexec dbus-launch --exit-with-session startxfce4\n' > /root/.vnc/xstartup
                chmod +x /root/.vnc/xstartup
            """.trimIndent()
            check(exec(i, vnc) { } == 0) { "VNC সেটআপ ব্যর্থ" }
        }
        // leave chroot mounts clean after install
        unmount(i)
    }

    fun vncStart(i: Inst, log: (String) -> Unit): Int = exec(
        i,
        "rm -f /tmp/.X1-lock /tmp/.X11-unix/X1; (vncserver :1 -geometry 1280x720 -depth 24 -localhost yes >/tmp/vnc.log 2>&1 </dev/null); cat /tmp/vnc.log",
        log
    )

    fun vncStop(i: Inst, log: (String) -> Unit): Int = exec(
        i,
        "(vncserver -kill :1 >/tmp/vnc.log 2>&1 </dev/null); rm -f /tmp/.X1-lock /tmp/.X11-unix/X1; cat /tmp/vnc.log",
        log
    )

    // ------------------------------------------------------------------ helpers

    private fun httpText(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 30000
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private fun download(url: String, dest: File, log: (String) -> Unit) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 30000
        val total = c.contentLengthLong
        val part = File(dest.path + ".part")
        var done = 0L
        var lastPct = -10
        c.inputStream.use { ins ->
            FileOutputStream(part).use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct >= lastPct + 10) { lastPct = pct; log("  $pct% (${done / 1048576} MB)") }
                    }
                }
            }
        }
        check(part.renameTo(dest)) { "ফাইল সেভ ব্যর্থ" }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { ins ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** No-root extraction (symlinks kept, hard links copied, owner/setuid bits dropped). */
    private fun extractTarGz(tarFile: File, dest: File, log: (String) -> Unit) {
        dest.mkdirs()
        val root: Path = dest.toPath().toAbsolutePath().normalize()
        var count = 0
        val pendingLinks = mutableListOf<Pair<File, File>>()
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(FileInputStream(tarFile), 1 shl 16))).use { tin ->
            var e: TarArchiveEntry? = tin.nextEntry
            while (e != null) {
                val rel = e.name.removePrefix("./").trimStart('/')
                val f = File(dest, rel)
                if (rel.isNotEmpty() && f.toPath().toAbsolutePath().normalize().startsWith(root)) {
                    val mode = e.mode and 0x1FF
                    when {
                        e.isDirectory -> { f.mkdirs(); runCatching { Os.chmod(f.path, mode or 0x1C0) } }
                        e.isSymbolicLink -> {
                            f.parentFile?.mkdirs()
                            Files.deleteIfExists(f.toPath())
                            Os.symlink(e.linkName, f.path)
                        }
                        e.isLink -> pendingLinks += f to File(dest, e.linkName.removePrefix("./").trimStart('/'))
                        e.isFile -> {
                            f.parentFile?.mkdirs()
                            Files.deleteIfExists(f.toPath())
                            FileOutputStream(f).use { out -> tin.copyTo(out) }
                            runCatching { Os.chmod(f.path, mode or 0x180) }
                        }
                        else -> {} // device nodes / fifos are not needed
                    }
                }
                count++
                if (count % 3000 == 0) log("  $count ফাইল…")
                e = tin.nextEntry
            }
        }
        for ((link, target) in pendingLinks) {
            runCatching {
                link.parentFile?.mkdirs()
                Files.deleteIfExists(link.toPath())
                Files.copy(target.toPath(), link.toPath())
            }
        }
        log("  extract শেষ ($count এন্ট্রি)")
    }

    /** Deletes a directory tree WITHOUT following symlinks. */
    private fun safeDelete(dir: File) {
        val p = dir.toPath()
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(p, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(d: Path, a: BasicFileAttributes): FileVisitResult {
                d.toFile().apply { setReadable(true); setWritable(true); setExecutable(true) }
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(f: Path, a: BasicFileAttributes): FileVisitResult {
                runCatching { Files.deleteIfExists(f) }
                return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(f: Path, e: IOException): FileVisitResult = FileVisitResult.CONTINUE
            override fun postVisitDirectory(d: Path, e: IOException?): FileVisitResult {
                runCatching { Files.deleteIfExists(d) }
                return FileVisitResult.CONTINUE
            }
        })
    }

    companion object {
        const val PATHV = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

        val TERM_CMD = listOf(
            "/bin/sh", "-c",
            "if [ -x /usr/bin/script ]; then exec /usr/bin/script -qfc 'stty cols 60 rows 40 2>/dev/null; exec /bin/bash -l' /dev/null; " +
                "else exec /bin/bash -i 2>&1; fi"
        )

        private val CONFIG = """
            rm -f /etc/resolv.conf
            printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' > /etc/resolv.conf
            printf '127.0.0.1 localhost\n' > /etc/hosts
            mkdir -p /etc/apt/apt.conf.d /root /tmp
            chmod 1777 /tmp
            echo 'APT::Sandbox::User "root";' > /etc/apt/apt.conf.d/01-ubuntubox
            echo 'export LANG=C.UTF-8' >> /root/.bashrc
            echo configured
        """.trimIndent()
    }
}

/** Strips ANSI escapes, handles \r and backspace so a plain Text can show terminal output. */
class TermBuffer {
    private val sb = StringBuilder()
    private var esc = 0
    private var cr = false

    @Synchronized
    fun feed(s: String) {
        for (c in s) {
            when (esc) {
                1 -> esc = when (c) { '[' -> 2; ']' -> 3; else -> 0 }
                2 -> if (c in '@'..'~') esc = 0
                3 -> if (c == '\u0007') esc = 0 else if (c == '\u001B') esc = 1
                else -> when (c) {
                    '\u001B' -> esc = 1
                    '\r' -> cr = true
                    '\n' -> { cr = false; sb.append('\n') }
                    '\b' -> if (sb.isNotEmpty() && sb.last() != '\n') sb.setLength(sb.length - 1)
                    '\u0007' -> {}
                    else -> {
                        if (cr) { sb.setLength(sb.lastIndexOf("\n") + 1); cr = false }
                        sb.append(c)
                    }
                }
            }
        }
        if (sb.length > 100_000) sb.delete(0, sb.length - 80_000)
    }

    @Synchronized
    fun snapshot(): String = sb.toString()
}

class Session(private val proc: Process) {
    val text = MutableStateFlow("")
    @Volatile var alive = true
    private val buf = TermBuffer()
    private val writer = Executors.newSingleThreadExecutor()

    init {
        thread(isDaemon = true) {
            val r = InputStreamReader(proc.inputStream, Charsets.UTF_8)
            val c = CharArray(4096)
            while (true) {
                val n = try { r.read(c) } catch (e: IOException) { -1 }
                if (n < 0) break
                buf.feed(String(c, 0, n))
                text.value = buf.snapshot()
            }
            alive = false
            buf.feed("\n[সেশন শেষ]\n")
            text.value = buf.snapshot()
        }
    }

    fun send(s: String) {
        writer.execute {
            try {
                proc.outputStream.write(s.toByteArray())
                proc.outputStream.flush()
            } catch (_: IOException) {
            }
        }
    }

    fun close() {
        send("exit\n")
        writer.execute { runCatching { proc.destroy() } }
        writer.shutdown()
    }
}
