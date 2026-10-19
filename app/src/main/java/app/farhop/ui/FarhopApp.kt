package app.farhop.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SettingsVoice
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Emergency
import androidx.compose.material.icons.outlined.Emergency
import androidx.compose.material.icons.rounded.SettingsVoice
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.farhop.AppContainer
import app.farhop.service.MeshService
import app.farhop.ui.chat.ChatScreen
import app.farhop.ui.chats.ChatsScreen
import app.farhop.ui.contact.ContactScreen
import app.farhop.ui.nearby.NearbyScreen
import app.farhop.ui.onboarding.OnboardingScreen
import app.farhop.ui.settings.SettingsScreen
import app.farhop.ui.talk.TalkScreen
import app.farhop.ui.theme.farhop
import app.farhop.ui.components.OnAccentInk
import app.farhop.ui.components.glow
import app.farhop.ui.components.voidBackground
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Brush
import kotlinx.serialization.Serializable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource

sealed interface Route {
    @Serializable data object Chats : Route
    @Serializable data object Nearby : Route
    @Serializable data object Talk : Route
    @Serializable data object Settings : Route
    @Serializable data class Chat(val contactId: String) : Route
    @Serializable data class Contact(val contactId: String) : Route
    @Serializable data object Help : Route
    @Serializable data class Group(val groupId: String) : Route
    @Serializable data class GroupInfo(val groupId: String) : Route
    @Serializable data object CreateGroup : Route
    @Serializable data object Walkie : Route
    @Serializable data object Field : Route
    @Serializable data object Sos : Route
    @Serializable data object Radar : Route
    @Serializable data class Channel(val channelId: String) : Route
    @Serializable data object Sideload : Route
    @Serializable data object TripPack : Route
    @Serializable data object Map : Route
}

@Composable
fun FarhopApp(container: AppContainer, openContactId: String?, onContactOpened: () -> Unit = {}, openScreen: String? = null, onScreenOpened: () -> Unit = {}) {
    val vm: MeshViewModel = viewModel(key = "mesh") { MeshViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Gate 1: the vault. No passcode yet → create one (onboarding, or an upgrade of an older install).
    when (state.vault) {
        app.farhop.security.Vault.State.NONE -> {
            if (state.identityFileExists) {
                app.farhop.ui.lock.SetPasscodeScreen(vm, upgrading = true, onDone = {})
            } else {
                OnboardingScreen(vm = vm, hasVault = false, onDone = {
                    vm.finishOnboarding()
                    if (Permissions.meshGranted(context)) MeshService.start(context)
                })
            }
            return
        }
        app.farhop.security.Vault.State.LOCKED -> {
            app.farhop.ui.lock.LockScreen(vm, onWiped = { restartFresh(context) })
            return
        }
        app.farhop.security.Vault.State.UNLOCKED -> Unit
    }

    if (!state.identityLoaded) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }

    val needsOnboarding = state.identity == null || !state.settings.onboarded
    if (needsOnboarding) {
        OnboardingScreen(
            vm = vm,
            hasVault = true,
            onDone = {
                vm.finishOnboarding()
                if (Permissions.meshGranted(context)) MeshService.start(context)
            },
        )
        return
    }

    // The connection doctor watches radios and permissions even while the mesh is off,
    // so the Nearby screen can say *why* nothing is happening.
    LaunchedEffect(Unit) { container.doctor.start(); container.walkie.start() }

    // Auto-start the mesh once per process when allowed.
    LaunchedEffect(state.settings.meshAutoStart) {
        if (state.settings.meshAutoStart && !state.running && Permissions.meshGranted(context)) MeshService.start(context)
    }

    val nav = rememberNavController()
    // A notification tap opens that chat once; the id is consumed so a lock/unlock or rotation cannot replay it.
    LaunchedEffect(openContactId) {
        if (openContactId != null) {
            nav.navigate(Route.Chat(openContactId)) { launchSingleTop = true }
            onContactOpened()
        }
    }
    LaunchedEffect(openScreen) {
        when (openScreen) {
            "sos" -> nav.navigate(Route.Sos) { launchSingleTop = true }
            "radar" -> nav.navigate(Route.Radar) { launchSingleTop = true }
            else -> return@LaunchedEffect
        }
        onScreenOpened()
    }

    val backStack by nav.currentBackStackEntryAsState()
    val dest = backStack?.destination
    val showBar = dest == null || listOf(Route.Chats, Route.Nearby, Route.Talk, Route.Field, Route.Settings).any { r ->
        when (r) {
            Route.Chats -> dest.hasRoute<Route.Chats>()
            Route.Nearby -> dest.hasRoute<Route.Nearby>()
            Route.Talk -> dest.hasRoute<Route.Talk>()
            Route.Field -> dest.hasRoute<Route.Field>()
            Route.Settings -> dest.hasRoute<Route.Settings>()
            else -> false
        }
    }

    val mx = MaterialTheme.farhop
    // Gate 2: the screen lock is an *overlay*. The screens underneath stay composed, so a draft,
    // the place you were, a camera result or a scan in progress all survive the lock.
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().voidBackground(MaterialTheme.colorScheme.background, mx.signal, mx.isDark)) {
        Box(Modifier.weight(1f)) {
            NavHost(
                navController = nav,
                startDestination = Route.Chats,
                enterTransition = { fadeIn(tween(180)) + slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(220)) { it / 8 } },
                exitTransition = { fadeOut(tween(140)) },
                popEnterTransition = { fadeIn(tween(180)) },
                popExitTransition = { fadeOut(tween(140)) + slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(220)) { it / 8 } },
            ) {
                composable<Route.Chats> {
                    ChatsScreen(
                        container, state,
                        onOpenChat = { nav.navigate(Route.Chat(it)) },
                        onOpenGroup = { nav.navigate(Route.Group(it)) },
                        onFindPeople = { nav.navigate(Route.Nearby) { launchSingleTop = true } },
                        onCreateGroup = { nav.navigate(Route.CreateGroup) },
                        onOpenChannel = { nav.navigate(Route.Channel(it)) },
                    )
                }
                composable<Route.CreateGroup> {
                    app.farhop.ui.group.CreateGroupScreen(container, onBack = { nav.popBackStack() }, onCreated = { id -> nav.navigate(Route.Group(id)) { popUpTo<Route.Chats>() } })
                }
                composable<Route.Group> { entry ->
                    val r = entry.toRoute<Route.Group>()
                    app.farhop.ui.group.GroupChatScreen(container, state, r.groupId, onBack = { nav.popBackStack() }, onOpenInfo = { nav.navigate(Route.GroupInfo(r.groupId)) })
                }
                composable<Route.GroupInfo> { entry ->
                    val r = entry.toRoute<Route.GroupInfo>()
                    app.farhop.ui.group.GroupInfoScreen(container, state, r.groupId, onBack = { nav.popBackStack() }, onLeft = { nav.popBackStack<Route.Chats>(inclusive = false) })
                }
                composable<Route.Nearby> {
                    NearbyScreen(container, state, vm, onOpenChat = { nav.navigate(Route.Chat(it)) }, onOpenContact = { nav.navigate(Route.Contact(it)) })
                }
                composable<Route.Talk> { TalkScreen(container, state, onOpenWalkie = { nav.navigate(Route.Walkie) { launchSingleTop = true } }) }
                composable<Route.Walkie> { app.farhop.ui.walkie.WalkieScreen(container, state, onClose = { nav.popBackStack() }) }
                composable<Route.Field> { app.farhop.ui.field.FieldScreen(container, state, vm, onOpenRadar = { nav.navigate(Route.Radar) { launchSingleTop = true } }, onOpenSos = { nav.navigate(Route.Sos) { launchSingleTop = true } }) }
                composable<Route.Sos> { app.farhop.ui.sos.SosScreen(container, onBack = { nav.popBackStack() }, onOpenRadar = { nav.navigate(Route.Radar) { launchSingleTop = true } }) }
                composable<Route.Radar> { app.farhop.ui.radar.RadarScreen(container, state, vm, onBack = { nav.popBackStack() }, onOpenMap = { nav.navigate(Route.Map) { launchSingleTop = true } }) }
                composable<Route.Map> { app.farhop.ui.map.MapScreen(container, onBack = { nav.popBackStack() }) }
                composable<Route.Channel> { entry ->
                    val r = entry.toRoute<Route.Channel>()
                    app.farhop.ui.channel.ChannelScreen(container, state, r.channelId, onBack = { nav.popBackStack() })
                }
                composable<Route.Settings> { SettingsScreen(vm, state, container, onOpenHelp = { nav.navigate(Route.Help) }, onOpenSideload = { nav.navigate(Route.Sideload) }, onOpenTripPack = { nav.navigate(Route.TripPack) }) }
                composable<Route.Sideload> { app.farhop.ui.sideload.SideloadScreen(container, onBack = { nav.popBackStack() }) }
                composable<Route.TripPack> { app.farhop.ui.trip.TripPackScreen(container, state, onBack = { nav.popBackStack() }) }
                composable<Route.Help> { app.farhop.ui.help.HelpScreen(onBack = { nav.popBackStack() }) }
                composable<Route.Chat> { entry ->
                    val r = entry.toRoute<Route.Chat>()
                    ChatScreen(container, state, r.contactId, onBack = { nav.popBackStack() }, onOpenContact = { nav.navigate(Route.Contact(r.contactId)) })
                }
                composable<Route.Contact> { entry ->
                    val r = entry.toRoute<Route.Contact>()
                    ContactScreen(container, state, r.contactId, onBack = { nav.popBackStack() }, onOpenChat = { nav.navigate(Route.Chat(r.contactId)) { popUpTo<Route.Chats>() } })
                }
            }
        }
        if (showBar) {
            MeshOffBanner(state)
            BottomBar(nav, state)
        }
    }
    if (state.uiLocked) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                // Swallow every touch so nothing underneath can be tapped through the lock.
                .pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent() } } },
        ) {
            app.farhop.ui.lock.LockScreen(vm, onWiped = { restartFresh(context) })
        }
    }
    }
}

/** After a wipe the in-memory singletons are stale; the only clean state is a new process. */
fun restartFresh(context: android.content.Context) {
    var c: android.content.Context? = context
    while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
    (c as? android.app.Activity)?.finishAffinity()
    android.os.Process.killProcess(android.os.Process.myPid())
}

/**
 * One line above the tabs whenever the mesh is not running: the single most
 * common reason "nothing works" is that Farhop is simply off. One tap fixes it.
 */
@Composable
private fun MeshOffBanner(state: MeshUiState) {
    if (state.running) return
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) {
        if (Permissions.meshGranted(context)) MeshService.start(context)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(m.queued.copy(alpha = if (m.isDark) 0.16f else 0.22f))
            .clickable { if (Permissions.meshGranted(context)) MeshService.start(context) else launcher.launch(Permissions.mesh().toTypedArray()) }
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Farhop is off", style = MaterialTheme.typography.titleSmall, color = m.queued)
            Text("Nobody can reach you until it's on.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
        }
        Text("Turn on", style = MaterialTheme.typography.labelLarge, color = m.queued, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    }
}

private data class Tab(val route: Route, val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

@Composable
private fun BottomBar(nav: NavHostController, state: MeshUiState) {
    val tabs = remember {
        listOf(
            Tab(Route.Chats, "Chats", Icons.Outlined.ChatBubbleOutline, Icons.Rounded.ChatBubble),
            Tab(Route.Nearby, "People", Icons.Outlined.Radar, Icons.Rounded.Radar),
            Tab(Route.Talk, "Talk", Icons.Outlined.SettingsVoice, Icons.Rounded.SettingsVoice),
            Tab(Route.Field, "Field", Icons.Outlined.Emergency, Icons.Rounded.Emergency),
            Tab(Route.Settings, "Settings", Icons.Outlined.Settings, Icons.Rounded.Settings),
        )
    }
    val backStack by nav.currentBackStackEntryAsState()
    val dest = backStack?.destination
    val m = MaterialTheme.farhop
    Column(Modifier.fillMaxWidth().background(m.surface2.copy(alpha = 0.96f))) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Brush.horizontalGradient(listOf(m.line, m.signal.copy(alpha = 0.45f), m.line))))
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val selected = when (tab.route) {
                    Route.Chats -> dest?.hasRoute<Route.Chats>() == true
                    Route.Nearby -> dest?.hasRoute<Route.Nearby>() == true
                    Route.Talk -> dest?.hasRoute<Route.Talk>() == true
                    Route.Field -> dest?.hasRoute<Route.Field>() == true
                    Route.Settings -> dest?.hasRoute<Route.Settings>() == true
                    else -> false
                }
                val badge = when (tab.route) {
                    Route.Chats -> state.unread
                    Route.Nearby -> state.authenticatedLinks.size
                    else -> 0
                }
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            nav.navigate(tab.route) {
                                popUpTo(nav.graph.startDestinationId) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                        .heightIn(min = 52.dp)
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val tint = if (selected) m.signal else m.textMuted
                    Box(
                        Modifier
                            .then(if (selected) Modifier.glow(m.signal, radius = 6.dp, alpha = 0.35f) else Modifier)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (selected) m.signal.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent)
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                    ) {
                        BadgedBox(badge = {
                            if (badge > 0) Badge(containerColor = if (tab.route == Route.Chats) m.signal else m.verified, contentColor = OnAccentInk) {
                                Text(badge.toString())
                            }
                        }) {
                            Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = tab.label, tint = tint, modifier = Modifier.size(22.dp))
                        }
                    }
                    Text(tab.label, style = MaterialTheme.typography.labelSmall, color = tint, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}
