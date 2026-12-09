package com.maheshgkraj.lockzone

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

class LockOverlayActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TARGET_PKG = "target_pkg"
        const val EXTRA_DISABLE_GUEST_MODE = "disable_guest_mode"
        const val EXTRA_EXIT_SAFE_SPACE = "exit_safe_space"
        const val EXTRA_MINDFUL_PAUSE = "mindful_pause"
        const val EXTRA_PIN_REQUIRED = "pin_required"
    }

    private lateinit var prefs: LockPrefs
    private var targetPkg: String = ""
    private var disablingGuestMode: Boolean = false
    private var exitingSafeSpace: Boolean = false
    private var mindfulPause: Boolean = false
    private var pinRequired: Boolean = true
    private var failedAttempts: Int = 0
    private val unlockSuccessState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        prefs = LockPrefs(this)
        targetPkg = intent.getStringExtra(EXTRA_TARGET_PKG) ?: ""
        disablingGuestMode = intent.getBooleanExtra(EXTRA_DISABLE_GUEST_MODE, false)
        exitingSafeSpace = intent.getBooleanExtra(EXTRA_EXIT_SAFE_SPACE, false)
        mindfulPause = intent.getBooleanExtra(EXTRA_MINDFUL_PAUSE, false)
        pinRequired = intent.getBooleanExtra(EXTRA_PIN_REQUIRED, true)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (exitingSafeSpace) {
                    finish()
                    return
                }
                goHome()
            }
        })

        val targetAppLabel = resolveAppLabel(targetPkg)
        val displayTitle = when {
            exitingSafeSpace -> "Exit Kid & Guest Safe Space"
            disablingGuestMode -> "Exit Guest Hand-Over Mode"
            else -> targetAppLabel
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var pauseCompleted by remember { mutableStateOf(!mindfulPause) }
                var showRecoveryDialog by remember { mutableStateOf(false) }
                var forcePinFallback by remember { mutableStateOf(false) }
                val isUnlocked by unlockSuccessState
                val usePattern = prefs.isPatternLockEnabled && !forcePinFallback

                if (showRecoveryDialog) {
                    PinRecoveryDialog(
                        prefs = prefs,
                        onDismiss = { showRecoveryDialog = false },
                        onResetSuccess = {
                            showRecoveryDialog = false
                            triggerAnimatedUnlock()
                        }
                    )
                }

                if (!pauseCompleted) {
                    MindfulPauseScreen(
                        appTitle = displayTitle,
                        onContinue = {
                            if (!pinRequired) {
                                triggerAnimatedUnlock()
                            } else {
                                pauseCompleted = true
                                if (prefs.isBiometricEnabled && canUseBiometric()) {
                                    launchBiometricPrompt()
                                }
                            }
                        },
                        onGoBack = { goHome() }
                    )
                } else if (usePattern) {
                    LockPatternScreen(
                        appTitle = displayTitle,
                        subtitle = when {
                            isUnlocked -> "Identity Verified • Unlocking..."
                            prefs.isInvisiblePatternEnabled -> "Draw Invisible Pattern or Use Fingerprint"
                            else -> "Draw Pattern or Use Fingerprint"
                        },
                        invisiblePath = prefs.isInvisiblePatternEnabled,
                        showFingerprint = prefs.isBiometricEnabled && canUseBiometric(),
                        showForgot = prefs.hasRecoveryQuestion() && !isUnlocked,
                        isUnlocked = isUnlocked,
                        onForgotClick = { showRecoveryDialog = true },
                        onSwitchToPin = { forcePinFallback = true },
                        onTriggerFingerprint = { launchBiometricPrompt() },
                        onPatternCompleted = { seq ->
                            if (prefs.verifyMasterPattern(seq)) {
                                failedAttempts = 0
                                triggerAnimatedUnlock()
                                true
                            } else {
                                failedAttempts++
                                if (failedAttempts == 3 && prefs.isIntruderSelfieEnabled) {
                                    IntruderVault.captureSilentSelfie(
                                        context = this,
                                        lifecycleOwner = this,
                                        targetAppName = displayTitle
                                    )
                                }
                                false
                            }
                        }
                    )
                } else {
                    LockPinScreen(
                        appTitle = displayTitle,
                        subtitle = when {
                            isUnlocked -> "Identity Verified • Unlocking..."
                            exitingSafeSpace -> "Master PIN or Fingerprint Required"
                            prefs.isGuestModeActive && !disablingGuestMode -> "Guest Mode Active • Protected App"
                            else -> "Enter PIN or Use Fingerprint"
                        },
                        showFingerprint = prefs.isBiometricEnabled && canUseBiometric(),
                        showForgotPin = prefs.hasRecoveryQuestion() && !isUnlocked,
                        isUnlocked = isUnlocked,
                        onForgotPinClick = { showRecoveryDialog = true },
                        onPinSubmitted = { pin ->
                            when {
                                prefs.verifyMasterPin(pin) -> {
                                    failedAttempts = 0
                                    triggerAnimatedUnlock()
                                    true
                                }
                                !exitingSafeSpace && !disablingGuestMode && prefs.verifyDecoyPin(pin) -> {
                                    failedAttempts = 0
                                    onDecoyAuthenticated()
                                    true
                                }
                                else -> {
                                    failedAttempts++
                                    if (failedAttempts == 3 && prefs.isIntruderSelfieEnabled) {
                                        IntruderVault.captureSilentSelfie(
                                            context = this,
                                            lifecycleOwner = this,
                                            targetAppName = displayTitle
                                        )
                                    }
                                    false
                                }
                            }
                        },
                        onTriggerFingerprint = { launchBiometricPrompt() }
                    )
                }
            }
        }

        if (!mindfulPause && prefs.isBiometricEnabled && canUseBiometric()) {
            launchBiometricPrompt()
        }
    }

    override fun onDestroy() {
        LockMonitorService.isOverlayShowing = false
        super.onDestroy()
    }

    private fun goHome() {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(homeIntent)
        finish()
    }

    private fun triggerAnimatedUnlock() {
        if (unlockSuccessState.value) return
        unlockSuccessState.value = true
        lifecycleScope.launch {
            delay(360L)
            onMasterAuthenticated()
        }
    }

    private fun onMasterAuthenticated() {
        when {
            exitingSafeSpace -> {
                prefs.isSafeSpaceActive = false
                ContextCompat.startForegroundService(this, Intent(this, LockMonitorService::class.java))
            }
            disablingGuestMode -> {
                prefs.isGuestModeActive = false
                ContextCompat.startForegroundService(this, Intent(this, LockMonitorService::class.java))
            }
            targetPkg.isNotBlank() -> {
                LockMonitorService.markAppUnlocked(targetPkg)
            }
        }
        finish()
    }

    private fun onDecoyAuthenticated() {
        prefs.isSafeSpaceActive = true
        prefs.isProtectionEnabled = true
        ContextCompat.startForegroundService(this, Intent(this, LockMonitorService::class.java))
        val safeIntent = Intent(this, SafeSpaceActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(safeIntent)
        finish()
    }

    private fun canUseBiometric(): Boolean {
        val bm = BiometricManager.from(this)
        return bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                BiometricManager.BIOMETRIC_SUCCESS
    }

    private fun launchBiometricPrompt() {
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    triggerAnimatedUnlock()
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("LockZone Authentication")
            .setSubtitle("Verify your identity to unlock")
            .setNegativeButtonText("Use PIN / Pattern")
            .build()
        prompt.authenticate(info)
    }

    private fun resolveAppLabel(pkg: String): String {
        if (pkg.isBlank()) return "Protected App"
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }
    }
}

@Composable
fun PatternGridCanvas(
    modifier: Modifier = Modifier,
    invisiblePath: Boolean = false,
    isError: Boolean = false,
    onPatternFinished: (String) -> Unit
) {
    val selectedNodes = remember { mutableStateListOf<Int>() }
    var dragPosition by remember { mutableStateOf<Offset?>(null) }

    val lineColor = when {
        isError -> Color(0xFFF87171)
        invisiblePath -> Color.Transparent
        else -> Color(0xFF38BDF8)
    }

    Canvas(
        modifier = modifier
            .pointerInput(invisiblePath) {
                detectDragGestures(
                    onDragStart = { start ->
                        selectedNodes.clear()
                        dragPosition = start
                        hitTestNode(start, size.width.toFloat(), size.height.toFloat())?.let {
                            selectedNodes.add(it)
                        }
                    },
                    onDrag = { change, _ ->
                        val pos = change.position
                        dragPosition = pos
                        hitTestNode(pos, size.width.toFloat(), size.height.toFloat())?.let { node ->
                            if (!selectedNodes.contains(node)) {
                                selectedNodes.add(node)
                            }
                        }
                    },
                    onDragEnd = {
                        dragPosition = null
                        if (selectedNodes.isNotEmpty()) {
                            val seq = selectedNodes.joinToString("-")
                            onPatternFinished(seq)
                            selectedNodes.clear()
                        }
                    },
                    onDragCancel = {
                        dragPosition = null
                        selectedNodes.clear()
                    }
                )
            }
    ) {
        val centers = Array(9) { idx ->
            val col = idx % 3
            val row = idx / 3
            val stepX = size.width / 3f
            val stepY = size.height / 3f
            Offset(stepX * (col + 0.5f), stepY * (row + 0.5f))
        }

        // Connecting segments
        if (selectedNodes.size >= 2) {
            for (i in 0 until selectedNodes.size - 1) {
                drawLine(
                    color = lineColor,
                    start = centers[selectedNodes[i]],
                    end = centers[selectedNodes[i + 1]],
                    strokeWidth = 6.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        // Active finger trailing line
        val currentDrag = dragPosition
        if (currentDrag != null && selectedNodes.isNotEmpty()) {
            drawLine(
                color = lineColor.copy(alpha = if (invisiblePath) 0f else 0.65f),
                start = centers[selectedNodes.last()],
                end = currentDrag,
                strokeWidth = 5.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        // 9 Nodes
        for (i in 0 until 9) {
            val isSelected = selectedNodes.contains(i) && !invisiblePath
            val nodeColor = when {
                isError && selectedNodes.contains(i) -> Color(0xFFF87171)
                isSelected -> Color(0xFF38BDF8)
                else -> Color(0xFF64748B)
            }
            if (isSelected) {
                drawCircle(
                    color = nodeColor.copy(alpha = 0.22f),
                    radius = 24.dp.toPx(),
                    center = centers[i]
                )
            }
            drawCircle(
                color = nodeColor,
                radius = 9.dp.toPx(),
                center = centers[i]
            )
        }
    }
}

private fun hitTestNode(point: Offset, width: Float, height: Float): Int? {
    val stepX = width / 3f
    val stepY = height / 3f
    val hitRadius = minOf(stepX, stepY) * 0.34f
    for (i in 0 until 9) {
        val col = i % 3
        val row = i / 3
        val cx = stepX * (col + 0.5f)
        val cy = stepY * (row + 0.5f)
        if (hypot(point.x - cx, point.y - cy) <= hitRadius) return i
    }
    return null
}

@Composable
fun LockPatternScreen(
    appTitle: String,
    subtitle: String,
    invisiblePath: Boolean,
    showFingerprint: Boolean,
    showForgot: Boolean,
    isUnlocked: Boolean,
    onForgotClick: () -> Unit,
    onSwitchToPin: () -> Unit,
    onTriggerFingerprint: () -> Unit,
    onPatternCompleted: (String) -> Boolean
) {
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0F172A)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(modifier = Modifier.height(10.dp))

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedBiometricScanner(
                    isUnlocked = isUnlocked,
                    showFingerprint = showFingerprint,
                    onClick = onTriggerFingerprint
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(appTitle, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    fontSize = 14.sp,
                    color = if (isUnlocked) Color(0xFF34D399) else Color(0xFF94A3B8)
                )
                if (errorMsg != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(errorMsg!!, color = Color(0xFFF87171), fontSize = 13.sp)
                }
            }

            PatternGridCanvas(
                modifier = Modifier.size(280.dp),
                invisiblePath = invisiblePath,
                isError = errorMsg != null,
                onPatternFinished = { seq ->
                    if (seq.split("-").size < 4) {
                        errorMsg = "Connect at least 4 dots"
                    } else if (!onPatternCompleted(seq)) {
                        errorMsg = "Incorrect pattern. Try again."
                    } else {
                        errorMsg = null
                    }
                }
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onSwitchToPin) {
                    Text("Use PIN / Decoy PIN", color = Color(0xFF38BDF8), fontSize = 13.sp)
                }
                if (showForgot) {
                    TextButton(onClick = onForgotClick) {
                        Text("Forgot?", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun PinRecoveryDialog(
    prefs: LockPrefs,
    onDismiss: () -> Unit,
    onResetSuccess: () -> Unit
) {
    var answer by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reset Master Lock") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Security Question: ${prefs.getRecoveryQuestion()}",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
                OutlinedTextField(
                    value = answer,
                    onValueChange = { answer = it; err = null },
                    label = { Text("Your Answer") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = newPin,
                    onValueChange = { newPin = it.filter { c -> c.isDigit() }.take(4); err = null },
                    label = { Text("New 4-Digit Master PIN") },
                    singleLine = true
                )
                if (err != null) {
                    Text(err!!, color = Color(0xFFF87171), fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                when {
                    !prefs.verifyRecoveryAnswer(answer) -> err = "Incorrect security answer"
                    newPin.length != 4 -> err = "Enter a 4-digit PIN"
                    else -> {
                        prefs.setMasterPin(newPin)
                        prefs.isPatternLockEnabled = false
                        onResetSuccess()
                    }
                }
            }) {
                Text("Reset & Unlock")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun AnimatedBiometricScanner(
    isUnlocked: Boolean,
    showFingerprint: Boolean,
    onClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "scanner")
    val pulseProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )
    val scanLineRatio by infiniteTransition.animateFloat(
        initialValue = 0.15f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scanLine"
    )

    val unlockScale by animateFloatAsState(
        targetValue = if (isUnlocked) 1.22f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "unlockScale"
    )
    val accentColor by animateColorAsState(
        targetValue = if (isUnlocked) Color(0xFF34D399) else Color(0xFF38BDF8),
        animationSpec = tween(250),
        label = "accentColor"
    )

    Box(
        modifier = Modifier
            .size(116.dp)
            .scale(unlockScale)
            .clickable(enabled = showFingerprint && !isUnlocked) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.30f
            val maxRadius = size.minDimension * 0.49f

            val r1 = baseRadius + (maxRadius - baseRadius) * pulseProgress
            drawCircle(
                color = accentColor.copy(alpha = (1f - pulseProgress) * 0.55f),
                radius = r1,
                center = center,
                style = Stroke(width = 2.5.dp.toPx())
            )

            val p2 = (pulseProgress + 0.5f) % 1f
            val r2 = baseRadius + (maxRadius - baseRadius) * p2
            drawCircle(
                color = accentColor.copy(alpha = (1f - p2) * 0.40f),
                radius = r2,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = 0.28f),
                        Color(0xFF1E293B)
                    ),
                    center = center,
                    radius = baseRadius
                ),
                radius = baseRadius,
                center = center
            )

            if (showFingerprint && !isUnlocked) {
                val beamY = center.y - baseRadius * 0.65f + (baseRadius * 1.3f * scanLineRatio)
                drawLine(
                    color = accentColor.copy(alpha = 0.85f),
                    start = Offset(center.x - baseRadius * 0.55f, beamY),
                    end = Offset(center.x + baseRadius * 0.55f, beamY),
                    strokeWidth = 2.dp.toPx()
                )
            }
        }

        Icon(
            imageVector = when {
                isUnlocked -> Icons.Default.CheckCircle
                showFingerprint -> Icons.Default.Fingerprint
                else -> Icons.Default.Lock
            },
            contentDescription = "Biometric Scanner",
            tint = accentColor,
            modifier = Modifier.size(38.dp)
        )
    }
}

@Composable
fun MindfulPauseScreen(
    appTitle: String,
    onContinue: () -> Unit,
    onGoBack: () -> Unit
) {
    var secondsLeft by remember { mutableIntStateOf(10) }

    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1000L)
            secondsLeft--
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF0B132B)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1C2541)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.SelfImprovement,
                    contentDescription = null,
                    tint = Color(0xFF5BC0BE),
                    modifier = Modifier.size(44.dp)
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Take a Mindful Breath",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Take a deep breath before opening $appTitle. Is this intentional right now?",
                fontSize = 15.sp,
                color = Color(0xFF94A3B8),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(32.dp))
            Text(
                text = if (secondsLeft > 0) "${secondsLeft}s" else "Ready",
                fontSize = 40.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFF5BC0BE)
            )
            Spacer(modifier = Modifier.height(36.dp))
            Button(
                onClick = onGoBack,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Close & Stay Focused")
            }
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = onContinue,
                enabled = secondsLeft == 0,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (secondsLeft > 0) "Wait ${secondsLeft}s to Continue" else "Continue to $appTitle")
            }
        }
    }
}

@Composable
fun LockPinScreen(
    appTitle: String,
    subtitle: String,
    showFingerprint: Boolean,
    showForgotPin: Boolean,
    isUnlocked: Boolean,
    onForgotPinClick: () -> Unit,
    onPinSubmitted: (String) -> Boolean,
    onTriggerFingerprint: () -> Unit
) {
    var enteredPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF0F172A)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(modifier = Modifier.height(12.dp))

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedBiometricScanner(
                    isUnlocked = isUnlocked,
                    showFingerprint = showFingerprint,
                    onClick = onTriggerFingerprint
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = appTitle,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    fontSize = 14.sp,
                    color = if (isUnlocked) Color(0xFF34D399) else Color(0xFF94A3B8)
                )

                Spacer(modifier = Modifier.height(22.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    repeat(4) { idx ->
                        val filled = isUnlocked || idx < enteredPin.length
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isUnlocked -> Color(0xFF34D399)
                                        filled -> Color(0xFF38BDF8)
                                        else -> Color(0xFF334155)
                                    }
                                )
                        )
                    }
                }

                if (errorMsg != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(text = errorMsg!!, color = Color(0xFFF87171), fontSize = 13.sp)
                }

                if (showForgotPin) {
                    TextButton(onClick = onForgotPinClick) {
                        Text("Forgot PIN?", color = Color(0xFF94A3B8), fontSize = 12.sp)
                    }
                }
            }

            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("FP", "0", "DEL")
            )

            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                rows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        row.forEach { key ->
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (key == "FP" && !showFingerprint) Color.Transparent
                                        else Color(0xFF1E293B)
                                    )
                                    .clickable(enabled = !isUnlocked && !(key == "FP" && !showFingerprint)) {
                                        when (key) {
                                            "DEL" -> {
                                                if (enteredPin.isNotEmpty()) {
                                                    enteredPin = enteredPin.dropLast(1)
                                                    errorMsg = null
                                                }
                                            }
                                            "FP" -> onTriggerFingerprint()
                                            else -> {
                                                if (enteredPin.length < 4) {
                                                    enteredPin += key
                                                    errorMsg = null
                                                    if (enteredPin.length == 4) {
                                                        val ok = onPinSubmitted(enteredPin)
                                                        if (!ok) {
                                                            errorMsg = "Incorrect PIN. Try again."
                                                            enteredPin = ""
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                when (key) {
                                    "DEL" -> Icon(
                                        Icons.AutoMirrored.Filled.Backspace,
                                        contentDescription = "Delete",
                                        tint = Color.White
                                    )
                                    "FP" -> if (showFingerprint) {
                                        Icon(
                                            Icons.Default.Fingerprint,
                                            contentDescription = "Fingerprint",
                                            tint = Color(0xFF38BDF8),
                                            modifier = Modifier.size(32.dp)
                                        )
                                    }
                                    else -> Text(
                                        text = key,
                                        fontSize = 24.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}