package com.shiftpulse.app

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val BgCanvas = Color(0xFF090B10)
private val CardSurface = Color(0xFF131722)
private val CardBorder = Color(0xFF23293A)
private val TextMuted = Color(0xFF94A3B8)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ShiftReminderScheduler.ensureChannel(this)
        ShiftWidgetProvider.refreshAll(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = BgCanvas, surface = CardSurface)) {
                ShiftPulseScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShiftPulseScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = remember { RosterStorage(context) }

    var schedule by remember { mutableStateOf(storage.loadSchedule()) }
    var selectedName by remember { mutableStateOf(storage.loadSelectedEmployee()) }
    var settings by remember { mutableStateOf(storage.loadSettings()) }
    var shiftDefs by remember { mutableStateOf(storage.loadCustomDefinitions()) }
    var targetMonth by remember { mutableStateOf(schedule?.referenceMonth ?: YearMonth.now()) }
    var now by remember { mutableStateOf(LocalDateTime.now()) }

    var isScanningImage by remember { mutableStateOf(false) }
    var pendingOcrDraft by remember { mutableStateOf<OcrDraftRoster?>(null) }
    var showEmployeeSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            now = LocalDateTime.now()
            delay(30_000L)
        }
    }

    fun scanImageRoster(uri: Uri) {
        isScanningImage = true
        scope.launch {
            runCatching {
                RosterImageParser.parseImageUri(context, uri, targetMonth)
            }.onSuccess { draft ->
                isScanningImage = false
                pendingOcrDraft = draft
            }.onFailure { err ->
                isScanningImage = false
                Toast.makeText(context, "Image scan failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            ShiftReminderScheduler.rescheduleAll(context)
            Toast.makeText(context, "Shift reminders enabled", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "Notification permission denied", Toast.LENGTH_LONG).show()
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) scanImageRoster(uri)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (RosterParser.isImageUri(context, uri)) {
            scanImageRoster(uri)
            return@rememberLauncherForActivityResult
        }
        runCatching {
            val parsed = RosterParser.parseUri(context, uri, targetMonth)
            storage.saveSchedule(parsed)
            schedule = parsed
            targetMonth = parsed.referenceMonth
            val nextSelected = parsed.employees.firstOrNull { it.name == selectedName }?.name
                ?: parsed.employees.first().name
            selectedName = nextSelected
            storage.saveSelectedEmployee(nextSelected)
            ShiftReminderScheduler.rescheduleAll(context)
            Toast.makeText(
                context,
                "Loaded ${parsed.employees.size} staff (${parsed.referenceMonth})",
                Toast.LENGTH_SHORT
            ).show()
            if (parsed.employees.size > 1) showEmployeeSheet = true
        }.onFailure { err ->
            Toast.makeText(context, "Parse failed: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun launchDocumentUpload() {
        filePickerLauncher.launch(
            arrayOf(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "text/csv",
                "text/comma-separated-values",
                "image/*",
                "application/octet-stream"
            )
        )
    }

    fun launchImageUpload() {
        imagePickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    val currentEmployee = remember(schedule, selectedName) {
        schedule?.employees?.firstOrNull { it.name == selectedName }
            ?: schedule?.employees?.firstOrNull()
    }

    val today = now.toLocalDate()
    val tomorrow = today.plusDays(1)
    val todayCode = currentEmployee?.shifts?.get(today)
    val tomorrowCode = currentEmployee?.shifts?.get(tomorrow)
    val todayDef = ShiftCatalog.resolve(todayCode, shiftDefs)
    val tomorrowDef = ShiftCatalog.resolve(tomorrowCode, shiftDefs)

    val hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else true

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = BgCanvas,
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SHIFTPULSE",
                            color = TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .clickable(enabled = schedule != null) { showEmployeeSheet = true }
                        ) {
                            Text(
                                text = currentEmployee?.name ?: "No Roster Loaded",
                                color = Color.White,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (schedule != null) {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "Switch person",
                                    tint = TextMuted,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButton(
                            onClick = { showSettingsSheet = true },
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(CardSurface)
                                .border(1.dp, CardBorder, CircleShape)
                        ) {
                            Icon(
                                imageVector = if (settings.enabled && hasNotificationPermission) {
                                    Icons.Rounded.NotificationsActive
                                } else {
                                    Icons.Rounded.NotificationsOff
                                },
                                contentDescription = "Reminders",
                                tint = if (settings.enabled && hasNotificationPermission) Color(0xFF38BDF8) else TextMuted
                            )
                        }

                        IconButton(
                            onClick = { launchImageUpload() },
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF0EA5E9))
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Image,
                                contentDescription = "Scan Roster Image",
                                tint = Color.White
                            )
                        }

                        IconButton(
                            onClick = { launchDocumentUpload() },
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF2563EB))
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.UploadFile,
                                contentDescription = "Upload Excel or CSV",
                                tint = Color.White
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                if (!hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    NotificationBanner {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }

                if (currentEmployee == null) {
                    EmptyRosterCard(
                        targetMonth = targetMonth,
                        onMonthChange = { targetMonth = it },
                        onUploadImage = { launchImageUpload() },
                        onUploadFile = { launchDocumentUpload() }
                    )
                } else {
                    TodayHeroCard(
                        date = today,
                        def = todayDef,
                        now = now,
                        role = currentEmployee.role
                    )

                    TomorrowBoldCard(
                        date = tomorrow,
                        todayDef = todayDef,
                        tomorrowDef = tomorrowDef
                    )

                    UpcomingStrip(
                        today = today,
                        shifts = currentEmployee.shifts,
                        defs = shiftDefs,
                        onCycleShift = { date ->
                            val currentSchedule = schedule ?: return@UpcomingStrip
                            val existingCode = currentEmployee.shifts[date] ?: "--"
                            val idx = ShiftCatalog.editableCycle.indexOf(existingCode)
                            val nextCode = ShiftCatalog.editableCycle[(idx + 1) % ShiftCatalog.editableCycle.size]
                            val updatedEmployees = currentSchedule.employees.map { emp ->
                                if (emp.name != currentEmployee.name) emp
                                else {
                                    val mutable = emp.shifts.toMutableMap()
                                    if (nextCode == "--") mutable.remove(date) else mutable[date] = nextCode
                                    emp.copy(shifts = mutable)
                                }
                            }
                            val updatedSchedule = currentSchedule.copy(employees = updatedEmployees)
                            schedule = updatedSchedule
                            storage.saveSchedule(updatedSchedule)
                            ShiftReminderScheduler.rescheduleAll(context)
                        }
                    )

                    WidgetPinCard(onPinWidget = { requestPinShiftWidget(context) })

                    MonthControlBar(
                        fileName = schedule?.fileName.orEmpty(),
                        month = targetMonth,
                        onChangeMonth = { newMonth ->
                            targetMonth = newMonth
                            Toast.makeText(
                                context,
                                "Next upload without header dates will map to $newMonth",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        if (isScanningImage) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(24.dp))
                        .background(CardSurface)
                        .border(1.dp, CardBorder, RoundedCornerShape(24.dp))
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CircularProgressIndicator(color = Color(0xFF38BDF8))
                    Text(
                        text = "Scanning Roster Grid...",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Running on-device OCR & column alignment",
                        color = TextMuted,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }

    pendingOcrDraft?.let { draft ->
        OcrReviewSheet(
            draft = draft,
            initialSelectedName = selectedName,
            defs = shiftDefs,
            onConfirm = { finalDraft, startDate, chosenName ->
                val parsed = finalDraft.toParsedSchedule(startDate)
                storage.saveSchedule(parsed)
                schedule = parsed
                targetMonth = parsed.referenceMonth
                selectedName = chosenName
                storage.saveSelectedEmployee(chosenName)
                ShiftReminderScheduler.rescheduleAll(context)
                pendingOcrDraft = null
                Toast.makeText(
                    context,
                    "Saved ${parsed.employees.size} staff starting $startDate",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = { pendingOcrDraft = null }
        )
    }

    if (showEmployeeSheet && schedule != null) {
        EmployeePickerSheet(
            employees = schedule!!.employees,
            selectedName = selectedName,
            onSelect = { emp ->
                selectedName = emp.name
                storage.saveSelectedEmployee(emp.name)
                ShiftReminderScheduler.rescheduleAll(context)
                showEmployeeSheet = false
            },
            onDismiss = { showEmployeeSheet = false }
        )
    }

    if (showSettingsSheet) {
        ReminderAndTimingSheet(
            settings = settings,
            defs = shiftDefs,
            onUpdateSettings = { updated ->
                settings = updated
                storage.saveSettings(updated)
                ShiftReminderScheduler.rescheduleAll(context)
            },
            onUpdateShiftStart = { code, newStart, newEnd ->
                val updatedMap = shiftDefs.toMutableMap()
                val existing = updatedMap[code] ?: return@ReminderAndTimingSheet
                updatedMap[code] = existing.copy(startTime = newStart, endTime = newEnd)
                shiftDefs = updatedMap
                storage.saveCustomDefinitions(updatedMap)
                ShiftReminderScheduler.rescheduleAll(context)
            },
            onTestNotification = {
                if (!hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    ShiftReminderScheduler.sendImmediateTestNotification(
                        context,
                        title = "Today: Shift ${todayDef.code} • Tomorrow: ${tomorrowDef.code}",
                        body = "Today: ${todayDef.label} (${todayDef.timeRangeFormatted()}) | Tomorrow: ${tomorrowDef.label}"
                    )
                }
            },
            onOpenExactAlarmSettings = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM))
                }
            },
            onPinWidget = { requestPinShiftWidget(context) },
            onDismiss = { showSettingsSheet = false }
        )
    }
}

private fun requestPinShiftWidget(context: Context) {
    val manager = AppWidgetManager.getInstance(context)
    val provider = ComponentName(context, ShiftWidgetProvider::class.java)
    if (manager.isRequestPinAppWidgetSupported) {
        val callback = PendingIntent.getBroadcast(
            context,
            4001,
            Intent(context, ShiftWidgetProvider::class.java).apply {
                action = ShiftWidgetProvider.ACTION_REFRESH_WIDGET
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        manager.requestPinAppWidget(provider, null, callback)
    } else {
        Toast.makeText(
            context,
            "Long-press your home screen → Widgets → ShiftPulse",
            Toast.LENGTH_LONG
        ).show()
    }
}

@Composable
private fun WidgetPinCard(onPinWidget: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(CardSurface)
            .border(1.dp, CardBorder, RoundedCornerShape(18.dp))
            .clickable { onPinWidget() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1E3A8A)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Widgets,
                    contentDescription = null,
                    tint = Color(0xFF38BDF8)
                )
            }
            Column {
                Text(
                    text = "Home Screen Widget",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Pin Today & Tomorrow shifts with auto midnight rollover",
                    color = TextMuted,
                    fontSize = 12.sp
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.AddCircleOutline,
            contentDescription = "Add Widget",
            tint = Color(0xFF38BDF8)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OcrReviewSheet(
    draft: OcrDraftRoster,
    initialSelectedName: String?,
    defs: Map<String, ShiftDefinition>,
    onConfirm: (OcrDraftRoster, LocalDate, String) -> Unit,
    onDismiss: () -> Unit
) {
    var editedDraft by remember(draft) { mutableStateOf(draft) }
    var startDate by remember(draft) { mutableStateOf(draft.detectedStartDate) }
    var selectedIdx by remember(draft) {
        val matchIdx = draft.employees.indexOfFirst { it.name.equals(initialSelectedName, ignoreCase = true) }
        mutableStateOf(if (matchIdx >= 0) matchIdx else 0)
    }

    val activeEmp = editedDraft.employees.getOrNull(selectedIdx) ?: editedDraft.employees.first()
    val dateFmt = remember { DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CardSurface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Verify Scanned Roster",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "Found ${editedDraft.employees.size} staff × ${editedDraft.columnCount} days. Pick your name, set Column 1's date, and tap any cell to fix OCR typos.",
                color = TextMuted,
                fontSize = 13.sp
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(BgCanvas)
                    .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("COLUMN 1 START DATE", color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(startDate.format(dateFmt), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { startDate = startDate.minusDays(1) }) {
                        Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous day", tint = Color.White)
                    }
                    TextButton(onClick = { startDate = LocalDate.now() }) {
                        Text("Today", fontSize = 12.sp)
                    }
                    IconButton(onClick = { startDate = startDate.plusDays(1) }) {
                        Icon(Icons.Rounded.ChevronRight, contentDescription = "Next day", tint = Color.White)
                    }
                }
            }

            Text("SELECT YOUR NAME", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                editedDraft.employees.forEachIndexed { idx, emp ->
                    FilterChip(
                        selected = idx == selectedIdx,
                        onClick = { selectedIdx = idx },
                        label = { Text(emp.name, fontWeight = FontWeight.Bold) }
                    )
                }
            }

            Text(
                text = "EXTRACTED SHIFTS FOR ${activeEmp.name.uppercase()} (TAP TO FIX)",
                color = TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (col in 0 until editedDraft.columnCount) {
                    val date = startDate.plusDays(col.toLong())
                    val code = activeEmp.columnShifts[col] ?: "--"
                    val def = ShiftCatalog.resolve(code, defs)

                    Column(
                        modifier = Modifier
                            .width(64.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(BgCanvas)
                            .border(1.dp, Color(def.gradientStart), RoundedCornerShape(14.dp))
                            .clickable {
                                val nextIdx = (ShiftCatalog.editableCycle.indexOf(code) + 1) % ShiftCatalog.editableCycle.size
                                val nextCode = ShiftCatalog.editableCycle[nextIdx]
                                val updatedEmps = editedDraft.employees.mapIndexed { idx, emp ->
                                    if (idx != selectedIdx) emp
                                    else {
                                        val nextMap = emp.columnShifts.toMutableMap()
                                        if (nextCode == "--") nextMap.remove(col) else nextMap[col] = nextCode
                                        emp.copy(columnShifts = nextMap)
                                    }
                                }
                                editedDraft = editedDraft.copy(employees = updatedEmps)
                            }
                            .padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = date.format(DateTimeFormatter.ofPattern("d MMM")),
                            color = TextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(def.gradientStart))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = def.code,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Black
                            )
                        }
                    }
                }
            }

            Button(
                onClick = { onConfirm(editedDraft, startDate, activeEmp.name) },
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Icon(Icons.Rounded.Check, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("SAVE ROSTER & SET REMINDERS", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun TodayHeroCard(
    date: LocalDate,
    def: ShiftDefinition,
    now: LocalDateTime,
    role: String
) {
    val dateLabel = date.format(DateTimeFormatter.ofPattern("EEEE, d MMM", Locale.ENGLISH)).uppercase()
    val statusText = remember(now, def) { computeLiveStatus(now, def) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(def.gradientStart), Color(def.gradientEnd))
                )
            )
            .padding(24.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.25f),
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = "TODAY • $dateLabel",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                if (role.isNotBlank()) {
                    Text(
                        text = role,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = def.code,
                    color = Color.White,
                    fontSize = 92.sp,
                    fontWeight = FontWeight.Black,
                    lineHeight = 92.sp
                )

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = def.label,
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = def.timeRangeFormatted(),
                        color = Color(def.accent),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.2f))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color(def.accent))
                )
                Text(
                    text = statusText,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun TomorrowBoldCard(
    date: LocalDate,
    todayDef: ShiftDefinition,
    tomorrowDef: ShiftDefinition
) {
    val dateLabel = date.format(DateTimeFormatter.ofPattern("EEEE, d MMM", Locale.ENGLISH)).uppercase()
    val isShiftChange = todayDef.code != tomorrowDef.code && tomorrowDef.isWorkingShift

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(CardSurface)
            .border(1.dp, CardBorder, RoundedCornerShape(24.dp))
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "TOMORROW • $dateLabel",
                color = TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp
            )
            Text(
                text = tomorrowDef.label,
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = tomorrowDef.timeRangeFormatted(),
                color = Color(tomorrowDef.accent),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (isShiftChange) {
                Surface(
                    color = Color(tomorrowDef.gradientStart).copy(alpha = 0.2f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "SHIFT CHANGE: ${todayDef.code} → ${tomorrowDef.code}",
                        color = Color(tomorrowDef.accent),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(tomorrowDef.gradientStart), Color(tomorrowDef.gradientEnd))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = tomorrowDef.code,
                color = Color.White,
                fontSize = if (tomorrowDef.code.length > 2) 32.sp else 46.sp,
                fontWeight = FontWeight.Black
            )
        }
    }
}

@Composable
private fun UpcomingStrip(
    today: LocalDate,
    shifts: Map<LocalDate, String>,
    defs: Map<String, ShiftDefinition>,
    onCycleShift: (LocalDate) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "NEXT 7 DAYS",
                color = TextMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp
            )
            Text(
                text = "Tap a day to quick-edit",
                color = TextMuted.copy(alpha = 0.7f),
                fontSize = 11.sp
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            for (offset in 0L..6L) {
                val day = today.plusDays(offset)
                val def = ShiftCatalog.resolve(shifts[day], defs)
                val isToday = offset == 0L

                Column(
                    modifier = Modifier
                        .width(68.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (isToday) Color(def.gradientStart).copy(alpha = 0.22f) else CardSurface)
                        .border(
                            width = if (isToday) 2.dp else 1.dp,
                            color = if (isToday) Color(def.gradientStart) else CardBorder,
                            shape = RoundedCornerShape(18.dp)
                        )
                        .clickable { onCycleShift(day) }
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = day.dayOfWeek.name.take(3),
                        color = TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = day.dayOfMonth.toString(),
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(def.gradientStart))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = def.code,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyRosterCard(
    targetMonth: YearMonth,
    onMonthChange: (YearMonth) -> Unit,
    onUploadImage: () -> Unit,
    onUploadFile: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(CardSurface)
            .border(1.dp, CardBorder, RoundedCornerShape(28.dp))
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.TableChart,
            contentDescription = null,
            tint = Color(0xFF38BDF8),
            modifier = Modifier.size(56.dp)
        )
        Text(
            text = "Upload Your Shift Roster",
            color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold
        )
        Text(
            text = "Scan a screenshot/photo of your shift table (offline OCR) or import an .xlsx / .csv sheet.",
            color = TextMuted,
            fontSize = 14.sp
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IconButton(onClick = { onMonthChange(targetMonth.minusMonths(1)) }) {
                Icon(Icons.Rounded.ChevronLeft, contentDescription = "Prev", tint = Color.White)
            }
            Text(
                text = targetMonth.format(DateTimeFormatter.ofPattern("MMMM yyyy")),
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
            IconButton(onClick = { onMonthChange(targetMonth.plusMonths(1)) }) {
                Icon(Icons.Rounded.ChevronRight, contentDescription = "Next", tint = Color.White)
            }
        }
        Button(
            onClick = onUploadImage,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0EA5E9)),
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
        ) {
            Icon(Icons.Rounded.Image, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("SCAN ROSTER IMAGE / SCREENSHOT", fontWeight = FontWeight.Bold)
        }
        OutlinedButton(
            onClick = onUploadFile,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Icon(Icons.Rounded.UploadFile, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("IMPORT .XLSX / .CSV FILE", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun NotificationBanner(onEnable: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF7C2D12))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "Allow notifications so ShiftPulse can remind you before duty.",
            color = Color.White,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(10.dp))
        Button(
            onClick = onEnable,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF97316))
        ) {
            Text("ALLOW", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MonthControlBar(
    fileName: String,
    month: YearMonth,
    onChangeMonth: (YearMonth) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardSurface)
            .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("ACTIVE ROSTER", color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(
                text = fileName,
                color = Color.White,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onChangeMonth(month.minusMonths(1)) }) {
                Icon(Icons.Rounded.ChevronLeft, contentDescription = null, tint = TextMuted)
            }
            Text(
                text = month.format(DateTimeFormatter.ofPattern("MMM yy")),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            IconButton(onClick = { onChangeMonth(month.plusMonths(1)) }) {
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = TextMuted)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmployeePickerSheet(
    employees: List<EmployeeRoster>,
    selectedName: String?,
    onSelect: (EmployeeRoster) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, employees) {
        if (query.isBlank()) employees
        else employees.filter { it.name.contains(query, ignoreCase = true) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CardSurface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Select Your Name", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search name...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filtered.forEach { emp ->
                    val isSelected = emp.name == selectedName
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isSelected) Color(0xFF1E3A8A) else BgCanvas)
                            .clickable { onSelect(emp) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(emp.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            if (emp.role.isNotBlank()) {
                                Text(emp.role, color = TextMuted, fontSize = 12.sp)
                            }
                        }
                        if (isSelected) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Color(0xFF38BDF8))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderAndTimingSheet(
    settings: ReminderSettings,
    defs: Map<String, ShiftDefinition>,
    onUpdateSettings: (ReminderSettings) -> Unit,
    onUpdateShiftStart: (String, LocalTime, LocalTime) -> Unit,
    onTestNotification: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onPinWidget: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CardSurface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Reminders & Shift Timings", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Pre-Shift Reminder", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("${settings.minutesBeforeShift} min before shift starts", color = TextMuted, fontSize = 12.sp)
                }
                Switch(
                    checked = settings.enabled,
                    onCheckedChange = { onUpdateSettings(settings.copy(enabled = it)) }
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(30, 60, 90, 120).forEach { mins ->
                    FilterChip(
                        selected = settings.minutesBeforeShift == mins,
                        onClick = { onUpdateSettings(settings.copy(minutesBeforeShift = mins)) },
                        label = { Text("${mins}m") }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Nightly Tomorrow Briefing", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(
                        "Daily at %02d:%02d".format(settings.eveningPreviewHour, settings.eveningPreviewMinute),
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = settings.eveningPreviewEnabled,
                    onCheckedChange = { onUpdateSettings(settings.copy(eveningPreviewEnabled = it)) }
                )
            }

            HorizontalDivider(color = CardBorder)

            Text("Shift Start Hours (Tap to Cycle +1h)", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            listOf("A", "B", "C", "G", "D", "N").forEach { code ->
                val def = defs[code] ?: return@forEach
                val start = def.startTime ?: return@forEach
                val end = def.endTime ?: return@forEach
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(BgCanvas)
                        .clickable {
                            val nextStart = start.plusHours(1)
                            val durationHours = Duration.between(start, end).toHours().let { if (it <= 0) it + 24 else it }
                            onUpdateShiftStart(code, nextStart, nextStart.plusHours(durationHours))
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${def.code} — ${def.label}", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(def.timeRangeFormatted(), color = Color(def.accent), fontWeight = FontWeight.SemiBold)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onTestNotification,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Test Alert")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    OutlinedButton(
                        onClick = onOpenExactAlarmSettings,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Exact Alarms")
                    }
                }
            }

            Button(
                onClick = onPinWidget,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D4ED8)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Widgets, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Add Today & Tomorrow Widget to Home Screen", fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun computeLiveStatus(now: LocalDateTime, def: ShiftDefinition): String {
    if (!def.isWorkingShift || def.startTime == null || def.endTime == null) {
        return "Off duty today — recharge"
    }
    val today = now.toLocalDate()
    val start = LocalDateTime.of(today, def.startTime)
    val end = if (def.endTime.isBefore(def.startTime)) {
        LocalDateTime.of(today.plusDays(1), def.endTime)
    } else {
        LocalDateTime.of(today, def.endTime)
    }

    return when {
        now.isBefore(start) -> {
            val d = Duration.between(now, start)
            "Starts in ${d.toHours()}h ${d.toMinutes() % 60}m"
        }
        now.isBefore(end) -> {
            val d = Duration.between(now, end)
            "ON DUTY NOW • Ends in ${d.toHours()}h ${d.toMinutes() % 60}m"
        }
        else -> "Shift completed for today"
    }
}
