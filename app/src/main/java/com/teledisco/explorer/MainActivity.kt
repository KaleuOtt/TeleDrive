package com.teledisco.explorer

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.teledisco.explorer.tg.TdClient
import com.teledisco.explorer.ui.AppLockScreen
import com.teledisco.explorer.ui.BackupScreen
import com.teledisco.explorer.ui.DashboardScreen
import com.teledisco.explorer.ui.DownloadsScreen
import com.teledisco.explorer.ui.DriveDrawerSheet
import com.teledisco.explorer.ui.FilesScreen
import com.teledisco.explorer.ui.GalleryScreen
import com.teledisco.explorer.ui.LoginScreen
import com.teledisco.explorer.ui.MediaViewer
import com.teledisco.explorer.ui.SettingsScreen
import com.teledisco.explorer.ui.TdPalette
import com.teledisco.explorer.ui.TdStateView
import com.teledisco.explorer.ui.TeleDiscoTheme
import com.teledisco.explorer.ui.TrashScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                App.instance.downloads.shareEvents.collect { shareItem(it) }
            }
        }

        handleShare(intent)

        setContent {
            val vm: AppViewModel = viewModel()
            val mode by vm.themeMode.collectAsStateWithLifecycle()
            val userPrefs by vm.userPrefs.collectAsStateWithLifecycle()
            val appLocked by vm.appLocked.collectAsStateWithLifecycle()
            LaunchedEffect(vm) {
                vm.openExternalEvents.collect { (uri, mime) ->
                    openExternal(uri, mime)
                }
            }
            LaunchedEffect(vm) {
                vm.shareMultiEvents.collect { (uris, label) ->
                    shareMultipleUris(uris, label)
                }
            }
            TeleDiscoTheme(mode, userPrefs.accentPreset) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        Root(vm)
                        if (appLocked) {
                            AppLockScreen(vm)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleShare(i: Intent?) {
        if (i == null) return
        val uris: List<Uri> = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM),
            )
            Intent.ACTION_SEND_MULTIPLE ->
                (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)) ?: emptyList()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) {
            App.instance.incoming.value = uris
            setIntent(Intent(this, MainActivity::class.java))
        }
    }

    private fun shareItem(item: DlItem) {
        val uri = item.uri ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeOf(item.node.name)
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Compartilhar ${item.node.name}"))
    }

    private fun shareMultipleUris(uris: List<Uri>, label: String) {
        if (uris.isEmpty()) return
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        runCatching {
            startActivity(Intent.createChooser(intent, label))
        }.onFailure {
            android.widget.Toast.makeText(this, "Nenhum aplicativo disponível para compartilhar.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun openExternal(uri: Uri, mime: String) {
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(view, "Abrir com"))
        }.onFailure {
            android.widget.Toast.makeText(this, "Nenhum aplicativo encontrado para abrir este arquivo.", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun Root(vm: AppViewModel) {
    val auth by vm.auth.collectAsStateWithLifecycle()
    when (val a = auth) {
        is TdClient.Auth.Loading -> TdStateView(
            loading = true,
            title = "Conectando ao Telegram…",
            subtitle = "Preparando a sessão local e o cliente TDLib.",
        )
        is TdClient.Auth.NeedPhone,
        is TdClient.Auth.NeedCode,
        is TdClient.Auth.NeedPassword -> LoginScreen(vm)
        is TdClient.Auth.Ready -> MainTabs(vm)
        is TdClient.Auth.Closed -> TdStateView(
            icon = Icons.Filled.CloudOff,
            title = "Sessão encerrada",
            subtitle = "Feche e abra o aplicativo novamente para entrar com sua conta.",
        )
        is TdClient.Auth.Unsupported -> TdStateView(
            icon = Icons.Filled.Lock,
            title = "Etapa não suportada",
            subtitle = "Estado recebido do Telegram: ${a.state}",
            isError = true,
        )
    }
}

@Composable
private fun MainTabs(vm: AppViewModel) {
    val tab by vm.tab.collectAsStateWithLifecycle()
    val recent by vm.recentMode.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val active = dl.count { it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING }
    val viewer by vm.viewer.collectAsStateWithLifecycle()
    val universalTarget by vm.universalViewer.collectAsStateWithLifecycle()
    val page by vm.settingsPage.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val openMenu: () -> Unit = { scope.launch { drawerState.open() } }
    val indexState by vm.indexState.collectAsStateWithLifecycle()
    val backupCfg by vm.backupSettings.collectAsStateWithLifecycle()
    val permState by vm.storagePermissions.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    var runtimePromptedOnLogin by remember { mutableStateOf(false) }
    var showAllFilesPrompt by remember { mutableStateOf(false) }
    var allFilesPromptDismissed by remember { mutableStateOf(false) }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        vm.refreshBackupAndStorageStatus()
        val updated = StoragePermissions.inspect(App.instance)
        if (!updated.allNecessaryGranted && !allFilesPromptDismissed) {
            showAllFilesPrompt = true
        }
    }

    LaunchedEffect(Unit) {
        vm.refreshBackupAndStorageStatus()
        if (!runtimePromptedOnLogin) {
            runtimePromptedOnLogin = true
            val st = StoragePermissions.inspect(App.instance)
            if (!st.mediaGranted || !st.notificationsGranted) {
                runtimePermLauncher.launch(StoragePermissions.runtimePermissionsToRequest())
            } else if (!st.allFilesGranted && !allFilesPromptDismissed) {
                showAllFilesPrompt = true
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    vm.onAppResumed()
                    val st = StoragePermissions.inspect(App.instance)
                    if (st.allNecessaryGranted) showAllFilesPrompt = false
                }
                Lifecycle.Event.ON_STOP -> vm.onAppStopped()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    Box(Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = viewer == null,
            drawerContent = {
                DriveDrawerSheet(vm) { scope.launch { drawerState.close() } }
            },
        ) {
            Scaffold(
                bottomBar = {
                    val navColors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp,
                    ) {
                        NavigationBarItem(
                            selected = tab == Tab.FILES && !recent,
                            onClick = { vm.openTab(Tab.FILES) },
                            colors = navColors,
                            icon = { Icon(Icons.Filled.Folder, null) },
                            label = { Text("Arquivos") },
                        )
                        NavigationBarItem(
                            selected = tab == Tab.FILES && recent,
                            onClick = { vm.clearSelection(); vm.openRecent() },
                            colors = navColors,
                            icon = { Icon(Icons.Filled.Schedule, null) },
                            label = { Text("Recentes") },
                        )
                        NavigationBarItem(
                            selected = tab == Tab.GALLERY,
                            onClick = { vm.openTab(Tab.GALLERY) },
                            colors = navColors,
                            icon = { Icon(Icons.Filled.PhotoLibrary, null) },
                            label = { Text("Galeria") },
                        )
                        NavigationBarItem(
                            selected = tab == Tab.DOWNLOADS,
                            onClick = { vm.openTab(Tab.DOWNLOADS) },
                            colors = navColors,
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (active > 0) {
                                            Badge(containerColor = TdPalette.BadgeRed, contentColor = Color.White) {
                                                Text("$active")
                                            }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Filled.Download, null)
                                }
                            },
                            label = { Text("Downloads") },
                        )
                    }
                },
            ) { pad ->
                Box(Modifier.padding(bottom = pad.calculateBottomPadding()).fillMaxSize()) {
                    when (tab) {
                        Tab.FILES -> FilesScreen(vm, openMenu)
                        Tab.DOWNLOADS -> DownloadsScreen(vm, openMenu)
                        Tab.GALLERY -> GalleryScreen(vm, openMenu)
                        Tab.DASHBOARD -> DashboardScreen(vm, openMenu)
                        Tab.SETTINGS -> when (page) {
                            "trash" -> TrashScreen(vm)
                            "backup" -> BackupScreen(vm)
                            else -> SettingsScreen(vm, openMenu)
                        }
                    }
                }
            }
        }
        viewer?.let { MediaViewer(vm, it) }
        universalTarget?.let {
            com.teledisco.explorer.viewer.UniversalViewerOverlay(vm, it) {
                vm.universalViewer.value = null
            }
        }
        if (showAllFilesPrompt && !permState.allNecessaryGranted) {
            PostLoginPermissionsDialog(
                permState = permState,
                onGrantRuntime = { runtimePermLauncher.launch(StoragePermissions.runtimePermissionsToRequest()) },
                onGrantAllFiles = { vm.openAllFilesSettings() },
                onLater = {
                    allFilesPromptDismissed = true
                    showAllFilesPrompt = false
                },
            )
        } else if (indexState is AppViewModel.IndexState.Loaded && !backupCfg.onboarded) {
            BackupOnboardingDialog(
                allFilesGranted = permState.allFilesGranted,
                onAuthorizeAllFiles = { vm.openAllFilesSettings() },
                onConfigure = { vm.finishBackupOnboarding(openManager = true) },
                onSkip = { vm.finishBackupOnboarding(openManager = false) },
            )
        }
    }
}

@Composable
private fun PostLoginPermissionsDialog(
    permState: StoragePermissionState,
    onGrantRuntime: () -> Unit,
    onGrantAllFiles: () -> Unit,
    onLater: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text("Autorizar permissões necessárias") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Para enviar, baixar e fazer backup de qualquer arquivo sem precisar abrir as Configurações depois:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                PermissionStatusRow("Notificações de transferências", permState.notificationsGranted)
                PermissionStatusRow("Fotos, vídeos e áudios do aparelho", permState.mediaGranted)
                PermissionStatusRow("Acesso a todos os arquivos (Android)", permState.allFilesGranted)
            }
        },
        confirmButton = {
            if (!permState.mediaGranted || !permState.notificationsGranted) {
                Button(onClick = onGrantRuntime) { Text("Autorizar mídias e notificações") }
            } else if (!permState.allFilesGranted) {
                Button(onClick = onGrantAllFiles) { Text("Liberar todos os arquivos") }
            }
        },
        dismissButton = {
            TextButton(onClick = onLater) { Text("Agora não") }
        },
    )
}

@Composable
private fun PermissionStatusRow(label: String, granted: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (granted) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (granted) TdPalette.SuccessGreen else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (granted) FontWeight.Normal else FontWeight.Medium,
            ),
            color = if (granted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun BackupOnboardingDialog(
    allFilesGranted: Boolean,
    onAuthorizeAllFiles: () -> Unit,
    onConfigure: () -> Unit,
    onSkip: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onSkip,
        title = { Text("Permissões e Backup") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Para enviar qualquer tipo de arquivo sem bloqueios do Android, autorize o acesso a todos os arquivos do celular. " +
                        "Você também pode escolher as pastas de origem e a pasta de destino no Telegram.",
                )
                if (!allFilesGranted) {
                    Spacer(Modifier.height(10.dp))
                    TextButton(onAuthorizeAllFiles) { Text("Autorizar todos os arquivos agora") }
                }
            }
        },
        confirmButton = {
            TextButton(onConfigure) { Text("Configurar pastas") }
        },
        dismissButton = {
            TextButton(onSkip) { Text("Depois") }
        },
    )
}
