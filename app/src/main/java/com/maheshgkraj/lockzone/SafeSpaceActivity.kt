package com.maheshgkraj.lockzone

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SafeAppItem(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?
)

class SafeSpaceActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = LockPrefs(this)
        prefs.isSafeSpaceActive = true
        prefs.isProtectionEnabled = true
        ContextCompat.startForegroundService(this, Intent(this, LockMonitorService::class.java))

        // Block Back button so child/guest cannot exit Safe Space without Master PIN
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Intentionally blocked
            }
        })

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SafeSpaceScreen(
                    prefs = prefs,
                    onRequestExit = {
                        val exitIntent = Intent(this, LockOverlayActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            putExtra(LockOverlayActivity.EXTRA_EXIT_SAFE_SPACE, true)
                        }
                        startActivity(exitIntent)
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val prefs = LockPrefs(this)
        if (!prefs.isSafeSpaceActive) {
            finish()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafeSpaceScreen(
    prefs: LockPrefs,
    onRequestExit: () -> Unit
) {
    val context = LocalContext.current
    var safeApps by remember { mutableStateOf<List<SafeAppItem>>(emptyList()) }

    LaunchedEffect(Unit) {
        safeApps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val allowed = prefs.getSafeSpacePackages()
            allowed.mapNotNull { pkg ->
                try {
                    val info = pm.getApplicationInfo(pkg, 0)
                    val label = pm.getApplicationLabel(info).toString()
                    val bmp = drawableToBitmap(pm.getApplicationIcon(info))?.asImageBitmap()
                    SafeAppItem(pkg, label, bmp)
                } catch (_: Exception) {
                    null
                }
            }.sortedBy { it.label.lowercase() }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.ChildCare,
                            contentDescription = null,
                            tint = Color(0xFF34D399)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Kid & Guest Safe Space", fontWeight = FontWeight.Bold)
                    }
                },
                actions = {
                    TextButton(onClick = onRequestExit) {
                        Icon(
                            Icons.Default.ExitToApp,
                            contentDescription = null,
                            tint = Color(0xFFF87171)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Exit", color = Color(0xFFF87171))
                    }
                }
            )
        }
    ) { padding ->
        if (safeApps.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No safe apps selected yet.\nTap Exit (Master PIN required) and mark apps with the Star icon on the Apps tab.",
                    textAlign = TextAlign.Center,
                    color = Color(0xFF94A3B8)
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(safeApps, key = { it.packageName }) { app ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                val launch = context.packageManager.getLaunchIntentForPackage(app.packageName)
                                if (launch != null) {
                                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    context.startActivity(launch)
                                }
                            }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (app.icon != null) {
                                Image(
                                    bitmap = app.icon,
                                    contentDescription = app.label,
                                    modifier = Modifier.size(52.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = app.label,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun drawableToBitmap(drawable: Drawable): Bitmap? {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        return drawable.bitmap
    }
    val w = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 96
    val h = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 96
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bitmap
}