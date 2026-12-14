package com.serverpilot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ServerPilotApp() }
    }
}

data class ServerProfile(
    val name: String, val host: String, val port: Int,
    val username: String, val password: String = "",
    val privateKey: String = ""
)

data class RemoteEntry(val name: String, val directory: Boolean, val size: Long)

class ServerViewModel : ViewModel() {
    var profile by mutableStateOf<ServerProfile?>(null)
    var connected by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var output by mutableStateOf("ServerPilot command console\nConnect to a server to begin.\n")
    var command by mutableStateOf("")
    var status by mutableStateOf("Not connected")
    var cpu by mutableStateOf("--")
    var memory by mutableStateOf("--")
    var disk by mutableStateOf("--")
    var uptime by mutableStateOf("--")
    var currentPath by mutableStateOf("/")
    var entries by mutableStateOf<List<RemoteEntry>>(emptyList())
    var error by mutableStateOf("")
    private var ssh: SshService? = null

    fun connect(p: ServerProfile) {
        viewModelScope.launch {
            busy = true; error = ""
            try {
                withContext(Dispatchers.IO) {
                    val service = SshService()
                    service.connect(p)
                    ssh = service
                }
                profile = p
                connected = true
                status = "Connected · ${p.host}"
                output += "\n[Connected to ${p.host}]\n"
                refreshStats()
                listFiles("/")
            } catch (e: Exception) {
                error = e.message ?: "Connection failed"
                status = "Connection failed"
            } finally { busy = false }
        }
    }

    fun disconnect() {
        viewModelScope.launch(Dispatchers.IO) { runCatching { ssh?.close() }; ssh = null }
        connected = false
        status = "Not connected"
    }

    fun runCommand(text: String) {
        if (!connected || text.isBlank()) return
        val service = ssh ?: return
        output += "\n$ $text\n"
        command = ""
        viewModelScope.launch {
            busy = true
            try {
                val result = withContext(Dispatchers.IO) { service.exec(text) }
                output += result + "\n"
            } catch (e: Exception) { output += "[Error] ${e.message}\n" }
            finally { busy = false }
        }
    }

    fun refreshStats() {
        if (!connected) return
        viewModelScope.launch {
            val s = ssh ?: return@launch
            try {
                val result = withContext(Dispatchers.IO) {
                    s.exec("printf 'CPU '; uptime; printf '\\nMEM '; free -h | awk '/Mem:/ {print $3 \"/\" $2}'; printf 'DISK '; df -h / | awk 'NR==2 {print $3 \"/\" $2 \" (\" $5 \" )\"}'; printf 'UPTIME '; uptime -p")
                }
                val lines = result.lines()
                cpu = lines.firstOrNull { it.startsWith("CPU") }?.removePrefix("CPU")?.trim() ?: "--"
                memory = lines.firstOrNull { it.startsWith("MEM") }?.removePrefix("MEM")?.trim() ?: "--"
                disk = lines.firstOrNull { it.startsWith("DISK") }?.removePrefix("DISK")?.trim() ?: "--"
                uptime = lines.firstOrNull { it.startsWith("UPTIME") }?.removePrefix("UPTIME")?.trim() ?: "--"
            } catch (_: Exception) { }
        }
    }

    fun listFiles(path: String) {
        if (!connected) return
        viewModelScope.launch {
            try {
                val s = ssh ?: return@launch
                val result = withContext(Dispatchers.IO) { s.list(path) }
                currentPath = path
                entries = result
            } catch (e: Exception) { error = e.message ?: "SFTP error" }
        }
    }

    fun deleteFile(path: String) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { ssh?.delete(path) } }
            listFiles(currentPath)
        }
    }
}

class SshService {
    private var client: net.schmizz.sshj.SSHClient? = null
    private var sftp: net.schmizz.sshj.sftp.SFTPClient? = null

    fun connect(p: ServerProfile) {
        val c = net.schmizz.sshj.SSHClient()
        // INSECURE prototype setting: accepts any server host key. Do not use with real credentials.
        c.addHostKeyVerifier(net.schmizz.sshj.transport.verification.PromiscuousVerifier())
        c.connect(p.host, p.port)
        if (p.privateKey.isNotBlank()) {
            val keyFile = java.io.File.createTempFile("serverpilot", ".key")
            try {
                keyFile.writeText(p.privateKey)
                keyFile.setReadable(true, true)
                c.authPublickey(p.username, c.loadKeys(keyFile.absolutePath))
            } finally { keyFile.delete() }
        } else {
            c.authPassword(p.username, p.password)
        }
        client = c
        sftp = c.newSFTPClient()
    }

    fun exec(command: String): String {
        val c = client ?: error("Not connected")
        val session = c.startSession()
        try {
            val cmd = session.exec(command)
            val out = cmd.inputStream.bufferedReader().readText()
            val err = cmd.errorStream.bufferedReader().readText()
            cmd.join()
            return out + if (err.isNotBlank()) "\n[stderr] $err" else ""
        } finally { session.close() }
    }

    fun list(path: String): List<RemoteEntry> {
        val client = sftp ?: error("SFTP unavailable")
        return client.ls(path).filter { it.name != "." && it.name != ".." }.map {
            RemoteEntry(it.name, it.attributes.isDirectory, it.attributes.size)
        }.sortedWith(compareByDescending<RemoteEntry> { it.directory }.thenBy { it.name.lowercase() })
    }

    fun delete(path: String) {
        val c = sftp ?: error("SFTP unavailable")
        val attrs = c.statExistence(path)
        if (attrs?.isDirectory == true) c.rmdir(path) else c.rm(path)
    }

    fun close() {
        runCatching { sftp?.close() }
        runCatching { client?.disconnect() }
        runCatching { client?.close() }
    }
}

@Composable
fun ServerPilotApp(vm: ServerViewModel = viewModel()) {
    var dark by remember { mutableStateOf(true) }
    var page by remember { mutableStateOf("Dashboard") }
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFF70D6C1), secondary = Color(0xFF8AB4F8),
        background = Color(0xFF101419), surface = Color(0xFF1A222B)
    ) else lightColorScheme(primary = Color(0xFF006B5B))
    MaterialTheme(colorScheme = colors) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Column { Text("ServerPilot"); Text("SSH Server Manager", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                    actions = {
                        IconButton(onClick = { dark = !dark }) {
                            Icon(if (dark) Icons.Default.LightMode else Icons.Default.DarkMode, "Theme")
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    listOf("Dashboard", "Terminal", "Files", "FTP").forEach { item ->
                        NavigationBarItem(
                            selected = page == item,
                            onClick = { page = item },
                            icon = { Icon(when(item) {
                                "Dashboard" -> Icons.Default.Dashboard
                                "Terminal" -> Icons.Default.Terminal
                                "Files" -> Icons.Default.Folder
                                else -> Icons.Default.Cloud
                            }, null) },
                            label = { Text(item) }
                        )
                    }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
                if (!vm.connected) ConnectPanel(vm)
                when (page) {
                    "Dashboard" -> DashboardPage(vm)
                    "Terminal" -> TerminalPage(vm)
                    "Files" -> FilesPage(vm)
                    "FTP" -> FtpPage()
                }
            }
        }
    }
}

@Composable
fun ConnectPanel(vm: ServerViewModel) {
    var name by remember { mutableStateOf("My Server") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("22") }
    var user by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var useKey by remember { mutableStateOf(false) }

    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("Connect to server", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(name, { name = it }, label = { Text("Server name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(host, { host = it }, label = { Text("Host / IP") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(port, { port = it }, label = { Text("Port") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(user, { user = it }, label = { Text("Username") }, modifier = Modifier.weight(2f), singleLine = true)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(useKey, { useKey = it })
                Text("Use SSH private key")
            }
            if (useKey) OutlinedTextField(key, { key = it }, label = { Text("Private key (PEM / OpenSSH)") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
            else OutlinedTextField(password, { password = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Button(
                onClick = {
                    if (host.isNotBlank() && user.isNotBlank()) vm.connect(
                        ServerProfile(name, host.trim(), port.toIntOrNull() ?: 22, user.trim(),
                            if (useKey) "" else password, if (useKey) key else "")
                    )
                },
                enabled = !vm.busy && host.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { if (vm.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Link, null); Spacer(Modifier.width(8.dp)); Text("Connect") }
            if (vm.error.isNotBlank()) Text(vm.error, color = MaterialTheme.colorScheme.error)
            Text("安全提示：此原型未验证 SSH 主机密钥，仅限隔离测试，切勿输入生产凭据。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun DashboardPage(vm: ServerViewModel) {
    Spacer(Modifier.height(14.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("Server overview", style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = { vm.refreshStats() }, enabled = vm.connected) { Icon(Icons.Default.Refresh, null); Text("Refresh") }
    }
    Text(vm.status, color = if (vm.connected) Color(0xFF70D6C1) else MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(12.dp))
    listOf("CPU / Load" to vm.cpu, "Memory" to vm.memory, "Disk" to vm.disk, "Uptime" to vm.uptime).forEach { (label, value) ->
        Card(Modifier.fillMaxWidth().padding(bottom = 9.dp)) {
            Column(Modifier.padding(15.dp)) {
                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
    if (vm.connected) OutlinedButton(onClick = { vm.disconnect() }, modifier = Modifier.fillMaxWidth()) { Text("Disconnect") }
}

@Composable
fun TerminalPage(vm: ServerViewModel) {
    Spacer(Modifier.height(8.dp))
    Text("SSH command console", style = MaterialTheme.typography.titleMedium)
    Card(Modifier.weight(1f).fillMaxWidth().padding(top = 10.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF090D10))) {
        Text(vm.output, Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), color = Color(0xFFB7F7D4), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(vm.command, { vm.command = it }, modifier = Modifier.weight(1f), singleLine = true,
            placeholder = { Text("Enter command…") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
        IconButton(onClick = { vm.runCommand(vm.command) }, enabled = vm.connected && vm.command.isNotBlank()) { Icon(Icons.Default.Send, "Run") }
    }
    Text("此版本使用 SSH exec，不支持 vim/tmux 等全屏交互式 PTY。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
}

@Composable
fun FilesPage(vm: ServerViewModel) {
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("SFTP File Manager", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        IconButton(onClick = { vm.listFiles(vm.currentPath) }, enabled = vm.connected) { Icon(Icons.Default.Refresh, "Refresh") }
    }
    Text(vm.currentPath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (vm.connected) {
        Row {
            TextButton(onClick = { vm.listFiles("/") }) { Text("Root") }
            TextButton(onClick = { vm.listFiles(vm.currentPath.substringBeforeLast("/", "").ifBlank { "/" }) }) { Text("Up") }
        }
    }
    LazyColumn {
        items(vm.entries) { entry ->
            ListItem(
                headlineContent = { Text(entry.name) },
                supportingContent = { Text(if (entry.directory) "Directory" else "${entry.size} bytes") },
                leadingContent = { Icon(if (entry.directory) Icons.Default.Folder else Icons.Default.InsertDriveFile, null) },
                trailingContent = { if (!entry.directory) IconButton(onClick = { vm.deleteFile("${vm.currentPath.trimEnd('/')}/${entry.name}") }) { Icon(Icons.Default.Delete, "Delete") } },
                modifier = Modifier.clickable(enabled = entry.directory) {
                    vm.listFiles("${vm.currentPath.trimEnd('/')}/${entry.name}")
                }
            )
            HorizontalDivider()
        }
    }
    if (!vm.connected) Text("Connect to an SSH server to browse files.")
}

@Composable
fun FtpPage() {
    Spacer(Modifier.height(12.dp))
    Icon(Icons.Default.CloudQueue, null, Modifier.size(42.dp), tint = MaterialTheme.colorScheme.primary)
    Text("FTP / FTPS", style = MaterialTheme.typography.titleLarge)
    Text("FTP connection and transfer functionality is not implemented yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
}
