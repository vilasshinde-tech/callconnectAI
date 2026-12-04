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
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.res.painterResource
import androidx.core.content.ContextCompat
import android.content.ClipData
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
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
    val homeScrollState = rememberScrollState()
    val accountSignedIn = AccountSessionStore.token(context).isNotBlank()
    var accountFormOpen by remember { mutableStateOf(false) }
    var anonymousFreeRemaining by remember { mutableStateOf(500) }
    var anonymousSubscriptionActive by remember { mutableStateOf(false) }
    var anonymousBillingAvailable by remember { mutableStateOf(false) }
    var anonymousProductId by remember { mutableStateOf("callconnectai_premium_monthly") }
    var anonymousPlayAccountId by remember { mutableStateOf(AccountApi.anonymousPlayAccountId(context)) }
    var subscriptionStatus by remember { mutableStateOf("") }
    var showSubscriptionRequired by remember { mutableStateOf(false) }
    val anonymousPlayClient = remember(context) {
        (context as? ComponentActivity)?.let { host ->
            PlaySubscriptionClient(
                activity = host,
                onStatus = { subscriptionStatus = it },
                onActivated = {},
                anonymous = true,
                onAnonymousActivated = { entitlement ->
                    anonymousFreeRemaining = entitlement.freeRemaining
                    anonymousSubscriptionActive = entitlement.state == "active"
                    anonymousBillingAvailable = entitlement.billingAvailable
                    showSubscriptionRequired = false
                }
            )
        }
    }
    DisposableEffect(anonymousPlayClient) {
        onDispose { anonymousPlayClient?.close() }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(accountSignedIn, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && !accountSignedIn) {
                screenScope.launch {
                    runCatching { AccountApi.anonymousEntitlement(context) }
                        .onSuccess { entitlement ->
                            anonymousFreeRemaining = entitlement.freeRemaining
                            anonymousSubscriptionActive = entitlement.state == "active"
                            anonymousBillingAvailable = entitlement.billingAvailable
                            anonymousProductId = entitlement.productId
                            anonymousPlayAccountId = entitlement.obfuscatedAccountId
                            if (entitlement.productId.isNotBlank()) {
                                anonymousPlayClient?.start(entitlement.productId, entitlement.obfuscatedAccountId)
                            }
                        }
                }
            }
            if (event == Lifecycle.Event.ON_RESUME && WhatsAppUiAutomationSettings.consumeSubscriptionRequired(context)) {
                showSubscriptionRequired = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    fun openAccountForm() {
        accountFormOpen = true
        screenScope.launch { homeScrollState.animateScrollTo(0) }
    }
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
    var showCallDataDisclosure by remember { mutableStateOf(false) }
    var callDataDisclosureAccepted by remember {
        mutableStateOf(context.getSharedPreferences("callconnect_disclosures", Context.MODE_PRIVATE).getBoolean("call_data_v1", false))
    }
    var showAccessibilityDisclosure by remember { mutableStateOf(false) }
    var showRestrictedSettingsHelp by remember { mutableStateOf(false) }
    var accessibilityDisclosureAccepted by remember {
        mutableStateOf(context.getSharedPreferences("callconnect_disclosures", Context.MODE_PRIVATE).getBoolean("accessibility_v1", false))
    }
    var pendingAccessibilitySettings by remember { mutableStateOf(false) }
    var pendingAutomaticEnable by remember { mutableStateOf(false) }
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
    fun beginSetup() {
        setupInProgress = true
        setupStatus = "Allow the call-detection steps. SMS, contact names and WhatsApp auto-send are optional."
        continueSetup.value()
    }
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
        if (contactsGranted) {
            setupStatus = "Contact names are enabled."
        } else {
            setupStatus = "Call history still works; saved contact names stay hidden."
        }
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsGranted = Build.VERSION.SDK_INT < 33 || hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        setupStatus = if (notificationsGranted) "Call notifications are enabled." else "Call detection can still run; Android notifications are off."
    }
    val smsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        smsPermissionGranted = hasPermission(context, Manifest.permission.SEND_SMS)
        if (!smsPermissionGranted) smsEnabled = false
        if (setupInProgress) {
            if (smsPermissionGranted) continueSetup.value() else {
                setupStatus = "SMS stayed off. Call monitoring and WhatsApp settings are separate."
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
    val restrictedSettingsAppInfoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        runCatching {
            accessibilitySettingsLauncher.launch(WhatsAppUiAutomationSettings.accessibilitySettingsIntent(context))
        }.onFailure {
            accessibilitySettingsLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }
    fun openAccessibilityPermissionFlow() {
        if (Build.VERSION.SDK_INT >= 33 && !isInstalledFromPlayStore(context)) {
            showRestrictedSettingsHelp = true
        } else {
            runCatching {
                accessibilitySettingsLauncher.launch(WhatsAppUiAutomationSettings.accessibilitySettingsIntent(context))
            }.onFailure {
                accessibilitySettingsLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
    }
    fun requestAccessibilitySettings() {
        if (accessibilityDisclosureAccepted) {
            openAccessibilityPermissionFlow()
        } else {
            pendingAccessibilitySettings = true
            showAccessibilityDisclosure = true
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
            !callLogGranted -> callLogLauncher.launch(Manifest.permission.READ_CALL_LOG)
            !phoneStateGranted -> phoneStateLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            !hasRole -> requestScreeningRole(context, roleLauncher)
            else -> {
                setupInProgress = false
                setupStatus = "Call detection is ready. Turn on SMS or WhatsApp auto-send in Message settings if you want those features."
            }
        }
        }
    }

    if (accountFormOpen) {
        CallConnectAuthScreen(
            context = context,
            onBack = { accountFormOpen = false },
            onAuthenticated = { accountFormOpen = false }
        )
    } else {
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(homeScrollState).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(15.dp), modifier = Modifier.size(44.dp)) {
                Image(painterResource(R.drawable.ic_callconnect_logo), contentDescription = "CallConnect logo", modifier = Modifier.fillMaxSize().padding(6.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("CallConnect AI", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                Text("CALL FOLLOW-UP", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { openAccountForm() }) {
                Text(if (accountSignedIn) "Account" else "Sign in", maxLines = 1)
            }
        }

        if (accountSignedIn) {
            AccountPanel(context, false, { shouldOpen -> if (shouldOpen) openAccountForm() }) {
                messageSettingsExpanded = true
                screenScope.launch {
                    kotlinx.coroutines.delay(150)
                    homeScrollState.animateScrollTo(homeScrollState.maxValue)
                }
            }
        }

        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF17345F)), elevation = CardDefaults.cardElevation(0.dp)) {
            Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xFF17345F), Color(0xFF24558A)))).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("CALL MONITORING", style = MaterialTheme.typography.labelMedium, color = Color(0xFFB9D4F3), fontWeight = FontWeight.Bold, letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified)
                    Surface(color = Color(0x33FFFFFF), shape = RoundedCornerShape(50)) { Text(if (hasRole) "● ON" else "○ OFF", Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
                }
                Text(if (hasRole) "You're ready for the next call" else "Never miss a follow-up", style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold)
                Text("CallConnect keeps your recent calls ready for a quick, personal reply.", style = MaterialTheme.typography.bodyMedium, color = Color(0xFFD6E5F6))
                val setupComplete = callLogGranted && phoneStateGranted && hasRole
                if (!setupComplete) Button(onClick = {
                    if (callDataDisclosureAccepted) beginSetup() else showCallDataDisclosure = true
                }) { Text(if (setupInProgress) "Continue call setup" else "Finish call setup") }
                if (setupStatus.isNotBlank()) Text(setupStatus, style = MaterialTheme.typography.bodySmall, color = Color.White)
                Text("Optional access is requested only when you turn on that feature. Android still shows its own permission and Accessibility screens.", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD6E5F6))
                if (Build.VERSION.SDK_INT >= 33 && !notificationsGranted) TextButton(onClick = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                    Text("Enable call notifications", color = Color.White)
                }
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

        DashboardOverview(
            title = "$activityPeriod overview",
            metrics = listOf(
                OverviewMetric("${periodRecords.size}", "Calls", Color(0xFF2457C5)),
                OverviewMetric("${periodRecords.count { it.status == "missed" }}", "Missed", Color(0xFFB94C43)),
                OverviewMetric("${periodRecords.count { it.status == "answered" }}", "Answered", Color(0xFF23845B)),
                OverviewMetric("${sentCount}", "WhatsApp sent", Color(0xFF23845B)),
                OverviewMetric("${pendingCount}", "In progress", Color(0xFF9B6812)),
                OverviewMetric("${failedCount}", "Not confirmed", Color(0xFFB94C43))
            )
        )

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Recent calls", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Tap a call to choose a reply", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("${filteredRecords.size} of ${records.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!contactsGranted) {
            TextButton(onClick = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) }) {
                Text("Allow contact names (optional)")
            }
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
                                                runCatching { AccountApi.authorize(context, "manual:${record.id}:${System.currentTimeMillis()}", phone, automatic = false) }
                                                    .onSuccess { authorization ->
                                                        authorization.freeRemaining?.let { anonymousFreeRemaining = it }
                                                        if (accessibilityEnabled && WhatsAppUiAutomationSettings.queueManual(context, record.id, phone, rowMessage, attachedImage, authorization.id, authorization.anonymous)) {
                                                            Toast.makeText(context, if (attachedImage == null) "Opening WhatsApp to send this message" else "Opening WhatsApp with the message and image", Toast.LENGTH_SHORT).show()
                                                        } else {
                                                            runCatching { AccountApi.result(context, authorization.id, "uncertain", authorization.anonymous) }
                                                            if (attachedImage == null) openWhatsAppDraft(context, phone, rowMessage)
                                                            else shareCallImage(context, phone, rowMessage, attachedImage!!)
                                                        }
                                                    }
                                                    .onFailure { error ->
                                                        if ((error as? AccountRequestException)?.code == "subscription_required") {
                                                            showSubscriptionRequired = true
                                                        } else {
                                                            Toast.makeText(context, error.message ?: "WhatsApp message could not be authorized", Toast.LENGTH_LONG).show()
                                                        }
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
                    Text(
                        if (whatsappMode == "automatic" && whatsappAutoEnabled && !accessibilityEnabled)
                            "Automatic WhatsApp is selected, but Android Accessibility is off. Open settings to enable it."
                        else "SMS and WhatsApp templates, automation",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
                    if (callDataDisclosureAccepted) smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                    else showCallDataDisclosure = true
                }) { Text("Allow SMS sending") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Enable automatic SMS")
                    androidx.compose.material3.Switch(
                        checked = smsEnabled,
                        onCheckedChange = { enabled ->
                            if (!enabled) smsEnabled = false
                            else if (smsPermissionGranted) smsEnabled = true
                            else if (callDataDisclosureAccepted) {
                                setupInProgress = false
                                smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                            } else showCallDataDisclosure = true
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
                    RadioButton(selected = whatsappMode == "manual", onClick = { whatsappMode = "manual"; whatsappAutoEnabled = false })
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
                    androidx.compose.material3.Switch(checked = whatsappAutoEnabled, onCheckedChange = { enabled ->
                        if (!enabled || accessibilityDisclosureAccepted) {
                            whatsappAutoEnabled = enabled
                            whatsappMode = if (enabled) "automatic" else "manual"
                        }
                        else { pendingAutomaticEnable = true; showAccessibilityDisclosure = true }
                    })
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
                Button(onClick = { requestAccessibilitySettings() }) {
                    Text("Review disclosure & Accessibility settings")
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
                Text("Automatic replies use WhatsApp UI automation on this phone; WhatsApp may restrict automated or unsolicited messaging. Reply only to callers who expect a WhatsApp response. One-reply and quota limits prevent repeats but cannot guarantee account safety. For production business messaging, use the official WhatsApp Business Platform with recipient opt-in and approved templates.", style = MaterialTheme.typography.bodySmall)
                Text("Each caller gets one automatic WhatsApp reply only; later calls to this number are skipped.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!accountSignedIn) Text(
                    if (anonymousSubscriptionActive) "Google Play subscription active on this phone"
                    else "Free WhatsApp messages remaining on this phone: $anonymousFreeRemaining",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
    if (showCallDataDisclosure) {
        AlertDialog(
            onDismissRequest = { showCallDataDisclosure = false },
            title = { Text("How CallConnect uses call and message access") },
            text = {
                Text("CallConnect reads call history to tell whether a call was missed or answered. If account call sync is enabled, caller number, call status, and time are sent to the CallConnect backend for your call history. CallConnect does not record call audio. SMS follow-ups are sent from your SIM and carrier charges may apply. WhatsApp automation is optional and requires a separate disclosure and your approval.")
            },
            confirmButton = {
                TextButton(onClick = {
                    context.getSharedPreferences("callconnect_disclosures", Context.MODE_PRIVATE).edit().putBoolean("call_data_v1", true).apply()
                    callDataDisclosureAccepted = true
                    showCallDataDisclosure = false
                    beginSetup()
                }) { Text("Agree and continue") }
            },
            dismissButton = { TextButton(onClick = { showCallDataDisclosure = false }) { Text("Cancel") } }
        )
    }
    if (showAccessibilityDisclosure) {
        AlertDialog(
            onDismissRequest = {
                showAccessibilityDisclosure = false
                if (pendingAccessibilitySettings && setupInProgress) {
                    setupInProgress = false
                    setupStatus = "Accessibility was not enabled. You can finish setup later."
                }
                pendingAccessibilitySettings = false
                pendingAutomaticEnable = false
            },
            title = { Text("WhatsApp automation disclosure") },
            text = {
                Text("When you enable automatic WhatsApp, CallConnect uses Android Accessibility to inspect WhatsApp while a CallConnect reply is pending, match the caller and your saved message, and tap Send. This sends the message through your WhatsApp account. Accessibility can access on-screen content while enabled; CallConnect uses it for this pending send only and does not record call audio. WhatsApp may restrict automated use. You can disable automation or Accessibility at any time.")
            },
            confirmButton = {
                TextButton(onClick = {
                    context.getSharedPreferences("callconnect_disclosures", Context.MODE_PRIVATE).edit().putBoolean("accessibility_v1", true).apply()
                    accessibilityDisclosureAccepted = true
                    showAccessibilityDisclosure = false
                    if (pendingAutomaticEnable) whatsappAutoEnabled = true
                    if (pendingAccessibilitySettings) openAccessibilityPermissionFlow()
                    pendingAutomaticEnable = false
                    pendingAccessibilitySettings = false
                }) { Text("Agree and continue") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showAccessibilityDisclosure = false
                    if (pendingAccessibilitySettings && setupInProgress) {
                        setupInProgress = false
                        setupStatus = "Accessibility was not enabled. You can finish setup later."
                    }
                    pendingAccessibilitySettings = false
                    pendingAutomaticEnable = false
                }) { Text("Cancel") }
            }
        )
    }
    if (showRestrictedSettingsHelp) {
        AlertDialog(
            onDismissRequest = { showRestrictedSettingsHelp = false },
            title = { Text("Allow Android's restricted setting") },
            text = {
                Text("This APK was installed outside Google Play, so Android blocked its Accessibility switch. Tap Open app info, then choose ⋮ → Allow restricted settings. On some Redmi phones, scroll to the bottom of App info to find it. Confirm with your screen lock. When you return, Accessibility settings will open so you can enable CallConnect WhatsApp automation. This permission lets CallConnect inspect WhatsApp and perform the send action while automation is enabled.")
            },
            confirmButton = {
                Button(onClick = {
                    showRestrictedSettingsHelp = false
                    restrictedSettingsAppInfoLauncher.launch(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.parse("package:${context.packageName}"))
                    )
                }) { Text("Open app info") }
            },
            dismissButton = {
                TextButton(onClick = { showRestrictedSettingsHelp = false }) { Text("Not now") }
            }
        )
    }
    if (showSubscriptionRequired) {
        AlertDialog(
            onDismissRequest = { showSubscriptionRequired = false },
            title = { Text("Free WhatsApp messages used") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (accountSignedIn) "The 500-message free allowance is used. Open your account subscription options to continue."
                        else "The 500-message free allowance is used. No CallConnect sign-in is needed. Subscribe through Google Play; CallConnect will verify payment and activate sending on this phone."
                    )
                    if (subscriptionStatus.isNotBlank()) Text(subscriptionStatus, style = MaterialTheme.typography.bodySmall)
                    if (!accountSignedIn && !anonymousBillingAvailable) Text(
                        "Google Play verification is not configured on the server yet. Payment cannot activate until the Play product and server verification are set up.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF9A5B13)
                    )
                    if (!accountSignedIn) TextButton(
                        enabled = anonymousBillingAvailable,
                        onClick = { anonymousPlayClient?.restore(anonymousProductId, anonymousPlayAccountId) }
                    ) { Text("Restore Google Play purchase") }
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (accountSignedIn) {
                        showSubscriptionRequired = false
                        screenScope.launch { homeScrollState.animateScrollTo(0) }
                    } else anonymousPlayClient?.subscribe()
                }, enabled = if (accountSignedIn) true else anonymousBillingAvailable && anonymousProductId.isNotBlank()) {
                    Text(if (accountSignedIn) "View subscription" else if (anonymousBillingAvailable) "Subscribe with Google Play" else "Subscription unavailable")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSubscriptionRequired = false }) { Text("Later") }
            }
        )
    }
}

@Composable
private fun CallConnectAuthScreen(
    context: Context,
    onBack: () -> Unit,
    onAuthenticated: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var creatingAccount by remember { mutableStateOf(false) }
    var verificationPending by remember { mutableStateOf(false) }
    var passwordVisible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    BackHandler(enabled = !busy) { onBack() }

    fun finishSignIn() {
        password = ""
        code = ""
        passwordVisible = false
        onAuthenticated()
    }

    Surface(Modifier.fillMaxSize(), color = Color(0xFFF5F7FC)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
        ) {
            Surface(
                color = Color(0xFF102B52),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp)
            ) {
                Column(
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 34.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    TextButton(onClick = onBack, enabled = !busy) {
                        Text("‹  Back", color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(color = Color.White, shape = RoundedCornerShape(16.dp), modifier = Modifier.size(48.dp)) {
                            Image(
                                painter = painterResource(R.drawable.ic_callconnect_logo),
                                contentDescription = "CallConnect AI",
                                modifier = Modifier.fillMaxSize().padding(7.dp)
                            )
                        }
                        Text("CallConnect AI", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        when {
                            verificationPending -> "Verify your email"
                            creatingAccount -> "Create your account"
                            else -> "Welcome back"
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (verificationPending) "Enter the six-digit code we sent to your email."
                        else "Sign in to keep your WhatsApp message allowance and subscription on this account.",
                        color = Color(0xFFD7E5FA),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE1E7F0)),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (!verificationPending) {
                        if (creatingAccount) {
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !busy,
                                singleLine = true,
                                label = { Text("Your name") }
                            )
                        }
                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it.trim() },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            singleLine = true,
                            label = { Text("Email address") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email)
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            singleLine = true,
                            label = { Text("Password") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            supportingText = if (creatingAccount) ({ Text("Use at least 10 characters.") }) else null,
                            trailingIcon = {
                                TextButton(onClick = { passwordVisible = !passwordVisible }, enabled = !busy) {
                                    Text(if (passwordVisible) "Hide" else "Show")
                                }
                            }
                        )
                        Button(
                            onClick = {
                                busy = true
                                status = ""
                                scope.launch {
                                    if (creatingAccount) {
                                        runCatching { AccountApi.register(context, name.trim(), email, password) }
                                            .onSuccess { developmentCode ->
                                                verificationPending = true
                                                password = ""
                                                passwordVisible = false
                                                status = if (developmentCode.isNotBlank()) "Test code: $developmentCode" else "Check your inbox for the verification code."
                                            }
                                            .onFailure { status = it.message ?: "Could not create your account." }
                                    } else {
                                        runCatching { AccountApi.login(context, email, password) }
                                            .onSuccess { finishSignIn() }
                                            .onFailure {
                                                if (it is AccountRequestException && it.code == "email_verification_required") {
                                                    verificationPending = true
                                                    password = ""
                                                    passwordVisible = false
                                                }
                                                status = it.message ?: "Could not sign in."
                                            }
                                    }
                                    busy = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy && email.isNotBlank() && if (creatingAccount) name.isNotBlank() && password.length >= 10 else password.isNotBlank(),
                            shape = RoundedCornerShape(14.dp)
                        ) { Text(if (busy) "Please wait…" else if (creatingAccount) "Create account" else "Sign in") }
                        TextButton(
                            onClick = {
                                creatingAccount = !creatingAccount
                                password = ""
                                passwordVisible = false
                                status = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy
                        ) {
                            Text(if (creatingAccount) "I already have an account" else "Create a new account")
                        }
                    } else {
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it.filter(Char::isDigit).take(6) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            singleLine = true,
                            label = { Text("6-digit verification code") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        Button(
                            onClick = {
                                busy = true
                                status = ""
                                scope.launch {
                                    runCatching { AccountApi.verify(context, email, code) }
                                        .onSuccess { finishSignIn() }
                                        .onFailure { status = it.message ?: "Could not verify your email." }
                                    busy = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy && code.length == 6,
                            shape = RoundedCornerShape(14.dp)
                        ) { Text(if (busy) "Please wait…" else "Verify email") }
                        TextButton(
                            onClick = {
                                busy = true
                                scope.launch {
                                    runCatching { AccountApi.resendVerification(context, email) }
                                        .onSuccess { testCode -> status = if (testCode.isNotBlank()) "Test code: $testCode" else "A new code was sent to your email." }
                                        .onFailure { status = it.message ?: "Could not resend the code." }
                                    busy = false
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Resend code") }
                        TextButton(
                            onClick = { verificationPending = false; code = ""; status = "" },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Use a different email") }
                    }
                    if (status.isNotBlank()) {
                        Surface(color = Color(0xFFF2F5FB), shape = RoundedCornerShape(12.dp)) {
                            Text(status, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            TextButton(
                onClick = onBack,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
            ) { Text("Continue without an account") }
        }
    }
}

@Composable
private fun AccountPanel(
    context: Context,
    formOpen: Boolean,
    setFormOpen: (Boolean) -> Unit,
    onOpenSettings: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val endpoint = AccountSessionStore.endpoint()
    var account by remember { mutableStateOf<AccountSnapshot?>(null) }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var verificationPending by remember { mutableStateOf(false) }
    var creatingAccount by remember { mutableStateOf(false) }
    var passwordVisible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var deletePassword by remember { mutableStateOf("") }
    var accountMenuExpanded by remember { mutableStateOf(false) }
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
                .onFailure {
                    account = null
                    if (it is AccountRequestException && it.requiresSignIn) AccountSessionStore.logout(context)
                    status = it.message ?: "Could not load your account."
                }
            busy = false
        }
    }
    LaunchedEffect(endpoint) { loadAccount() }
    LaunchedEffect(formOpen) {
        if (formOpen && AccountSessionStore.token(context).isBlank()) account = null
        if (!formOpen && account == null) {
            password = ""
            passwordVisible = false
        }
    }

    fun finishSignIn(snapshot: AccountSnapshot) {
        account = snapshot
        password = ""
        passwordVisible = false
        code = ""
        creatingAccount = false
        verificationPending = false
        status = ""
        setFormOpen(false)
        if (snapshot.billingAvailable) playClient?.start(snapshot.productId, snapshot.obfuscatedAccountId)
    }

    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color.White), border = BorderStroke(1.dp, Color(0xFFE6EAF1)), elevation = CardDefaults.cardElevation(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(if (account == null) "WhatsApp replies" else "Your account", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (account == null && !formOpen) {
                        Text("Sign in to use your WhatsApp allowance.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (account != null) {
                    Box {
                        IconButton(onClick = { accountMenuExpanded = true }) {
                            Text("⋮", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                        }
                        DropdownMenu(expanded = accountMenuExpanded, onDismissRequest = { accountMenuExpanded = false }) {
                            DropdownMenuItem(
                                text = { Text("Settings") },
                                onClick = { accountMenuExpanded = false; onOpenSettings() }
                            )
                            DropdownMenuItem(
                                text = { Text("Sign out") },
                                enabled = !busy,
                                onClick = {
                                    accountMenuExpanded = false
                                    busy = true
                                    scope.launch { AccountApi.logout(context); account = null; status = "Signed out on this phone."; busy = false }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete account and data", color = Color(0xFFB94C43)) },
                                onClick = { accountMenuExpanded = false; showDeleteDialog = true }
                            )
                        }
                    }
                }
                if (account == null && !formOpen) {
                    TextButton(onClick = { setFormOpen(true) }, enabled = !busy) { Text("Sign in") }
                }
            }
            if (account == null && formOpen) {
                HorizontalDivider()
                Text(
                    when {
                        verificationPending -> "Verify your email"
                        creatingAccount -> "Create an account"
                        else -> "Sign in"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                if (!verificationPending) {
                    Text("Your account keeps your WhatsApp allowance and subscription together across phones.", style = MaterialTheme.typography.bodyMedium)
                    if (creatingAccount) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("Name") })
                    OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("Email address") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                    OutlinedTextField(
                        password, { password = it }, Modifier.fillMaxWidth(),
                        enabled = !busy, singleLine = true, label = { Text("Password") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        supportingText = if (creatingAccount) ({ Text("Use at least 10 characters.") }) else null,
                        trailingIcon = { TextButton(onClick = { passwordVisible = !passwordVisible }) { Text(if (passwordVisible) "Hide" else "Show") } }
                    )
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && email.isNotBlank() && if (creatingAccount) name.isNotBlank() && password.length >= 10 else password.isNotEmpty(),
                        onClick = {
                            busy = true
                            status = ""
                            scope.launch {
                                if (creatingAccount) {
                                    runCatching { AccountApi.register(context, name.trim(), email.trim(), password) }
                                        .onSuccess { developmentCode ->
                                            verificationPending = true
                                            password = ""
                                            passwordVisible = false
                                            if (developmentCode.isNotBlank()) status = "Test code: $developmentCode"
                                        }
                                        .onFailure { status = it.message ?: "Could not create your account." }
                                } else {
                                    runCatching { AccountApi.login(context, email.trim(), password) }
                                        .onSuccess(::finishSignIn)
                                        .onFailure {
                                            if (it is AccountRequestException && it.code == "email_verification_required") {
                                                verificationPending = true
                                                password = ""
                                                passwordVisible = false
                                            }
                                            status = it.message ?: "Could not sign in."
                                        }
                                }
                                busy = false
                            }
                        }
                    ) { Text(if (busy) "Please wait…" else if (creatingAccount) "Create account" else "Sign in") }
                    TextButton(enabled = !busy, onClick = {
                        creatingAccount = !creatingAccount
                        password = ""
                        passwordVisible = false
                        status = ""
                    }) { Text(if (creatingAccount) "I already have an account" else "Create an account") }
                } else {
                    Text("Enter the code sent to ${email.trim()}.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(code, { code = it.filter { digit -> digit in '0'..'9' }.take(6) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("6-digit code") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Button(modifier = Modifier.fillMaxWidth(), enabled = !busy && code.length == 6, onClick = {
                        busy = true
                        status = ""
                        scope.launch {
                            runCatching { AccountApi.verify(context, email.trim(), code) }
                                .onSuccess(::finishSignIn)
                                .onFailure { status = it.message ?: "Could not verify your email." }
                            busy = false
                        }
                    }) { Text(if (busy) "Please wait…" else "Verify email") }
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            runCatching { AccountApi.resendVerification(context, email.trim()) }
                                .onSuccess { status = if (it.isNotBlank()) "Test code: $it" else "Check your inbox for a new code." }
                                .onFailure { status = it.message ?: "Could not resend the code." }
                            busy = false
                        }
                    }) { Text("Resend code") }
                    TextButton(enabled = !busy, onClick = {
                        verificationPending = false
                        code = ""
                        status = ""
                    }) { Text("Change email") }
                }
                TextButton(enabled = !busy, onClick = { setFormOpen(false) }) { Text("Continue without an account") }
            }
            account?.let { current ->
                Surface(color = if (current.state == "active") Color(0xFFE8F6EF) else Color(0xFFEAF1FF), shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(current.email, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text(if (current.state == "active") "Premium active${current.freeRemaining.let { " · $it free messages still available" }}" else "Free plan · ${current.freeRemaining} of ${current.freeGranted} free WhatsApp messages remain", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Free allowance is shared across devices on this account.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider(color = Color(0xFFE8ECF2))
                if (current.state == "active") {
                    Surface(color = Color(0xFFE8F6EF), shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Premium monthly", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = Color(0xFF176A49))
                            Text("Active on this account", style = MaterialTheme.typography.bodySmall, color = Color(0xFF176A49))
                            Text("Manage renewals or cancellation in Google Play.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    Surface(color = Color(0xFFEAF1FF), shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("Premium monthly", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = Color(0xFF163E87))
                                    Text("Keep automated WhatsApp replies running", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("₹280/mo", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color(0xFF163E87))
                            }
                            Text("Your first 500 WhatsApp messages are free. Subscription is billed and managed securely by Google Play.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(
                                enabled = !busy && current.billingAvailable,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { playClient?.subscribe() },
                                shape = RoundedCornerShape(12.dp)
                            ) { Text(if (current.billingAvailable) "Subscribe with Google Play" else "Available on Google Play") }
                        }
                    }
                }
                TextButton(
                    enabled = !busy && current.billingAvailable,
                    onClick = { playClient?.restore(current.productId, current.obfuscatedAccountId) }
                ) { Text("Restore Google Play purchase") }
                if (!current.billingAvailable) {
                    Text("Google Play checkout will activate after this app and its subscription product are published in Play Console. No payment can be taken yet.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF9A5B13))
                }
            }
            if (status.isNotBlank() && (formOpen || account != null)) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false; deletePassword = "" },
            title = { Text("Delete your CallConnect account?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This permanently removes your CallConnect account, linked devices, free-message quota record, and backend call metadata. This cannot be undone.")
                    OutlinedTextField(deletePassword, { deletePassword = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Confirm with your password") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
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

private data class OverviewMetric(
    val value: String,
    val label: String,
    val accent: Color
)

@Composable
private fun DashboardOverview(title: String, metrics: List<OverviewMetric>) {
    if (metrics.size != 6) return
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(0xFFE2E7F0)),
        elevation = CardDefaults.cardElevation(0.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(
                text = title,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            HorizontalDivider(color = Color(0xFFE8ECF2))
            OverviewMetricRow(metrics[0], metrics[1])
            HorizontalDivider(color = Color(0xFFE8ECF2))
            OverviewMetricRow(metrics[2], metrics[3])
            HorizontalDivider(color = Color(0xFFE8ECF2))
            OverviewMetricRow(metrics[4], metrics[5])
        }
    }
}

@Composable
private fun OverviewMetricRow(left: OverviewMetric, right: OverviewMetric) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OverviewMetricCell(left, Modifier.weight(1f))
        Box(
            Modifier
                .width(1.dp)
                .height(50.dp)
                .background(Color(0xFFE8ECF2))
        )
        OverviewMetricCell(right, Modifier.weight(1f).padding(start = 18.dp))
    }
}

@Composable
private fun OverviewMetricCell(metric: OverviewMetric, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Surface(color = metric.accent.copy(alpha = 0.13f), shape = CircleShape, modifier = Modifier.size(8.dp)) {}
            Text(metric.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Text(metric.value, style = MaterialTheme.typography.headlineSmall, color = metric.accent, fontWeight = FontWeight.Bold)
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

private fun isInstalledFromPlayStore(context: Context): Boolean = runCatching {
    val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    } else {
        @Suppress("DEPRECATION")
        context.packageManager.getInstallerPackageName(context.packageName)
    }
    installer == "com.android.vending"
}.getOrDefault(false)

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
