package app.ubuntubox

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun RadioRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
    }
}

@Composable
fun HomeScreen(vm: MainVM) {
    var confirmRoot by remember { mutableStateOf(false) }
    var confirmUninstall by remember { mutableStateOf<Inst?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Ubuntu Box", style = MaterialTheme.typography.headlineMedium)

        vm.message?.let { m ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(m, Modifier.weight(1f))
                    TextButton(onClick = { vm.message = null }) { Text("ঠিক আছে") }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("মোড (নতুন ইনস্টলের জন্য)", style = MaterialTheme.typography.titleMedium)
                RadioRow(vm.mode == ModeChoice.AUTO, "Auto — root পেলে chroot, না পেলে proot") { vm.changeMode(ModeChoice.AUTO) }
                RadioRow(vm.mode == ModeChoice.ROOT, "Root (chroot) — রুট পারমিশন লাগবে") { confirmRoot = true }
                RadioRow(vm.mode == ModeChoice.NOROOT, "No-root (proot) — রুট ছাড়াই") { vm.changeMode(ModeChoice.NOROOT) }
                Spacer(Modifier.height(4.dp))
                Text("Root অবস্থা: ${vm.rootStatus}")
                OutlinedButton(onClick = { vm.checkRoot() }) { Text("Root যাচাই করুন") }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = vm.share, onCheckedChange = { vm.changeShare(it) })
                    Text("ফোনের স্টোরেজ Ubuntu-র সাথে শেয়ার করুন (/sdcard)")
                }
                Text(
                    "ডিফল্ট বন্ধ — চালু করলে Ubuntu-র ভেতরের কমান্ড আপনার ফোনের ফাইল মুছতেও পারবে।",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Text("ইনস্টল করা Ubuntu", style = MaterialTheme.typography.titleMedium)
        if (vm.installs.isEmpty()) Text("এখনও কিছু ইনস্টল করা নেই।")
        vm.installs.forEach { inst ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(inst.title(), style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.openTerminal(inst) }, enabled = !vm.busy) { Text("টার্মিনাল") }
                        if (inst.ui == UiType.XFCE) {
                            if (vm.desktopOn[inst.key] == true) {
                                OutlinedButton(onClick = { vm.stopDesktop(inst) }) { Text("ডেস্কটপ বন্ধ") }
                            } else {
                                Button(onClick = { vm.startDesktop(inst) }, enabled = !vm.busy) { Text("ডেস্কটপ চালু (VNC)") }
                            }
                        }
                        if (inst.backend == BackendType.CHROOT) {
                            OutlinedButton(onClick = { vm.stopAndUnmount(inst) }) { Text("Stop & unmount") }
                        }
                        OutlinedButton(onClick = { confirmUninstall = inst }, enabled = !vm.busy) { Text("মুছুন") }
                    }
                }
            }
        }

        Button(onClick = { vm.screen = "install" }, modifier = Modifier.fillMaxWidth(), enabled = !vm.busy) {
            Text("নতুন ইনস্টল")
        }
    }

    if (confirmRoot) {
        AlertDialog(
            onDismissRequest = { confirmRoot = false },
            title = { Text("Root (chroot) মোড চালু করবেন?") },
            text = {
                Text(
                    "Root অ্যাপ (Magisk / KernelSU / APatch) আপনার কাছে পারমিশন চাইবে।\n\n" +
                        "• Ubuntu আলাদা ফোল্ডারে (/data/local/ubuntu-box) থাকবে, সিস্টেম ফাইলে হাত দেবে না\n" +
                        "• আসল /dev ও স্টোরেজ ডিফল্টে Ubuntu-তে মাউন্ট হয় না\n" +
                        "• মুছতে গেলে আগে সব mount খুলে যাচাই করা হয়\n\n" +
                        "আগের proot ইনস্টল যেমন আছে তেমনই থাকবে।"
                )
            },
            confirmButton = { TextButton(onClick = { confirmRoot = false; vm.enableRootMode() }) { Text("হ্যাঁ, চালু করুন") } },
            dismissButton = { TextButton(onClick = { confirmRoot = false }) { Text("বাতিল") } }
        )
    }

    confirmUninstall?.let { inst ->
        AlertDialog(
            onDismissRequest = { confirmUninstall = null },
            title = { Text("মুছে ফেলবেন?") },
            text = { Text("${inst.title()} এবং এর ভেতরের সব ফাইল মুছে যাবে। ফোনের অন্য ফাইল প্রভাবিত হবে না।") },
            confirmButton = { TextButton(onClick = { confirmUninstall = null; vm.uninstall(inst) }) { Text("মুছুন") } },
            dismissButton = { TextButton(onClick = { confirmUninstall = null }) { Text("বাতিল") } }
        )
    }
}

@Composable
fun InstallScreen(vm: MainVM) {
    var release by remember { mutableStateOf("24.04") }
    var ui by remember { mutableStateOf(UiType.TERMINAL) }
    var pass by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val passOk = ui != UiType.XFCE || pass.length in 6..8

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("নতুন ইনস্টল", style = MaterialTheme.typography.headlineSmall)

        Text("Ubuntu ভার্সন", style = MaterialTheme.typography.titleMedium)
        RadioRow(release == "24.04", "Ubuntu 24.04 LTS (Noble)") { release = "24.04" }
        RadioRow(release == "22.04", "Ubuntu 22.04 LTS (Jammy)") { release = "22.04" }

        Text("ইন্টারফেস", style = MaterialTheme.typography.titleMedium)
        RadioRow(ui == UiType.TERMINAL, "শুধু টার্মিনাল (হালকা)") { ui = UiType.TERMINAL }
        RadioRow(ui == UiType.XFCE, "XFCE ডেস্কটপ (VNC) — ~১.৫–২ GB জায়গা") { ui = UiType.XFCE }

        if (ui == UiType.XFCE) {
            OutlinedTextField(
                value = pass, onValueChange = { pass = it.take(8) }, singleLine = true,
                label = { Text("VNC পাসওয়ার্ড (৬–৮ অক্ষর)") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
        }

        Text("মোড: ${when (vm.mode) {
            ModeChoice.AUTO -> "Auto (ইনস্টলের সময় root যাচাই হবে)"
            ModeChoice.ROOT -> "Root (chroot)"
            ModeChoice.NOROOT -> "No-root (proot)"
        }}", style = MaterialTheme.typography.bodyMedium)

        Button(onClick = { confirm = true }, enabled = passOk, modifier = Modifier.fillMaxWidth()) { Text("ইনস্টল শুরু") }
        TextButton(onClick = { vm.screen = "home" }) { Text("পিছনে") }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("ইনস্টল নিশ্চিত করুন") },
            text = {
                Text(
                    "Ubuntu $release, ${if (ui == UiType.XFCE) "XFCE ডেস্কটপ" else "টার্মিনাল"}।\n\n" +
                        "• ইন্টারনেট থেকে অফিসিয়াল Ubuntu Base ডাউনলোড হবে (SHA256 যাচাইসহ)\n" +
                        "• শুধু এই অ্যাপের/Ubuntu-র নিজস্ব ফোল্ডারে ফাইল লেখা হবে\n" +
                        "• একই ভার্সন ও মোডে আগের ইনস্টল থাকলে তা প্রতিস্থাপিত হবে\n" +
                        "• ফোনের সিস্টেম, kernel বা boot পরিবর্তন হবে না"
                )
            },
            confirmButton = {
                TextButton(onClick = { confirm = false; vm.install(release, ui, if (ui == UiType.XFCE) pass else null) }) { Text("নিশ্চিত") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("বাতিল") } }
        )
    }
}

@Composable
fun LogScreen(vm: MainVM) {
    val scroll = rememberScrollState()
    val n = vm.logLines.size
    LaunchedEffect(n) { scroll.scrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text(if (vm.busy) "চলছে… (অ্যাপ বন্ধ করবেন না)" else "শেষ", style = MaterialTheme.typography.titleMedium)
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black).padding(6.dp)) {
            SelectionContainer {
                Text(
                    vm.logLines.joinToString("\n"), color = Color(0xFFE0E0E0),
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    modifier = Modifier.verticalScroll(scroll)
                )
            }
        }
        Button(onClick = { vm.screen = "home" }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) { Text("হোমে ফিরুন") }
    }
}

@Composable
fun TerminalScreen(vm: MainVM) {
    val s = vm.session
    if (s == null) { vm.screen = "home"; return }
    val text by s.text.collectAsState()
    val scroll = rememberScrollState()
    var input by remember { mutableStateOf("") }
    LaunchedEffect(text.length) { scroll.scrollTo(scroll.maxValue) }

    fun submit() { s.send(input + "\n"); input = "" }

    Column(Modifier.fillMaxSize().padding(6.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black).padding(6.dp)) {
            SelectionContainer {
                Text(
                    text, color = Color(0xFFE0E0E0), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    modifier = Modifier.verticalScroll(scroll)
                )
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                "Ctrl+C" to "\u0003", "Ctrl+D" to "\u0004", "Ctrl+L" to "\u000C",
                "Tab" to "\t", "Esc" to "\u001B", "↑" to "\u001B[A", "↓" to "\u001B[B"
            ).forEach { (label, seq) -> OutlinedButton(onClick = { s.send(seq) }) { Text(label, fontSize = 12.sp) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true,
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                placeholder = { Text("কমান্ড লিখুন") }
            )
            Button(onClick = { submit() }, modifier = Modifier.padding(start = 6.dp)) { Text("⏎") }
        }
        TextButton(onClick = { vm.closeTerminal() }) { Text("টার্মিনাল বন্ধ করুন") }
    }
}
