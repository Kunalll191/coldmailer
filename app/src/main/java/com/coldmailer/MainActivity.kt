package com.coldmailer

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Xml
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.util.Properties
import java.util.zip.ZipInputStream
import javax.mail.Authenticator
import javax.mail.Message
import javax.mail.PasswordAuthentication
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage

data class Acc(val email: String, val pass: String, val on: Boolean = true)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { App() } } }
    }
}

@Composable
fun App() {
    val ctx = LocalContextCompat()
    val scope = rememberCoroutineScope()
    val accounts = remember { mutableStateListOf<Acc>() }
    var newEmail by remember { mutableStateOf("") }
    var newPass by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("Hello {{Name}}") }
    var body by remember { mutableStateOf("Hi {{Name}},\n\nWrite your message here. Any Excel column works as {{ColumnName}}.\n\nRegards") }
    var footer by remember { mutableStateOf("If you do not want more emails from us, just reply STOP.") }
    var delaySec by remember { mutableStateOf("20") }
    var cap by remember { mutableStateOf("100") }
    var rows by remember { mutableStateOf<List<Map<String, String>>>(emptyList()) }
    var fileInfo by remember { mutableStateOf("No Excel file selected") }
    val log = remember { mutableStateListOf<String>() }
    var job by remember { mutableStateOf<Job?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) try {
            rows = readXlsx(ctx, uri)
            fileInfo = "${rows.size} rows. Columns: ${rows.firstOrNull()?.keys?.joinToString()}"
        } catch (e: Exception) { fileInfo = "Could not read file: ${e.message}" }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Cold Mailer", style = MaterialTheme.typography.headlineSmall)

        Text("1. Sending accounts (use an app password)", style = MaterialTheme.typography.titleSmall)
        accounts.forEachIndexed { i, a ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(a.on, { accounts[i] = a.copy(on = it) })
                Text(a.email, Modifier.weight(1f))
                TextButton({ accounts.removeAt(i) }) { Text("Remove") }
            }
        }
        OutlinedTextField(newEmail, { newEmail = it }, label = { Text("Email") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(newPass, { newPass = it }, label = { Text("App password") }, modifier = Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation())
        Button({ if (newEmail.contains("@") && newPass.isNotBlank()) { accounts.add(Acc(newEmail.trim(), newPass.trim())); newEmail = ""; newPass = "" } }) { Text("Add account") }

        Text("2. Excel file (.xlsx, first row = headers, one column with Email)", style = MaterialTheme.typography.titleSmall)
        Button({ picker.launch(arrayOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) }) { Text("Upload Excel") }
        Text(fileInfo)

        Text("3. Message (use {{Name}}, {{Company}} etc.)", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(subject, { subject = it }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(body, { body = it }, label = { Text("Main message") }, modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp))
        OutlinedTextField(footer, { footer = it }, label = { Text("Opt-out line (added at the end)") }, modifier = Modifier.fillMaxWidth())

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(delaySec, { delaySec = it.filter(Char::isDigit) }, label = { Text("Seconds between mails") }, modifier = Modifier.weight(1f), singleLine = true)
            OutlinedTextField(cap, { cap = it.filter(Char::isDigit) }, label = { Text("Max per account") }, modifier = Modifier.weight(1f), singleLine = true)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = job?.isActive != true, onClick = {
                val active = accounts.filter { it.on }
                if (active.isEmpty() || rows.isEmpty()) { log.add("Add an account and upload Excel first"); return@Button }
                log.clear()
                job = scope.launch(Dispatchers.IO) {
                    val emailKey = rows.first().keys.firstOrNull { it.lowercase().contains("mail") } ?: run { withContext(Dispatchers.Main) { log.add("No Email column found") }; return@launch }
                    val used = IntArray(active.size)
                    var sent = 0
                    for ((n, row) in rows.withIndex()) {
                        val to = row[emailKey]?.trim().orEmpty()
                        if (!to.contains("@")) { withContext(Dispatchers.Main) { log.add("Row ${n + 2}: skipped, no valid email") }; continue }
                        val limit = cap.toIntOrNull() ?: 100
                        val idx = (0 until active.size).map { (n + it) % active.size }.firstOrNull { used[it] < limit }
                        if (idx == null) { withContext(Dispatchers.Main) { log.add("All accounts reached the limit. Stopped.") }; break }
                        val acc = active[idx]
                        val msg = fill(body, row) + if (footer.isNotBlank()) "\n\n--\n$footer" else ""
                        try {
                            send(acc, to, fill(subject, row), msg)
                            used[idx]++; sent++
                            withContext(Dispatchers.Main) { log.add("Sent to $to from ${acc.email}") }
                        } catch (e: Exception) {
                            withContext(Dispatchers.Main) { log.add("FAILED $to: ${e.message}") }
                        }
                        delay((delaySec.toLongOrNull() ?: 20L) * 1000)
                    }
                    withContext(Dispatchers.Main) { log.add("Done. Sent $sent of ${rows.size}") }
                }
            }) { Text("Start sending") }
            OutlinedButton({ job?.cancel(); log.add("Stopped") }) { Text("Stop") }
        }
        log.takeLast(60).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
fun LocalContextCompat(): Context = androidx.compose.ui.platform.LocalContext.current

fun fill(t: String, row: Map<String, String>): String {
    var out = t
    for ((k, v) in row) out = out.replace(Regex("\\{\\{\\s*" + Regex.escape(k) + "\\s*\\}\\}", RegexOption.IGNORE_CASE), Regex.escapeReplacement(v))
    return out.replace(Regex("\\{\\{[^}]*\\}\\}"), "")
}

fun smtpHost(email: String): String {
    val d = email.substringAfter("@").lowercase()
    return when {
        d == "gmail.com" || d == "googlemail.com" -> "smtp.gmail.com"
        d.contains("outlook") || d.contains("hotmail") || d.contains("live.") -> "smtp-mail.outlook.com"
        d.contains("yahoo") -> "smtp.mail.yahoo.com"
        else -> "smtp.$d"
    }
}

fun send(a: Acc, to: String, subject: String, body: String) {
    val p = Properties().apply {
        put("mail.smtp.auth", "true"); put("mail.smtp.starttls.enable", "true")
        put("mail.smtp.host", smtpHost(a.email)); put("mail.smtp.port", "587")
        put("mail.smtp.connectiontimeout", "15000"); put("mail.smtp.timeout", "20000")
    }
    val s = Session.getInstance(p, object : Authenticator() {
        override fun getPasswordAuthentication() = PasswordAuthentication(a.email, a.pass)
    })
    val m = MimeMessage(s)
    m.setFrom(InternetAddress(a.email))
    m.setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
    m.setSubject(subject, "UTF-8")
    m.setText(body, "UTF-8")
    Transport.send(m)
}

fun colIndex(ref: String): Int {
    var n = 0
    for (c in ref) { if (c.isLetter()) n = n * 26 + (c.uppercaseChar() - 'A' + 1) else break }
    return n - 1
}

fun readXlsx(ctx: Context, uri: Uri): List<Map<String, String>> {
    var ss: ByteArray? = null
    var sheet: ByteArray? = null
    ctx.contentResolver.openInputStream(uri)!!.use { ins ->
        ZipInputStream(ins).use { z ->
            var e = z.nextEntry
            while (e != null) {
                if (e.name == "xl/sharedStrings.xml") ss = z.readBytes()
                if (e.name == "xl/worksheets/sheet1.xml") sheet = z.readBytes()
                e = z.nextEntry
            }
        }
    }
    val shared = mutableListOf<String>()
    ss?.let {
        val p = Xml.newPullParser(); p.setInput(ByteArrayInputStream(it), null)
        val sb = StringBuilder(); var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && p.name == "si") sb.clear()
            if (ev == XmlPullParser.START_TAG && p.name == "t") sb.append(p.nextText())
            if (ev == XmlPullParser.END_TAG && p.name == "si") shared.add(sb.toString())
            ev = p.next()
        }
    }
    val data = sheet ?: error("No sheet found")
    val p = Xml.newPullParser(); p.setInput(ByteArrayInputStream(data), null)
    val table = mutableListOf<Map<Int, String>>()
    var cur: MutableMap<Int, String>? = null
    var col = 0; var type = ""; var ev = p.eventType
    while (ev != XmlPullParser.END_DOCUMENT) {
        if (ev == XmlPullParser.START_TAG) when (p.name) {
            "row" -> cur = mutableMapOf()
            "c" -> { col = colIndex(p.getAttributeValue(null, "r") ?: ""); type = p.getAttributeValue(null, "t") ?: "" }
            "v" -> { val t = p.nextText(); cur?.put(col, if (type == "s") shared.getOrElse(t.toInt()) { "" } else t) }
            "t" -> if (type == "inlineStr") cur?.put(col, p.nextText())
        } else if (ev == XmlPullParser.END_TAG && p.name == "row") { cur?.let { table.add(it) }; cur = null }
        ev = p.next()
    }
    if (table.isEmpty()) return emptyList()
    val head = table[0].mapValues { it.value.trim() }
    return table.drop(1).map { r -> head.entries.associate { (i, h) -> h to (r[i] ?: "").trim() } }
        .filter { it.values.any { v -> v.isNotBlank() } }
}
