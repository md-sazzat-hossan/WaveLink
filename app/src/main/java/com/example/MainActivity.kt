package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.data.CallSessionState
import com.example.ui.screens.ActiveCallMiniBanner
import com.example.ui.screens.CallOverlayScreen
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.ChatsScreen
import com.example.ui.screens.RadarScreen
import com.example.ui.screens.WalkieScreen
import com.example.ui.theme.WaveLinkTheme
import com.example.ui.viewmodel.WaveLinkViewModel

object WaveRoutes {
    const val RADAR = "radar"
    const val WALKIE = "walkie"
    const val CHATS = "chats"
    const val CHAT_DETAIL = "chat/{conversationId}"

    fun chatDetail(conversationId: String): String = "chat/${Uri.encode(conversationId)}"
}

private data class TopLevelTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

class MainActivity : ComponentActivity() {

    private val viewModel: WaveLinkViewModel by viewModels {
        val app = application as WaveLinkApp
        WaveLinkViewModel.Factory(app.repository)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WaveLinkTheme {
                WaveLinkRoot(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun WaveLinkRoot(viewModel: WaveLinkViewModel) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var callMinimized by remember { mutableStateOf(false) }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
    }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (!hasMicPermission) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotif = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasNotif) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Reset callMinimized when call ends or incoming call arrives
    LaunchedEffect(uiState.callState) {
        when (uiState.callState) {
            is CallSessionState.Idle,
            is CallSessionState.IncomingRinging,
            is CallSessionState.OutgoingRinging -> callMinimized = false
            else -> Unit
        }
    }

    val tabs = remember {
        listOf(
            TopLevelTab(
                route = WaveRoutes.RADAR,
                labelRes = R.string.tab_radar,
                selectedIcon = Icons.Filled.Radar,
                unselectedIcon = Icons.Outlined.Radar,
                testTag = "radar_tab"
            ),
            TopLevelTab(
                route = WaveRoutes.WALKIE,
                labelRes = R.string.tab_walkie,
                selectedIcon = Icons.Filled.Radio,
                unselectedIcon = Icons.Outlined.Radio,
                testTag = "walkie_tab"
            ),
            TopLevelTab(
                route = WaveRoutes.CHATS,
                labelRes = R.string.tab_chats,
                selectedIcon = Icons.AutoMirrored.Filled.Chat,
                unselectedIcon = Icons.AutoMirrored.Outlined.Chat,
                testTag = "chats_tab"
            )
        )
    }

    val isTopLevel = currentRoute in listOf(WaveRoutes.RADAR, WaveRoutes.WALKIE, WaveRoutes.CHATS)

    val navigateToTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Row(modifier = Modifier.fillMaxSize()) {
                if (useRail && isTopLevel) {
                    NavigationRail(modifier = Modifier.statusBarsPadding()) {
                        tabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    TabIconWithBadge(
                                        tab = tab,
                                        selected = selected,
                                        unreadCount = if (tab.route == WaveRoutes.CHATS) uiState.totalUnread else 0
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                Scaffold(
                    modifier = Modifier.weight(1f),
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    bottomBar = {
                        if (!useRail && isTopLevel) {
                            NavigationBar(windowInsets = WindowInsets.navigationBars) {
                                tabs.forEach { tab ->
                                    val selected = currentRoute == tab.route
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { navigateToTab(tab.route) },
                                        icon = {
                                            TabIconWithBadge(
                                                tab = tab,
                                                selected = selected,
                                                unreadCount = if (tab.route == WaveRoutes.CHATS) uiState.totalUnread else 0
                                            )
                                        },
                                        label = { Text(stringResource(tab.labelRes)) },
                                        modifier = Modifier.testTag(tab.testTag)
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
                            .statusBarsPadding()
                    ) {
                        val activeConnected = uiState.callState as? CallSessionState.Connected
                        if (callMinimized && activeConnected != null) {
                            ActiveCallMiniBanner(
                                peerName = activeConnected.peerName,
                                onReturnToCall = { callMinimized = false },
                                onEndCall = { viewModel.endActiveCall() }
                            )
                        }

                        NavHost(
                            navController = navController,
                            startDestination = WaveRoutes.RADAR,
                            modifier = Modifier.weight(1f)
                        ) {
                            composable(WaveRoutes.RADAR) {
                                RadarScreen(
                                    uiState = uiState,
                                    hasMicPermission = hasMicPermission,
                                    onRequestMicPermission = {
                                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    },
                                    onRefreshRadar = { viewModel.refreshRadar() },
                                    onConnectManualIp = { viewModel.connectManualIp(it) },
                                    onClearManualMessage = { viewModel.clearManualMessage() },
                                    onUpdateDisplayName = { viewModel.updateDisplayName(it) },
                                    onUpdateRogerBeep = { viewModel.updateRogerBeep(it) },
                                    onUpdateDefaultSpeaker = { viewModel.updateDefaultSpeakerCall(it) },
                                    onStartCall = { peer ->
                                        if (!hasMicPermission) {
                                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        } else {
                                            viewModel.initiateCall(peer)
                                        }
                                    },
                                    onOpenChat = { peer ->
                                        navController.navigate(WaveRoutes.chatDetail(peer.id))
                                    },
                                    onOpenWalkieForPeer = { peer ->
                                        viewModel.selectWalkieTarget(peer.id)
                                        navigateToTab(WaveRoutes.WALKIE)
                                    }
                                )
                            }

                            composable(WaveRoutes.WALKIE) {
                                WalkieScreen(
                                    uiState = uiState,
                                    hasMicPermission = hasMicPermission,
                                    onRequestMicPermission = {
                                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    },
                                    onSelectTarget = { viewModel.selectWalkieTarget(it) },
                                    onStartPtt = { viewModel.startWalkieTalk() },
                                    onStopPtt = { viewModel.stopWalkieTalk() }
                                )
                            }

                            composable(WaveRoutes.CHATS) {
                                ChatsScreen(
                                    uiState = uiState,
                                    onOpenConversation = { conv ->
                                        navController.navigate(WaveRoutes.chatDetail(conv.conversationId))
                                    }
                                )
                            }

                            composable(
                                route = WaveRoutes.CHAT_DETAIL,
                                arguments = listOf(navArgument("conversationId") { type = NavType.StringType })
                            ) { entry ->
                                val convId = Uri.decode(entry.arguments?.getString("conversationId") ?: "")
                                val messages by viewModel.observeConversation(convId)
                                    .collectAsStateWithLifecycle(initialValue = emptyList())
                                val summary = uiState.conversations.firstOrNull { it.conversationId == convId }
                                val isTyping = uiState.typingPeerIds.contains(convId)

                                ChatDetailScreen(
                                    conversationId = convId,
                                    summary = summary,
                                    messages = messages,
                                    isPeerTyping = isTyping,
                                    onBack = { navController.popBackStack() },
                                    onSetActiveConversation = { viewModel.setActiveConversation(it) },
                                    onSendMessage = { text -> viewModel.sendMessage(convId, text) },
                                    onTypingChanged = { typing -> viewModel.notifyTyping(convId, typing) },
                                    onStartCall = {
                                        if (!hasMicPermission) {
                                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        } else {
                                            viewModel.initiateCallById(convId)
                                        }
                                    },
                                    onClearChat = { viewModel.clearConversation(convId) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Fullscreen Voice Call overlay when active & not minimized
        if (uiState.callState !is CallSessionState.Idle && !callMinimized) {
            CallOverlayScreen(
                callState = uiState.callState,
                txAmplitude = uiState.txAmplitude,
                rxAmplitude = uiState.rxAmplitude,
                onAccept = {
                    if (!hasMicPermission) {
                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    viewModel.acceptIncomingCall()
                },
                onReject = { viewModel.rejectIncomingCall() },
                onEndCall = { viewModel.endActiveCall() },
                onToggleMute = { viewModel.toggleCallMute() },
                onToggleSpeaker = { viewModel.toggleCallSpeaker() },
                onMinimizeToChat = { callMinimized = true }
            )
        }
    }
}

@Composable
private fun TabIconWithBadge(
    tab: TopLevelTab,
    selected: Boolean,
    unreadCount: Int
) {
    val icon = if (selected) tab.selectedIcon else tab.unselectedIcon
    val label = stringResource(tab.labelRes)
    if (unreadCount > 0) {
        BadgedBox(
            badge = {
                Badge {
                    Text(if (unreadCount > 99) "99+" else unreadCount.toString())
                }
            }
        ) {
            Icon(imageVector = icon, contentDescription = label)
        }
    } else {
        Icon(imageVector = icon, contentDescription = label)
    }
}
