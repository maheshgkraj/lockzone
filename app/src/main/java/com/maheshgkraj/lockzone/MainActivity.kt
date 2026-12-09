package com.maheshgkraj.lockzone

import android.Manifest
import android.app.Activity
import android.app.TimePickerDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

data class AppEntry(
    val packageName: String,
    val label: String
)

class MainActivity : ComponentActivity() {

    private lateinit var prefs: LockPrefs
    private lateinit var billingManager: BillingManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = LockPrefs(this)
        billingManager = BillingManager(this, prefs)
        billingManager.startConnection()
        AdMobManager.initialize(this)
        scheduleWatchdog()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var pinReady by remember { mutableStateOf(prefs.hasMasterPin()) }
                if (!pinReady) {
                    PinSetupScreen(
                        onPinCreated = { newPin ->
                            prefs.setMasterPin(newPin)
                            prefs.isProtectionEnabled = true
                            startMonitorService()
                            pinReady = true
                        }
                    )
                } else {
                    LockZoneDashboard(
                        prefs = prefs,
                        billingManager = billingManager,
                        onServiceToggle = { enabled ->
                            prefs.isProtectionEnabled = enabled
                            if (enabled) startMonitorService()
                            else stopService(Intent(this, LockMonitorService::class.java))
                        }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        billingManager.destroy()
        super.onDestroy()
    }

    private fun startMonitorService() {
        ContextCompat.startForegroundService(this, Intent(this, LockMonitorService::class.java))
    }

    private fun scheduleWatchdog() {
        val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "lockzone_watchdog",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}

@Composable
fun PinSetupScreen(onPinCreated: (String) -> Unit) {
    var pin1 by remember { mutableStateOf("") }
    var pin2 by remember { mutableStateOf("") }
    var step by remember { mutableIntStateOf(1) }
    var error by remember { mutableStateOf<String?>(null) }

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0F172A)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                Icons.Default.Shield,
                contentDescription = null,
                tint = Color(0xFF38BDF8),
                modifier = Modifier.size(56.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Welcome to LockZone",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (step == 1) "Create a 4-digit Master PIN" else "Confirm your 4-digit Master PIN",
                color = Color(0xFF94A3B8)
            )
            Spacer(modifier = Modifier.height(24.dp))

            OutlinedTextField(
                value = if (step == 1) pin1 else pin2,
                onValueChange = { input ->
                    val digits = input.filter { it.isDigit() }.take(4)
                    if (step == 1) pin1 = digits else pin2 = digits
                    error = null
                },
                label = { Text("4-Digit PIN") },
                singleLine = true
            )

            if (error != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(text = error!!, color = Color(0xFFF87171))
            }

            Spacer(modifier = Modifier.height(20.dp))

            Button(
                onClick = {
                    if (step == 1) {
                        if (pin1.length == 4) step = 2
                        else error = "Enter 4 digits"
                    } else {
                        if (pin1 == pin2) onPinCreated(pin1)
                        else {
                            error = "PINs did not match. Try again."
                            pin1 = ""
                            pin2 = ""
                            step = 1
                        }
                    }
                }
            ) {
                Text(if (step == 1) "Next" else "Activate LockZone")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LockZoneDashboard(
    prefs: LockPrefs,
    billingManager: BillingManager,
    onServiceToggle: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val isPro by billingManager.isProFlow.collectAsState()
    val priceLabel by billingManager.priceLabelFlow.collectAsState()
    val billingStatus by billingManager.statusMsgFlow.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var protectionActive by remember { mutableStateOf(prefs.isProtectionEnabled) }
    var guestModeActive by remember { mutableStateOf(prefs.isGuestModeActive) }
    var healthScore by remember { mutableIntStateOf(ZoneEvaluator.calculateHealthScore(context)) }
    var showProSheet by remember { mutableStateOf(false) }
    var adStatusMsg by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (prefs.isProtectionEnabled) {
                    ContextCompat.startForegroundService(context, Intent(context, LockMonitorService::class.java))
                }
                healthScore = ZoneEvaluator.calculateHealthScore(context)
                guestModeActive = prefs.isGuestModeActive
                billingManager.refreshEntitlementState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showProSheet) {
        AlertDialog(
            onDismissRequest = { showProSheet = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.WorkspacePremium, contentDescription = null, tint = Color(0xFFFBBF24))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("LockZone Pro")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isPro) "Pro Access is ACTIVE on this device."
                        else "Upgrade once to remove all ads forever and unlock all smart privacy tools:",
                        fontSize = 14.sp
                    )
                    Text("• Zero Ads across the entire app", fontSize = 13.sp, color = Color(0xFFCBD5E1))
                    Text("• Trusted Wi-Fi Zones & Time Schedules", fontSize = 13.sp, color = Color(0xFFCBD5E1))
                    Text("• Notification Shield & Calculator Disguise", fontSize = 13.sp, color = Color(0xFFCBD5E1))
                    Text("• Decoy PIN & Kid-Safe Launcher", fontSize = 13.sp, color = Color(0xFFCBD5E1))
                    Text("• Unlimited AES-256 Vault & Intruder Logs", fontSize = 13.sp, color = Color(0xFFCBD5E1))

                    if (billingStatus != null) {
                        Text(billingStatus!!, fontSize = 12.sp, color = Color(0xFF38BDF8))
                    }
                    if (adStatusMsg != null) {
                        Text(adStatusMsg!!, fontSize = 12.sp, color = Color(0xFF34D399))
                    }

                    if (!isPro && activity != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { billingManager.launchPurchaseFlow(activity) }
                        ) {
                            Text("Unlock Lifetime Pro ($priceLabel)")
                        }
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                AdMobManager.showRewardedProPass(
                                    activity = activity,
                                    onRewardGranted = {
                                        prefs.grantRewardedPro24Hours()
                                        billingManager.refreshEntitlementState()
                                        adStatusMsg = "24-Hour Pro Pass Unlocked!"
                                    },
                                    onUnavailable = {
                                        adStatusMsg = "Loading rewarded video... try again in a moment."
                                    }
                                )
                            }
                        ) {
                            Icon(Icons.Default.PlayCircleOutline, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Watch Ad for 24h Pro Pass")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { billingManager.restorePurchases() }) {
                    Text("Restore Purchase")
                }
            },
            dismissButton = {
                TextButton(onClick = { showProSheet = false }) {
                    Text("Close")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("LockZone", fontWeight = FontWeight.Bold)
                            if (isPro) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "PRO",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFFFBBF24)
                                )
                            }
                        }
                        Text(
                            text = when {
                                guestModeActive -> "Guest Hand-Over Mode ON"
                                ScheduleEvaluator.isScheduleCurrentlyActive(prefs) -> "Scheduled Focus Lock ON"
                                ZoneEvaluator.isInTrustedZone(context, prefs) -> "Trusted Wi-Fi Zone (Auto-Unlocked)"
                                protectionActive -> "Protection Active • Health $healthScore%"
                                else -> "Protection Paused"
                            },
                            fontSize = 12.sp,
                            color = if (guestModeActive) Color(0xFFFBBF24) else Color(0xFF38BDF8)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showProSheet = true }) {
                        Icon(
                            imageVector = Icons.Default.WorkspacePremium,
                            contentDescription = "LockZone Pro",
                            tint = if (isPro) Color(0xFFFBBF24) else Color(0xFF94A3B8)
                        )
                    }
                    Switch(
                        checked = protectionActive,
                        onCheckedChange = {
                            protectionActive = it
                            onServiceToggle(it)
                        }
                    )
                }
            )
        },
        bottomBar = {
            Column {
                if (!isPro) {
                    AdaptiveBannerSlot()
                }
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.Apps, contentDescription = null) },
                        label = { Text("Apps") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.WifiLock, contentDescription = null) },
                        label = { Text("Smart") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.EnhancedEncryption, contentDescription = null) },
                        label = { Text("Vault") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                        icon = { Icon(Icons.Default.Shield, contentDescription = null) },
                        label = { Text("Security") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 4,
                        onClick = { selectedTab = 4 },
                        icon = { Icon(Icons.Default.HealthAndSafety, contentDescription = null) },
                        label = { Text("Health") }
                    )
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when (selectedTab) {
                0 -> AppsLockTab(prefs)
                1 -> SmartModesTab(
                    prefs = prefs,
                    isPro = isPro,
                    onRequestPro = { showProSheet = true },
                    guestModeActive = guestModeActive,
                    onGuestModeChanged = { active ->
                        prefs.isGuestModeActive = active
                        guestModeActive = active
                        if (active) {
                            prefs.isProtectionEnabled = true
                            protectionActive = true
                            LockMonitorService.clearAllUnlocks()
                            onServiceToggle(true)
                        }
                    }
                )
                2 -> EncryptedVaultTab(
                    isPro = isPro,
                    onRequestPro = { showProSheet = true }
                )
                3 -> SecurityVaultTab(
                    prefs = prefs,
                    isPro = isPro,
                    onRequestPro = { showProSheet = true }
                )
                4 -> ProtectionHealthTab(
                    prefs = prefs,
                    onRefresh = { healthScore = ZoneEvaluator.calculateHealthScore(context) }
                )
            }
        }
    }
}

@Composable
fun EncryptedVaultTab(
    isPro: Boolean,
    onRequestPro: () -> Unit
) {
    val context = LocalContext.current
    var mediaItems by remember { mutableStateOf(PrivateVault.listMedia(context)) }
    var noteItems by remember { mutableStateOf(PrivateVault.listNotes(context)) }
    var previewBytes by remember { mutableStateOf<ByteArray?>(null) }
    var showNoteDialog by remember { mutableStateOf(false) }
    var noteTitle by remember { mutableStateOf("") }
    var noteBody by remember { mutableStateOf("") }

    val totalVaultCount = mediaItems.size + noteItems.size
    val reachedFreeLimit = !isPro && totalVaultCount >= 5

    val docPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && PrivateVault.importDocument(context, uri)) {
            mediaItems = PrivateVault.listMedia(context)
        }
    }

    if (previewBytes != null) {
        val bmp = remember(previewBytes) {
            BitmapFactory.decodeByteArray(previewBytes, 0, previewBytes!!.size)?.asImageBitmap()
        }
        AlertDialog(
            onDismissRequest = { previewBytes = null },
            title = { Text("Decrypted Vault Preview") },
            text = {
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Text("Encrypted document stored safely in AES-256 Vault.")
                }
            },
            confirmButton = {
                TextButton(onClick = { previewBytes = null }) { Text("Close") }
            }
        )
    }

    if (showNoteDialog) {
        AlertDialog(
            onDismissRequest = { showNoteDialog = false },
            title = { Text("New Encrypted Note") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = noteTitle,
                        onValueChange = { noteTitle = it },
                        label = { Text("Title (e.g., Bank Locker / Passwords)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = noteBody,
                        onValueChange = { noteBody = it },
                        label = { Text("Secret Note Content") },
                        minLines = 3
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (PrivateVault.saveEncryptedNote(context, noteTitle, noteBody)) {
                        noteItems = PrivateVault.listNotes(context)
                        noteTitle = ""
                        noteBody = ""
                        showNoteDialog = false
                    }
                }) {
                    Text("Encrypt & Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNoteDialog = false }) { Text("Cancel") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("AES-256 Encrypted Private Vault", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isPro)
                            "Unlimited hardware-encrypted photos, PDFs, and private notes."
                        else
                            "Free tier includes up to 5 encrypted items ($totalVaultCount/5 used).",
                        fontSize = 13.sp,
                        color = Color(0xFF94A3B8)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = {
                            if (reachedFreeLimit) onRequestPro()
                            else docPicker.launch(arrayOf("image/*", "application/pdf"))
                        }) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Hide Photo / PDF")
                        }
                        OutlinedButton(onClick = {
                            if (reachedFreeLimit) onRequestPro()
                            else showNoteDialog = true
                        }) {
                            Icon(Icons.Default.NoteAdd, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("New Note")
                        }
                    }
                }
            }
        }

        item {
            Text("Encrypted Files (${mediaItems.size})", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }

        if (mediaItems.isEmpty()) {
            item {
                Text("No hidden files yet.", fontSize = 13.sp, color = Color(0xFF94A3B8))
            }
        } else {
            items(mediaItems, key = { it.file.absolutePath }) { item ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            previewBytes = PrivateVault.readDecryptedBytes(item)
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (item.isImage) Icons.Default.Image else Icons.Default.PictureAsPdf,
                            contentDescription = null,
                            tint = Color(0xFF38BDF8),
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.displayName, fontWeight = FontWeight.SemiBold)
                            Text(item.dateLabel, fontSize = 11.sp, color = Color(0xFF94A3B8))
                        }
                        IconButton(onClick = {
                            PrivateVault.deleteFile(item.file)
                            mediaItems = PrivateVault.listMedia(context)
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete")
                        }
                    }
                }
            }
        }

        item {
            Text("Secure Notes (${noteItems.size})", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }

        if (noteItems.isEmpty()) {
            item {
                Text("No encrypted notes yet.", fontSize = 13.sp, color = Color(0xFF94A3B8))
            }
        } else {
            items(noteItems, key = { it.file.absolutePath }) { note ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(note.title, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(note.body, fontSize = 13.sp, color = Color(0xFFCBD5E1))
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(note.dateLabel, fontSize = 11.sp, color = Color(0xFF94A3B8))
                        }
                        IconButton(onClick = {
                            PrivateVault.deleteFile(note.file)
                            noteItems = PrivateVault.listNotes(context)
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete note")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppsLockTab(prefs: LockPrefs) {
    val context = LocalContext.current
    var allApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var lockedSet by remember { mutableStateOf(prefs.getLockedPackages()) }
    var guestSet by remember { mutableStateOf(prefs.getGuestPackages()) }
    var safeSet by remember { mutableStateOf(prefs.getSafeSpacePackages()) }
    var mindfulSet by remember { mutableStateOf(prefs.getMindfulPackages()) }
    var scheduledSet by remember { mutableStateOf(prefs.getScheduledPackages()) }

    LaunchedEffect(Unit) {
        allApps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            pm.queryIntentActivities(mainIntent, 0)
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo.packageName
                    if (pkg == context.packageName) null
                    else AppEntry(pkg, ri.loadLabel(pm).toString())
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
        }
    }

    val filtered = remember(allApps, searchQuery) {
        if (searchQuery.isBlank()) allApps
        else allApps.filter { it.label.contains(searchQuery, ignoreCase = true) }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search installed apps...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Clock = Schedule • Lotus = 10s Pause • Star = Safe • Person = Guest • Lock = Always",
            fontSize = 10.sp,
            color = Color(0xFF94A3B8)
        )
        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filtered, key = { it.packageName }) { app ->
                val isLocked = lockedSet.contains(app.packageName)
                val isGuest = guestSet.contains(app.packageName)
                val isSafe = safeSet.contains(app.packageName)
                val isMindful = mindfulSet.contains(app.packageName)
                val isScheduled = scheduledSet.contains(app.packageName)

                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(app.label, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(app.packageName, fontSize = 10.sp, color = Color(0xFF94A3B8), maxLines = 1)
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                modifier = Modifier.size(32.dp),
                                onClick = {
                                    prefs.toggleScheduledPackage(app.packageName)
                                    scheduledSet = prefs.getScheduledPackages()
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Schedule,
                                    contentDescription = "Scheduled Lock",
                                    tint = if (isScheduled) Color(0xFFA78BFA) else Color.Gray,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            IconButton(
                                modifier = Modifier.size(32.dp),
                                onClick = {
                                    prefs.toggleMindfulPackage(app.packageName)
                                    mindfulSet = prefs.getMindfulPackages()
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SelfImprovement,
                                    contentDescription = "Mindful 10s Pause",
                                    tint = if (isMindful) Color(0xFF5BC0BE) else Color.Gray,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            IconButton(
                                modifier = Modifier.size(32.dp),
                                onClick = {
                                    prefs.toggleSafeSpacePackage(app.packageName)
                                    safeSet = prefs.getSafeSpacePackages()
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = "Kid-Safe Space App",
                                    tint = if (isSafe) Color(0xFF34D399) else Color.Gray,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            IconButton(
                                modifier = Modifier.size(32.dp),
                                onClick = {
                                    prefs.toggleGuestPackage(app.packageName)
                                    guestSet = prefs.getGuestPackages()
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PersonOff,
                                    contentDescription = "Guest Mode Lock",
                                    tint = if (isGuest) Color(0xFFFBBF24) else Color.Gray,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            IconButton(
                                modifier = Modifier.size(32.dp),
                                onClick = {
                                    prefs.toggleLockedPackage(app.packageName)
                                    lockedSet = prefs.getLockedPackages()
                                }
                            ) {
                                Icon(
                                    imageVector = if (isLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                                    contentDescription = "Toggle Lock",
                                    tint = if (isLocked) Color(0xFF38BDF8) else Color.Gray,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SmartModesTab(
    prefs: LockPrefs,
    isPro: Boolean,
    onRequestPro: () -> Unit,
    guestModeActive: Boolean,
    onGuestModeChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var trustedWifis by remember { mutableStateOf(prefs.getTrustedWifiSsids()) }
    var manualSsid by remember { mutableStateOf("") }
    val currentSsid = remember(trustedWifis) { ZoneEvaluator.getCurrentWifiSsid(context) }

    var scheduleEnabled by remember { mutableStateOf(prefs.isScheduleEnabled) }
    var startMinutes by remember { mutableIntStateOf(prefs.scheduleStartMinutes) }
    var endMinutes by remember { mutableIntStateOf(prefs.scheduleEndMinutes) }

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Card 1: Guest Hand-Over Mode
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Guest Hand-Over Mode", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(
                                "Instantly locks all Guest & Locked apps before handing your phone to someone.",
                                fontSize = 13.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Switch(
                            checked = guestModeActive,
                            onCheckedChange = { onGuestModeChanged(it) }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Tip: Pull down your phone's Quick Settings shade and add the 'Guest Lock' tile for 1-tap activation from any screen.",
                        fontSize = 12.sp,
                        color = Color(0xFF38BDF8)
                    )
                }
            }
        }

        // Card 2: Time-Based Auto-Lock Schedules (Pro)
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Time-Based Auto-Lock Schedule", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                if (!isPro) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("PRO", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFBBF24))
                                }
                            }
                            Text(
                                "Automatically lock Clock-marked apps during work/study hours or overnight sleep.",
                                fontSize = 13.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Switch(
                            checked = scheduleEnabled && isPro,
                            onCheckedChange = { wantEnable ->
                                if (wantEnable && !isPro) {
                                    onRequestPro()
                                } else {
                                    scheduleEnabled = wantEnable
                                    prefs.isScheduleEnabled = wantEnable
                                }
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (!isPro) {
                                    onRequestPro()
                                    return@OutlinedButton
                                }
                                TimePickerDialog(
                                    context,
                                    { _, h, m ->
                                        startMinutes = h * 60 + m
                                        prefs.scheduleStartMinutes = startMinutes
                                    },
                                    startMinutes / 60,
                                    startMinutes % 60,
                                    false
                                ).show()
                            }
                        ) {
                            Text("From: ${ScheduleEvaluator.formatMinutes(startMinutes)}")
                        }
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (!isPro) {
                                    onRequestPro()
                                    return@OutlinedButton
                                }
                                TimePickerDialog(
                                    context,
                                    { _, h, m ->
                                        endMinutes = h * 60 + m
                                        prefs.scheduleEndMinutes = endMinutes
                                    },
                                    endMinutes / 60,
                                    endMinutes % 60,
                                    false
                                ).show()
                            }
                        ) {
                            Text("To: ${ScheduleEvaluator.formatMinutes(endMinutes)}")
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (ScheduleEvaluator.isScheduleCurrentlyActive(prefs))
                            "Schedule is CURRENTLY ACTIVE (${prefs.getScheduledPackages().size} apps protected)"
                        else
                            "Schedule standby • Mark apps with the Clock icon on the Apps tab",
                        fontSize = 12.sp,
                        color = Color(0xFFA78BFA)
                    )
                }
            }
        }

        // Card 3: Trusted Wi-Fi Zones (Pro)
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Trusted Wi-Fi Zones", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        if (!isPro) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("PRO", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFBBF24))
                        }
                    }
                    Text(
                        "Automatically pause App Lock when connected to your Home or Office Wi-Fi.",
                        fontSize = 13.sp,
                        color = Color(0xFF94A3B8)
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    if (!ZoneEvaluator.hasLocationPermission(context)) {
                        OutlinedButton(onClick = {
                            if (!isPro) onRequestPro()
                            else locationLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                        }) {
                            Text("Grant Location Permission to Detect Wi-Fi Name")
                        }
                    } else if (currentSsid != null) {
                        Button(onClick = {
                            if (!isPro) onRequestPro()
                            else {
                                prefs.addTrustedWifi(currentSsid)
                                trustedWifis = prefs.getTrustedWifiSsids()
                            }
                        }) {
                            Text("+ Trust Current Wi-Fi ($currentSsid)")
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = manualSsid,
                            onValueChange = { manualSsid = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Or enter Wi-Fi SSID...") },
                            singleLine = true
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(onClick = {
                            if (!isPro) {
                                onRequestPro()
                            } else {
                                prefs.addTrustedWifi(manualSsid)
                                trustedWifis = prefs.getTrustedWifiSsids()
                                manualSsid = ""
                            }
                        }) {
                            Text("Add")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    trustedWifis.forEach { ssid ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("• $ssid", fontWeight = FontWeight.Medium)
                            IconButton(onClick = {
                                prefs.removeTrustedWifi(ssid)
                                trustedWifis = prefs.getTrustedWifiSsids()
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SecurityVaultTab(
    prefs: LockPrefs,
    isPro: Boolean,
    onRequestPro: () -> Unit
) {
    val context = LocalContext.current
    var selfieEnabled by remember { mutableStateOf(prefs.isIntruderSelfieEnabled) }
    var hasCamPerm by remember { mutableStateOf(IntruderVault.hasCameraPermission(context)) }
    val allRecords = remember(selfieEnabled, isPro) { IntruderVault.listRecords(context) }
    var visibleRecords by remember(allRecords, isPro) {
        mutableStateOf(if (isPro) allRecords else allRecords.take(3))
    }

    var usePattern by remember { mutableStateOf(prefs.isPatternLockEnabled) }
    var invisiblePath by remember { mutableStateOf(prefs.isInvisiblePatternEnabled) }
    var showPatternSetup by remember { mutableStateOf(false) }

    var antiTamperEnabled by remember { mutableStateOf(prefs.isAntiTamperEnabled) }
    var shieldEnabled by remember { mutableStateOf(prefs.isNotificationShieldEnabled) }
    var hasNotifAccess by remember { mutableStateOf(NotificationShieldService.isNotificationAccessEnabled(context)) }
    var calcDisguised by remember { mutableStateOf(prefs.isCalculatorDisguised) }

    var hasDecoy by remember { mutableStateOf(prefs.hasDecoyPin()) }
    var decoyInput by remember { mutableStateOf("") }
    var decoyMsg by remember { mutableStateOf<String?>(null) }

    var hasRecovery by remember { mutableStateOf(prefs.hasRecoveryQuestion()) }
    var questionInput by remember { mutableStateOf(prefs.getRecoveryQuestion().ifBlank { "What is your favorite teacher's name?" }) }
    var answerInput by remember { mutableStateOf("") }
    var recoveryMsg by remember { mutableStateOf<String?>(null) }

    if (showPatternSetup) {
        var firstPattern by remember { mutableStateOf<String?>(null) }
        var setupError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showPatternSetup = false },
            title = {
                Text(if (firstPattern == null) "Draw New 3×3 Pattern" else "Redraw Pattern to Confirm")
            },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (firstPattern == null) "Connect at least 4 dots" else "Draw the same pattern again",
                        fontSize = 13.sp,
                        color = Color(0xFF94A3B8)
                    )
                    if (setupError != null) {
                        Text(setupError!!, color = Color(0xFFF87171), fontSize = 12.sp)
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    PatternGridCanvas(
                        modifier = Modifier.size(230.dp),
                        invisiblePath = false,
                        isError = setupError != null,
                        onPatternFinished = { seq ->
                            if (seq.split("-").size < 4) {
                                setupError = "Connect at least 4 dots"
                            } else if (firstPattern == null) {
                                firstPattern = seq
                                setupError = null
                            } else if (firstPattern == seq) {
                                prefs.setMasterPattern(seq)
                                usePattern = true
                                showPatternSetup = false
                            } else {
                                setupError = "Patterns did not match. Start again."
                                firstPattern = null
                            }
                        }
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showPatternSetup = false }) { Text("Cancel") }
            }
        )
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotifAccess = NotificationShieldService.isNotificationAccessEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val camLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCamPerm = granted
        if (granted) {
            prefs.isIntruderSelfieEnabled = true
            selfieEnabled = true
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Card 1: 3x3 Pattern Lock + Invisible Path Mode
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("3×3 Pattern Lock Mode", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(
                                "Unlock apps with a 3×3 gesture pattern instead of typing a 4-digit PIN.",
                                fontSize = 13.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Switch(
                            checked = usePattern,
                            onCheckedChange = { enable ->
                                if (enable && !prefs.hasMasterPattern()) {
                                    showPatternSetup = true
                                } else {
                                    prefs.isPatternLockEnabled = enable
                                    usePattern = enable
                                }
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = { showPatternSetup = true }) {
                        Text(if (prefs.hasMasterPattern()) "Redraw / Change Pattern" else "Set 3×3 Pattern")
                    }
                    if (usePattern) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Invisible Pattern Path (Anti-Shoulder Surf)", fontSize = 13.sp)
                            Switch(
                                checked = invisiblePath,
                                onCheckedChange = {
                                    invisiblePath = it
                                    prefs.isInvisiblePatternEnabled = it
                                }
                            )
                        }
                    }
                }
            }
        }

        // Card 2: Anti-Tamper Settings & Uninstall Guard
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Anti-Tamper Settings Guard", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text(
                            "Locks Android Settings & Package Installer so nobody can force-stop or uninstall LockZone.",
                            fontSize = 13.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    Switch(
                        checked = antiTamperEnabled,
                        onCheckedChange = { enable ->
                            antiTamperEnabled = enable
                            prefs.isAntiTamperEnabled = enable
                        }
                    )
                }
            }
        }

        // Card 3: Offline Recovery Security Question
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Offline PIN Recovery Question", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        if (hasRecovery) {
                            Text("SET", color = Color(0xFF34D399), fontWeight = FontWeight.Bold)
                        }
                    }
                    Text(
                        "Lets you reset a forgotten Master PIN or Pattern directly from the lock screen.",
                        fontSize = 13.sp,
                        color = Color(0xFF94A3B8)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = questionInput,
                        onValueChange = { questionInput = it; recoveryMsg = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Security Question") },
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = answerInput,
                            onValueChange = { answerInput = it; recoveryMsg = null },
                            modifier = Modifier.weight(1f),
                            label = { Text("Secret Answer") },
                            singleLine = true
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(onClick = {
                            if (questionInput.isBlank() || answerInput.isBlank()) {
                                recoveryMsg = "Enter both question & answer"
                            } else {
                                prefs.setRecoveryQuestion(questionInput, answerInput)
                                hasRecovery = true
                                answerInput = ""
                                recoveryMsg = "Recovery question saved!"
                            }
                        }) {
                            Text("Save")
                        }
                    }
                    if (recoveryMsg != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(recoveryMsg!!, fontSize = 12.sp, color = Color(0xFF38BDF8))
                    }
                }
            }
        }

        // Card 4: Notification Content Shield (Pro)
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Notification Content Shield", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                if (!isPro) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("PRO", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFBBF24))
                                }
                            }
                            Text(
                                "Hides message previews from locked apps so friends cannot peek at incoming chats.",
                                fontSize = 13.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Switch(
                            checked = shieldEnabled && hasNotifAccess && isPro,
                            onCheckedChange = { wantEnable ->
                                if (wantEnable && !isPro) {
                                    onRequestPro()
                                } else if (wantEnable && !hasNotifAccess) {
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                } else {
                                    prefs.isNotificationShieldEnabled = wantEnable
                                    shieldEnabled = wantEnable
                                }
                            }
                        )
                    }
                    if (!hasNotifAccess) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(onClick = {
                            if (!isPro) onRequestPro()
                            else context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }) {
                            Text("Grant Notification Access")
                        }
                    }
                }
            }
        }

        // Card 5: Calculator Disguise Icon (Pro)
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Disguise App as Calculator", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            if (!isPro) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("PRO", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFBBF24))
                            }
                        }
                        Text(
                            "Changes LockZone's icon and name in your app drawer to 'Calculator'.",
                            fontSize = 13.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    Switch(
                        checked = calcDisguised,
                        onCheckedChange = { enable ->
                            if (enable && !isPro) {
                                onRequestPro()
                            } else {
                                calcDisguised = enable
                                prefs.isCalculatorDisguised = enable
                                applyCalculatorDisguise(context, enable)
                            }
                        }
                    )
                }
            }
        }

        // Card 6: Decoy / Kid-Safe Profile (Pro)
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Decoy / Kid-Safe PIN", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                if (!isPro) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("PRO", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFBBF24))
                                }
                            }
                            Text(
                                "Entering this secondary PIN opens a restricted Kid-Safe launcher with only Starred apps.",
                                fontSize = 13.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        if (hasDecoy) {
                            Text("ACTIVE", color = Color(0xFF34D399), fontWeight = FontWeight.Bold)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = decoyInput,
                            onValueChange = { decoyInput = it.filter { c -> c.isDigit() }.take(4); decoyMsg = null },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text(if (hasDecoy) "New 4-digit Decoy PIN" else "Set 4-digit Decoy PIN") },
                            singleLine = true
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(onClick = {
                            if (!isPro) {
                                onRequestPro()
                                return@Button
                            }
                            when {
                                decoyInput.length != 4 -> decoyMsg = "Enter 4 digits"
                                prefs.verifyMasterPin(decoyInput) -> decoyMsg = "Must differ from Master PIN"
                                else -> {
                                    prefs.setDecoyPin(decoyInput)
                                    hasDecoy = true
                                    decoyInput = ""
                                    decoyMsg = "Decoy PIN saved!"
                                }
                            }
                        }) {
                            Text("Save")
                        }
                    }

                    if (decoyMsg != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(decoyMsg!!, fontSize = 12.sp, color = Color(0xFF38BDF8))
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            if (!isPro) onRequestPro()
                            else context.startActivity(Intent(context, SafeSpaceActivity::class.java))
                        }) {
                            Text("Launch Kid-Safe Space Now")
                        }
                        if (hasDecoy) {
                            TextButton(onClick = {
                                prefs.clearDecoyPin()
                                hasDecoy = false
                                decoyMsg = "Decoy PIN removed"
                            }) {
                                Text("Disable", color = Color(0xFFF87171))
                            }
                        }
                    }
                }
            }
        }

        // Card 7: Intruder Selfie
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Intruder Selfie", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(
                                "Silently snaps a front-camera photo after 3 wrong PIN/Pattern attempts.",
                                fontSize = 13.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Switch(
                            checked = selfieEnabled && hasCamPerm,
                            onCheckedChange = { wantEnable ->
                                if (wantEnable && !hasCamPerm) {
                                    camLauncher.launch(Manifest.permission.CAMERA)
                                } else {
                                    prefs.isIntruderSelfieEnabled = wantEnable
                                    selfieEnabled = wantEnable
                                }
                            }
                        )
                    }
                    if (!hasCamPerm) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(onClick = {
                            camLauncher.launch(Manifest.permission.CAMERA)
                        }) {
                            Text("Grant Camera Permission")
                        }
                    }
                }
            }
        }

        // Card 8: Intruder Logs
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isPro) "Intruder Logs (${visibleRecords.size})" else "Intruder Logs (${visibleRecords.size}/${allRecords.size})",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                if (visibleRecords.isNotEmpty()) {
                    TextButton(onClick = {
                        IntruderVault.clearAll(context)
                        visibleRecords = emptyList()
                    }) {
                        Text("Clear All", color = Color(0xFFF87171))
                    }
                }
            }
        }

        if (visibleRecords.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "No intruder attempts recorded yet.",
                        modifier = Modifier.padding(16.dp),
                        color = Color(0xFF94A3B8)
                    )
                }
            }
        } else {
            items(visibleRecords, key = { it.file.absolutePath }) { rec ->
                val bitmap = remember(rec.file.absolutePath) {
                    BitmapFactory.decodeFile(rec.file.absolutePath)?.asImageBitmap()
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = "Intruder photo",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rec.appName, fontWeight = FontWeight.Bold)
                            Text(rec.timestampText, fontSize = 12.sp, color = Color(0xFF94A3B8))
                        }
                        IconButton(onClick = {
                            IntruderVault.deleteRecord(rec)
                            val updated = IntruderVault.listRecords(context)
                            visibleRecords = if (isPro) updated else updated.take(3)
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete log")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ProtectionHealthTab(prefs: LockPrefs, onRefresh: () -> Unit) {
    val context = LocalContext.current
    val hasUsage = ZoneEvaluator.hasUsageStatsPermission(context)
    val hasOverlay = ZoneEvaluator.hasOverlayPermission(context)
    val hasBattery = ZoneEvaluator.isIgnoringBatteryOptimizations(context)
    var relockChoice by remember { mutableLongStateOf(prefs.relockTimeoutMs) }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { onRefresh() }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Battery-Kill Guardian & Permissions", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(
                "Complete these steps so Android never stops LockZone in the background.",
                fontSize = 13.sp,
                color = Color(0xFF94A3B8)
            )
        }

        item {
            PermissionRow(
                title = "1. Usage Access (Detect Opened Apps)",
                granted = hasUsage,
                onFix = {
                    context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }
            )
        }

        item {
            PermissionRow(
                title = "2. Display Over Other Apps (Show Lock Screen)",
                granted = hasOverlay,
                onFix = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            )
        }

        item {
            PermissionRow(
                title = "3. Unrestricted Battery (Prevent OS Kill)",
                granted = hasBattery,
                onFix = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            item {
                PermissionRow(
                    title = "4. Foreground Service Notification",
                    granted = true,
                    onFix = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                )
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Vivo / Xiaomi / Oppo Extra Protection", fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "On Vivo Funtouch OS, tap 'Allow background usage' text and choose Unrestricted, then enable High Background Power & Autostart.",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(onClick = { openOemBatterySettings(context) }) {
                        Text("Open OEM Battery & Autostart Settings")
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Relock Timing Rule", fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    val options = listOf(
                        0L to "Immediately on exit",
                        -1L to "Until screen turns off",
                        300_000L to "5 minutes grace period"
                    )
                    options.forEach { (ms, label) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            RadioButton(
                                selected = relockChoice == ms,
                                onClick = {
                                    relockChoice = ms
                                    prefs.relockTimeoutMs = ms
                                }
                            )
                            Text(label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PermissionRow(title: String, granted: Boolean, onFix: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
            if (granted) {
                Text("ACTIVE", color = Color(0xFF4ADE80), fontWeight = FontWeight.Bold)
            } else {
                Button(onClick = onFix) { Text("Enable") }
            }
        }
    }
}

fun applyCalculatorDisguise(context: Context, enableDisguise: Boolean) {
    val pm = context.packageManager
    val defaultComp = ComponentName(context, MainActivity::class.java)
    val aliasComp = ComponentName(context, "com.maheshgkraj.lockzone.CalculatorAlias")

    if (enableDisguise) {
        pm.setComponentEnabledSetting(
            aliasComp,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
        pm.setComponentEnabledSetting(
            defaultComp,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
    } else {
        pm.setComponentEnabledSetting(
            defaultComp,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
        pm.setComponentEnabledSetting(
            aliasComp,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
    }
}

fun openOemBatterySettings(context: Context) {
    val candidates = listOf(
        Intent().setComponent(
            ComponentName(
                "com.vivo.abe",
                "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"
            )
        ),
        Intent().setComponent(
            ComponentName(
                "com.iqoo.powersaving",
                "com.iqoo.powersaving.PowerSavingManagerActivity"
            )
        ),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    )
    for (intent in candidates) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        } catch (_: Exception) {
        }
    }
}