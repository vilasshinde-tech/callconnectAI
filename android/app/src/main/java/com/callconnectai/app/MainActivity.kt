package com.callconnectai.app

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.painterResource
import androidx.core.content.ContextCompat
import android.content.ClipData
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = CallConnectColors, shapes = androidx.compose.material3.Shapes(
                extraSmall = RoundedCornerShape(8.dp),
                small = RoundedCornerShape(12.dp),
                medium = RoundedCornerShape(16.dp),
                large = RoundedCornerShape(20.dp),
                extraLarge = RoundedCornerShape(24.dp)
            )) {
                Surface(color = MaterialTheme.colorScheme.background) { CallConnectHome(this) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        WhatsAppUiAutomationSettings.clearStalePending(this)
    }
}

private val CallConnectColors = lightColorScheme(
    primary = Color(0xFF2457C5),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8EEFF),
    onPrimaryContainer = Color(0xFF122B65),
    secondary = Color(0xFF167A70),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8EEFF),
    onSecondaryContainer = Color(0xFF122B65),
    background = Color(0xFFF4F6FA),
    surface = Color.White,
    onSurface = Color(0xFF172033),
    surfaceVariant = Color(0xFFEEF1F6),
    onSurfaceVariant = Color(0xFF4C5668),
    outline = Color(0xFFD4DAE4)
)

@Composable
private fun CallConnectHome(context: Context) {
    val screenScope = rememberCoroutineScope()
    var hasRole by remember { mutableStateOf(isScreeningRoleHeld(context)) }
    var contactsGranted by remember { mutableStateOf(hasPermission(context, Manifest.permission.READ_CONTACTS)) }
    var callLogGranted by remember { mutableStateOf(hasPermission(context, Manifest.permission.READ_CALL_LOG)) }
    var phoneStateGranted by remember { mutableStateOf(hasPermission(context, Manifest.permission.READ_PHONE_STATE)) }
    var whatsappMode by remember { mutableStateOf(WhatsAppUiAutomationSettings.mode(context)) }
    var whatsappAutoEnabled by remember { mutableStateOf(WhatsAppUiAutomationSettings.enabled(context)) }
    var whatsappMissedEnabled by remember { mutableStateOf(WhatsAppUiAutomationSettings.missedEnabled(context)) }
    var whatsappAnsweredEnabled by remember { mutableStateOf(WhatsAppUiAutomationSettings.answeredEnabled(context)) }
    var accessibilityEnabled by remember { mutableStateOf(WhatsAppUiAutomationSettings.isServiceEnabled(context)) }
    var batteryExempt by remember { mutableStateOf(isBatteryOptimizationIgnored(context)) }
    var missedMessage by remember { mutableStateOf(WhatsAppUiAutomationSettings.missedBody(context)) }
    var answeredMessage by remember { mutableStateOf(WhatsAppUiAutomationSettings.answeredBody(context)) }
    var smsPermissionGranted by remember { mutableStateOf(hasPermission(context, Manifest.permission.SEND_SMS)) }
    var smsEnabled by remember { mutableStateOf(SmsAutomationSettings.enabled(context)) }
    var smsMissedEnabled by remember { mutableStateOf(SmsAutomationSettings.missedEnabled(context)) }
    var smsAnsweredEnabled by remember { mutableStateOf(SmsAutomationSettings.answeredEnabled(context)) }
    var smsMissedMessage by remember { mutableStateOf(SmsAutomationSettings.missedBody(context)) }
    var smsAnsweredMessage by remember { mutableStateOf(SmsAutomationSettings.answeredBody(context)) }
    var smsStatus by remember { mutableStateOf("") }
    var setupInProgress by remember { mutableStateOf(false) }
    var setupStatus by remember { mutableStateOf("") }
    var smsSetupSkipped by remember { mutableStateOf(false) }
    var notificationsGranted by remember { mutableStateOf(Build.VERSION.SDK_INT < 33 || hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)) }
    var messagingStatus by remember { mutableStateOf("") }
    var messageSettingsExpanded by remember { mutableStateOf(false) }
    var expandedCallId by remember { mutableStateOf<String?>(null) }
    var callerNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var callSearch by remember { mutableStateOf("") }
    var callFilter by remember { mutableStateOf("All") }
    var activityPeriod by remember { mutableStateOf("Today") }
    val records by CallConnectDatabase.get(context).callRecordDao().observeRecent().collectAsStateWithLifecycle(initialValue = emptyList())
    val today = LocalDate.now()
    val periodStartDate = when (activityPeriod) {
        "Yesterday" -> today.minusDays(1)
        "Last 7 days" -> today.minusDays(6)
        else -> today
    }
    val periodEndDate = if (activityPeriod == "Yesterday") today else today.plusDays(1)
    val periodStart = remember(activityPeriod, periodStartDate) {
        periodStartDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
    val periodEnd = remember(activityPeriod, periodEndDate) {
        periodEndDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
    val dao = remember(context) { CallConnectDatabase.get(context).callRecordDao() }
    val sentCount by remember(periodStart, periodEnd) { dao.observeWhatsAppSentCount(periodStart, periodEnd) }
        .collectAsStateWithLifecycle(initialValue = 0)
    val pendingCount by remember(periodStart, periodEnd) { dao.observeWhatsAppPendingCount(periodStart, periodEnd) }
        .collectAsStateWithLifecycle(initialValue = 0)
    val failedCount by remember(periodStart, periodEnd) { dao.observeWhatsAppFailedCount(periodStart, periodEnd) }
        .collectAsStateWithLifecycle(initialValue = 0)
    val periodRecords = records.filter { it.occurredAt >= periodStart && it.occurredAt < periodEnd }
    val contactNumbers = records.mapNotNull { it.callerNumber }.distinct()
    val filteredRecords = periodRecords.filter { record ->
        val matchesFilter = when (callFilter) {
            "Missed" -> record.status == "missed"
            "Answered" -> record.status == "answered"
            else -> true
        }
        val query = callSearch.trim()
        val matchesSearch = query.isBlank() ||
            record.callerNumber?.contains(query, ignoreCase = true) == true ||
            record.callerNumber?.let { callerNames[it]?.contains(query, ignoreCase = true) } == true
        matchesFilter && matchesSearch
    }

    LaunchedEffect(contactNumbers, contactsGranted) {
        callerNames = if (!contactsGranted) emptyMap() else withContext(Dispatchers.IO) {
            contactNumbers.mapNotNull { phone -> lookupCallerName(context, phone)?.let { phone to it } }.toMap()
        }
    }

    val continueSetup = remember { mutableStateOf<() -> Unit>({}) }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        hasRole = isScreeningRoleHeld(context)
        if (setupInProgress) {
            if (hasRole) continueSetup.value() else {
                setupInProgress = false
                setupStatus = "Call detection role was not enabled. Tap Finish setup to try again."
            }
        }
    }
    val phoneStateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        phoneStateGranted = hasPermission(context, Manifest.permission.READ_PHONE_STATE)
        if (setupInProgress) {
            if (phoneStateGranted) continueSetup.value() else {
                setupInProgress = false
                setupStatus = "Phone permission was not allowed. Tap Finish setup to try again."
            }
        } else if (phoneStateGranted) requestScreeningRole(context, roleLauncher)
    }
    val callLogLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        callLogGranted = hasPermission(context, Manifest.permission.READ_CALL_LOG)
        if (setupInProgress) {
            if (callLogGranted) continueSetup.value() else {
                setupInProgress = false
                setupStatus = "Call history permission was not allowed. Tap Finish setup to try again."
            }
        } else if (phoneStateGranted) requestScreeningRole(context, roleLauncher)
        else phoneStateLauncher.launch(Manifest.permission.READ_PHONE_STATE)
    }
    val contactsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        contactsGranted = hasPermission(context, Manifest.permission.READ_CONTACTS)
        if (setupInProgress) {
            if (contactsGranted) continueSetup.value() else {
                setupInProgress = false
                setupStatus = "Contacts permission was not allowed. Tap Finish setup to try again."
            }
        } else callLogLauncher.launch(Manifest.permission.READ_CALL_LOG)
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsGranted = Build.VERSION.SDK_INT < 33 || hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        if (setupInProgress) {
            if (notificationsGranted) continueSetup.value() else {
                setupInProgress = false
                setupStatus = "Notifications were not allowed. Tap Finish setup to try again."
            }
        }
    }
    val smsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        smsPermissionGranted = hasPermission(context, Manifest.permission.SEND_SMS)
        if (!smsPermissionGranted) smsEnabled = false
        if (setupInProgress) {
            if (smsPermissionGranted) continueSetup.value() else {
                smsSetupSkipped = true
                setupStatus = "Android did not grant SMS access. Continue setup for WhatsApp; SMS may require the default SMS role."
            }
        }
    }
    val accessibilitySettingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        accessibilityEnabled = WhatsAppUiAutomationSettings.isServiceEnabled(context)
        if (setupInProgress) {
            setupInProgress = false
            setupStatus = if (accessibilityEnabled) "Setup complete. CallConnect is ready." else "Accessibility is still off. Turn on CallConnect in Android settings, then return here."
        }
    }
    val batterySettingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        batteryExempt = isBatteryOptimizationIgnored(context)
    }
    var imagePickerCallId by remember { mutableStateOf<String?>(null) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val callId = imagePickerCallId
        if (uri != null && callId != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            CallDraftStore.saveImage(context, callId, uri)
        }
        imagePickerCallId = null
    }

    SideEffect {
        continueSetup.value = {
        when {
            Build.VERSION.SDK_INT >= 33 && !notificationsGranted -> notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            !contactsGranted -> contactsLauncher.launch(Manifest.permission.READ_CONTACTS)
            !callLogGranted -> callLogLauncher.launch(Manifest.permission.READ_CALL_LOG)
            !phoneStateGranted -> phoneStateLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            !hasRole -> requestScreeningRole(context, roleLauncher)
            !smsPermissionGranted && !smsSetupSkipped -> smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
            !accessibilityEnabled -> accessibilitySettingsLauncher.launch(WhatsAppUiAutomationSettings.accessibilitySettingsIntent(context))
            else -> {
                setupInProgress = false
                setupStatus = if (smsPermissionGranted) {
                    "Setup complete. Call detection and WhatsApp are ready."
                } else {
                    "Call detection and WhatsApp are ready. Automatic SMS is unavailable until Android grants SMS access."
                }
            }
        }
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(15.dp), modifier = Modifier.size(44.dp)) {
                Image(painterResource(R.drawable.ic_callconnect_logo), contentDescription = "CallConnect logo", modifier = Modifier.fillMaxSize().padding(6.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("CallConnect AI", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                Text("CALL FOLLOW-UP", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Surface(color = if (hasRole) Color(0xFFE5F5EE) else Color(0xFFFFF1DC), shape = RoundedCornerShape(50)) {
                Row(Modifier.padding(horizontal = 11.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(color = if (hasRole) Color(0xFF19865A) else Color(0xFFBD7A1D), shape = RoundedCornerShape(50)) { Spacer(Modifier.height(7.dp).padding(horizontal = 3.dp)) }
                    Text(if (hasRole) "Active" else "Setup", style = MaterialTheme.typography.labelMedium, color = if (hasRole) Color(0xFF176A49) else Color(0xFF895915), fontWeight = FontWeight.SemiBold)
                }
            }
        }

        AccountBillingPanel(context)

        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF17345F)), elevation = CardDefaults.cardElevation(0.dp)) {
            Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xFF17345F), Color(0xFF24558A)))).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("CALL MONITORING", style = MaterialTheme.typography.labelMedium, color = Color(0xFFB9D4F3), fontWeight = FontWeight.Bold, letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified)
                    Surface(color = Color(0x33FFFFFF), shape = RoundedCornerShape(50)) { Text(if (hasRole) "● ON" else "○ OFF", Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
                }
                Text(if (hasRole) "You're ready for the next call" else "Never miss a follow-up", style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold)
                Text("CallConnect keeps your recent calls ready for a quick, personal reply.", style = MaterialTheme.typography.bodyMedium, color = Color(0xFFD6E5F6))
                val setupComplete = notificationsGranted && contactsGranted && callLogGranted && phoneStateGranted && hasRole && accessibilityEnabled
                if (!setupComplete) Button(onClick = {
                    setupInProgress = true
                    setupStatus = "Follow Android's prompts. Each permission still needs your approval."
                    continueSetup.value()
                }) { Text(if (setupInProgress) "Continue setup" else "Finish setup") }
                if (setupStatus.isNotBlank()) Text(setupStatus, style = MaterialTheme.typography.bodySmall, color = Color.White)
                Text("Install from Google Play to avoid the unknown-app install switch. For a shared APK, Android asks the installer source for approval before installation.", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD6E5F6))
            }
        }

        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Today", "Yesterday", "Last 7 days").forEach { period ->
                androidx.compose.material3.FilterChip(
                    selected = activityPeriod == period,
                    onClick = { activityPeriod = period },
                    label = { Text(period, maxLines = 1) }
                )
            }
        }

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 390.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCard("${sentCount}", "WhatsApp sent", Modifier.weight(1f), Color(0xFFE8F6EF), Color(0xFF23845B))
                        MetricCard("${pendingCount}", "In progress", Modifier.weight(1f), Color(0xFFFFF4DD), Color(0xFF9B6812))
                    }
                    MetricCard("${failedCount}", "Not confirmed", Modifier.fillMaxWidth(), Color(0xFFFFEFED), Color(0xFFB94C43))
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricCard("${sentCount}", "WhatsApp sent", Modifier.weight(1f), Color(0xFFE8F6EF), Color(0xFF23845B))
                    MetricCard("${pendingCount}", "In progress", Modifier.weight(1f), Color(0xFFFFF4DD), Color(0xFF9B6812))
                    MetricCard("${failedCount}", "Not confirmed", Modifier.weight(1f), Color(0xFFFFEFED), Color(0xFFB94C43))
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 390.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCard("${periodRecords.size}", "Calls", Modifier.weight(1f), Color(0xFFEDF3FF), Color(0xFF2457C5))
                        MetricCard("${periodRecords.count { it.status == "missed" }}", "Missed", Modifier.weight(1f), Color(0xFFFFEFED), Color(0xFFB94C43))
                    }
                    MetricCard("${periodRecords.count { it.status == "answered" }}", "Answered", Modifier.fillMaxWidth(), Color(0xFFEAF6F0), Color(0xFF23845B))
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricCard("${periodRecords.size}", "Calls", Modifier.weight(1f), Color(0xFFEDF3FF), Color(0xFF2457C5))
                    MetricCard("${periodRecords.count { it.status == "missed" }}", "Missed", Modifier.weight(1f), Color(0xFFFFEFED), Color(0xFFB94C43))
                    MetricCard("${periodRecords.count { it.status == "answered" }}", "Answered", Modifier.weight(1f), Color(0xFFEAF6F0), Color(0xFF23845B))
                }
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Recent calls", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Tap a call to choose a reply", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("${filteredRecords.size} of ${records.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedTextField(
            value = callSearch,
            onValueChange = { callSearch = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            leadingIcon = { Text("⌕", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) },
            trailingIcon = if (callSearch.isNotEmpty()) ({ TextButton(onClick = { callSearch = "" }) { Text("Clear") } }) else null,
            placeholder = { Text("Search name or number") }
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Missed", "Answered").forEach { filter ->
                androidx.compose.material3.FilterChip(
                    selected = callFilter == filter,
                    onClick = { callFilter = filter },
                    label = {
                        val count = when (filter) {
                            "Missed" -> records.count { it.status == "missed" }
                            "Answered" -> records.count { it.status == "answered" }
                            else -> records.size
                        }
                        Text(if (filter == "All") "All $count" else "$filter $count")
                    }
                )
            }
        }
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(22.dp), border = BorderStroke(1.dp, Color(0xFFE6EAF1)), elevation = CardDefaults.cardElevation(0.dp)) {
            if (filteredRecords.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (records.isEmpty()) "No recent calls yet" else "No calls match this search", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(if (records.isEmpty()) "New call events will appear here." else "Try another name, number, or filter.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Column {
                    filteredRecords.forEachIndexed { index, record -> key(record.id) {
                        val defaultMissed = missedMessage
                        val defaultAnswered = answeredMessage
                        var rowMessage by remember(record.id) {
                            mutableStateOf(CallDraftStore.message(context, record.id) ?: if (record.status.lowercase() == "missed") defaultMissed else defaultAnswered)
                        }
                        var selectedTemplate by remember(record.id) {
                            mutableStateOf(CallDraftStore.template(context, record.id) ?: if (record.status.lowercase() == "missed") "missed" else "answered")
                        }
                        var templateMenuOpen by remember(record.id) { mutableStateOf(false) }
                        var attachedImage by remember(record.id) { mutableStateOf(CallDraftStore.image(context, record.id)) }
                        val callerName = record.callerNumber?.let { callerNames[it] }
                        val isExpanded = expandedCallId == record.id
                        if (index > 0) HorizontalDivider(color = Color(0xFFEDF0F5), thickness = 1.dp)
                        Row(
                            Modifier.fillMaxWidth().clickable { expandedCallId = if (isExpanded) null else record.id }.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(color = if (record.status == "missed") Color(0xFFFFEFED) else Color(0xFFEAF1FF), shape = CircleShape) {
                                Text(
                                    (callerName?.firstOrNull()?.uppercase() ?: record.callerNumber?.lastOrNull()?.toString() ?: "?").toString(),
                                    Modifier.padding(11.dp),
                                    color = if (record.status == "missed") Color(0xFFB94C43) else Color(0xFF2457C5),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(callerName ?: record.callerNumber ?: "Unknown caller", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (callerName != null) {
                                    Text(record.callerNumber.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(if (record.status == "missed") "↙ Missed" else if (record.status == "answered") "↗ Answered" else "• ${record.status.replaceFirstChar { it.uppercase() }}", style = MaterialTheme.typography.labelSmall, color = if (record.status == "missed") Color(0xFFB94C43) else Color(0xFF667085))
                                    Text("·", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                                    Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(record.occurredAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                            }
                            Text(if (isExpanded) "⌃" else "›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (isExpanded) {
                            Column(Modifier.fillMaxWidth().padding(start = 68.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (record.callerNumber != null && (record.status == "missed" || record.status == "answered")) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Reply", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                        Box {
                                            TextButton(onClick = { templateMenuOpen = true }) { Text("${selectedTemplate.replaceFirstChar { it.uppercase() }} template ▾") }
                                            DropdownMenu(expanded = templateMenuOpen, onDismissRequest = { templateMenuOpen = false }) {
                                                DropdownMenuItem(text = { Text("Missed-call template") }, onClick = {
                                                    selectedTemplate = "missed"; rowMessage = missedMessage
                                                    CallDraftStore.save(context, record.id, selectedTemplate, rowMessage)
                                                    templateMenuOpen = false
                                                })
                                                DropdownMenuItem(text = { Text("Answered-call template") }, onClick = {
                                                    selectedTemplate = "answered"; rowMessage = answeredMessage
                                                    CallDraftStore.save(context, record.id, selectedTemplate, rowMessage)
                                                    templateMenuOpen = false
                                                })
                                            }
                                        }
                                    }
                                    OutlinedTextField(
                                        value = rowMessage,
                                        onValueChange = { rowMessage = it; selectedTemplate = "custom"; CallDraftStore.save(context, record.id, selectedTemplate, it) },
                                        modifier = Modifier.fillMaxWidth(),
                                        minLines = 2,
                                        maxLines = 4,
                                        placeholder = { Text("Write a message for this caller") }
                                    )
                                    if (attachedImage == null) {
                                        TextButton(onClick = { imagePickerCallId = record.id; imagePicker.launch(arrayOf("image/*")) }) { Text("＋ Add image") }
                                    } else {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text("Image attached", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
                                            TextButton(onClick = { imagePickerCallId = record.id; imagePicker.launch(arrayOf("image/*")) }) { Text("Change") }
                                            TextButton(onClick = { CallDraftStore.saveImage(context, record.id, null); attachedImage = null }) { Text("✕") }
                                        }
                                    }
                                    Button(
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = rowMessage.isNotBlank(),
                                        onClick = {
                                            CallDraftStore.save(context, record.id, selectedTemplate, rowMessage)
                                            val phone = record.callerNumber
                                            if (phone.isNullOrBlank()) {
                                                Toast.makeText(context, "Caller number is unavailable", Toast.LENGTH_SHORT).show()
                                            } else screenScope.launch {
                                                runCatching {
                                                    AccountApi.authorize(context, "manual:${record.id}:${System.currentTimeMillis()}", phone, automatic = false)
                                                }.onSuccess { authorization ->
                                                    if (accessibilityEnabled && WhatsAppUiAutomationSettings.queueManual(context, record.id, phone, rowMessage, attachedImage, authorization.id)) {
                                                        Toast.makeText(context, if (attachedImage == null) "Opening WhatsApp to send this message" else "Opening WhatsApp with the message and image", Toast.LENGTH_SHORT).show()
                                                    } else {
                                                        screenScope.launch { runCatching { AccountApi.result(context, authorization.id, "uncertain") } }
                                                        if (attachedImage == null) openWhatsAppDraft(context, phone, rowMessage)
                                                        else shareCallImage(context, phone, rowMessage, attachedImage!!)
                                                    }
                                                }.onFailure { error ->
                                                    Toast.makeText(context, error.message ?: "Sign in and verify the account quota before sending", Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    ) { Text(if (attachedImage == null) "Send message" else "Send message + image") }
                                } else Text("A caller number and answered/missed result are needed to send a reply.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } }
                }
            }
        }
        Card(onClick = { messageSettingsExpanded = !messageSettingsExpanded }, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(20.dp), border = BorderStroke(1.dp, Color(0xFFE6EAF1)), elevation = CardDefaults.cardElevation(0.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(color = Color(0xFFEAF1FF), shape = RoundedCornerShape(13.dp)) { Text("✉", Modifier.padding(horizontal = 11.dp, vertical = 9.dp), color = Color(0xFF2457C5), style = MaterialTheme.typography.titleMedium) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Message settings", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("SMS and WhatsApp templates, automation", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(if (messageSettingsExpanded) "Hide  −" else "Open  +", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            }
        }
        if (messageSettingsExpanded) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(22.dp), border = BorderStroke(1.dp, Color(0xFFE6EAF1)), elevation = CardDefaults.cardElevation(0.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Automatic SMS", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (smsPermissionGranted) "SMS will be sent from this phone's SIM. Carrier charges may apply."
                    else "Allow SMS sending to send saved follow-up texts from this phone's SIM.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!smsPermissionGranted) Button(onClick = {
                    setupInProgress = false
                    smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                }) { Text("Allow SMS sending") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Enable automatic SMS")
                    androidx.compose.material3.Switch(
                        checked = smsEnabled,
                        onCheckedChange = { enabled ->
                            if (!enabled) smsEnabled = false
                            else if (smsPermissionGranted) smsEnabled = true
                            else {
                                setupInProgress = false
                                smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                            }
                        }
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("SMS after missed calls")
                    androidx.compose.material3.Switch(checked = smsMissedEnabled, onCheckedChange = { smsMissedEnabled = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("SMS after answered calls")
                    androidx.compose.material3.Switch(checked = smsAnsweredEnabled, onCheckedChange = { smsAnsweredEnabled = it })
                }
                OutlinedTextField(value = smsMissedMessage, onValueChange = { smsMissedMessage = it }, label = { Text("Missed-call SMS") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = smsAnsweredMessage, onValueChange = { smsAnsweredMessage = it }, label = { Text("Answered-call SMS") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                Text("SMS uses the caller number found in the call log. No number list is needed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Each caller gets one automatic SMS only; later calls to this number are skipped.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = {
                    SmsAutomationSettings.save(context, smsEnabled && smsPermissionGranted, smsMissedEnabled, smsAnsweredEnabled, smsMissedMessage, smsAnsweredMessage)
                    smsEnabled = smsEnabled && smsPermissionGranted
                    smsStatus = "SMS settings saved on this phone."
                }) { Text("Save SMS settings") }
                if (smsStatus.isNotBlank()) Text(smsStatus, style = MaterialTheme.typography.bodySmall)
                Text("Google Play restricts SMS and call-log permissions; publishing may require eligible default-handler status and review.", style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("WhatsApp message rules", style = MaterialTheme.typography.titleMedium)
                Text("Choose manual drafts or automatic sending through WhatsApp on this phone.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = whatsappMode == "manual", onClick = { whatsappMode = "manual" })
                    Column {
                        Text("Manual WhatsApp")
                        Text("Opens the caller's chat with your text filled in. You review and tap Send.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = whatsappMode == "automatic", onClick = { whatsappMode = "automatic" })
                    Column {
                        Text("Automatic WhatsApp")
                        Text("Uses Android Accessibility to open the caller's WhatsApp chat and tap Send.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Enable automatic WhatsApp")
                    androidx.compose.material3.Switch(checked = whatsappAutoEnabled, onCheckedChange = { whatsappAutoEnabled = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Send after missed calls")
                    androidx.compose.material3.Switch(checked = whatsappMissedEnabled, onCheckedChange = { whatsappMissedEnabled = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Also send after answered calls")
                    androidx.compose.material3.Switch(checked = whatsappAnsweredEnabled, onCheckedChange = { whatsappAnsweredEnabled = it })
                }
                OutlinedTextField(value = missedMessage, onValueChange = { missedMessage = it }, label = { Text("Missed-call message") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = answeredMessage, onValueChange = { answeredMessage = it }, label = { Text("Answered-call message") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                Text(if (accessibilityEnabled) "Accessibility is enabled. CallConnect can tap Send and return here after WhatsApp confirms delivery." else "WhatsApp can open and fill a draft without this permission. To auto-tap Send and return here, enable Downloaded apps → CallConnect WhatsApp automation in Accessibility settings.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = { accessibilitySettingsLauncher.launch(WhatsAppUiAutomationSettings.accessibilitySettingsIntent(context)) }) {
                    Text("Open Accessibility settings")
                }
                Text(
                    if (batteryExempt) "Background battery restriction is disabled for reliable call follow-ups."
                    else "Allow background activity so Android can run the follow-up after the app is closed.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!batteryExempt) Button(onClick = {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:${context.packageName}"))
                    runCatching { batterySettingsLauncher.launch(intent) }
                }) { Text("Allow background call processing") }
                Text("Automatic mode sends to the number from each incoming call. The phone must be unlocked, and that caller number plus the exact message must be visible in WhatsApp before Send is tapped. WhatsApp may restrict or ban the account. Manual drafts remain available in Recent calls.", style = MaterialTheme.typography.bodySmall)
                Text("Each caller gets one automatic WhatsApp reply only; later calls to this number are skipped.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = {
                    WhatsAppUiAutomationSettings.save(
                        context,
                        whatsappMode,
                        whatsappAutoEnabled,
                        whatsappMissedEnabled,
                        whatsappAnsweredEnabled,
                        missedMessage,
                        answeredMessage
                    )
                    messagingStatus = if (whatsappMode == "automatic" && whatsappAutoEnabled && !accessibilityEnabled) {
                        "Automatic settings saved. Enable CallConnect AI in Accessibility settings to send."
                    } else if (whatsappMode == "automatic" && whatsappAutoEnabled) {
                        "Automatic WhatsApp saved on this phone; Business API is not used."
                    } else {
                        "Manual WhatsApp mode saved; no automatic message will be sent."
                    }
                }) { Text("Save WhatsApp settings") }
                val automationStatus = WhatsAppUiAutomationSettings.lastStatus(context)
                if (automationStatus.isNotBlank()) Text("Last WhatsApp send: $automationStatus", style = MaterialTheme.typography.bodySmall)
                if (messagingStatus.isNotBlank()) Text(messagingStatus, style = MaterialTheme.typography.bodySmall)
            }
        }
        }
        Spacer(Modifier.height(2.dp))
        Text(if (callLogGranted) "Call outcomes are reconciled from Android call history after the call." else "Without call log permission, incoming events are recorded but their final outcome remains unknown.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun AccountBillingPanel(context: Context) {
    val scope = rememberCoroutineScope()
    var endpoint by remember { mutableStateOf(AccountSessionStore.endpoint(context)) }
    var account by remember { mutableStateOf<AccountSnapshot?>(null) }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var verificationPending by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var deletePassword by remember { mutableStateOf("") }
    val activity = context as? ComponentActivity
    val playClient = remember(activity) {
        activity?.let { host -> PlaySubscriptionClient(host, { status = it }, { account = it }) }
    }
    DisposableEffect(playClient) { onDispose { playClient?.close() } }

    fun loadAccount() {
        if (AccountSessionStore.token(context).isBlank()) return
        busy = true
        scope.launch {
            runCatching { AccountApi.me(context) }
                .onSuccess { account = it; playClient?.start(it.productId, it.obfuscatedAccountId); status = "Account connected." }
                .onFailure { account = null; status = it.message ?: "Could not connect to the account." }
            busy = false
        }
    }
    LaunchedEffect(endpoint) { if (endpoint.isNotBlank()) loadAccount() }

    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color.White), border = BorderStroke(1.dp, Color(0xFFE6EAF1)), elevation = CardDefaults.cardElevation(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("CallConnect account", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(account?.let { "${it.freeRemaining} of ${it.freeGranted} free WhatsApp messages left" } ?: "500 free WhatsApp messages · then ₹279/month", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (account != null) TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch { AccountApi.logout(context); account = null; status = "Signed out on this phone."; busy = false }
                }) { Text("Sign out") }
            }
            if (endpoint.isBlank()) {
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Backend HTTPS URL") }, placeholder = { Text("https://api.your-domain.com") })
                Text("The app connects directly to your secure CallConnect backend. A public HTTPS server is required; localhost only works during USB development.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && endpoint.isNotBlank(), onClick = {
                        runCatching { AccountSessionStore.saveEndpoint(context, endpoint) }
                            .onSuccess { status = "Backend URL saved."; loadAccount() }
                            .onFailure { status = it.message ?: "Invalid backend URL." }
                    }) { Text(if (AccountSessionStore.token(context).isBlank()) "Save backend" else "Reconnect") }
                }
            }
            if (account == null && endpoint.isNotBlank()) {
                OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Email") })
                if (!verificationPending) {
                    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Password · at least 10 characters") })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                runCatching { AccountApi.login(context, email, password) }
                                    .onSuccess { account = it; playClient?.start(it.productId, it.obfuscatedAccountId); status = "Signed in." }
                                    .onFailure { status = it.message ?: "Sign in failed." }
                                busy = false
                            }
                        }) { Text("Sign in") }
                        TextButton(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                runCatching { AccountApi.register(context, name.ifBlank { email.substringBefore('@') }, email, password) }
                                    .onSuccess { developmentCode -> verificationPending = true; status = if (developmentCode.isNotBlank()) "Development verification code: $developmentCode" else "Verification code sent to your email." }
                                    .onFailure { status = it.message ?: "Registration failed." }
                                busy = false
                            }
                        }) { Text("Create account") }
                    }
                    if (name.isBlank()) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name (for new account)") })
                } else {
                    OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("6-digit email code") })
                    Button(enabled = !busy && code.length == 6, onClick = {
                        busy = true
                        scope.launch {
                            runCatching { AccountApi.verify(context, email, code) }
                                .onSuccess { account = it; verificationPending = false; playClient?.start(it.productId, it.obfuscatedAccountId); status = "Email verified. Account ready." }
                                .onFailure { status = it.message ?: "Email verification failed." }
                            busy = false
                        }
                    }) { Text("Verify email") }
                }
            }
            account?.let { current ->
                Surface(color = if (current.state == "active") Color(0xFFE8F6EF) else Color(0xFFEAF1FF), shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(current.email, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text(if (current.state == "active") "Premium active${current.freeRemaining.let { " · $it free messages still available" }}" else "Free plan · ${current.freeRemaining} free WhatsApp messages remain", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Button(enabled = !busy && current.billingAvailable, modifier = Modifier.fillMaxWidth(), onClick = { playClient?.subscribe() }) { Text("Subscribe with Google Play") }
                TextButton(enabled = !busy && current.billingAvailable, onClick = { playClient?.restore(current.productId, current.obfuscatedAccountId) }) { Text("Restore Google Play purchase") }
                TextButton(enabled = !busy, onClick = { showDeleteDialog = true }) { Text("Delete account and data", color = Color(0xFFB94C43)) }
                Text("Google Play confirms payment; the backend activates the subscription automatically. Pending payments do not unlock messages.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!current.billingAvailable) Text("Play checkout is not enabled on this server yet.", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB94C43))
            }
            if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall, color = if (status.contains("failed", true) || status.contains("error", true) || status.contains("not ", true)) Color(0xFFB94C43) else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false; deletePassword = "" },
            title = { Text("Delete your CallConnect account?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This permanently removes your account, device links, quota record, and backend call metadata. Cancel any Google Play subscription separately first; deleting the CallConnect account does not cancel Google Play billing.")
                    OutlinedTextField(deletePassword, { deletePassword = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Confirm with your password") })
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && deletePassword.isNotBlank(), onClick = {
                    busy = true
                    scope.launch {
                        runCatching { AccountApi.deleteAccount(context, deletePassword) }
                            .onSuccess { account = null; showDeleteDialog = false; status = "Account data deleted." }
                            .onFailure { status = it.message ?: "Could not delete account." }
                        deletePassword = ""
                        busy = false
                    }
                }) { Text("Delete permanently", color = Color(0xFFB94C43)) }
            },
            dismissButton = { TextButton(onClick = { showDeleteDialog = false; deletePassword = "" }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun MetricCard(value: String, label: String, modifier: Modifier, tint: Color, accent: Color) {
    Card(modifier, shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color.White), border = BorderStroke(1.dp, Color(0xFFE6EAF1)), elevation = CardDefaults.cardElevation(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(color = tint, shape = RoundedCornerShape(9.dp)) {
                Spacer(Modifier.height(5.dp).padding(horizontal = 9.dp))
            }
            Text(value, style = MaterialTheme.typography.headlineSmall, color = accent, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

private fun requestScreeningRole(context: Context, launcher: ActivityResultLauncher<Intent>) {
    val manager = context.getSystemService(RoleManager::class.java)
    if (manager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
        launcher.launch(manager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
    }
}

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun isBatteryOptimizationIgnored(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)
    } else true

private fun lookupCallerName(context: Context, phone: String): String? {
    if (phone.isBlank()) return null
    val uri = ContactsContract.PhoneLookup.CONTENT_FILTER_URI.buildUpon().appendPath(phone).build()
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()
}

private fun openWhatsAppDraft(context: Context, rawPhone: String, message: String) {
    val phone = rawPhone.filter(Char::isDigit)
    if (phone.length < 8 || message.isBlank()) {
        Toast.makeText(context, "Phone number or message is unavailable", Toast.LENGTH_SHORT).show()
        return
    }
    val url = "https://wa.me/$phone?text=${Uri.encode(message)}"
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        Toast.makeText(context, "WhatsApp could not be opened", Toast.LENGTH_SHORT).show()
    }
}

private fun shareCallImage(context: Context, rawPhone: String, message: String, image: Uri) {
    val phone = rawPhone.filter(Char::isDigit)
    if (phone.length < 8) {
        Toast.makeText(context, "Caller number is unavailable", Toast.LENGTH_SHORT).show()
        return
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/*"
        putExtra(Intent.EXTRA_STREAM, image)
        putExtra(Intent.EXTRA_TEXT, message)
        clipData = ClipData.newUri(context.contentResolver, "Call follow-up image", image)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        setPackage("com.whatsapp")
    }
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(context, "WhatsApp could not open the image share screen", Toast.LENGTH_SHORT).show()
    }
}

private fun isScreeningRoleHeld(context: Context): Boolean {
    val manager = context.getSystemService(RoleManager::class.java)
    return manager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && manager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
}
