package app.ubuntubox

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: MainVM by viewModels()

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)

        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.systemBarsPadding().imePadding()) {
                    BackHandler(enabled = vm.screen != "home" && !(vm.screen == "log" && vm.busy)) { vm.back() }
                    when (vm.screen) {
                        "install" -> InstallScreen(vm)
                        "log" -> LogScreen(vm)
                        "term" -> TerminalScreen(vm)
                        else -> HomeScreen(vm)
                    }
                }
            }
        }
    }
}

class MainVM(app: Application) : AndroidViewModel(app) {
    val engine = Engine(app)
    private val prefs get() = engine.prefs

    var rootStatus by mutableStateOf("যাচাই করা হয়নি")
    var mode by mutableStateOf(prefs.mode)
    var share by mutableStateOf(prefs.shareStorage)
    var installs by mutableStateOf(prefs.installs())
    var busy by mutableStateOf(false)
    var screen by mutableStateOf("home")
    var message by mutableStateOf<String?>(null)
    var session by mutableStateOf<Session?>(null)
    private var sessionInst: Inst? = null
    val logLines = mutableStateListOf<String>()
    val desktopOn = mutableStateMapOf<String, Boolean>()

    private fun log(s: String) {
        logLines.add(s)
        if (logLines.size > 1500) repeat(500) { logLines.removeAt(0) }
    }

    private fun keepAlive() {
        val ctx = getApplication<Application>()
        if (busy || session != null || desktopOn.values.any { it }) KeepAliveService.start(ctx) else KeepAliveService.stop(ctx)
    }

    fun back() {
        when (screen) {
            "term" -> closeTerminal()
            else -> screen = "home"
        }
    }

    fun changeMode(m: ModeChoice) { mode = m; prefs.mode = m }

    fun changeShare(v: Boolean) { share = v; prefs.shareStorage = v }

    fun checkRoot() {
        rootStatus = "যাচাই হচ্ছে… (root অ্যাপের পপআপে Allow দিন)"
        viewModelScope.launch(Dispatchers.IO) {
            rootStatus = if (RootUtil.request()) "root পাওয়া গেছে ✔" else "root নেই / পারমিশন দেওয়া হয়নি"
        }
    }

    /** Called after the user confirmed the dialog. */
    fun enableRootMode() {
        rootStatus = "root পারমিশন চাওয়া হচ্ছে…"
        viewModelScope.launch(Dispatchers.IO) {
            if (RootUtil.request()) {
                changeMode(ModeChoice.ROOT)
                rootStatus = "root পাওয়া গেছে ✔"
                message = "Root মোড চালু। এখন \"নতুন ইনস্টল\" চাপলে chroot-এ ইনস্টল হবে।"
            } else {
                rootStatus = "root নেই / পারমিশন দেওয়া হয়নি"
                message = "Root পারমিশন পাওয়া যায়নি, মোড বদলায়নি।"
            }
        }
    }

    private fun chooseBackend(): BackendType = when (mode) {
        ModeChoice.NOROOT -> BackendType.PROOT
        ModeChoice.ROOT -> if (RootUtil.request()) BackendType.CHROOT else error("Root পারমিশন পাওয়া যায়নি")
        ModeChoice.AUTO -> if (RootUtil.request()) BackendType.CHROOT else {
            log("root পাওয়া যায়নি → proot (no-root) মোড ব্যবহার হবে")
            BackendType.PROOT
        }
    }

    fun install(release: String, ui: UiType, pass: String?) {
        busy = true; logLines.clear(); screen = "log"; keepAlive()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val backend = chooseBackend()
                val inst = Inst(backend, release, ui)
                log("মোড: ${inst.title()}")
                check(engine.wipe(inst) { log(it) } == 0) { "আগের ফোল্ডার নিরাপদে মোছা যায়নি" }
                engine.install(inst, pass) { log(it) }
                prefs.addInstall(inst)
                installs = prefs.installs()
                log("✅ ইনস্টল সম্পন্ন")
            } catch (e: Throwable) {
                log("❌ ${e.message}")
            } finally {
                busy = false; keepAlive()
            }
        }
    }

    fun openTerminal(inst: Inst) {
        if (session != null) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                session = Session(engine.process(inst, Engine.TERM_CMD))
                sessionInst = inst
                screen = "term"
                keepAlive()
            } catch (e: Throwable) {
                message = "টার্মিনাল চালু করা যায়নি: ${e.message}"
            }
        }
    }

    fun closeTerminal() {
        val inst = sessionInst
        session?.close()
        session = null; sessionInst = null; screen = "home"
        keepAlive()
        if (inst != null) unmountIfIdle(inst)
    }

    private fun unmountIfIdle(inst: Inst) {
        if (inst.backend == BackendType.CHROOT && desktopOn[inst.key] != true && session == null) {
            viewModelScope.launch(Dispatchers.IO) { engine.unmount(inst) }
        }
    }

    fun startDesktop(inst: Inst) {
        viewModelScope.launch(Dispatchers.IO) {
            message = "ডেস্কটপ চালু হচ্ছে…"
            val out = StringBuilder()
            val rc = engine.vncStart(inst) { out.appendLine(it) }
            if (rc != 0) {
                message = "VNC চালু হয়নি: ${out.toString().takeLast(300)}"
                return@launch
            }
            desktopOn[inst.key] = true
            keepAlive()
            message = "ডেস্কটপ চালু (localhost:5901)। VNC viewer খুলছে…"
            try {
                getApplication<Application>().startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("vnc://127.0.0.1:5901")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: ActivityNotFoundException) {
                message = "ডেস্কটপ চালু আছে। একটি VNC viewer (যেমন bVNC / RealVNC) ইনস্টল করে 127.0.0.1:5901 এ কানেক্ট করুন।"
            }
        }
    }

    fun stopDesktop(inst: Inst) {
        viewModelScope.launch(Dispatchers.IO) {
            engine.vncStop(inst) { }
            desktopOn[inst.key] = false
            keepAlive()
            unmountIfIdle(inst)
            message = "ডেস্কটপ বন্ধ"
        }
    }

    fun stopAndUnmount(inst: Inst) {
        viewModelScope.launch(Dispatchers.IO) {
            desktopOn[inst.key] = false
            engine.unmount(inst)
            keepAlive()
            message = "সব প্রসেস বন্ধ ও mount খুলে ফেলা হয়েছে"
        }
    }

    fun uninstall(inst: Inst) {
        busy = true; keepAlive()
        viewModelScope.launch(Dispatchers.IO) {
            val out = StringBuilder()
            val rc = try { engine.wipe(inst) { out.appendLine(it) } } catch (e: Throwable) { out.appendLine(e.message); 1 }
            if (rc == 0) {
                prefs.removeInstall(inst)
                installs = prefs.installs()
                message = "${inst.title()} মুছে ফেলা হয়েছে"
            } else {
                message = "নিরাপত্তার কারণে মোছা হয়নি:\n${out.toString().takeLast(300)}"
            }
            busy = false; keepAlive()
        }
    }
}

class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("ub", "Ubuntu Box", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "ub")
            .setContentTitle("Ubuntu Box চলছে")
            .setContentText("ইনস্টল / টার্মিনাল / ডেস্কটপ সক্রিয়")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
        return START_NOT_STICKY
    }

    companion object {
        fun start(c: Context) {
            runCatching { ContextCompat.startForegroundService(c, Intent(c, KeepAliveService::class.java)) }
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, KeepAliveService::class.java))
        }
    }
}
