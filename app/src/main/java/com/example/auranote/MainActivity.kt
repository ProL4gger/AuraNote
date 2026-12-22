package com.example.auranote

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.auranote.p2p.P2pConnectionState
import com.example.auranote.p2p.P2pSyncService
import com.example.auranote.p2p.WifiDirectManager
import com.example.auranote.p2p.NoteSyncCoordinator
import com.example.auranote.ui.editor.EditorScreen
import com.example.auranote.ui.notes.NotesListScreen
import com.example.auranote.ui.peers.PeersSheetState
import com.example.auranote.ui.theme.AuraNoteTheme
import com.example.auranote.ui.theme.ThemeMode
import com.example.auranote.ui.theme.resolveDarkTheme

class MainActivity : ComponentActivity() {

    private lateinit var wifiDirectManager: WifiDirectManager
    private var permissionGrantedState = mutableStateOf(false)
    private var askedPermissionBefore = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        wifiDirectManager = WifiDirectManager.getInstance(applicationContext)
        NoteSyncCoordinator.getInstance(applicationContext)
        permissionGrantedState.value = wifiDirectManager.hasPermission()

        val prefs = getSharedPreferences("auranote_prefs", Context.MODE_PRIVATE)
        askedPermissionBefore = prefs.getBoolean("asked_nearby_wifi", false)

        val savedTheme = runCatching {
            ThemeMode.valueOf(prefs.getString("theme_mode", ThemeMode.SYSTEM.name)!!)
        }.getOrDefault(ThemeMode.SYSTEM)

        setContent {
            var themeMode by rememberSaveable { mutableStateOf(savedTheme) }
            var selectedNoteId by rememberSaveable { mutableStateOf<String?>(null) }
            var hasPermission by permissionGrantedState
            val sessionState by wifiDirectManager.sessionState.collectAsState()
            val isDark = themeMode.resolveDarkTheme()

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { granted ->
                askedPermissionBefore = true
                prefs.edit().putBoolean("asked_nearby_wifi", true).apply()
                hasPermission = granted
                if (granted) {
                    wifiDirectManager.refreshAfterPermissionGranted()
                }
            }
            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) {
                prefs.edit().putBoolean("asked_notifications", true).apply()
            }

            LaunchedEffect(sessionState.connectionState) {
                if (sessionState.connectionState is P2pConnectionState.Connected) {
                    val hasNotifPermission = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                    val askedNotif = prefs.getBoolean("asked_notifications", false)
                    if (!hasNotifPermission && !askedNotif) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    P2pSyncService.start(this@MainActivity)
                }
            }

            LaunchedEffect(isDark) {
                val barStyle = if (isDark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }

            val cycleTheme: () -> Unit = {
                val modes = ThemeMode.entries
                val next = modes[(themeMode.ordinal + 1) % modes.size]
                themeMode = next
                prefs.edit().putString("theme_mode", next.name).apply()
            }

            val permanentlyDenied = !hasPermission &&
                    askedPermissionBefore &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(
                        this,
                        Manifest.permission.NEARBY_WIFI_DEVICES
                    )

            val peersSheetState = remember(hasPermission, permanentlyDenied, sessionState) {
                PeersSheetState(
                    hasPermission = hasPermission,
                    permissionPermanentlyDenied = permanentlyDenied,
                    session = sessionState,
                    onRequestPermission = {
                        permissionLauncher.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
                    },
                    onOpenAppSettings = {
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", packageName, null)
                            )
                        )
                    },
                    onStartDiscovery = { wifiDirectManager.startDiscovery() },
                    onStopDiscovery = { wifiDirectManager.stopDiscovery() },
                    onCreateGroup = { wifiDirectManager.createGroup() },
                    onConnectPeer = { address -> wifiDirectManager.connectToPeer(address) },
                    onDisconnect = { wifiDirectManager.disconnect() }
                )
            }

            AuraNoteTheme(themeMode = themeMode) {
                val activeId = selectedNoteId
                if (activeId == null) {
                    NotesListScreen(
                        themeMode = themeMode,
                        peersSheetState = peersSheetState,
                        onCycleThemeMode = cycleTheme,
                        onOpenNote = { id -> selectedNoteId = id }
                    )
                } else {
                    EditorScreen(
                        noteId = activeId,
                        themeMode = themeMode,
                        peersSheetState = peersSheetState,
                        onCycleThemeMode = cycleTheme,
                        onNavigateBack = { selectedNoteId = null }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        wifiDirectManager.startListening()
    }

    override fun onResume() {
        super.onResume()
        val granted = wifiDirectManager.hasPermission()
        if (granted && !permissionGrantedState.value) {
            permissionGrantedState.value = true
            wifiDirectManager.refreshAfterPermissionGranted()
        } else {
            permissionGrantedState.value = granted
        }
    }

    override fun onStop() {
        wifiDirectManager.stopListening()
        super.onStop()
    }
}