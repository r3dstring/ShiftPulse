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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

    var busyMessage by remember { mutableStateOf<String?>(null) }
    var pendingOcrDraft by remember { mutableStateOf<OcrDraftRoster?>(null) }
    var editingDate by remember { mutableStateOf<LocalDate?>(null) }
    var showMonthSheet by remember { mutableStateOf(false) }
    var showEmployeeSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            now = LocalDateTime.now()
            delay(30_000L)
        }
    }

    fun applyImportedSchedule(incoming: ParsedSchedule, preferredName: String? = null) {
        val merged = ShiftCatalog.mergeSchedules(schedule, incoming)
        storage.saveSchedule(merged)
        schedule = merged
        targetMonth = merged.referenceMonth
        val nextSelected = merged.employees.firstOrNull {
            it.name.equals(preferredName ?: selectedName, ignoreCase = true)
        }?.name ?: merged.employees.first().name
        selectedName = nextSelected
        storage.saveSelectedEmployee(nextSelected)
        ShiftReminderScheduler.rescheduleAll(context)
    }

    fun scanImageRoster(uri: Uri) {
        busyMessage = "Scanning roster grid & cell colors..."
        scope.launch {
            runCatching {
                RosterImageParser.parseImageUri(context, uri, targetMonth)
            }.onSuccess { draft ->
                busyMessage = null
                pendingOcrDraft = draft
            }.onFailure { err ->
                busyMessage = null
                Toast.makeText(context, "Image scan failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun importSpreadsheet(uri: Uri) {
        busyMessage = "Parsing workbook & color-coded duty areas..."
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    RosterParser.parseUri(context, uri, targetMonth)
                }
            }.onSuccess { parsed ->
                busyMessage = null
                applyImportedSchedule(parsed)
                val areaDetectedCount = parsed.employees.sumOf { emp ->
                    emp.shifts.values.count { it.area != DutyArea.NONE }
                }
                Toast.makeText(
                    context,
                    "Loaded ${parsed.employees.size} staff (${parsed.referenceMonth}) • $areaDetectedCount area tags",
                    Toast.LENGTH_SHORT
                ).show()
                if (parsed.employees.size > 1) showEmployeeSheet = true
            }.onFailure { err ->
                busyMessage = null
                Toast.makeText(context, "Parse failed: ${err.message}", Toast.LENGTH_LONG).show()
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
        } else {
            importSpreadsheet(uri)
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
    val yesterday = today.minusDays(1)
    val tomorrow = today.plusDays(1)

    val yesterdayEntry = currentEmployee?.shifts?.get(yesterday)
    val todayEntry = currentEmployee?.shifts?.get(today)
    val tomorrowEntry = currentEmployee?.shifts?.get(tomorrow)

    val yesterdayDef = yesterdayEntry?.let { ShiftCatalog.resolve(it.code, shiftDefs) }
    val todayDef = ShiftCatalog.resolve(todayEntry?.code, shiftDefs)
    val tomorrowDef = ShiftCatalog.resolve(tomorrowEntry?.code, shiftDefs)

    val todayArea = todayEntry?.area ?: DutyArea.NONE
    val tomorrowArea = tomorrowEntry?.area ?: DutyArea.NONE

    val hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else true

    fun updateDayEntry(date: LocalDate, newCode: String, newArea: DutyArea) {
        val currentSchedule = schedule ?: return
        val activeEmp = currentEmployee ?: return
        val updatedEmployees = currentSchedule.employees.map { emp ->
            if (emp.name != activeEmp.name) emp
            else {
                val mutable = emp.shifts.toMutableMap()
                if (newCode == "--" || newCode.isBlank()) {
                    mutable.remove(date)
                } else {
                    mutable[date] = ShiftEntry(newCode, newArea).normalized()
                }
                emp.copy(shifts = mutable)
            }
        }
        val updatedSchedule = currentSchedule.copy(employees = updatedEmployees)
        schedule = updatedSchedule
        storage.saveSchedule(updatedSchedule)
        ShiftReminderScheduler.rescheduleAll(context)
    }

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
                                contentDescription = "Reminders & Settings",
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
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
                        area = todayArea,
                        yesterdayDef = yesterdayDef,
                        yesterdayArea = yesterdayEntry?.area ?: DutyArea.NONE,
                        now = now,
                        role = currentEmployee.role,
                        onTapEdit = { editingDate = today }
                    )

                    TomorrowBoldCard(
                        date = tomorrow,
                        todayDef = todayDef,
                        todayArea = todayArea,
                        tomorrowDef = tomorrowDef,
                        tomorrowArea = tomorrowArea,
                        onTapEdit = { editingDate = tomorrow }
                    )

                    UpcomingStrip(
                        today = today,
                        shifts = currentEmployee.shifts,
                        defs = shiftDefs,
                        onSelectDay = { date -> editingDate = date },
                        onOpenFullMonth = { showMonthSheet = true }
                    )

                    DutyAreaLegendStrip()

                    if ((schedule?.employees?.size ?: 0) > 1) {
                        ShiftMatesCard(
                            today = today,
                            tomorrow = tomorrow,
                            me = currentEmployee,
                            allEmployees = schedule!!.employees,
                            defs = shiftDefs
                        )
                    }

                    WidgetPinCard(onPinWidget = { requestPinShiftWidget(context) })

                    MonthControlBar(
                        fileName = schedule?.fileName.orEmpty(),
                        month = targetMonth,
                        onChangeMonth = { newMonth ->
                            targetMonth = newMonth
                            Toast.makeText(
                                context,
                                "Next headerless upload maps to $newMonth",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        busyMessage?.let { msg ->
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
                        text = msg,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    editingDate?.let { date ->
        val existing = currentEmployee?.shifts?.get(date)
        EditDaySheet(
            date = date,
            initialCode = existing?.code ?: "--",
            initialArea = existing?.area ?: DutyArea.NONE,
            defs = shiftDefs,
            onSave = { code, area ->
                updateDayEntry(date, code, area)
                editingDate = null
            },
            onDismiss = { editingDate = null }
        )
    }

    if (showMonthSheet && currentEmployee != null) {
        FullMonthSheet(
            initialMonth = targetMonth,
            employee = currentEmployee,
            defs = shiftDefs,
            onTapDate = { date ->
                showMonthSheet = false
                editingDate = date
            },
            onDismiss = { showMonthSheet = false }
        )
    }

    pendingOcrDraft?.let { draft ->
        OcrReviewSheet(
            draft = draft,
            initialSelectedName = selectedName,
            defs = shiftDefs,
            onConfirm = { finalDraft, startDate, chosenName ->
                val parsed = finalDraft.toParsedSchedule(startDate)
                applyImportedSchedule(parsed, preferredName = chosenName)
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
            hasRoster = schedule != null,
            onUpdateSettings = { updated ->
                settings = updated
                storage.saveSettings(updated)
                ShiftReminderScheduler.rescheduleAll(context)
            },
            onUpdateShiftTiming = { code, newStart, newEnd ->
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
                    val todayAreaTxt = if (todayArea != DutyArea.NONE) " (${todayArea.displayName})" else ""
                    val tomAreaTxt = if (tomorrowArea != DutyArea.NONE) " (${tomorrowArea.displayName})" else ""
                    ShiftReminderScheduler.sendImmediateTestNotification(
                        context,
                        title = "Today: ${todayDef.code}$todayAreaTxt • Tomorrow: ${tomorrowDef.code}",
                        body = "Today: ${todayDef.label} ${todayDef.timeRangeFormatted()}$todayAreaTxt | Tomorrow: ${tomorrowDef.label}$tomAreaTxt"
                    )
                }
            },
            onOpenExactAlarmSettings = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM))
                }
            },
            onPinWidget = { requestPinShiftWidget(context) },
            onClearRoster = {
                storage.clearSchedule()
                ShiftReminderScheduler.cancelAll(context)
                schedule = null
                selectedName = null
                ShiftWidgetProvider.refreshAll(context)
                showSettingsSheet = false
                Toast.makeText(context, "Saved roster cleared", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showSettingsSheet = false }
        )
    }
}

@Composable
private fun DutyAreaPill(area: DutyArea, compact: Boolean = false) {
    if (area == DutyArea.NONE) return
    Surface(
        color = Color(area.badgeBgHex),
        shape = if (compact) RoundedCornerShape(8.dp) else RoundedCornerShape(50)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(
                horizontal = if (compact) 8.dp else 11.dp,
                vertical = if (compact) 3.dp else 5.dp
            )
        ) {
            Box(
                modifier = Modifier
                    .size(if (compact) 6.dp else 7.dp)
                    .clip(CircleShape)
                    .background(Color(area.badgeTextHex))
            )
            Text(
                text = if (compact) area.shortLabel else area.displayName.uppercase(Locale.ENGLISH),
                color = Color(area.badgeTextHex),
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.6.sp
            )
        }
    }
}

@Composable
private fun DutyAreaLegendStrip() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CardSurface)
            .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        listOf(DutyArea.FIELD, DutyArea.INTERMEDIATE, DutyArea.PRODUCT).forEach { area ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color(area.barColorHex))
                )
                Text(
                    text = when (area) {
                        DutyArea.FIELD -> "Field"
                        DutyArea.INTERMEDIATE -> "Intermediate"
                        DutyArea.PRODUCT -> "Product"
                        DutyArea.NONE -> ""
                    },
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun TodayHeroCard(
    date: LocalDate,
    def: ShiftDefinition,
    area: DutyArea,
    yesterdayDef: ShiftDefinition?,
    yesterdayArea: DutyArea,
    now: LocalDateTime,
    role: String,
    onTapEdit: () -> Unit
) {
    val dateLabel = date.format(DateTimeFormatter.ofPattern("EEEE, d MMM", Locale.ENGLISH)).uppercase()
    val statusText = remember(now, def, yesterdayDef, yesterdayArea) {
        computeLiveStatus(now, def, yesterdayDef, yesterdayArea)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(def.gradientStart), Color(def.gradientEnd))
                )
            )
            .clickable { onTapEdit() }
            .padding(22.dp)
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
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                if (role.isNotBlank()) {
                    Text(
                        text = role,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
                    fontSize = 88.sp,
                    fontWeight = FontWeight.Black,
                    lineHeight = 88.sp
                )

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (area != DutyArea.NONE) {
                        DutyAreaPill(area = area)
                    }
                    Text(
                        text = def.label,
                        color = Color.White,
                        fontSize = 21.sp,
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
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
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
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "Edit today",
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun TomorrowBoldCard(
    date: LocalDate,
    todayDef: ShiftDefinition,
    todayArea: DutyArea,
    tomorrowDef: ShiftDefinition,
    tomorrowArea: DutyArea,
    onTapEdit: () -> Unit
) {
    val dateLabel = date.format(DateTimeFormatter.ofPattern("EEEE, d MMM", Locale.ENGLISH)).uppercase()
    val isShiftChange = todayDef.code != tomorrowDef.code && tomorrowDef.isWorkingShift
    val isAreaChange = todayArea != tomorrowArea && tomorrowArea != DutyArea.NONE && todayArea != DutyArea.NONE

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(CardSurface)
            .border(1.dp, CardBorder, RoundedCornerShape(24.dp))
            .clickable { onTapEdit() }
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
                fontSize = 23.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = tomorrowDef.timeRangeFormatted(),
                color = Color(tomorrowDef.accent),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 2.dp)
            ) {
                if (tomorrowArea != DutyArea.NONE) {
                    DutyAreaPill(area = tomorrowArea, compact = true)
                }
                if (isShiftChange) {
                    Surface(
                        color = Color(tomorrowDef.gradientStart).copy(alpha = 0.22f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "${todayDef.code} → ${tomorrowDef.code}",
                            color = Color(tomorrowDef.accent),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                } else if (isAreaChange) {
                    Surface(
                        color = Color(tomorrowArea.barColorHex).copy(alpha = 0.2f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "AREA CHANGE",
                            color = Color(tomorrowArea.barColorHex),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.width(12.dp))

        Box(
            modifier = Modifier
                .size(86.dp)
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
                fontSize = if (tomorrowDef.code.length > 2) 30.sp else 44.sp,
                fontWeight = FontWeight.Black
            )
        }
    }
}

@Composable
private fun UpcomingStrip(
    today: LocalDate,
    shifts: Map<LocalDate, ShiftEntry>,
    defs: Map<String, ShiftDefinition>,
    onSelectDay: (LocalDate) -> Unit,
    onOpenFullMonth: () -> Unit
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
            TextButton(
                onClick = onOpenFullMonth,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Icon(Icons.Rounded.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Full Month", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            for (offset in 0L..6L) {
                val day = today.plusDays(offset)
                val entry = shifts[day]
                val def = ShiftCatalog.resolve(entry?.code, defs)
                val area = entry?.area ?: DutyArea.NONE
                val isToday = offset == 0L

                Column(
                    modifier = Modifier
                        .width(72.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (isToday) Color(def.gradientStart).copy(alpha = 0.22f) else CardSurface)
                        .border(
                            width = if (isToday) 2.dp else 1.dp,
                            color = if (isToday) Color(def.gradientStart) else CardBorder,
                            shape = RoundedCornerShape(18.dp)
                        )
                        .clickable { onSelectDay(day) }
                        .padding(top = 11.dp, bottom = 8.dp, start = 6.dp, end = 6.dp),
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
                    // Color-coded bottom bar indicating Duty Area (Yellow / Blue / Pink)
                    Box(
                        modifier = Modifier
                            .padding(top = 3.dp)
                            .fillMaxWidth(0.75f)
                            .height(5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (area != DutyArea.NONE) Color(area.barColorHex) else Color.Transparent
                            )
                    )
                }
            }
        }
    }
}

@Composable
private fun ShiftMatesCard(
    today: LocalDate,
    tomorrow: LocalDate,
    me: EmployeeRoster,
    allEmployees: List<EmployeeRoster>,
    defs: Map<String, ShiftDefinition>
) {
    var expanded by remember { mutableStateOf(false) }
    var showTomorrow by remember { mutableStateOf(false) }

    val activeDate = if (showTomorrow) tomorrow else today
    val myEntry = me.shifts[activeDate]
    val myCode = myEntry?.code

    val mates = remember(activeDate, myCode, allEmployees, me.name) {
        if (myCode.isNullOrBlank() || ShiftCatalog.isNonWorkingCode(myCode)) {
            emptyList()
        } else {
            allEmployees.filter { emp ->
                emp.name != me.name && emp.shifts[activeDate]?.code == myCode
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(CardSurface)
            .border(1.dp, CardBorder, RoundedCornerShape(18.dp))
            .clickable { expanded = !expanded }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1E293B)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Groups, contentDescription = null, tint = Color(0xFF38BDF8))
                }
                Column {
                    Text(
                        text = "Shift Mates (${if (showTomorrow) "Tomorrow" else "Today"})",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (myCode == null || ShiftCatalog.isNonWorkingCode(myCode)) {
                            "You're off duty"
                        } else {
                            "${mates.size} colleague(s) on Shift $myCode"
                        },
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = TextMuted
            )
        }

        if (expanded) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !showTomorrow,
                    onClick = { showTomorrow = false },
                    label = { Text("Today") }
                )
                FilterChip(
                    selected = showTomorrow,
                    onClick = { showTomorrow = true },
                    label = { Text("Tomorrow") }
                )
            }

            if (mates.isEmpty()) {
                Text(
                    text = if (myCode == null || ShiftCatalog.isNonWorkingCode(myCode)) {
                        "No working shift scheduled on this day."
                    } else {
                        "No other colleagues matched on Shift $myCode."
                    },
                    color = TextMuted,
                    fontSize = 13.sp
                )
            } else {
                mates.forEach { mate ->
                    val mateArea = mate.shifts[activeDate]?.area ?: DutyArea.NONE
                    val mateDef = ShiftCatalog.resolve(mate.shifts[activeDate]?.code, defs)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(BgCanvas)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(mate.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            if (mate.role.isNotBlank()) {
                                Text(mate.role, color = TextMuted, fontSize = 11.sp)
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            DutyAreaPill(area = mateArea, compact = true)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(mateDef.gradientStart))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(mateDef.code, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditDaySheet(
    date: LocalDate,
    initialCode: String,
    initialArea: DutyArea,
    defs: Map<String, ShiftDefinition>,
    onSave: (String, DutyArea) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedCode by remember(date) { mutableStateOf(initialCode) }
    var selectedArea by remember(date) { mutableStateOf(initialArea) }
    val dateFmt = remember { DateTimeFormatter.ofPattern("EEEE, d MMM yyyy", Locale.ENGLISH) }
    val isWorking = !ShiftCatalog.isNonWorkingCode(selectedCode)

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CardSurface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = date.format(dateFmt),
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold
            )

            Text("SHIFT CODE", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ShiftCatalog.editableCodes.forEach { code ->
                    val def = ShiftCatalog.resolve(code, defs)
                    val isSelected = code == selectedCode
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) Color(def.gradientStart) else BgCanvas)
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) Color.White else CardBorder,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                selectedCode = code
                                if (ShiftCatalog.isNonWorkingCode(code)) {
                                    selectedArea = DutyArea.NONE
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = code,
                            color = Color.White,
                            fontWeight = FontWeight.Black,
                            fontSize = 15.sp
                        )
                    }
                }
            }

            if (isWorking) {
                Text("DUTY AREA (CELL COLOR)", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(DutyArea.FIELD, DutyArea.INTERMEDIATE, DutyArea.PRODUCT, DutyArea.NONE).forEach { area ->
                        val isSelected = selectedArea == area
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) Color(area.badgeBgHex) else BgCanvas)
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) Color.White else Color(area.barColorHex),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable { selectedArea = area }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = when (area) {
                                    DutyArea.FIELD -> "Field"
                                    DutyArea.INTERMEDIATE -> "Interm."
                                    DutyArea.PRODUCT -> "Product"
                                    DutyArea.NONE -> "None"
                                },
                                color = if (isSelected) Color(area.badgeTextHex) else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            Button(
                onClick = { onSave(selectedCode, if (isWorking) selectedArea else DutyArea.NONE) },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Icon(Icons.Rounded.Check, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("SAVE SHIFT & AREA", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FullMonthSheet(
    initialMonth: YearMonth,
    employee: EmployeeRoster,
    defs: Map<String, ShiftDefinition>,
    onTapDate: (LocalDate) -> Unit,
    onDismiss: () -> Unit
) {
    var month by remember(initialMonth) { mutableStateOf(initialMonth) }
    val today = LocalDate.now()

    val monthEntries = remember(month, employee) {
        (1..month.lengthOfMonth()).mapNotNull { day ->
            employee.shifts[month.atDay(day)]
        }
    }
    val fieldCount = monthEntries.count { it.area == DutyArea.FIELD }
    val interCount = monthEntries.count { it.area == DutyArea.INTERMEDIATE }
    val prodCount = monthEntries.count { it.area == DutyArea.PRODUCT }
    val offCount = monthEntries.count { ShiftCatalog.isNonWorkingCode(it.code) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CardSurface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = { month = month.minusMonths(1) }) {
                    Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous month", tint = Color.White)
                }
                Text(
                    text = month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)),
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                IconButton(onClick = { month = month.plusMonths(1) }) {
                    Icon(Icons.Rounded.ChevronRight, contentDescription = "Next month", tint = Color.White)
                }
            }

            // Monthly Duty Area & Off-Day Summary
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatChip("Field", fieldCount, Color(DutyArea.FIELD.barColorHex), Modifier.weight(1f))
                StatChip("Interm.", interCount, Color(DutyArea.INTERMEDIATE.barColorHex), Modifier.weight(1f))
                StatChip("Product", prodCount, Color(DutyArea.PRODUCT.barColorHex), Modifier.weight(1f))
                StatChip("Off/L", offCount, Color(0xFFF97316), Modifier.weight(1f))
            }

            // Weekday Header (Mon..Sun)
            Row(modifier = Modifier.fillMaxWidth()) {
                listOf("M", "T", "W", "T", "F", "S", "S").forEach { d ->
                    Text(
                        text = d,
                        color = TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            val firstDowOffset = month.atDay(1).dayOfWeek.value - 1 // Monday=0
            val totalCells = firstDowOffset + month.lengthOfMonth()
            val numRows = (totalCells + 6) / 7

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (r in 0 until numRows) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        for (c in 0 until 7) {
                            val dayNum = r * 7 + c - firstDowOffset + 1
                            if (dayNum !in 1..month.lengthOfMonth()) {
                                Spacer(modifier = Modifier.weight(1f).height(54.dp))
                            } else {
                                val date = month.atDay(dayNum)
                                val entry = employee.shifts[date]
                                val def = ShiftCatalog.resolve(entry?.code, defs)
                                val area = entry?.area ?: DutyArea.NONE
                                val isToday = date == today

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(56.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (entry != null) Color(def.gradientStart).copy(alpha = 0.24f) else BgCanvas)
                                        .border(
                                            width = if (isToday) 2.dp else 1.dp,
                                            color = if (isToday) Color.White else CardBorder,
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        .clickable { onTapDate(date) }
                                        .padding(vertical = 4.dp, horizontal = 2.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = dayNum.toString(),
                                        color = if (isToday) Color.White else TextMuted,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = if (entry != null) def.code else "·",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Black
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(0.75f)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(
                                                if (area != DutyArea.NONE) Color(area.barColorHex) else Color.Transparent
                                            )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatChip(label: String, count: Int, dotColor: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(BgCanvas)
            .border(1.dp, CardBorder, RoundedCornerShape(12.dp))
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
            Text(label, color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Text("${count}d", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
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
                    .size(38.dp)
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
                    text = "Pin Today & Tomorrow shifts + duty area badge",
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
    var editingCol by remember(draft) { mutableStateOf<Int?>(null) }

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
                text = "Detected ${editedDraft.employees.size} staff × ${editedDraft.columnCount} days with cell color areas (Yellow=Field, Blue=Intermediate, Pink=Product). Tap any day chip to adjust.",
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
                        onClick = {
                            selectedIdx = idx
                            editingCol = null
                        },
                        label = { Text(emp.name, fontWeight = FontWeight.Bold) }
                    )
                }
            }

            Text(
                text = "EXTRACTED SHIFTS & AREAS FOR ${activeEmp.name.uppercase()} (TAP TO EDIT)",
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
                    val entry = activeEmp.columnShifts[col]
                    val code = entry?.code ?: "--"
                    val area = entry?.area ?: DutyArea.NONE
                    val def = ShiftCatalog.resolve(code, defs)
                    val isEditing = editingCol == col

                    Column(
                        modifier = Modifier
                            .width(68.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isEditing) Color(0xFF1E3A8A) else BgCanvas)
                            .border(
                                width = if (isEditing) 2.dp else 1.dp,
                                color = if (isEditing) Color.White else Color(def.gradientStart),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clickable { editingCol = if (isEditing) null else col }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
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
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.75f)
                                .height(5.dp)
                                .clip(RoundedCornerShape(50))
                                .background(
                                    if (area != DutyArea.NONE) Color(area.barColorHex) else Color.Transparent
                                )
                        )
                    }
                }
            }

            // Inline Shift + Area Editor for tapped OCR column
            editingCol?.let { col ->
                val curEntry = activeEmp.columnShifts[col]
                val curCode = curEntry?.code ?: "--"
                val curArea = curEntry?.area ?: DutyArea.NONE
                val colDate = startDate.plusDays(col.toLong())

                fun patchCell(nextCode: String, nextArea: DutyArea) {
                    val updatedEmps = editedDraft.employees.mapIndexed { idx, emp ->
                        if (idx != selectedIdx) emp
                        else {
                            val nextMap = emp.columnShifts.toMutableMap()
                            if (nextCode == "--") {
                                nextMap.remove(col)
                            } else {
                                nextMap[col] = ShiftEntry(nextCode, nextArea).normalized()
                            }
                            emp.copy(columnShifts = nextMap)
                        }
                    }
                    editedDraft = editedDraft.copy(employees = updatedEmps)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(BgCanvas)
                        .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Editing ${colDate.format(DateTimeFormatter.ofPattern("EEE, d MMM"))}",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ShiftCatalog.editableCodes.forEach { code ->
                            FilterChip(
                                selected = curCode == code,
                                onClick = { patchCell(code, curArea) },
                                label = { Text(code, fontWeight = FontWeight.Bold) }
                            )
                        }
                    }
                    if (!ShiftCatalog.isNonWorkingCode(curCode)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(DutyArea.FIELD, DutyArea.INTERMEDIATE, DutyArea.PRODUCT, DutyArea.NONE).forEach { area ->
                                FilterChip(
                                    selected = curArea == area,
                                    onClick = { patchCell(curCode, area) },
                                    label = {
                                        Text(
                                            when (area) {
                                                DutyArea.FIELD -> "Field"
                                                DutyArea.INTERMEDIATE -> "Interm."
                                                DutyArea.PRODUCT -> "Product"
                                                DutyArea.NONE -> "None"
                                            },
                                            fontSize = 11.sp
                                        )
                                    }
                                )
                            }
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
            text = "Reads Excel (.xlsx) cell fills & screenshot colors automatically: Yellow = Field Duty, Blue = Intermediate Area, Pink = Product Area.",
            color = TextMuted,
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )
        DutyAreaLegendStrip()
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
    hasRoster: Boolean,
    onUpdateSettings: (ReminderSettings) -> Unit,
    onUpdateShiftTiming: (String, LocalTime, LocalTime) -> Unit,
    onTestNotification: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onPinWidget: () -> Unit,
    onClearRoster: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CardSurface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(15.dp)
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        val t = LocalTime.of(settings.eveningPreviewHour, settings.eveningPreviewMinute).minusMinutes(30)
                        onUpdateSettings(settings.copy(eveningPreviewHour = t.hour, eveningPreviewMinute = t.minute))
                    }) {
                        Icon(Icons.Rounded.Remove, contentDescription = "-30m", tint = TextMuted)
                    }
                    IconButton(onClick = {
                        val t = LocalTime.of(settings.eveningPreviewHour, settings.eveningPreviewMinute).plusMinutes(30)
                        onUpdateSettings(settings.copy(eveningPreviewHour = t.hour, eveningPreviewMinute = t.minute))
                    }) {
                        Icon(Icons.Rounded.Add, contentDescription = "+30m", tint = TextMuted)
                    }
                    Switch(
                        checked = settings.eveningPreviewEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(eveningPreviewEnabled = it)) }
                    )
                }
            }

            HorizontalDivider(color = CardBorder)

            Text("Shift Timings (Start / End ±30m)", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            listOf("A", "B", "C", "G", "D", "N").forEach { code ->
                val def = defs[code] ?: return@forEach
                val start = def.startTime ?: return@forEach
                val end = def.endTime ?: return@forEach
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(BgCanvas)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${def.code} — ${def.label}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(def.timeRangeFormatted(), color = Color(def.accent), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { onUpdateShiftTiming(code, start.plusMinutes(30), end) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text("Start +30m", fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = { onUpdateShiftTiming(code, start, end.plusMinutes(30)) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text("End +30m", fontSize = 11.sp)
                        }
                    }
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
                Text("Add Home Screen Widget", fontWeight = FontWeight.Bold)
            }

            if (hasRoster) {
                OutlinedButton(
                    onClick = onClearRoster,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF87171)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Clear Saved Roster")
                }
            }
        }
    }
}

private fun computeLiveStatus(
    now: LocalDateTime,
    todayDef: ShiftDefinition,
    yesterdayDef: ShiftDefinition?,
    yesterdayArea: DutyArea
): String {
    val today = now.toLocalDate()

    // Check if an overnight shift from yesterday (e.g., C: 22:00-06:00 or N: 20:00-08:00) is still active right now
    if (yesterdayDef != null &&
        yesterdayDef.isWorkingShift &&
        yesterdayDef.startTime != null &&
        yesterdayDef.endTime != null &&
        yesterdayDef.endTime.isBefore(yesterdayDef.startTime)
    ) {
        val overnightEnd = LocalDateTime.of(today, yesterdayDef.endTime)
        if (now.isBefore(overnightEnd)) {
            val rem = Duration.between(now, overnightEnd)
            val areaTag = if (yesterdayArea != DutyArea.NONE) " (${yesterdayArea.shortLabel})" else ""
            return "ON NIGHT DUTY ${yesterdayDef.code}$areaTag • Ends in ${rem.toHours()}h ${rem.toMinutes() % 60}m"
        }
    }

    if (!todayDef.isWorkingShift || todayDef.startTime == null || todayDef.endTime == null) {
        return "Off duty today — recharge"
    }

    val start = LocalDateTime.of(today, todayDef.startTime)
    val end = if (todayDef.endTime.isBefore(todayDef.startTime)) {
        LocalDateTime.of(today.plusDays(1), todayDef.endTime)
    } else {
        LocalDateTime.of(today, todayDef.endTime)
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
