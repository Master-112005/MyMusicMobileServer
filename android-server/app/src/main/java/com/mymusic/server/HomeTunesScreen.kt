package com.mymusic.server

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File

private fun audioPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

private fun granted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun missingPermissions(context: Context): List<String> {
    val missing = mutableListOf<String>()
    if (!granted(context, audioPermission())) missing += audioPermission()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !granted(context, Manifest.permission.POST_NOTIFICATIONS)
    ) {
        missing += Manifest.permission.POST_NOTIFICATIONS
    }
    return missing
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val power = context.getSystemService(PowerManager::class.java) ?: return false
    return power.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestBatteryExemption(context: Context) {
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
    try {
        context.startActivity(direct)
    } catch (_: Exception) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}

@Composable
fun HomeTunesScreen() {
    val context = LocalContext.current
    val snapshot by ServerController.snapshot.collectAsState()

    var refreshTick by remember { mutableIntStateOf(0) }
    val audioGranted = remember(refreshTick) { granted(context, audioPermission()) }
    val notificationsGranted = remember(refreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            granted(context, Manifest.permission.POST_NOTIFICATIONS)
    }
    val batteryIgnored = remember(refreshTick) { isIgnoringBatteryOptimizations(context) }
    var autoStart by remember { mutableStateOf(Prefs.isAutoStartEnabled(context)) }
    var localMessage by remember { mutableStateOf<String?>(null) }
    var showRemoveDialog by remember { mutableStateOf(false) }

    val permissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshTick++
    }

    // Ask once on first launch; afterwards the permission card has a button.
    LaunchedEffect(Unit) {
        val missing = missingPermissions(context)
        if (missing.isNotEmpty()) permissionsLauncher.launch(missing.toTypedArray())
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val path = FolderPaths.documentTreeUriToPath(uri)
            if (path == null) {
                localMessage =
                    "That folder has no real filesystem path. Pick a folder on internal storage or an SD card."
            } else if (!File(path).isDirectory) {
                localMessage = "Folder not found at $path. Pick the folder again and allow music access."
            } else {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                ServerController.setFolder(path)
                localMessage = null
                if (!audioGranted) {
                    permissionsLauncher.launch(arrayOf(audioPermission()))
                }
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = HomeTunesPalette.background,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ScreenHeader()

            val banner = snapshot.error ?: localMessage
            if (banner != null) {
                MessageBanner(banner, isError = snapshot.error != null)
            }

            StatusCard(
                snapshot = snapshot,
                onStart = { ServerController.requestStart() },
                onStop = { ServerController.requestStop() },
            )

            FolderCard(
                snapshot = snapshot,
                onChooseFolder = { folderPicker.launch(null) },
                onRescan = { ServerController.rescan() },
            )

            if (snapshot.running) {
                ConnectionCard(
                    snapshot = snapshot,
                    onRemovePhone = { showRemoveDialog = true },
                )
            } else {
                IdleHintCard(snapshot)
            }

            if (!audioGranted || !notificationsGranted) {
                PermissionCard(
                    audioGranted = audioGranted,
                    notificationsGranted = notificationsGranted,
                    onGrant = {
                        val missing = missingPermissions(context)
                        if (missing.isNotEmpty()) permissionsLauncher.launch(missing.toTypedArray())
                    },
                )
            }

            SettingsCard(
                autoStart = autoStart,
                batteryIgnored = batteryIgnored,
                onAutoStartChange = {
                    autoStart = it
                    Prefs.setAutoStartEnabled(context, it)
                },
                onBatteryExemption = { requestBatteryExemption(context) },
            )

            Text(
                text = "Runs the shared HomeTunes Rust server on this phone. Music is only read locally.",
                color = HomeTunesPalette.textSecondary.copy(alpha = 0.75f),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            )
        }
    }

    if (showRemoveDialog) {
        AlertDialog(
            onDismissRequest = { showRemoveDialog = false },
            containerColor = HomeTunesPalette.card,
            titleContentColor = HomeTunesPalette.textPrimary,
            textContentColor = HomeTunesPalette.textSecondary,
            title = { Text("Remove paired phone?") },
            text = {
                Text("Its key is revoked immediately and any active stream stops. The phone will need the new pairing code to reconnect.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveDialog = false
                        ServerController.removePhone()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = HomeTunesPalette.danger),
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ScreenHeader() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(HomeTunesPalette.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "♪",
                color = HomeTunesPalette.accent,
                fontSize = 25.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Column {
            Text(
                text = "HomeTunes",
                color = HomeTunesPalette.textPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Phone music server for MyMusic",
                color = HomeTunesPalette.textSecondary,
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = HomeTunesPalette.card),
        border = BorderStroke(1.dp, HomeTunesPalette.cardBorder),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
private fun MessageBanner(message: String, isError: Boolean) {
    val background = if (isError) HomeTunesPalette.dangerSoft else HomeTunesPalette.warningSoft
    val foreground = if (isError) HomeTunesPalette.danger else HomeTunesPalette.warning
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = background),
        border = BorderStroke(1.dp, foreground.copy(alpha = 0.35f)),
    ) {
        Text(
            text = message,
            color = foreground,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun StatusCard(
    snapshot: ServerSnapshot,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val dotColor = when {
        snapshot.isError -> HomeTunesPalette.danger
        snapshot.running && snapshot.scanning -> HomeTunesPalette.warning
        snapshot.running -> HomeTunesPalette.accent
        else -> HomeTunesPalette.textSecondary
    }
    SectionCard {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = snapshot.statusTitle(),
                    color = HomeTunesPalette.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = snapshot.statusDetail(),
                    color = HomeTunesPalette.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
        }

        if (snapshot.running || snapshot.paired || snapshot.songCount > 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Metric(
                    label = "Songs",
                    value = snapshot.songCount.toString(),
                    modifier = Modifier.weight(1f),
                )
                Metric(
                    label = "Paired phone",
                    value = snapshot.pairedDevice ?: if (snapshot.paired) "Phone" else "None",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (snapshot.running) {
            OutlinedButton(
                onClick = onStop,
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, HomeTunesPalette.danger.copy(alpha = 0.55f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = HomeTunesPalette.danger,
                ),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Stop server", fontWeight = FontWeight.SemiBold)
            }
        } else {
            Button(
                onClick = onStart,
                enabled = snapshot.folder != null,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HomeTunesPalette.accent,
                    contentColor = Color(0xFF052E22),
                    disabledContainerColor = HomeTunesPalette.cardBorder,
                    disabledContentColor = HomeTunesPalette.textSecondary,
                ),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(
                    if (snapshot.isError) "Try again" else "Start server",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                )
            }
            if (snapshot.folder == null) {
                Text(
                    text = "Choose a music folder to enable Start.",
                    color = HomeTunesPalette.textSecondary,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(HomeTunesPalette.background)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, color = HomeTunesPalette.textSecondary, fontSize = 11.sp)
        Spacer(Modifier.height(3.dp))
        Text(
            text = value,
            color = HomeTunesPalette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FolderCard(
    snapshot: ServerSnapshot,
    onChooseFolder: () -> Unit,
    onRescan: () -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Music folder",
                color = HomeTunesPalette.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (snapshot.scanning) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = HomeTunesPalette.accent,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(6.dp))
                Text("Scanning", color = HomeTunesPalette.accent, fontSize = 12.sp)
            }
        }

        SelectionContainer {
            Text(
                text = snapshot.folder ?: "No folder selected yet.",
                color = if (snapshot.folder != null) HomeTunesPalette.textPrimary else HomeTunesPalette.textSecondary,
                fontFamily = if (snapshot.folder != null) FontFamily.Monospace else FontFamily.Default,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }

        val skipped = if (snapshot.skippedCount > 0) {
            " Skipped ${snapshot.skippedCount} unreadable file(s)."
        } else {
            ""
        }
        Text(
            text = "Reads .mp3 and .m4a files in every subfolder.$skipped",
            color = HomeTunesPalette.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onChooseFolder,
                enabled = !snapshot.running,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Choose folder")
            }
            if (snapshot.running) {
                OutlinedButton(
                    onClick = onRescan,
                    enabled = !snapshot.scanning,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Rescan")
                }
            }
        }
        if (snapshot.running) {
            Text(
                text = "Stop the server to change the music folder.",
                color = HomeTunesPalette.textSecondary,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun IdleHintCard(snapshot: ServerSnapshot) {
    SectionCard {
        Text(
            text = "Ready when you are",
            color = HomeTunesPalette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = if (snapshot.folder == null) {
                "Pick the top folder of your music, then press Start server. Your address, 6-digit pairing code and QR code will appear here."
            } else {
                "Press Start server to show the address, 6-digit pairing code and QR code for the MyMusic app."
            },
            color = HomeTunesPalette.textSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun ConnectionCard(
    snapshot: ServerSnapshot,
    onRemovePhone: () -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Connect your phone",
                color = HomeTunesPalette.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            HostChip(snapshot.hostKind)
        }

        if (snapshot.host == null) {
            Text(
                text = "Waiting for a Wi-Fi or Tailscale address…",
                color = HomeTunesPalette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "Connect to Wi-Fi, or open Tailscale on this phone. The server starts listening automatically as soon as an address appears.",
                color = HomeTunesPalette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        } else {
            Text(
                text = if (snapshot.hostKind == "tailscale") {
                    "Tailscale address · works away from home"
                } else {
                    "Home Wi-Fi address"
                },
                color = HomeTunesPalette.textSecondary,
                fontSize = 12.sp,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                SelectionContainer(Modifier.weight(1f)) {
                    Text(
                        text = snapshot.url.orEmpty(),
                        color = HomeTunesPalette.accent,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                    )
                }
                CopyButton(label = "Copy", text = snapshot.url.orEmpty())
            }
            if (snapshot.hostKind == "tailscale" && snapshot.lanIp != null) {
                Text(
                    text = "Also listening on home Wi-Fi: ${snapshot.lanIp}:${snapshot.port}",
                    color = HomeTunesPalette.textSecondary,
                    fontSize = 11.sp,
                )
            }
        }

        HorizontalDivider(color = HomeTunesPalette.cardBorder)

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = "PAIRING CODE",
                color = HomeTunesPalette.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.4.sp,
            )
            Text(
                text = snapshot.pairingCode.chunked(1).joinToString(" "),
                color = HomeTunesPalette.textPrimary,
                fontFamily = FontFamily.Monospace,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp,
            )
            if (snapshot.lockoutSeconds > 0) {
                Text(
                    text = "Too many wrong codes. Try again in ${snapshot.lockoutSeconds}s.",
                    color = HomeTunesPalette.warning,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (snapshot.qrWidth > 0 && snapshot.qrModules.isNotEmpty()) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White)
                        .padding(10.dp),
                ) {
                    QrCodeView(
                        width = snapshot.qrWidth,
                        modules = snapshot.qrModules,
                        modifier = Modifier.size(220.dp),
                    )
                }
            }
            Text(
                text = "Scan with the MyMusic app, or copy the pairing link.",
                color = HomeTunesPalette.textSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            val clipboard = LocalClipboardManager.current
            var linkCopied by remember(snapshot.pairingUri) { mutableStateOf(false) }
            OutlinedButton(
                onClick = {
                    clipboard.setText(AnnotatedString(snapshot.pairingUri.orEmpty()))
                    linkCopied = true
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(if (linkCopied) "Pairing link copied" else "Copy pairing link")
            }
        }

        if (snapshot.paired) {
            HorizontalDivider(color = HomeTunesPalette.cardBorder)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Paired phone", color = HomeTunesPalette.textSecondary, fontSize = 12.sp)
                    Text(
                        text = snapshot.pairedDevice ?: "Phone",
                        color = HomeTunesPalette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = onRemovePhone,
                    colors = ButtonDefaults.textButtonColors(contentColor = HomeTunesPalette.danger),
                ) {
                    Text("Remove phone")
                }
            }
        }
    }
}

@Composable
private fun HostChip(kind: String) {
    val (label, background, foreground) = when (kind) {
        "tailscale" -> Triple("TAILSCALE", HomeTunesPalette.blueSoft, HomeTunesPalette.blue)
        "wifi" -> Triple("WI-FI", HomeTunesPalette.accentSoft, HomeTunesPalette.accent)
        else -> Triple("NO NETWORK", HomeTunesPalette.warningSoft, HomeTunesPalette.warning)
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            color = foreground,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
        )
    }
}

@Composable
private fun CopyButton(label: String, text: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    TextButton(
        onClick = {
            clipboard.setText(AnnotatedString(text))
            copied = true
        },
    ) {
        Text(if (copied) "Copied" else label, fontSize = 13.sp)
    }
}

@Composable
private fun QrCodeView(width: Int, modules: String, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val quietZone = 2
        val total = width + quietZone * 2
        val cell = size.minDimension / total
        val dark = Color(0xFF0B0F16)
        for (row in 0 until width) {
            for (col in 0 until width) {
                val index = row * width + col
                if (index < modules.length && modules[index] == '1') {
                    drawRect(
                        color = dark,
                        topLeft = Offset((col + quietZone) * cell, (row + quietZone) * cell),
                        size = Size(cell + 0.4f, cell + 0.4f),
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    audioGranted: Boolean,
    notificationsGranted: Boolean,
    onGrant: () -> Unit,
) {
    SectionCard {
        Text(
            text = "Permissions",
            color = HomeTunesPalette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (!audioGranted) {
            Text(
                text = "HomeTunes needs read access to audio files on this phone so the scanner can index the folder you choose. Nothing is uploaded or changed.",
                color = HomeTunesPalette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }
        if (!notificationsGranted) {
            Text(
                text = "Notifications are off, so the foreground server status may be hidden. Allow notifications to see the address and pairing code while the app is in the background.",
                color = HomeTunesPalette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }
        Button(
            onClick = onGrant,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = HomeTunesPalette.accent,
                contentColor = Color(0xFF052E22),
            ),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text("Allow permissions", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SettingsCard(
    autoStart: Boolean,
    batteryIgnored: Boolean,
    onAutoStartChange: (Boolean) -> Unit,
    onBatteryExemption: () -> Unit,
) {
    SectionCard {
        Text(
            text = "Background & startup",
            color = HomeTunesPalette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Start after reboot",
                    color = HomeTunesPalette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Reopen the server with your saved folder and port after the phone restarts.",
                    color = HomeTunesPalette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = autoStart,
                onCheckedChange = onAutoStartChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF052E22),
                    checkedTrackColor = HomeTunesPalette.accent,
                    uncheckedThumbColor = HomeTunesPalette.textSecondary,
                    uncheckedTrackColor = HomeTunesPalette.cardBorder,
                    uncheckedBorderColor = HomeTunesPalette.cardBorder,
                ),
            )
        }

        HorizontalDivider(color = HomeTunesPalette.cardBorder)

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Battery optimisation",
                color = HomeTunesPalette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (batteryIgnored) "Unrestricted" else "Restricted",
                color = if (batteryIgnored) HomeTunesPalette.accent else HomeTunesPalette.warning,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = if (batteryIgnored) {
                "HomeTunes is exempt from battery restrictions, so streaming keeps working with the screen off."
            } else {
                "Recommended: allow HomeTunes to ignore battery optimisation so Android does not cut off the server while the phone sleeps."
            },
            color = HomeTunesPalette.textSecondary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
        if (!batteryIgnored) {
            OutlinedButton(
                onClick = onBatteryExemption,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, HomeTunesPalette.warning.copy(alpha = 0.55f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = HomeTunesPalette.warning),
            ) {
                Text("Allow background running")
            }
        }
    }
}
