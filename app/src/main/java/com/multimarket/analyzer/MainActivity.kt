package com.multimarket.analyzer

import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import android.os.Bundle
import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import java.util.zip.ZipInputStream
import java.io.ByteArrayOutputStream
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import android.graphics.Paint as AndroidPaint
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Navy = Color(0xFF10243A)
private val Green = Color(0xFF14966C)
private val Page = Color(0xFFF3F6F9)
private val Muted = Color(0xFF718096)
private val Red = Color(0xFFC64D55)
private val Amber = Color(0xFFB7791F)

data class ImportedStockFile(val candles: List<Candle>, val message: String, val symbol: String)

data class Candle(
    val date: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double
)

private fun Candle.isValidForAnalysis(): Boolean =
    date.isNotBlank() &&
    open.isFinite() && high.isFinite() && low.isFinite() &&
    close.isFinite() && volume.isFinite() &&
    open > 0.0 && high > 0.0 && low > 0.0 && close > 0.0 &&
    volume >= 0.0 &&
    high >= maxOf(open, close, low) &&
    low <= minOf(open, close)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(243, 246, 249)
        window.navigationBarColor = android.graphics.Color.WHITE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        setContent { MaterialTheme { AnalyzerScreen(::readFile) } }
    }

    private fun readCsv(uri: Uri): Pair<List<Candle>, String> {
        return try {
            val input = contentResolver.openInputStream(uri)
                ?: return emptyList<Candle>() to "تعذر فتح الملف."
            val lines = BufferedReader(InputStreamReader(input)).use { it.readLines() }
            if (lines.size < 2) return emptyList<Candle>() to "الملف فارغ أو لا يحتوي على صف بيانات بعد عناوين الأعمدة. تأكد من اختيار ملف CSV الصحيح."

            val delimiter = when {
                lines.first().count { it == ';' } > lines.first().count { it == ',' } -> ';'
                lines.first().contains('\t') -> '\t'
                else -> ','
            }
            val header = splitCsvLine(lines.first(), delimiter).map { it.trim().lowercase(Locale.ROOT) }
            fun indexOf(vararg names: String, fallback: Int): Int {
                val found = header.indexOfFirst { h -> names.any { h == it || h.contains(it) } }
                return if (found >= 0) found else fallback
            }
            val dateI = indexOf("date", "التاريخ", fallback = 0)
            val openI = indexOf("open", "الفتح", fallback = 1)
            val highI = indexOf("high", "الأعلى", "اعلى", fallback = 2)
            val lowI = indexOf("low", "الأدنى", "ادنى", fallback = 3)
            val closeI = indexOf("close", "price", "last", "الإغلاق", "الاغلاق", "السعر", fallback = 4)
            val volumeI = indexOf("volume", "vol.", "vol", "الحجم", fallback = 5)
            val parsed = lines.drop(1).mapNotNull { line ->
                val cells = splitCsvLine(line, delimiter)
                val needed = listOf(dateI, openI, highI, lowI, closeI, volumeI)
                if (cells.size <= (needed.maxOrNull() ?: 5)) null else try {
                    val candle = Candle(
                        cells[dateI].trim(),
                        parseNumber(cells[openI]),
                        parseNumber(cells[highI]),
                        parseNumber(cells[lowI]),
                        parseNumber(cells[closeI]),
                        parseNumber(cells[volumeI])
                    )
                    if (candle.isValidForAnalysis()) candle else null
                } catch (_: Exception) { null }
            }.sortedBy { dateSortKey(it.date) }.distinctBy { dateSortKey(it.date) }

            val note = when {
                parsed.size < 35 -> "تم استيراد ${parsed.size} جلسة فقط. يلزم 35 جلسة على الأقل لبدء التحليل وحساب RSI وMACD بصورة أفضل؛ أضف بيانات تاريخية أكثر."
                parsed.size < 50 -> "تم استيراد ${parsed.size} جلسة. يمكنك الاطلاع على التحليل، لكن SMA 50 (متوسط آخر 50 جلسة) والتقييم الفني الكامل يحتاجان إلى 50 جلسة على الأقل."
                else -> "تم استيراد ${parsed.size} جلسة والتحقق من سلامة الأسعار."
            }
            parsed to note
        } catch (e: Exception) {
            emptyList<Candle>() to "تعذرت قراءة الملف. تحقق من أنه CSV وأن الصف الأول يحتوي على عناوين الأعمدة، وبالترتيب: Date, Open, High, Low, Close, Volume. التفاصيل: ${e.message ?: "صيغة الملف غير صحيحة"}"
        }
    }

    private fun readFile(uri: Uri): ImportedStockFile {
        val fileName = contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) c.getString(i) else ""
        }.orEmpty()
        val imported = if (fileName.endsWith(".xlsx", true) ||
            contentResolver.getType(uri)?.contains("spreadsheetml") == true) readExcel(uri) else readCsv(uri)
        return ImportedStockFile(imported.first, imported.second, stockSymbolFromFileName(fileName))
    }

    private fun stockSymbolFromFileName(fileName: String): String {
        var base = fileName.substringAfterLast('/').substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9_-]"), "")
            .uppercase(Locale.ROOT)
        if (base.isBlank()) return ""
        base = base.replace(Regex("^(HISTORICAL[_-]?DATA|HISTORY[_-]?DATA|DATA)[_-]+"), "")
        base = base.replace(Regex("[_-](DAILY|WEEKLY|MONTHLY|HISTORICAL|HISTORY|PRICES|PRICE)$"), "")
            .trim('_', '-')
        if (base.isBlank() || base.all(Char::isDigit)) return ""
        return base.take(24)
    }

    private fun readExcel(uri: Uri): Pair<List<Candle>, String> = try {
        val parts=mutableMapOf<String,String>()
        ZipInputStream(contentResolver.openInputStream(uri) ?: error("تعذر فتح الملف")).use { z ->
            var e=z.nextEntry
            while(e!=null) {
                if(e.name=="xl/sharedStrings.xml" || e.name=="xl/worksheets/sheet1.xml") {
                    val b=ByteArrayOutputStream(); z.copyTo(b); parts[e.name]=b.toString("UTF-8")
                }
                z.closeEntry(); e=z.nextEntry
            }
        }
        val sheet=parts["xl/worksheets/sheet1.xml"] ?: error("ورقة البيانات الأولى غير موجودة")
        val shared=Regex("<si[^>]*>(.*?)</si>",RegexOption.DOT_MATCHES_ALL).findAll(parts["xl/sharedStrings.xml"] ?: "")
            .map { m -> Regex("<t[^>]*>(.*?)</t>",RegexOption.DOT_MATCHES_ALL).findAll(m.groupValues[1]).joinToString("") { it.groupValues[1] } }.toList()
        fun col(ref:String):Int { var v=0; ref.takeWhile{it.isLetter()}.uppercase(Locale.ROOT).forEach{v=v*26+(it-'A'+1)}; return v-1 }
        val rows=Regex("<row[^>]*>(.*?)</row>",RegexOption.DOT_MATCHES_ALL).findAll(sheet).map { m ->
            val row=mutableMapOf<Int,String>()
            Regex("<c([^>]*)>(.*?)</c>",RegexOption.DOT_MATCHES_ALL).findAll(m.groupValues[1]).forEach { cell ->
                val ref=Regex("r=\"([A-Z]+[0-9]+)\"").find(cell.groupValues[1])?.groupValues?.get(1) ?: return@forEach
                val type=Regex("t=\"([^\"]+)\"").find(cell.groupValues[1])?.groupValues?.get(1) ?: ""
                val raw=Regex("<v>(.*?)</v>",RegexOption.DOT_MATCHES_ALL).find(cell.groupValues[2])?.groupValues?.get(1) ?: ""
                row[col(ref)]=if(type=="s") shared.getOrNull(raw.toIntOrNull() ?: -1) ?: "" else raw
            }; row
        }.toList()
        if(rows.size<2) error("لا توجد صفوف بيانات بعد عناوين الأعمدة في ملف Excel. تأكد من اختيار ورقة العمل التي تحتوي على الأسعار.")
        val h=rows.first().mapValues{it.value.lowercase(Locale.ROOT).trim()}
        fun ix(vararg names:String,fallback:Int)=h.entries.firstOrNull{(_,v)->names.any{v==it || v.contains(it)}}?.key ?: fallback
        val d=ix("date","التاريخ",fallback=0); val o=ix("open","الفتح",fallback=1)
        val hi=ix("high","الأعلى","اعلى",fallback=2); val lo=ix("low","الأدنى","ادنى",fallback=3)
        val c=ix("close","الإغلاق","الاغلاق",fallback=4); val v=ix("volume","الحجم",fallback=5)
        val data=rows.drop(1).mapNotNull { r -> try {
            val rawDate=r[d].orEmpty()
            val date=rawDate.toDoubleOrNull()?.let { serial ->
                val cal=Calendar.getInstance(); cal.timeInMillis=(serial-25569.0).toLong()*86400000L
                SimpleDateFormat("yyyy-MM-dd",Locale.US).format(cal.time)
            } ?: rawDate
            val x=Candle(date,parseNumber(r[o]?: ""),parseNumber(r[hi]?: ""),parseNumber(r[lo]?: ""),parseNumber(r[c]?: ""),parseNumber(r[v]?: "0"))
            if(x.isValidForAnalysis()) x else null
        } catch(_:Exception){null} }.sortedBy{dateSortKey(it.date)}.distinctBy{dateSortKey(it.date)}
        data to when {
            data.size < 35 -> "تم استيراد ${data.size} جلسة من Excel. يلزم 35 جلسة على الأقل لبدء التحليل وحساب RSI وMACD بصورة أفضل؛ أضف بيانات تاريخية أكثر."
            data.size < 50 -> "تم استيراد ${data.size} جلسة من Excel؛ SMA 50 (متوسط آخر 50 جلسة) والتقييم الفني الكامل يحتاجان إلى 50 جلسة على الأقل."
            else -> "تم استيراد ${data.size} جلسة تداول من Excel بعد التحقق من سلامة الأسعار."
        }
    } catch(e:Exception){ emptyList<Candle>() to "تعذرت قراءة ملف Excel. تحقق من وجود عناوين الأعمدة وترتيبها: Date, Open, High, Low, Close, Volume، ومن أن الملف بصيغة XLSX. التفاصيل: ${e.message ?: "تحقق من الملف."}" }

    private fun parseNumber(raw: String): Double {
        var cleaned = raw.trim()
            .replace("\"", "")
            .replace(" ", "")
            .replace("\u00A0", "")
        val suffix = cleaned.lastOrNull()?.uppercaseChar()
        if (suffix == 'K' || suffix == 'M' || suffix == 'B') cleaned = cleaned.dropLast(1)
        if (cleaned.contains(',') && cleaned.contains('.')) {
            cleaned = if (cleaned.lastIndexOf(',') > cleaned.lastIndexOf('.')) {
                cleaned.replace(".", "").replace(',', '.')
            } else {
                cleaned.replace(",", "")
            }
        } else if (cleaned.contains(',')) {
            val decimals = cleaned.substringAfterLast(',').length
            cleaned = if (decimals in 1..2) cleaned.replace(',', '.') else cleaned.replace(",", "")
        }
        val number = cleaned.toDouble()
        return number * when (suffix) {
            'K' -> 1_000.0
            'M' -> 1_000_000.0
            'B' -> 1_000_000_000.0
            else -> 1.0
        }
    }

    private fun splitCsvLine(line: String, delimiter: Char): List<String> {
        val out = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> {
                    cell.append('"'); i++
                }
                ch == '"' -> quoted = !quoted
                ch == delimiter && !quoted -> {
                    out.add(cell.toString()); cell.clear()
                }
                else -> cell.append(ch)
            }
            i++
        }
        out.add(cell.toString())
        return out
    }

    private fun dateSortKey(value: String): String {
        val s = value.trim()
        val iso = Regex("^(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})").find(s)
        if (iso != null) return "${iso.groupValues[1].padStart(4, '0')}-${iso.groupValues[2].padStart(2, '0')}-${iso.groupValues[3].padStart(2, '0')}"
        val dmy = Regex("^(\\d{1,2})[-/](\\d{1,2})[-/](\\d{4})").find(s)
        if (dmy != null) return "${dmy.groupValues[3]}-${dmy.groupValues[2].padStart(2, '0')}-${dmy.groupValues[1].padStart(2, '0')}"
        return s
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyzerScreen(importFile: (Uri) -> ImportedStockFile) {
    var symbol by remember { mutableStateOf("") }
    var candles by remember { mutableStateOf(emptyList<Candle>()) }
    var message by remember { mutableStateOf("ابدأ بكتابة رمز السهم، ثم اختر مصدر بياناته: مجلد MetaStock أو ملف Excel/CSV.") }
    var result by remember { mutableStateOf<Analysis?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var period by remember { mutableStateOf("يومي") }
    var indexedSymbols by remember { mutableStateOf(emptyList<String>()) }
    var indexSearch by remember { mutableStateOf("") }
    var indexExpanded by remember { mutableStateOf(false) }
    var classicFilter by remember { mutableStateOf("الكل") }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var metastockTree by remember { mutableStateOf(context.getSharedPreferences("metastock", android.content.Context.MODE_PRIVATE).getString("treeUri", null)) }
    LaunchedEffect(metastockTree) {
        val savedTree = metastockTree
        if (savedTree != null && indexedSymbols.isEmpty()) {
            scope.launch {
                try {
                    val loaded = withContext(Dispatchers.IO) {
                        MetaStockImporter.importFolder(context.contentResolver, Uri.parse(savedTree), "")
                    }
                    indexedSymbols = loaded.indexedSymbols
                    message = loaded.note
                } catch (e: SecurityException) {
                    context.getSharedPreferences("metastock", android.content.Context.MODE_PRIVATE).edit().remove("treeUri").apply()
                    metastockTree = null
                    indexedSymbols = emptyList()
                    message = "انتهت صلاحية الوصول إلى مجلد MetaStock. اختر المجلد مرة أخرى من زر تحميل مجلد الميتاستوك."
                } catch (e: Exception) {
                    message = "تعذرت قراءة قائمة الأسهم المحفوظة. اختر مجلد MetaStock مرة أخرى وتأكد من احتوائه على ملفات الفهرس."
                }
            }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            try {
                context.contentResolver.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.getSharedPreferences("metastock", android.content.Context.MODE_PRIVATE).edit().putString("treeUri", tree.toString()).apply()
                metastockTree = tree.toString()
                indexSearch = ""
                message = "جارٍ قراءة قائمة الأسهم من MetaStock..."
                scope.launch {
                    try {
                        val loaded = withContext(Dispatchers.IO) {
                            MetaStockImporter.importFolder(context.contentResolver, tree, symbol)
                        }
                        indexedSymbols = loaded.indexedSymbols
                        message = loaded.note
                        if (loaded.candles.isNotEmpty()) {
                            val prepared = withContext(Dispatchers.Default) {
                                val detected = detectDataPeriod(loaded.candles)
                                val grouped = aggregateCandles(loaded.candles, detected)
                                Triple(detected, grouped, if (grouped.size >= 35) TechnicalAnalyzer.analyze(grouped) else null)
                            }
                            candles = loaded.candles
                            symbol = loaded.symbol
                            period = prepared.first
                            result = prepared.third
                            if (prepared.second.size < 35) message = "تم تحميل ${loaded.candles.size} جلسة تداول صالحة فقط. يلزم 35 جلسة على الأقل لبدء التحليل؛ جرّب اختيار سهم أو فترة تتوفر لها بيانات تاريخية أكثر."
                        }
                    } catch (e: SecurityException) {
                        context.getSharedPreferences("metastock", android.content.Context.MODE_PRIVATE).edit().remove("treeUri").apply()
                        metastockTree = null
                        indexedSymbols = emptyList()
                        message = "لا توجد صلاحية للوصول إلى هذا المجلد. اختر مجلد MetaStock مرة أخرى."
                        result = null
                        candles = emptyList()
                    } catch (e: Exception) {
                        message = "تعذرت قراءة مجلد MetaStock. تأكد من اختيار المجلد الرئيسي الذي يحتوي على ملفات الفهرس وبيانات الأسهم."
                        result = null
                        candles = emptyList()
                    }
                }
            } catch (e: SecurityException) {
                message = "لم يتم منح صلاحية الوصول إلى المجلد. اختر مجلد MetaStock ووافق على السماح بالوصول إليه."
                result = null
                candles = emptyList()
            } catch (e: Exception) {
                message = "تعذر فتح مجلد MetaStock. حاول اختياره مرة أخرى."
                result = null
                candles = emptyList()
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !isLoading) {
            isLoading = true
            result = null
            message = "جارٍ قراءة الملف وتحليل البيانات..."
            scope.launch {
                try {
                    val loaded = withContext(Dispatchers.IO) { importFile(uri) }
                    val prepared = withContext(Dispatchers.Default) {
                        val detected = detectDataPeriod(loaded.candles)
                        val grouped = aggregateCandles(loaded.candles, detected)
                        Triple(detected, grouped, if (grouped.size >= 35) TechnicalAnalyzer.analyze(grouped) else null)
                    }
                    candles = loaded.candles
                    symbol = loaded.symbol
                    period = prepared.first
                    result = prepared.third
                    message = if (prepared.second.size < 35) {
                        "تم تحميل ${loaded.candles.size} جلسة من البيانات، لكن بعد تجميعها على الفترة ${prepared.first} أصبح المتاح ${prepared.second.size} جلسة فقط. يلزم 35 جلسة على الأقل لإجراء التحليل؛ اختر فترة أقصر أو وفّر بيانات تاريخية أوسع."
                    } else loaded.message
                } catch (e: Exception) {
                    candles = emptyList()
                    result = null
                    message = "تعذر استيراد الملف أو تحليل بياناته. تحقق من صيغة الملف وترتيب الأعمدة ثم حاول مرة أخرى."
                } finally {
                    isLoading = false
                }
            }
        }
    }

    Scaffold(
        containerColor = Color(0xFFE8FBEA),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "تحميل بيانات الأسهم",
                        color = Color(0xFF075C20),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                },
                actions = {
                    Icon(
                        Icons.Default.ShowChart,
                        null,
                        tint = Color(0xFF00A52B),
                        modifier = Modifier.padding(end = 18.dp).size(32.dp)
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFDDF8E2))
            )
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp)
        ) {
            Box(
                Modifier.fillMaxWidth()
                    .background(
                        Brush.verticalGradient(listOf(Color(0xFF087A22), Color(0xFFB8F6BE), Color(0xFF087A22))),
                        RoundedCornerShape(28.dp)
                    )
                    .padding(14.dp)
            ) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Button(onClick = { folderPicker.launch(null) }, modifier = Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(30.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF075C20), contentColor = Color.White)) { Text("تحميل مجلد الميتاستوك", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.height(14.dp))
                    BasicTextField(
                        value = symbol,
                        onValueChange = { symbol = it.uppercase(Locale.ROOT) },
                        modifier = Modifier.fillMaxWidth()
                            .border(2.dp, Color(0xFF168B39), RoundedCornerShape(28.dp))
                            .background(Color.White, RoundedCornerShape(28.dp))
                            .padding(horizontal = 14.dp, vertical = 20.dp),
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = Color(0xFF174E9B),
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                            textAlign = TextAlign.Center
                        ),
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                if (symbol.isBlank()) {
                                    Text(
                                        "كود السهم",
                                        color = Color(0xFF174E9B),
                                        fontSize = 22.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        textAlign = TextAlign.Center
                                    )
                                }
                                inner()
                            }
                        }
                    )

                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            val code = symbol.trim().uppercase(Locale.ROOT)
                            val treeString = metastockTree
                            if (code.isBlank()) message = "اكتب كود السهم أولاً."
                            else if (treeString == null) message = "اختر مجلد بيانات MetaStock أولاً."
                            else {
                                message = "جارٍ تحميل بيانات السهم $code من MetaStock..."
                                result = null
                                scope.launch {
                                    try {
                                        val loaded = withContext(Dispatchers.IO) {
                                            MetaStockImporter.importFolder(context.contentResolver, Uri.parse(treeString), code)
                                        }
                                        val prep = withContext(Dispatchers.Default) {
                                            val detected = detectDataPeriod(loaded.candles)
                                            val grouped = aggregateCandles(loaded.candles, detected)
                                            Triple(detected, grouped.size, if (grouped.size >= 35) TechnicalAnalyzer.analyze(grouped) else null)
                                        }
                                        candles = loaded.candles
                                        symbol = loaded.symbol.ifBlank { code }
                                        period = prep.first
                                        result = prep.third
                                        message = if (prep.second < 35) "تم تحميل ${loaded.candles.size} جلسة تداول صالحة فقط؛ يلزم 35 جلسة على الأقل لبدء التحليل. تحقق من نطاق البيانات التاريخية للسهم." else loaded.note
                                    } catch (e: SecurityException) {
                                        context.getSharedPreferences("metastock", android.content.Context.MODE_PRIVATE).edit().remove("treeUri").apply()
                                        metastockTree = null
                                        indexedSymbols = emptyList()
                                        message = "انتهت صلاحية الوصول إلى مجلد MetaStock. اختر المجلد مرة أخرى."
                                        candles = emptyList()
                                        result = null
                                    } catch (e: Exception) {
                                        message = "تعذر تحميل بيانات السهم من MetaStock. تحقق من ملفات السهم داخل المجلد ثم حاول مرة أخرى."
                                        candles = emptyList()
                                        result = null
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(28.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Green)
                    ) { Text("تحميل السهم من مجلد الميتاستوك", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            picker.launch(arrayOf("text/*","text/csv","application/vnd.ms-excel","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                        },
                        modifier = Modifier.fillMaxWidth().height(66.dp),
                        shape = RoundedCornerShape(34.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF00C82B),
                            contentColor = Color.White
                        ),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 7.dp)
                    ) {
                        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Excel/CSV", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
                                Spacer(Modifier.width(8.dp))
                                CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) {
                                    Text("تحميل السهم من ملف", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            val oldTree = metastockTree
                            if (oldTree != null) {
                                try {
                                    context.contentResolver.releasePersistableUriPermission(
                                        Uri.parse(oldTree), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                                    )
                                } catch (_: Exception) { }
                            }
                            context.getSharedPreferences("metastock", android.content.Context.MODE_PRIVATE)
                                .edit().remove("treeUri").apply()
                            metastockTree = null
                            indexedSymbols = emptyList()
                            indexSearch = ""
                            indexExpanded = false
                            symbol = ""
                            candles = emptyList()
                            message = "تمت إعادة ضبط البرنامج وإلغاء فهرس MetaStock."
                            result = null
                            period = "يومي"
                        },
                        modifier = Modifier.size(60.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFE50916),
                            contentColor = Color.White
                        ),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 8.dp),
                        contentPadding = PaddingValues(8.dp)
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.Sync, null, modifier = Modifier.size(18.dp))
                            Text("RESET", fontSize = 8.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
                Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Info, null, tint = Green)
                    Spacer(Modifier.width(8.dp))
                    Text(message, color = Muted, fontSize = 12.sp)
                }
            }
            if (isLoading) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = Green,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(9.dp))
                    Text("جارٍ تجهيز التحليل...", color = Green, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.fillMaxWidth().padding(13.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("قائمة الأسهم المتاحة في MetaStock", color = Navy, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(if (indexedSymbols.isEmpty()) "حمّل مجلد الميتاستوك من الزر أعلاه أولاً." else "${indexedSymbols.size} رمز سهم موجود في المجلد ويمكن البحث عنه وتحميل بياناته", color = Muted, fontSize = 12.sp)
                        }
                        Button(
                            onClick = { indexExpanded = !indexExpanded },
                            modifier = Modifier.height(42.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF16A34A),
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp)
                        ) {
                            Text(
                                if (indexExpanded) "إغلاق القائمة" else "فتح القائمة",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                    if (indexExpanded && indexedSymbols.isNotEmpty()) {
                        BasicTextField(value = indexSearch, onValueChange = { indexSearch = it.uppercase(Locale.ROOT) },
                            modifier = Modifier.fillMaxWidth().background(Page, RoundedCornerShape(10.dp)).padding(12.dp), singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(color = Navy, fontSize = 14.sp),
                            decorationBox = { inner -> Box { if (indexSearch.isBlank()) Text("ابحث برمز السهم أو اسم الشركة", color = Muted); inner() } })
                        Spacer(Modifier.height(8.dp))
                        val filteredSymbols = indexedSymbols.filter { ticker ->
                            ticker.contains(indexSearch.trim(), ignoreCase = true)
                        }
                        Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                            filteredSymbols.forEach { ticker ->
                                TextButton(onClick = {
                                    val uriString = metastockTree
                                    if (uriString != null) {
                                        indexSearch = ticker
                                        message = "جارٍ تحميل بيانات $ticker..."
                                        result = null
                                        scope.launch {
                                            try {
                                                val treeUri = Uri.parse(uriString)
                                                val loaded = withContext(Dispatchers.IO) {
                                                    MetaStockImporter.importFolder(context.contentResolver, treeUri, ticker)
                                                }
                                                val analysisData = withContext(Dispatchers.Default) {
                                                    val detected = detectDataPeriod(loaded.candles)
                                                    val grouped = aggregateCandles(loaded.candles, detected)
                                                    val analysis = if (grouped.size >= 35) TechnicalAnalyzer.analyze(grouped) else null
                                                    Triple(detected, grouped.size, analysis)
                                                }
                                                candles = loaded.candles
                                                symbol = loaded.symbol
                                                period = analysisData.first
                                                result = analysisData.third
                                                message = if (analysisData.second < 35) "تم تحميل ${loaded.candles.size} جلسة تداول صالحة فقط؛ يلزم 35 جلسة على الأقل لبدء التحليل. تحقق من نطاق البيانات التاريخية للسهم." else loaded.note
                                            } catch (e: Exception) {
                                                message = "تعذر تحميل $ticker: ${e.message ?: "خطأ"}"
                                            }
                                        }
                                    } else message = "اختر مجلد بيانات MetaStock أولاً."
                                }, modifier = Modifier.fillMaxWidth()) {
                        Column(horizontalAlignment = Alignment.Start) {
                                        Text(ticker, color = Green, fontWeight = FontWeight.Bold)
                                        Text("رمز السهم", color = Muted, fontSize = 12.sp)
                                    }
                                }
                                Divider(color = Page)
                            }
                            if (filteredSymbols.isEmpty()) Text("لا توجد رموز مطابقة.", color = Muted, fontSize = 12.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            val a = result
            if (a == null) {
                Text("ماذا يقدم لك المحلل الفني؟", color = Navy, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(5.dp))
                Text(
                    "أدوات تساعدك على فهم حركة السهم من خلال تحليل بيانات الأسعار التاريخية ومجموعة من المؤشرات الفنية.",
                    color = Muted, fontSize = 12.sp, lineHeight = 18.sp
                )
                Feature("التقييم الفني النهائي وأسبابه", "يعرض التقييم الفني العام للسهم ودرجته، ومدى توافق المؤشرات، مع توضيح أسباب النتيجة والخلاصة العملية.")
                Feature("ملخص حالة السهم", "يوضح الحالة الحالية للسهم، وهل تميل الإشارات الفنية إلى الشراء أم البيع، مع بيان قوة الإشارة.")
                Feature("التوصيات حسب مستوى المخاطرة", "يعرض أساليب التعامل مع السهم وفق مستويات المخاطرة المنخفضة والمتوسطة والمرتفعة.")
                Feature("ملخص التحليل الفني", "يقدم قراءة مختصرة لنتائج التحليل والاتجاه العام للسهم.")
                Feature("مناطق الدعم والمقاومة", "يحدد مستويات الأسعار المهمة التي قد يرتد منها السهم أو يواجه عندها مقاومة.")
                Feature("المؤشرات الفنية وما توضحه", "يشرح إشارات المؤشرات الفنية ومدى توافقها وما تعنيه بالنسبة إلى اتجاه السهم وقوة حركته.")
                Feature("حجم التداول وحركة السعر", "يربط بين حركة السعر وحجم التداول، ويوضح نشاط التداول مقارنة بمستوياته المعتادة.")
                Feature("التقرير الفني التفصيلي للسهم", "يجمع تفاصيل التحليل وأسباب التقييم والنماذج السعرية والمستويات المهمة والسيناريوهات المحتملة.")
                Feature("النماذج الكلاسيكية", "يرصد النماذج السعرية الكلاسيكية ويعرض حالتها واتجاهها ومستويات التأكيد والأهداف والإبطال.")
                Feature("إشارات الشموع — آخر 10 جلسات", "يرصد نماذج الشموع اليابانية الحديثة ويشرح دلالتها الفنية المحتملة.")
                Feature("سيناريوهات محتملة لحركة السعر", "يعرض السيناريوهات المحتملة لحركة السهم والمستويات التي تساعد على متابعة كل سيناريو.")
                Spacer(Modifier.height(8.dp))
                Text("ترتيب الأعمدة المطلوب: Date (التاريخ)، Open (الفتح)، High (أعلى سعر)، Low (أقل سعر)، Close (الإغلاق)، Volume (حجم التداول).", color = Muted, fontSize = 11.sp)
                Spacer(Modifier.height(4.dp))
                Text("التحليل مبني على البيانات التاريخية المستوردة، وهو أداة مساعدة وليس توصية شراء أو بيع.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
            } else {
                Text("تحليل ${symbol.ifBlank { "السهم المستورد" }}", color = Navy, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("آخر جلسة: ${a.last.date}", color = Muted, fontSize = 11.sp)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf("يومي","أسبوعي","شهري").forEach { p ->
                        FilterChip(
                            selected = period == p,
                            onClick = {
                                if (!isLoading && period != p) {
                                    isLoading = true
                                    message = "جارٍ إعادة التحليل على الفترة $p..."
                                    val sourceCandles = candles
                                    scope.launch {
                                        try {
                                            val prepared = withContext(Dispatchers.Default) {
                                                val grouped = aggregateCandles(sourceCandles, p)
                                                grouped to if (grouped.size >= 35) TechnicalAnalyzer.analyze(grouped) else null
                                            }
                                            if (prepared.first.size >= 35) {
                                                period = p
                                                result = prepared.second
                                                message = "الفترة $p: تتوفر ${prepared.first.size} جلسة بعد تجميع البيانات، وهي كافية لبدء التحليل."
                                            } else {
                                                message = "الفترة $p تضم ${prepared.first.size} جلسة فقط بعد تجميع الأسعار، بينما يحتاج التحليل إلى 35 جلسة على الأقل. لم يغيّر البرنامج الفترة المختارة؛ اختر فترة زمنية أقصر لتوفير عدد جلسات أكبر."
                                            }
                                        } catch (e: Exception) {
                                            message = "تعذر إعادة التحليل على الفترة المختارة. حاول مرة أخرى."
                                        } finally {
                                            isLoading = false
                                        }
                                    }
                                }
                            },
                            enabled = !isLoading,
                            label = { Text(p) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFFD5BCEB),
                                selectedLabelColor = Navy,
                                containerColor = Color.White,
                                labelColor = Navy
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = period == p,
                                borderColor = Muted,
                                selectedBorderColor = Color(0xFFB18AD8)
                            )
                        )
                    }
                }
                Text("الفترة الزمنية للتحليل: ${period}",color=Muted,fontSize=11.sp)

                Spacer(Modifier.height(12.dp))
                SectionTitle("التقييم الفني النهائي")
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.fillMaxWidth().padding(15.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("التوصية الفنية الموحدة", color = Muted, fontSize = 12.sp)
                                Text(
                                    a.executionRecommendation,
                                    color = recommendationColor(a.executionRecommendation),
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Text(a.scoreLabel, color = scoreColor(a.scoreLabel), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                "${a.score} / 100",
                                color = scoreColor(a.scoreLabel),
                                fontSize = 25.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { (a.score / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(8.dp),
                            color = scoreColor(a.scoreLabel),
                            trackColor = Page
                        )
                        Spacer(Modifier.height(9.dp))
                        Text(a.scoreInterpretation, color = Navy, fontSize = 12.sp, lineHeight = 18.sp)
                        Spacer(Modifier.height(7.dp))
                        Text(a.executionRecommendationReason, color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
                        Spacer(Modifier.height(9.dp))
                        Text("تفاصيل الدرجة الفنية", color = Navy, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        a.scoreParts.forEach { part ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(part.name, Modifier.weight(1f), color = Navy, fontSize = 11.sp)
                                Text("${part.points}/${part.maxPoints}", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(Modifier.height(7.dp))
                        Text(
                            if (a.sessions < 50) "عدد الجلسات: ${a.sessions}. أقل من 50 جلسة؛ لذلك لا يتوفر SMA 50 ويظل التقييم مبدئيًا."
                            else "عدد الجلسات: ${a.sessions} جلسة • " + if (a.volumeAvailable) "بيانات حجم التداول متاحة" else "بيانات حجم التداول غير مكتملة ولا تؤكد الإشارات",
                            color = Amber, fontSize = 11.sp, lineHeight = 16.sp
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "تم توحيد الدرجة والتصنيف والتوصية في هذا التقييم. قراءة التجميع أو التصريف أدناه معلومة مساندة وليست تقييمًا فنيًا ثانيًا. التقييم آلي وليس أمرًا بتنفيذ صفقة أو ضمانًا للربح.",
                            color = Muted, fontSize = 10.sp, lineHeight = 15.sp
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))

                SectionTitle("ملخص حالة السهم")
                val nearestSupport = a.supports.firstOrNull()
                val nearestResistance = a.resistances.firstOrNull()
                val secondResistance = a.resistances.getOrNull(1)
                val breakoutBuy = nearestResistance?.plus(a.atr * 0.2) ?: (a.last.close + a.atr * 0.5)
                val supportBuy = nearestSupport?.let { it + a.atr * 0.2 }
                val breakdownExit = nearestSupport?.minus(a.atr * 0.2) ?: a.invalidation
                val supportText = a.supports.take(5).joinToString(" - ") { money(it) }.ifBlank { "غير متاح" }
                val resistanceText = a.resistances.take(5).joinToString(" - ") { money(it) }.ifBlank { "غير متاح" }
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text("قراءة مساندة لحركة السعر وحجم التداول", color = Muted, fontSize = 11.sp)
                        Text(
                            a.marketState,
                            color = marketStateColor(a.marketState),
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Spacer(Modifier.height(5.dp))
                        Text("وضوح القراءة: ${a.marketStateStrength}", color = Navy, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text("المعنى ببساطة", color = Navy, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(a.marketStateInterpretation, color = marketStateColor(a.marketState), fontSize = 12.sp, lineHeight = 18.sp)
                        Spacer(Modifier.height(5.dp))
                        Text(a.marketStateReason, color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
                        Spacer(Modifier.height(5.dp))
                        Text(
                            "هذا تقدير فني من بيانات السعر والحجم، وليس إثباتًا لتحركات المحافظ أو المستثمرين الكبار.",
                            color = Muted, fontSize = 10.sp, lineHeight = 15.sp
                        )
                    }
                }
                Spacer(Modifier.height(9.dp))
                ResultCard(
                    "الدعوم: ${supportText}\n" +
                    "المقاومات: ${resistanceText}\n" +
                    "مستوى إبطال السيناريو (وقف الخسارة المقترح): ${money(a.invalidation)}؛ إغلاق السعر أسفل هذا المستوى يعني أن السيناريو الصاعد لم يعد صالحًا.\n\n" +
                    "الأهداف السعرية التقديرية (وليست مضمونة):\n" +
                    "قريب: ${money(a.targets[0])}\n" +
                    "متوسط: ${money(a.targets[1])}\n" +
                    "بعيد: ${money(a.targets[2])}\n\n" +
                    "خطة التعامل في الصعود:\n" +
                    "سيناريو الشراء بعد الاختراق: ${money(breakoutBuy)}، بشرط إغلاق السعر أعلى المقاومة مع نشاط تداول يؤكد الاختراق.\n" +
                    "سيناريو الشراء من الدعم: ${supportBuy?.let(::money) ?: "لا يوجد دعم قريب محدد"}، بشرط ظهور ارتداد واضح وتأكيده؛ مجرد ملامسة الدعم لا تكفي.\n" +
                    "منطقة محتملة لجني الربح أو تخفيف الكمية: قرب المقاومة ${nearestResistance?.let(::money) ?: "غير متاحة"}، مع متابعة الهدف القريب ${money(a.targets[0])}.\n\n" +
                    "خطة التعامل في الهبوط:\n" +
                    "سيناريو الخروج أو تخفيف الكمية: عند كسر الدعم وإغلاق السعر أسفل ${money(breakdownExit)}.\n" +
                    "شراء بعد الهبوط: راقب الدعم ${nearestSupport?.let(::money) ?: "غير متاح"}؛ لا يتم الشراء إلا بعد ارتداد وتأكيد انعكاس، وليس لمجرد ملامسة الدعم.\n" +
                    "المقاومة التالية للبيع: ${secondResistance?.let(::money) ?: nearestResistance?.let(::money) ?: "غير متاحة"}."
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    "كل المستويات والأهداف تقديرات آلية مبنية على البيانات التاريخية والفترة المختارة، وليست أسعارًا مضمونة. لا تعتمد على اختراق أو ارتداد قبل تأكيده بإغلاق السعر وحجم التداول. وقد يتجاوز السعر مستوى وقف الخسارة عند حدوث فجوة سعرية.",
                    color = Muted, fontSize = 11.sp, lineHeight = 17.sp
                )

                val bullishSetup = a.finalRating == "شراء قوي" || a.finalRating == "شراء بحذر"
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text("توصيات حسب مستوى المخاطرة", color = Navy, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text("اختر الأسلوب الذي يناسب قدرتك على تحمل تقلبات السعر؛ وتظل المستويات تقديرية.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
                        Spacer(Modifier.height(9.dp))
                        Text("LOW RISK — مخاطرة منخفضة", color = Green, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (bullishSetup) "الشراء: انتظر إغلاقًا أعلى من المقاومة عند ${money(breakoutBuy)} مع تأكيد حجم التداول. لا تطارد السعر قبل التأكيد.\nالبيع وجني الربح: راقب الهدف الأول ${money(a.targets[0])} ثم الهدف الثاني ${money(a.targets[1])}.\nوقف الخسارة: إغلاق أسفل ${money(a.invalidation)}."
                            else "الشراء: انتظار؛ لا توجد حاليًا إشارة شراء نهائية. لا تدخل إلا بعد تحسن التقييم واختراق المقاومة ${money(nearestResistance ?: breakoutBuy)} بإغلاق مؤكد.\nالبيع: راقب كسر الدعم وإغلاقًا أسفل ${money(breakdownExit)} لتأكيد استمرار الضعف.\nالمستهدفات: تُراجع بعد ظهور إشارة صعود مؤكدة.",
                            color = Muted, fontSize = 11.sp, lineHeight = 17.sp
                        )
                        Spacer(Modifier.height(9.dp))
                        Divider(color = Page)
                        Spacer(Modifier.height(8.dp))
                        Text("MEDIUM RISK — مخاطرة متوسطة", color = Amber, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (bullishSetup) "الشراء: دخول تدريجي بعد ارتداد مؤكد من منطقة الدعم ${supportBuy?.let(::money) ?: "غير محددة"}، أو بعد اختراق ${money(breakoutBuy)} بإغلاق.\nالبيع وجني الربح: تخفيف جزء من الكمية عند ${money(a.targets[0])}، ومتابعة ${money(a.targets[1])} كهدف تالٍ.\nوقف الخسارة: إغلاق أسفل ${money(a.invalidation)}."
                            else "الشراء: انتظر تأكيد انعكاس صاعد عند الدعم ${nearestSupport?.let(::money) ?: "غير متاح"} أو اختراق المقاومة؛ لا تشترِ لمجرد ملامسة الدعم.\nالبيع: خفف المراكز عند كسر الدعم، وتابع مستوى ${money(breakdownExit)}.\nالمستهدفات: لا تُفعّل قبل تأكيد سيناريو الصعود.",
                            color = Muted, fontSize = 11.sp, lineHeight = 17.sp
                        )
                        Spacer(Modifier.height(9.dp))
                        Divider(color = Page)
                        Spacer(Modifier.height(8.dp))
                        Text("HIGH RISK — مخاطرة مرتفعة", color = Red, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (bullishSetup) "الشراء: للمضاربة وبكمية محدودة فقط؛ يمكن مراقبة ارتداد مؤكد قرب الدعم ${supportBuy?.let(::money) ?: "غير محدد"}، مع عدم تعزيز المركز إلا بعد تأكيد الاختراق.\nالبيع وجني الربح: أهداف متدرجة عند ${money(a.targets[0])} ثم ${money(a.targets[1])} ثم ${money(a.targets[2])}.\nوقف الخسارة: الالتزام بمستوى إبطال السيناريو ${money(a.invalidation)} دون توسيعه."
                            else "الشراء: لا يُنصح بدخول مضاربي قبل ظهور انعكاس صاعد واضح وتغير التقييم النهائي إلى إيجابي.\nالبيع: تجنب زيادة المراكز، وراقب كسر الدعم وإغلاقًا أسفل ${money(breakdownExit)}.\nالمستهدفات: تُحدد من جديد عند ظهور إشارة صعود مؤكدة.",
                            color = Muted, fontSize = 11.sp, lineHeight = 17.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("التوصيات آلية وتعليمية وليست ضمانًا للربح. قد تحدث فجوات سعرية تتجاوز وقف الخسارة، لذلك راجع السيولة والأخبار وبيانات الشركة قبل اتخاذ القرار.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                PriceTrendChart(aggregateCandles(candles, period))

                SectionTitle("ملخص التحليل الفني")
                ResultCard(
                    "الحالة: ${a.scoreLabel}\n" +
                    "الاتجاه الحالي: ${a.trend}\n" +
                    "درجة توافق المؤشرات: ${a.score}/100\n" +
                    when {
                        a.score >= 75 && a.trend == "صاعد" ->
                            "القراءة: أغلب المؤشرات متوافقة مع اتجاه صاعد، لكن يلزم متابعة تأكيد الحركة."
                        a.score <= 35 && a.trend == "هابط" ->
                            "القراءة: توجد ضغوط فنية هابطة؛ راجع مستويات الدعم ومؤشرات الزخم."
                        a.score >= 62 ->
                            "القراءة: توجد إشارات إيجابية جزئيًا، لكنها لا تزال بحاجة إلى تأكيد."
                        else ->
                            "القراءة: الإشارات مختلطة أو غير كافية لتحديد اتجاه واضح."
                    }
                )
                Spacer(Modifier.height(8.dp))
                Text("هذه قراءة تعليمية آلية للبيانات التاريخية وليست توصية شراء أو بيع أو ضمانًا للربح.", color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
                Spacer(Modifier.height(12.dp))
                // Build 343 preview: render all five detected levels in each card.
                SectionTitle("مناطق الدعم والمقاومة")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Metric("الدعوم الأقرب", a.supports.joinToString("\n") { money(it) }.ifBlank { "غير متاح" }, Modifier.weight(1f))
                    Metric("المقاومات الأقرب", a.resistances.joinToString("\n") { money(it) }.ifBlank { "غير متاح" }, Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                SectionTitle("المؤشرات الفنية الستة")
                val nearEma30 = a.ema30?.let { kotlin.math.abs(a.last.close - it) / it <= 0.005 } ?: false
                val nearSma50 = a.sma50?.let { kotlin.math.abs(a.last.close - it) / it <= 0.005 } ?: false
                val ema30Color = a.ema30?.let { when {
                    nearEma30 -> Amber
                    a.last.close > it -> Green
                    else -> Red
                } } ?: Muted
                val sma50Color = a.sma50?.let { when {
                    nearSma50 -> Amber
                    a.last.close > it -> Green
                    else -> Red
                } } ?: Muted
                val rsiColor = when {
                    a.rsi > 70.0 -> Red
                    a.rsi in 48.0..52.0 -> Amber
                    a.rsi > 52.0 -> Green
                    a.rsi >= 30.0 -> Red
                    else -> Amber
                }
                val macdColor = a.macd?.let { if (it > 0.0) Green else if (it < 0.0) Red else Amber } ?: Muted
                val signalColor = if (a.macd != null && a.macdSignal != null) when {
                    a.macd > a.macdSignal -> Green
                    a.macd < a.macdSignal -> Red
                    else -> Amber
                } else Muted
                val atrChange = if (a.atrPrevious > 0.0) (a.atr - a.atrPrevious) / a.atrPrevious else 0.0
                val atrColor = when {
                    atrChange > 0.03 -> Red
                    atrChange < -0.03 -> Green
                    else -> Amber
                }
                val rsiState = when {
                    a.rsi > 70.0 -> "تشبع شرائي: ضغط الشراء مرتفع وقد يتعرض السهم لتصحيح؛ ليست إشارة بيع تلقائية."
                    a.rsi in 48.0..52.0 -> "حول مستوى 50: توازن نسبي بين قوى الشراء والبيع."
                    a.rsi > 52.0 -> "قوة إيجابية: المشترون لديهم أفضلية نسبية."
                    a.rsi >= 30.0 -> "ضعف نسبي: البائعون لديهم أفضلية نسبية."
                    else -> "تشبع بيعي: ضغط البيع مرتفع وقد يظهر ارتداد، دون ضمان حدوثه."
                }
                val ema30State = a.ema30?.let { when {
                    nearEma30 -> "السعر قريب من EMA 30؛ يختبر المتوسط وقد يتحدد الاتجاه بعد تجاوزه أو الارتداد منه."
                    a.last.close > it -> "السعر أعلى من EMA 30؛ الاتجاه القصير يميل للإيجابية."
                    else -> "السعر أقل من EMA 30؛ الاتجاه القصير يميل للسلبية."
                } } ?: "لا تتوفر بيانات كافية لحساب المتوسط."
                val sma50State = a.sma50?.let { when {
                    nearSma50 -> "السعر قريب من SMA 50؛ يختبر المتوسط وقد يعمل دعماً أو مقاومة."
                    a.last.close > it -> "السعر أعلى من SMA 50؛ الاتجاه المتوسط يميل للإيجابية."
                    else -> "السعر أقل من SMA 50؛ الاتجاه المتوسط يميل للسلبية."
                } } ?: "لا تتوفر بيانات كافية لحساب المتوسط."
                val macdState = a.macd?.let { when {
                    it > 0.0 -> "أعلى من الصفر: الزخم العام إيجابي."
                    it < 0.0 -> "أقل من الصفر: الزخم العام سلبي."
                    else -> "حول الصفر: لا توجد أفضلية واضحة للزخم."
                } } ?: "غير متاح."
                val signalState = if (a.macd != null && a.macdSignal != null) when {
                    a.macd > a.macdSignal -> "MACD أعلى من خط الإشارة: الزخم يتحسن وقد يدعم الصعود."
                    a.macd < a.macdSignal -> "MACD أقل من خط الإشارة: الزخم يضعف وقد يدعم الهبوط."
                    else -> "المؤشران متساويان: توازن في الزخم."
                } else "غير متاح."
                val atrState = when {
                    atrChange > 0.03 -> "ATR يرتفع مقارنة بالقراءة السابقة؛ التذبذب واتساع الحركة والمخاطرة أعلى."
                    atrChange < -0.03 -> "ATR ينخفض مقارنة بالقراءة السابقة؛ حركة السعر أهدأ والتذبذب أقل."
                    else -> "ATR مستقر نسبياً مقارنة بالقراءة السابقة؛ مستوى التذبذب لم يتغير كثيراً."
                }
                val bollingerColor = when {
                    a.last.close > a.bbUpper -> Red
                    a.last.close < a.bbLower -> Green
                    a.last.close > a.bbMiddle -> Green
                    a.last.close < a.bbMiddle -> Red
                    else -> Amber
                }
                val bollingerState = when {
                    a.last.close > a.bbUpper -> "الإغلاق أعلى الحد العلوي: قوة سعرية أو امتداد للحركة؛ ليست إشارة بيع تلقائية."
                    a.last.close < a.bbLower -> "الإغلاق أسفل الحد السفلي: ضغط بيعي مرتفع؛ لا يعني شراء تلقائياً دون تأكيد ارتداد."
                    a.last.close > a.bbMiddle -> "السعر بين الخط الأوسط والحد العلوي: ميل إيجابي نسبيًا."
                    a.last.close < a.bbMiddle -> "السعر بين الخط الأوسط والحد السفلي: ميل سلبي نسبيًا."
                    else -> "السعر عند الخط الأوسط: توازن حول متوسط 20 جلسة."
                }
                val indicatorRows = listOf(
                    Triple("Bollinger Bands", money(a.bbMiddle), bollingerColor to when {
                        a.last.close > a.bbUpper -> "فوق الحد العلوي"
                        a.last.close < a.bbLower -> "تحت الحد السفلي"
                        a.last.close > a.bbMiddle -> "فوق المتوسط"
                        a.last.close < a.bbMiddle -> "تحت المتوسط"
                        else -> "عند المتوسط"
                    }),
                    Triple("RSI 14", one(a.rsi), rsiColor to when {
                        a.rsi > 70.0 -> "تشبع شرائي"
                        a.rsi in 48.0..52.0 -> "متوازن"
                        a.rsi > 52.0 -> "إيجابي"
                        a.rsi >= 30.0 -> "ضعف نسبي"
                        else -> "تشبع بيعي"
                    }),
                    Triple("EMA 30", a.ema30?.let(::money) ?: "غير متاح", ema30Color to when {
                        a.ema30 == null -> "غير متاح"
                        nearEma30 -> "اختبار المتوسط"
                        a.last.close > a.ema30 -> "إيجابي"
                        else -> "سلبي"
                    }),
                    Triple("SMA 50", a.sma50?.let(::money) ?: "غير متاح", sma50Color to when {
                        a.sma50 == null -> "غير متاح"
                        nearSma50 -> "اختبار المتوسط"
                        a.last.close > a.sma50 -> "إيجابي"
                        else -> "سلبي"
                    }),
                    Triple("MACD", a.macd?.let(::money) ?: "غير متاح", macdColor to when {
                        a.macd == null -> "غير متاح"
                        a.macd > 0.0 -> "زخم إيجابي"
                        a.macd < 0.0 -> "زخم سلبي"
                        else -> "متوازن"
                    }),
                    Triple("MACD Signal", a.macdSignal?.let(::money) ?: "غير متاح", signalColor to when {
                        a.macd == null || a.macdSignal == null -> "غير متاح"
                        a.macd > a.macdSignal -> "الزخم يتحسن"
                        a.macd < a.macdSignal -> "الزخم يضعف"
                        else -> "متوازن"
                    }),
                    Triple("ATR 14", money(a.atr), atrColor to when {
                        atrChange > 0.03 -> "تذبذب أعلى"
                        atrChange < -0.03 -> "تذبذب أقل"
                        else -> "مستقر"
                    })
                )
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                        Text("ملخص القيم والحالة الحالية", color = Navy, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("المؤشر", Modifier.weight(0.85f), color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text("القيمة", Modifier.weight(0.8f), color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text("الحالة", Modifier.weight(1.15f), color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        indicatorRows.forEach { (name, value, state) ->
                            HorizontalDivider(color = Page, thickness = 1.dp)
                            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(name, Modifier.weight(0.85f), color = Navy, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                Text(value, Modifier.weight(0.8f), color = Navy, fontSize = 10.sp)
                                Text(state.second, Modifier.weight(1.15f), color = state.first, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(Modifier.height(5.dp))
                        Text("الأخضر إيجابي، الأحمر سلبي، والأصفر محايد أو تحذيري. التشبع الشرائي أو البيعي لا يعني قرار شراء أو بيع تلقائياً.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("شرح كل مؤشر وقراءة حالته", color = Navy, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(7.dp))
                IndicatorGuide("Bollinger Bands – نطاقات بولينجر", "${money(a.bbLower)} | ${money(a.bbMiddle)} | ${money(a.bbUpper)}", bollingerState,
                    listOf("الحد العلوي" to "المتوسط المتحرك 20 جلسة + انحرافين معياريين.", "الخط الأوسط" to "المتوسط المتحرك البسيط لآخر 20 جلسة.", "الحد السفلي" to "المتوسط المتحرك 20 جلسة − انحرافين معياريين.", "ملاحظة" to "ملامسة الحدود لا تعني شراء أو بيع تلقائياً؛ تُقرأ مع الاتجاه وحركة السعر."),
                    bollingerColor)
                IndicatorGuide("RSI 14 – مؤشر القوة النسبية", one(a.rsi), rsiState,
                    listOf("أعلى من 70" to "تشبع شرائي؛ احتمال تصحيح بعد صعود قوي.", "من 50 إلى 70" to "قوة إيجابية وأفضلية نسبية للمشترين.", "حول 50" to "توازن نسبي بين الشراء والبيع.", "من 30 إلى أقل من 50" to "ضعف نسبي وأفضلية للبائعين.", "أقل من 30" to "تشبع بيعي؛ قد يظهر ارتداد دون ضمان."),
                    rsiColor)
                IndicatorGuide("EMA 30 – المتوسط المتحرك الأسي", a.ema30?.let(::money) ?: "غير متاح", ema30State,
                    listOf("السعر أعلى من EMA 30" to "ميل إيجابي قصير الأجل.", "السعر أقل من EMA 30" to "ميل سلبي قصير الأجل.", "السعر قريب من EMA 30" to "اختبار للمتوسط؛ راقب التجاوز أو الارتداد."),
                    ema30Color)
                IndicatorGuide("SMA 50 – المتوسط المتحرك البسيط", a.sma50?.let(::money) ?: "غير متاح", sma50State,
                    listOf("السعر أعلى من SMA 50" to "الاتجاه المتوسط يميل للإيجابية.", "السعر أقل من SMA 50" to "الاتجاه المتوسط يميل للسلبية.", "السعر قريب من SMA 50" to "قد يعمل المتوسط دعماً أو مقاومة."),
                    sma50Color)
                IndicatorGuide("MACD – مؤشر الزخم والاتجاه", a.macd?.let(::money) ?: "غير متاح", macdState,
                    listOf("أعلى من الصفر" to "زخم إيجابي يميل للصعود.", "أقل من الصفر" to "زخم سلبي يميل للهبوط.", "الاقتراب من الصفر صعوداً" to "تحسن محتمل في الزخم.", "الاقتراب من الصفر هبوطاً" to "ضعف محتمل في الزخم."),
                    macdColor)
                IndicatorGuide("MACD Signal – خط الإشارة", a.macdSignal?.let(::money) ?: "غير متاح", signalState,
                    listOf("MACD أعلى من Signal" to "الزخم يتحسن وإشارة لاحتمال الصعود.", "MACD أقل من Signal" to "الزخم يضعف وإشارة لاحتمال الهبوط.", "المؤشران متساويان" to "توازن في الزخم."),
                    signalColor)
                IndicatorGuide("ATR 14 – متوسط المدى الحقيقي", money(a.atr), atrState,
                    listOf("ارتفاع ATR" to "تذبذب أكبر وحركة أوسع ومخاطرة أعلى.", "انخفاض ATR" to "تذبذب أقل وحركة سعرية أهدأ.", "ثبات ATR" to "مستوى التذبذب مستقر نسبياً.", "ملاحظة" to "ATR يقيس التذبذب ولا يحدد اتجاه السعر."),
                    atrColor)

                Spacer(Modifier.height(12.dp))
                SectionTitle("حجم التداول وحركة السعر")
                val liquidityText = when {
                    !a.volumeAvailable -> "بيانات التداول غير كافية"
                    a.volumeRatio >= 1.3 -> "التداول مرتفع"
                    a.volumeRatio <= 0.7 -> "التداول منخفض"
                    else -> "التداول متوسط"
                }
                val liquidityColor = when {
                    !a.volumeAvailable -> Amber
                    a.volumeRatio >= 1.3 -> Green
                    a.volumeRatio <= 0.7 -> Red
                    else -> Amber
                }
                val priceLocation = when {
                    nearestSupport != null && (a.last.close - nearestSupport) / a.last.close <= 0.03 -> "السعر قريب من منطقة دعم"
                    nearestResistance != null && (nearestResistance - a.last.close) / a.last.close <= 0.025 -> "السعر قريب من منطقة مقاومة"
                    else -> "السعر بين مناطق الدعم والمقاومة"
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("حركة السعر وحجم التداول", Modifier.weight(1f), color = Navy, fontSize = 13.sp)
                            Text(liquidityText, color = liquidityColor, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        Spacer(Modifier.height(7.dp))
                        Text(
                            if (a.volumeAvailable) "حجم التداول مقارنة بالمعتاد: ${when {
                                a.volumeRatio >= 1.3 -> "أعلى من المعتاد"
                                a.volumeRatio <= 0.7 -> "أقل من المعتاد"
                                else -> "قريب من المعتاد"
                            }}" else "لا تتوفر بيانات كافية للحكم على حجم التداول.",
                            color = Muted, fontSize = 11.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Divider(color = Page)
                        Spacer(Modifier.height(9.dp))
                        Text("مكان السعر: $priceLocation", color = Navy, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Spacer(Modifier.height(6.dp))
                        Text("اتجاه السهم: ${a.trend}", color = when {
                            a.trend == "صاعد" || a.trend == "تحسن صاعد" -> Green
                            a.trend == "هابط" || a.trend == "ضغط هابط" -> Red
                            else -> Amber
                        }, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                // Cache expensive report calculations: typing in the symbol field must not rerun analysis.
                val reportCandles = remember(candles, period) { aggregateCandles(candles, period) }
                val marketDiagnostics = remember(reportCandles) { MarketAnalyzer.inspect(reportCandles) }
                val detectedClassicPatterns = remember(reportCandles) { ClassicPatternScanner.scan(reportCandles) }
                val marketReport = remember(reportCandles, a, detectedClassicPatterns, marketDiagnostics) {
                    MarketAnalyzer.buildReport(reportCandles, a, detectedClassicPatterns, marketDiagnostics)
                }
                SectionTitle("التقرير الفني التفصيلي للسهم")
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text("ملخص التحليل", color = Navy, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(5.dp))
                        Text(marketReport.summary, color = Navy, fontSize = 12.sp, lineHeight = 18.sp)
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Metric("الاتجاه العام", marketReport.trend, Modifier.weight(1f))
                            Metric("قوة التقييم", a.score.toString() + "/100", Modifier.weight(1f))
                            Metric("توافق الإشارات", marketReport.alignment, Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("مدى توافق المؤشرات الفنية مع بعضها", color = Navy, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        marketReport.indicatorReasons.forEach { reason ->
                            Text("• " + reason, color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
                        }
                        Spacer(Modifier.height(7.dp))
                        Text("النماذج السعرية التي رصدها البرنامج", color = Navy, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text(marketReport.patternSummary, color = Muted, fontSize = 10.sp, lineHeight = 16.sp)
                        Spacer(Modifier.height(7.dp))
                        Text("مستويات الأسعار المهمة للمتابعة", color = Navy, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text("سعر تأكيد الإشارة أو مستوى المتابعة: " + marketReport.triggerText, color = Color(0xFF315E9B), fontSize = 11.sp)
                        Text("الأهداف السعرية المحتملة (حسابات نظرية): " + marketReport.targetsText, color = Green, fontSize = 11.sp)
                        Text("مستوى إبطال السيناريو: " + money(a.invalidation), color = Red, fontSize = 11.sp)
                        Text("مناطق الدعم: " + marketReport.supportText, color = Muted, fontSize = 10.sp)
                        Text("مناطق المقاومة: " + marketReport.resistanceText, color = Muted, fontSize = 10.sp)
                        Spacer(Modifier.height(7.dp))
                        Text("لماذا حصل السهم على هذا التقييم؟ " + marketReport.reasonSummary, color = Muted, fontSize = 10.sp, lineHeight = 16.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                SectionTitle("النماذج الكلاسيكية")
                val classicData = reportCandles
                val averageVolume = remember(classicData) {
                    val volumeBaseline = classicData.takeLast(21).dropLast(1).map { it.volume }.filter { it > 0.0 }
                    volumeBaseline.average().takeIf { it.isFinite() && it > 0.0 } ?: 0.0
                }
                val currentVolumeRatio = remember(classicData, averageVolume) {
                    if (averageVolume > 0.0 && classicData.isNotEmpty()) classicData.last().volume / averageVolume else 0.0
                }
                val classicPatterns = remember(classicData, currentVolumeRatio, detectedClassicPatterns) {
                    detectedClassicPatterns.map { p ->
                        val distancePct = if (p.trigger > 0.0 && classicData.isNotEmpty()) abs(classicData.last().close - p.trigger) / p.trigger * 100.0 else 100.0
                        val proximityBonus = (10.0 - distancePct).coerceIn(0.0, 10.0)
                        val volumeBonus = when {
                            currentVolumeRatio >= 1.5 -> 8.0
                            currentVolumeRatio >= 1.2 -> 5.0
                            currentVolumeRatio >= 1.0 -> 2.0
                            else -> 0.0
                        }
                        val adjustedScore = (p.confidence + proximityBonus + volumeBonus).coerceIn(0.0, 100.0)
                        Triple(p, distancePct, adjustedScore)
                    }.sortedByDescending { it.third }
                }
                val filteredClassicPatterns = remember(classicPatterns, classicFilter) {
                    classicPatterns.filter { item ->
                        when (classicFilter) {
                            "قوي" -> item.third >= 70.0
                            "متوسط" -> item.third >= 50.0 && item.third < 70.0
                            "ضعيف" -> item.third < 50.0
                            else -> true
                        }
                    }
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text("يفحص البرنامج أشكالًا سعرية معروفة. وتظهر المستويات المحتملة إذا أكد السعر النموذج أو فشل في تأكيده؛ وهي مستويات تقديرية وليست نتائج مضمونة.", color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            listOf("الكل", "قوي", "متوسط", "ضعيف").forEach { option ->
                                FilterChip(selected = classicFilter == option, onClick = { classicFilter = option },
                                    label = { Text(option, fontSize = 11.sp) })
                            }
                        }
                        Spacer(Modifier.height(5.dp))
                        Text("مستوى تقييم النموذج: مرتفع عند 70% فأكثر، متوسط من 50% إلى أقل من 70%، ومنخفض أقل من 50%. هذه درجة فنية لترتيب النماذج وليست احتمالًا إحصائيًا لنجاحها.", color = Muted, fontSize = 10.sp)
                        Spacer(Modifier.height(8.dp))
                        if (filteredClassicPatterns.isEmpty()) {
                            Text(if (classicPatterns.isEmpty()) "لم يرصد الفحص نموذجًا كلاسيكيًا مستوفيًا للشروط. قد يكون السبب عدم اكتمال شكل النموذج أو عدم كفاية البيانات؛ لا يعني ذلك بالضرورة عدم وجود نموذج على الرسم." else "لا توجد نماذج ضمن مستوى الفلتر المختار.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                        } else {
                            filteredClassicPatterns.forEachIndexed { i, item ->
                                val p = item.first
                                val distancePct = item.second
                                val priority = item.third
                                if (i > 0) { Spacer(Modifier.height(8.dp)); Divider(color = Page); Spacer(Modifier.height(8.dp)) }
                                val pc = when(p.bias) { "صاعد" -> Green; "هابط" -> Red; else -> Amber }
                                Text(classicPatternBilingualName(p.name), color = Navy, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(5.dp))
                                val stageColor = when (p.stage) {
                                    "اختراق مؤكد" -> Green
                                    "فاشل" -> Red
                                    "قيد التكوين" -> Amber
                                    else -> Color(0xFF2875B8)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("حالة النموذج: ${p.stage}", color = stageColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    Text(if (p.volumeRatio > 0.0) "الحجم: ${String.format(Locale.US, "%.2f", p.volumeRatio)}× المتوسط (${String.format(Locale.US, "%.0f", p.volumeRatio * 100)}%)" else "الحجم: غير متاح", color = Muted, fontSize = 10.sp)
                                }
                                Spacer(Modifier.height(5.dp))
                                Text("السيولة اليومية المتوسطة: ${if (p.averageDailyValue > 0.0) String.format(Locale.US, "%.0f", p.averageDailyValue) else "غير متاحة"}", color = Muted, fontSize = 10.sp)
                                Text("الدخول: ${String.format(Locale.US, "%.4f", p.entryPrice)}  |  الهدف: ${String.format(Locale.US, "%.4f", p.targetSuccess)}  |  وقف الخسارة المقترح: ${String.format(Locale.US, "%.4f", p.invalidation)}", color = Navy, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                Text("تأكيد الاختراق يتطلب حجمًا لا يقل عن 1.20× المتوسط. وقف الخسارة المقترح لإدارة الصفقة، أما مستوى فشل النموذج فهو مرجع فني مستقل.", color = Muted, fontSize = 9.sp, lineHeight = 13.sp)
                                Text(if (p.riskReward > 0.0) "العائد إلى المخاطرة: ${String.format(Locale.US, "%.2f", p.riskReward)} : 1" else "العائد إلى المخاطرة: غير متاح", color = pc, fontSize = 10.sp)
                                Spacer(Modifier.height(5.dp))
                                ClassicPatternChart(aggregateCandles(candles, period).takeLast(180), p)
                            }
                        }
                        Spacer(Modifier.height(7.dp))
                        Text("تنبيه: يكتشف البرنامج النماذج بصورة تقريبية اعتمادًا على قمم وقيعان السعر. لا يُعد النموذج مؤكدًا إلا بعد إغلاق السعر خارج مستوى التأكيد، والأهداف قياسات نظرية لا تضمن وصول السعر إليها.", color = Amber, fontSize = 10.sp, lineHeight = 15.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                SectionTitle("إشارات الشموع — آخر 10 جلسات")
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(
                            "يعرض هذا القسم نماذج الشموع التي رُصدت خلال آخر 10 جلسات، ويتحقق مما إذا كان إغلاق الجلسة التالية قد أكد كل نموذج.",
                            color = Muted, fontSize = 11.sp, lineHeight = 17.sp
                        )
                        Spacer(Modifier.height(9.dp))
                        if (a.recentPatterns.isEmpty()) {
                            Text(
                                "لم يتم رصد نماذج شموع أساسية واضحة خلال آخر 10 جلسات.",
                                color = Muted, fontSize = 13.sp, lineHeight = 19.sp
                            )
                        } else {
                            a.recentPatterns.forEachIndexed { index, pattern ->
                                if (index > 0) {
                                    Spacer(Modifier.height(8.dp))
                                    Divider(color = Page)
                                    Spacer(Modifier.height(8.dp))
                                }
                                val patternColor = when (pattern.direction) {
                                    "إيجابي" -> Green
                                    "سلبي" -> Red
                                    else -> Amber
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        pattern.name,
                                        Modifier.weight(1f),
                                        color = patternColor,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(pattern.direction, color = patternColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                Spacer(Modifier.height(3.dp))
                                Text("التاريخ: ${pattern.date}", color = Muted, fontSize = 11.sp)
                                Spacer(Modifier.height(4.dp))
                                Text(pattern.explanation, color = Navy, fontSize = 11.sp, lineHeight = 17.sp)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    pattern.confirmation,
                                    color = if (pattern.confirmation.startsWith("تأكدت") || pattern.confirmation.startsWith("تحول إلى")) Green
                                    else if (pattern.confirmation.startsWith("أُبطلت")) Red else Amber,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    lineHeight = 17.sp
                                )
                                Spacer(Modifier.height(8.dp))
                                PatternPriceChart(candles.takeLast(16), pattern)
                                Spacer(Modifier.height(7.dp))
                                Text(
                                    "قمة النموذج: ${money(pattern.patternHigh)}   •   قاع النموذج: ${money(pattern.patternLow)}",
                                    color = Muted, fontSize = 10.sp
                                )
                                if (pattern.confirmationDate != null && pattern.confirmationPrice != null) {
                                    Text(
                                        "إغلاق التأكيد (${pattern.confirmationDate}): ${money(pattern.confirmationPrice)}",
                                        color = Green, fontSize = 10.sp, fontWeight = FontWeight.SemiBold
                                    )
                                }
                                if (pattern.entryPrice != null && pattern.stopPrice != null) {
                                    Text(
                                        "مستوى التفعيل: ${money(pattern.entryPrice)}   •   وقف/إبطال: ${money(pattern.stopPrice)}",
                                        color = Navy, fontSize = 10.sp
                                    )
                                }
                                if (pattern.targets.isNotEmpty()) {
                                    Text(
                                        "المستهدفات النظرية: م1 ${money(pattern.targets[0])}   •   م2 ${money(pattern.targets[1])}   •   م3 ${money(pattern.targets[2])}",
                                        color = if (pattern.direction == "إيجابي") Green else Red,
                                        fontSize = 10.sp, lineHeight = 16.sp
                                    )
                                } else {
                                    Text("النموذج المحايد لا يملك مستهدفًا اتجاهيًا قبل تأكيد الاختراق.", color = Amber, fontSize = 10.sp)
                                }
                                Spacer(Modifier.height(9.dp))
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF5F8F6)),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                        Text("ماذا يعني هذا النموذج؟ ببساطة", color = Navy, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        Spacer(Modifier.height(6.dp))
                                        Text("1. شكل النموذج: ${pattern.explanation}", color = Navy, fontSize = 11.sp, lineHeight = 17.sp)
                                        Spacer(Modifier.height(4.dp))
                                        val meaning = when (pattern.direction) {
                                            "إيجابي" -> "قد يشير إلى تحسن قوة المشترين ومحاولة السعر الارتداد لأعلى."
                                            "سلبي" -> "قد يشير إلى زيادة ضغط البائعين واحتمال تعرض السعر لهبوط."
                                            else -> "يعكس ترددًا بين المشترين والبائعين؛ والاتجاه لم يُحسم بعد."
                                        }
                                        Text("2. الدلالة المحتملة: $meaning", color = Navy, fontSize = 11.sp, lineHeight = 17.sp)
                                        Spacer(Modifier.height(4.dp))
                                        val expectation = when {
                                            pattern.confirmation.startsWith("تأكدت") -> "الإشارة اجتازت شرط التأكيد المبدئي؛ راقب استمرار الحركة نحو المستهدفات."
                                            pattern.confirmation.startsWith("أُبطلت") -> "السيناريو الأصلي فقد صلاحيته؛ لا تعتمد على مستهدفاته."
                                            pattern.confirmation.startsWith("تحول إلى") -> "خرج السعر من نطاق التردد؛ تابع اتجاه الاختراق بحذر."
                                            pattern.direction == "إيجابي" -> "ننتظر إغلاقًا أعلى قمة النموذج قبل اعتبار الصعود مؤكدًا."
                                            pattern.direction == "سلبي" -> "ننتظر إغلاقًا أسفل قاع النموذج قبل اعتبار الهبوط مؤكدًا."
                                            else -> "ننتظر إغلاقًا خارج قمة أو قاع النموذج لتحديد الاتجاه."
                                        }
                                        Text("3. ما الذي يؤكد الإشارة؟ $expectation", color = Navy, fontSize = 11.sp, lineHeight = 17.sp)
                                        Spacer(Modifier.height(4.dp))
                                        val action = when {
                                            pattern.confirmation.startsWith("أُبطلت") -> "القرار: تجنب تنفيذ هذا السيناريو، وأعد تقييم السهم."
                                            pattern.confirmation.startsWith("تأكدت") -> "القرار: متابعة السعر وإدارة المخاطرة؛ التأكيد لا يضمن الوصول للأهداف."
                                            pattern.confirmation.startsWith("تحول إلى") -> "القرار: انتظر ثبات الاختراق ولا تتسرع قبل وضوح الحركة."
                                            else -> "القرار: انتظار التأكيد، وعدم الدخول اعتمادًا على شكل الشمعة وحده."
                                        }
                                        Text("4. كيفية التعامل: $action", color = patternColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, lineHeight = 17.sp)
                                    }
                                }
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    "تنبيه: المستهدفات تقديرية مبنية على مدى شمعة النموذج، وليست توقعات مضمونة أو توصية مباشرة.",
                                    color = Muted, fontSize = 9.sp, lineHeight = 14.sp
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                SectionTitle("سيناريوهات محتملة لحركة السعر")
                ResultCard(
                    "الهدف التقديري قصير المدى: ${money(a.targets[0])}\n" +
                    "الهدف التقديري متوسط المدى: ${money(a.targets[1])}\n" +
                    "الهدف التقديري طويل المدى: ${money(a.targets[2])}\n" +
                    "مستوى إبطال السيناريو (مراجعة الفكرة عند تجاوزه): ${money(a.invalidation)}\n" +
                    "نسبة العائد المحتمل إلى المخاطرة: ${a.riskReward?.let { one(it) + " إلى 1" } ?: "غير متاحة"}"
                )
                Spacer(Modifier.height(8.dp))
                Text("السيناريوهات حسابات فنية افتراضية وليست توصية شراء أو بيع. قد تفشل المؤشرات في توقع حركة السعر.", color = Muted, fontSize = 11.sp, lineHeight = 17.sp)

            }
            Spacer(Modifier.height(18.dp))
            Text(
                "مصدر البيانات: ملف CSV أو Excel الذي تستورده يدويًا. البيانات تاريخية؛ تحقق من تاريخها وتغطيتها قبل قراءة التحليل.",
                color = Muted, fontSize = 10.sp, textAlign = TextAlign.Center, lineHeight = 16.sp
            )
            Spacer(Modifier.height(22.dp))
        }
    }
}

private fun dateSortKeyGlobal(value: String): String {
    val s = value.trim()
    val iso = Regex("^(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})").find(s)
    if (iso != null) return "${iso.groupValues[1].padStart(4, '0')}-${iso.groupValues[2].padStart(2, '0')}-${iso.groupValues[3].padStart(2, '0')}"
    val dmy = Regex("^(\\d{1,2})[-/](\\d{1,2})[-/](\\d{4})").find(s)
    if (dmy != null) return "${dmy.groupValues[3]}-${dmy.groupValues[2].padStart(2, '0')}-${dmy.groupValues[1].padStart(2, '0')}"
    return s
}

private fun normalizedDateParts(value: String): Triple<Int, Int, Int>? {
    val normalized = dateSortKeyGlobal(value)
    val match = Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(normalized) ?: return null
    return Triple(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt())
}

private fun detectDataPeriod(input: List<Candle>): String {
    if (input.size < 2) return "يومي"
    val dates = input.mapNotNull { candle ->
        val parts = normalizedDateParts(candle.date) ?: return@mapNotNull null
        Calendar.getInstance(Locale.US).apply {
            clear()
            set(parts.first, parts.second - 1, parts.third)
        }.timeInMillis / 86_400_000L
    }.sorted()
    if (dates.size < 2) return "يومي"
    val gaps = dates.zipWithNext { a, b -> (b - a).toInt() }.filter { it > 0 }.sorted()
    if (gaps.isEmpty()) return "يومي"
    val medianGap = gaps[gaps.size / 2]
    return when {
        medianGap >= 20 -> "شهري"
        medianGap >= 5 -> "أسبوعي"
        else -> "يومي"
    }
}

private fun aggregateCandles(input: List<Candle>, period: String): List<Candle> {
    if (period == "يومي") return input.sortedBy { dateSortKeyGlobal(it.date) }
    val groups = input.sortedBy { dateSortKeyGlobal(it.date) }.groupBy { candle ->
        val parts = normalizedDateParts(candle.date)
        if (parts == null) candle.date else {
            val (year, month, day) = parts
            if (period == "شهري") "%04d-%02d".format(Locale.US, year, month) else {
                val cal = Calendar.getInstance(Locale.US)
                cal.clear()
                cal.set(year, month - 1, day)
                "%04d-W%02d".format(Locale.US, year, cal.get(Calendar.WEEK_OF_YEAR))
            }
        }
    }
    return groups.toSortedMap().values.map { rows ->
        Candle(rows.first().date, rows.first().open, rows.maxOf { it.high },
            rows.minOf { it.low }, rows.last().close, rows.sumOf { it.volume })
    }
}

private fun classicPatternBilingualName(name: String): String {
    val english = mapOf(
        "القمة المزدوجة" to "Double Top",
        "القاع المزدوج" to "Double Bottom",
        "الرأس والكتفين" to "Head and Shoulders",
        "الرأس والكتفين المقلوب" to "Inverse Head and Shoulders",
        "القمة الثلاثية" to "Triple Top",
        "القاع الثلاثي" to "Triple Bottom",
        "الكوب والعروة" to "Cup and Handle",
        "الوتد الصاعد" to "Rising Wedge",
        "الوتد الهابط" to "Falling Wedge",
        "المثلث الصاعد" to "Ascending Triangle",
        "المثلث الهابط" to "Descending Triangle",
        "المثلث المتماثل" to "Symmetrical Triangle",
        "المستطيل (النطاق)" to "Rectangle",
        "العلم الصاعد" to "Bullish Flag",
        "العلم الهابط" to "Bearish Flag",
        "العلم الصاعد عالي الشدّة (High-Tight Flag)" to "High-Tight Bull Flag",
        "القناة الصاعدة" to "Ascending Channel",
        "القناة الهابطة" to "Descending Channel",
        "التشكيل المتسع (Broadening)" to "Broadening Formation",
        "الراية الصاعدة (Pennant)" to "Bullish Pennant",
        "الراية الهابطة (Pennant)" to "Bearish Pennant",
        "القاع المستدير (قاعدة صحن)" to "Rounding Bottom",
        "القمة المستديرة" to "Rounding Top",
        "التشكيل المتسع الصاعد" to "Bullish Broadening Formation",
        "التشكيل المتسع الهابط" to "Bearish Broadening Formation",
        "الماسية القمة (Diamond Top)" to "Diamond Top",
        "الماسية القاع (Diamond Bottom)" to "Diamond Bottom",
        "الحركة المقاسة الصاعدة (Measured Move)" to "Bullish Measured Move",
        "الحركة المقاسة الهابطة (Measured Move)" to "Bearish Measured Move",
        "اختراق نطاق التماسك" to "Consolidation Breakout",
        "كسر نطاق التماسك" to "Consolidation Breakdown",
        "القاع حرف V (V Bottom)" to "V Bottom",
        "القمة حرف V المقلوب (Inverted V)" to "Inverted V Top",
        "القاع الأنبوبي (Pipe Bottom)" to "Pipe Bottom",
        "القمة الأنبوبية (Pipe Top)" to "Pipe Top",
        "نموذج ثلاث دفعات — قمة (Three Drives)" to "Three Drives Top",
        "نموذج ثلاث دفعات — قاع (Three Drives)" to "Three Drives Bottom",
        "نموذج القرش (Shark Harmonic Pattern)" to "Shark Harmonic Pattern",
        "ABCD (نموذج فيبوناتشي)" to "ABCD Pattern",
        "الجزيرة الانعكاسية الهابطة (Island)" to "Bearish Island Reversal",
        "الجزيرة الانعكاسية الصاعدة (Island)" to "Bullish Island Reversal",
        "Spring (اختراق دعم وهمي)" to "Spring",
        "Upthrust (اختراق مقاومة وهمي)" to "Upthrust",
        "الكوب والعروة المقلوب" to "Inverted Cup and Handle",
        "Bump-and-Run (انعكاس هابط)" to "Bump-and-Run Reversal",
        "الوتد المتسع الصاعد (Broadening Wedge)" to "Rising Broadening Wedge",
        "الوتد المتسع الهابط (Broadening Wedge)" to "Falling Broadening Wedge",
        "موجات وولف (Wolfe Waves)" to "Wolfe Waves",
        "ثلاثة وديان ونهر (Three Valleys and a River)" to "Three Valleys and a River",
        "الابتلاع الشرائي (Bullish Engulfing)" to "Bullish Engulfing",
        "الابتلاع البيعي (Bearish Engulfing)" to "Bearish Engulfing",
        "خط الاختراق الشرائي (Piercing Line)" to "Piercing Line",
        "الغطاء السحابي الداكن (Dark Cloud Cover)" to "Dark Cloud Cover",
        "هارامي شرائي (Bullish Harami)" to "Bullish Harami",
        "هارامي بيعي (Bearish Harami)" to "Bearish Harami",
        "المطرقة (Hammer)" to "Hammer",
        "الشهاب (Shooting Star)" to "Shooting Star",
        "نجمة الصباح (Morning Star)" to "Morning Star",
        "نجمة المساء (Evening Star)" to "Evening Star",
        "دوجي (Doji) — تردد سعري" to "Doji"
    )
    return "$name — ${english[name] ?: name}"
}

@Composable
private fun rememberDoubleTapZoomModifier(): Modifier {
    var zoomed by remember { mutableStateOf(false) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    return Modifier
        .pointerInput(Unit) {
            detectTapGestures(
                onDoubleTap = {
                    zoomed = !zoomed
                    if (!zoomed) {
                        offsetX = 0f
                        offsetY = 0f
                    }
                }
            )
        }
        .pointerInput(zoomed) {
            detectDragGestures { change, dragAmount ->
                if (zoomed) {
                    change.consume()
                    offsetX += dragAmount.x
                    offsetY += dragAmount.y
                }
            }
        }
        .graphicsLayer {
            val scale = if (zoomed) 1.8f else 1f
            val maxOffsetX = size.width * (scale - 1f) / 2f
            val maxOffsetY = size.height * (scale - 1f) / 2f
            scaleX = scale
            scaleY = scale
            translationX = offsetX.coerceIn(-maxOffsetX, maxOffsetX)
            translationY = offsetY.coerceIn(-maxOffsetY, maxOffsetY)
            clip = true
        }
}

@Composable
private fun ClassicPatternChart(data: List<Candle>, pattern: ClassicPatternResult) {
    if (data.size < 3) return
    val levels = listOf("نجاح" to pattern.targetSuccess, "فشل" to pattern.targetFailure)
    val prices = data.flatMap { listOf(it.high, it.low) } + levels.map { it.second }
    val minPrice = prices.minOrNull() ?: return
    val maxPrice = prices.maxOrNull() ?: return
    val pad = ((maxPrice-minPrice)*.08).coerceAtLeast(maxPrice*.002)
    val low=(minPrice-pad).coerceAtLeast(0.000001)
    val high=maxPrice+pad
    val range=(high-low).coerceAtLeast(0.000001)


    Card(colors=CardDefaults.cardColors(containerColor=Color(0xFFFBFDFC)), shape=RoundedCornerShape(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Text("رسم النموذج على حركة السهم (آخر ${data.size} شمعة)", color=Navy, fontSize=11.sp, fontWeight=FontWeight.Bold)
            Canvas(rememberDoubleTapZoomModifier().then(Modifier.fillMaxWidth().height(205.dp))) {
                val left=8f; val right=size.width-8f; val top=10f; val bottom=size.height-8f
                val plotH=bottom-top; val dx=(right-left)/data.size; val bw=(dx*.55f).coerceAtLeast(2f)
                fun y(v:Double)=bottom-((v-low)/range).toFloat()*plotH
                fun x(i:Int)=left+(i+.5f)*dx
                data.forEachIndexed { i, candle ->
                    val xx=x(i)
                    val color = if(candle.close>=candle.open) Green else Red
                    drawLine(color,Offset(xx,y(candle.high)),Offset(xx,y(candle.low)),strokeWidth=1.4f)
                    drawRect(
                        color,
                        Offset(xx-bw/2,minOf(y(candle.open),y(candle.close))),
                        androidx.compose.ui.geometry.Size(bw,(abs(y(candle.open)-y(candle.close))).coerceAtLeast(2f))
                    )
                }
                // Draw only scanner-provided structural boundaries and verified pivot points.
                pattern.chartLines.forEach { line ->
                    if (line.startIndex in data.indices && line.endIndex in data.indices) {
                        drawLine(
                            color = Color(0xFF315E9B),
                            start = Offset(x(line.startIndex), y(line.startPrice)),
                            end = Offset(x(line.endIndex), y(line.endPrice)),
                            strokeWidth = 2.2f
                        )
                    }
                }
                val markerPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.rgb(24, 45, 70)
                    textSize = 25f
                    textAlign = AndroidPaint.Align.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
                }
                pattern.chartPoints.forEach { point ->
                    if (point.index in data.indices && point.price.isFinite()) {
                        val px = x(point.index)
                        val py = y(point.price)
                        drawCircle(Color(0xFFFFB020), radius = 6.5f, center = Offset(px, py))
                        drawCircle(Color.White, radius = 2.2f, center = Offset(px, py))
                        drawContext.canvas.nativeCanvas.drawText(point.label, px, (py - 12f).coerceAtLeast(top + 16f), markerPaint)
                    }
                }
                // Only meaningful horizontal target levels remain.
                levels.forEach { (label,price) ->
                    val yy=y(price); val color=when(label){"نجاح"->Green;else->Red}
                    drawLine(color,Offset(left,yy),Offset(right,yy),strokeWidth=1.8f)
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("الهدف النظري: ${money(pattern.targetSuccess)}",color=Green,fontSize=10.sp,fontWeight=FontWeight.Bold)
                Text("مستوى الإلغاء: ${money(pattern.targetFailure)}",color=Red,fontSize=10.sp,fontWeight=FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun PatternPriceChart(data: List<Candle>, pattern: CandlestickPattern) {
    if (data.isEmpty()) return
    val levels = buildList {
        pattern.entryPrice?.let { add("تفعيل" to it) }
        pattern.stopPrice?.let { add("وقف" to it) }
        pattern.targets.forEachIndexed { index, value -> add("م${index + 1}" to value) }
    }
    val allPrices = data.flatMap { listOf(it.high, it.low) } + levels.map { it.second }
    val minPrice = allPrices.minOrNull() ?: return
    val maxPrice = allPrices.maxOrNull() ?: return
    val padding = ((maxPrice - minPrice) * 0.10).coerceAtLeast(maxPrice * 0.002)
    val low = (minPrice - padding).coerceAtLeast(0.000001)
    val high = maxPrice + padding
    val range = (high - low).coerceAtLeast(0.000001)
    val patternIndex = data.indexOfLast { it.date == pattern.date }
    val confirmationIndex = pattern.confirmationDate?.let { date -> data.indexOfLast { it.date == date } } ?: -1
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFBFDFC)), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Text("خريطة النموذج والمستهدفات السعرية", color = Navy, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Canvas(rememberDoubleTapZoomModifier().then(Modifier.fillMaxWidth().height(220.dp))) {
                val left = 8f
                val right = size.width - 66f
                val top = 12f
                val bottom = size.height - 20f
                val plotWidth = (right - left).coerceAtLeast(1f)
                val plotHeight = (bottom - top).coerceAtLeast(1f)
                val dx = plotWidth / data.size
                val bodyWidth = (dx * 0.58f).coerceAtLeast(2f)
                fun y(price: Double) = bottom - ((price - low) / range).toFloat() * plotHeight

                val native = drawContext.canvas.nativeCanvas
                val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.rgb(113, 128, 150)
                    textSize = 23f
                    textAlign = AndroidPaint.Align.LEFT
                }
                for (grid in 0..4) {
                    val gy = top + plotHeight * grid / 4f
                    val price = high - range * grid / 4.0
                    native.drawText(String.format(Locale.US, "%.2f", price), right + 5f, gy + 7f, paint)
                }
                val patternCandlesCount = when {
                    pattern.name.contains("Morning Star") || pattern.name.contains("نجمة الصباح") ||
                    pattern.name.contains("Evening Star") || pattern.name.contains("نجمة المساء") -> 3
                    pattern.name.contains("Engulfing") || pattern.name.contains("الابتلاع") ||
                    pattern.name.contains("Harami") || pattern.name.contains("هارامي") ||
                    pattern.name.contains("Piercing") || pattern.name.contains("Dark Cloud") -> 2
                    else -> 1
                }
                val firstPatternIndex = (patternIndex - patternCandlesCount + 1).coerceAtLeast(0)
                data.forEachIndexed { i, candle ->
                    val x = left + (i + 0.5f) * dx
                    val color = if (candle.close >= candle.open) Green else Red
                    drawLine(color, Offset(x, y(candle.high)), Offset(x, y(candle.low)), strokeWidth = 1.5f)
                    val bodyTop = minOf(y(candle.open), y(candle.close))
                    val bodyBottom = maxOf(y(candle.open), y(candle.close))
                    drawRect(
                        color,
                        topLeft = Offset(x - bodyWidth / 2f, bodyTop),
                        size = androidx.compose.ui.geometry.Size(bodyWidth, (bodyBottom - bodyTop).coerceAtLeast(2f))
                    )
                }
                if (patternIndex >= 0) {
                    val selected = data.subList(firstPatternIndex, patternIndex + 1)
                    val selectedHigh = selected.maxOf { it.high }
                    val selectedLow = selected.minOf { it.low }
                    val ovalLeft = (left + (firstPatternIndex + 0.5f) * dx - bodyWidth).coerceAtLeast(left)
                    val ovalRight = (left + (patternIndex + 0.5f) * dx + bodyWidth).coerceAtMost(right)
                    val ovalTop = (y(selectedHigh) - 7f).coerceAtLeast(top)
                    val ovalBottom = (y(selectedLow) + 7f).coerceAtMost(bottom)
                    drawOval(
                        Color(0xFFB7791F),
                        Offset(ovalLeft, ovalTop),
                        androidx.compose.ui.geometry.Size(
                            (ovalRight - ovalLeft).coerceAtLeast(8f),
                            (ovalBottom - ovalTop).coerceAtLeast(8f)
                        ),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.2f)
                    )
                }
                levels.forEach { (label, price) ->
                    val yy = y(price)
                    val color = when {
                        label == "وقف" -> Red
                        label == "تفعيل" -> Color(0xFF315E9B)
                        else -> Green
                    }
                    var x = left
                    while (x < right) {
                        drawLine(color.copy(alpha = 0.75f), Offset(x, yy), Offset((x + 7f).coerceAtMost(right), yy), strokeWidth = 1.4f)
                        x += 12f
                    }
                    paint.color = color.toArgb()
                    paint.textSize = 22f
                    native.drawText("$label ${String.format(Locale.US, "%.2f", price)}", left + 3f, (yy - 4f).coerceAtLeast(top + 13f), paint)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(data.first().date, color = Muted, fontSize = 9.sp)
                Text("النموذج: ${pattern.date}", color = Color(0xFFB7791F), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Text(data.last().date, color = Muted, fontSize = 9.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("● النموذج", color = Color(0xFFB7791F), fontSize = 9.sp)
                Text("● التأكيد", color = Green, fontSize = 9.sp)
                Text("— المستهدفات", color = Green, fontSize = 9.sp)
                Text("— الوقف", color = Red, fontSize = 9.sp)
            }
        }
    }
}

@Composable
private fun PriceTrendChart(data: List<Candle>) {
    if (data.isEmpty()) return
    val bands = data.mapIndexed { index, _ ->
        if (index < 19) null else {
            val window = data.subList(index - 19, index + 1).map { it.close }
            val middle = window.average()
            val variance = window.map { (it - middle) * (it - middle) }.average()
            val deviation = kotlin.math.sqrt(variance)
            Triple((middle - 2.0 * deviation).coerceAtLeast(0.0), middle, middle + 2.0 * deviation)
        }
    }
    val visiblePrices = data.flatMap { listOf(it.low, it.high) } +
        bands.filterNotNull().flatMap { listOf(it.first, it.second, it.third) }
    val low = visiblePrices.minOrNull() ?: data.minOf { it.low }
    val high = visiblePrices.maxOrNull() ?: data.maxOf { it.high }
    val range = (high - low).coerceAtLeast(0.000001)
    val upperColor = Color(0xFF2878D0)
    val middleColor = Color(0xFFE09A20)
    val lowerColor = Color(0xFF2878D0)
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text("الرسم البياني للشموع اليابانية", color = Navy, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Canvas(rememberDoubleTapZoomModifier().then(Modifier.fillMaxWidth().height(230.dp))) {
                val dx = size.width / data.size
                val bodyWidth = (dx * 0.62f).coerceAtLeast(2f)
                fun y(price: Double) = size.height - ((price - low) / range).toFloat() * size.height
                data.forEachIndexed { i, candle ->
                    val x = (i + 0.5f) * dx
                    val candleColor = if (candle.close >= candle.open) Green else Red
                    drawLine(candleColor, Offset(x, y(candle.high)), Offset(x, y(candle.low)), strokeWidth = 1.5f)
                    val bodyTop = minOf(y(candle.open), y(candle.close))
                    val bodyBottom = maxOf(y(candle.open), y(candle.close))
                    val bodyHeight = (bodyBottom - bodyTop).coerceAtLeast(2f)
                    drawRect(candleColor, topLeft = Offset(x - bodyWidth / 2f, bodyTop),
                        size = androidx.compose.ui.geometry.Size(bodyWidth, bodyHeight))
                }
                for (i in 1 until bands.size) {
                    val previous = bands[i - 1] ?: continue
                    val current = bands[i] ?: continue
                    val x1 = (i - 0.5f) * dx
                    val x2 = (i + 0.5f) * dx
                    drawLine(upperColor, Offset(x1, y(previous.third)), Offset(x2, y(current.third)), strokeWidth = 1.8f)
                    drawLine(middleColor, Offset(x1, y(previous.second)), Offset(x2, y(current.second)), strokeWidth = 1.8f)
                    drawLine(lowerColor, Offset(x1, y(previous.first)), Offset(x2, y(current.first)), strokeWidth = 1.8f)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("العلوي والسفلي", color = upperColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text("الوسط SMA 20", color = middleColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            Text("البولينجر: 20 جلسة ±2 انحراف معياري | سعر الإغلاق في آخر جلسة: " +
                String.format(Locale.US, "%.2f", data.last().close), color = Muted, fontSize = 10.sp)
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(title, color = Navy, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(7.dp))
}

@Composable
private fun IndicatorGuide(
    title: String,
    value: String,
    currentInterpretation: String,
    rows: List<Pair<String, String>>,
    stateColor: Color
) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 7.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(11.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Navy, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(value, color = stateColor, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(5.dp))
            Text("الحالة الحالية: $currentInterpretation", color = stateColor, fontSize = 11.sp, lineHeight = 17.sp)
            Spacer(Modifier.height(7.dp))
            rows.forEach { (range, meaning) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
                    Text(range, color = Navy, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(0.9f))
                    Text(meaning, color = Muted, fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.weight(1.1f))
                }
            }
        }
    }
}

@Composable
fun Metric(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = semanticColor(value)) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(11.dp)) {
            Text(label, color = Muted, fontSize = 10.sp)
            Spacer(Modifier.height(5.dp))
            Text(value, color = valueColor, fontSize = 12.sp, fontWeight = FontWeight.Bold, lineHeight = 17.sp)
        }
    }
}

@Composable
fun ResultCard(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            text.split("\\n").forEach { line ->
                Text(line, color = semanticColor(line), fontSize = 13.sp, lineHeight = 22.sp)
            }
        }
    }
}

@Composable
fun Feature(title: String, desc: String) {
    Card(Modifier.fillMaxWidth().padding(top = 8.dp), colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Insights, null, tint = Green, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, color = Navy, fontWeight = FontWeight.Bold)
                Text(desc, color = Muted, fontSize = 11.sp)
            }
        }
    }
}

private fun scoreColor(label: String): Color = when (label) {
    "إيجابي فنيًا", "يميل للإيجابية", "قوي جداً", "قوي", "إيجابي" -> Green
    "ضعيف فنيًا", "ضعيف", "ضعيف جداً" -> Red
    else -> Amber
}

private fun classificationColor(label: String): Color = when (label) {
    "قوي جداً", "قوي", "إيجابي" -> Green
    "ضعيف", "ضعيف جداً" -> Red
    else -> Amber
}

private fun recommendationColor(label: String): Color = when (label) {
    "شراء", "شراء تدريجي" -> Green
    "تجنب" -> Red
    else -> Amber
}

// Apply the same positive/negative palette to all result text and metric values.
private fun semanticColor(text: String): Color {
    val s = text.trim()
    return when {
        listOf("ضعيف جداً", "ضعيف فنيًا", "ضعيف", "سلبي", "هابط", "ضغط هابط",
            "تصريف", "بيع قوي", "بيع بحذر", "تجنب", "كسر الدعم", "وقف الخسارة")
            .any { s.contains(it) } -> Red
        listOf("قوي جداً", "قوي", "إيجابي", "صاعد", "تحسن صاعد", "تجميع",
            "شراء قوي", "شراء بحذر", "شراء تدريجي", "شراء اختراق", "ارتداد")
            .any { s.contains(it) } -> Green
        else -> Navy
    }
}

private fun marketStateColor(label: String): Color = when (label) {
    "تجميع محتمل" -> Color(0xFF087F5B)
    "تصريف محتمل" -> Red
    "غير محسوم" -> Muted
    else -> Amber
}

private fun finalRatingColor(label: String): Color = when (label) {
    "شراء قوي" -> Green
    "شراء بحذر" -> Green
    "بيع بحذر" -> Red
    "بيع قوي" -> Red
    else -> Amber
}
private fun money(v: Double) = String.format(Locale.US, "%.2f", v)
private fun one(v: Double) = String.format(Locale.US, "%.1f", v)