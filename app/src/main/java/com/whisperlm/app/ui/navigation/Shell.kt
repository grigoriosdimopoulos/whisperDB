package com.whisperlm.app.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.whisperlm.app.ui.Glide
import com.whisperlm.app.ui.OpenDialogues
import com.whisperlm.app.ui.RootModel
import com.whisperlm.app.ui.components.ThinkingNet
import com.whisperlm.app.ui.screens.dialogue.DialogueModel
import com.whisperlm.app.ui.screens.dialogue.DialogueScreen
import com.whisperlm.app.ui.screens.dialogues.DialoguesScreen
import com.whisperlm.app.ui.screens.hearing.HearingScreen
import com.whisperlm.app.ui.screens.oracle.OracleScreen
import com.whisperlm.app.ui.screens.people.PeopleScreen
import com.whisperlm.app.ui.screens.person.PersonModel
import com.whisperlm.app.ui.screens.person.PersonScreen
import com.whisperlm.app.ui.screens.self.LicencesScreen
import com.whisperlm.app.ui.screens.self.SelfScreen
import com.whisperlm.app.ui.screens.workshop.WorkshopScreen
import com.whisperlm.app.ui.theme.Ink

object Places {
    internal const val DIALOGUE = "dialogue/{id}?at={at}"
    internal const val PERSON = "person/{id}"
    const val WORKSHOP = "workshop"
    const val LICENCES = "licences"

    fun dialogue(id: Long, at: Long = -1) = "dialogue/$id?at=$at"
    fun person(id: Long) = "person/$id"
}

/** The five main screens with the nerve that connects them, and what can be opened from there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Shell(model: RootModel, wide: Boolean) {
    // Said while composing, before the screens of the other shape are taken away.
    remember(wide) { model.open.move() }

    val nav = rememberNavController()
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    val tab = Tab.entries.firstOrNull { it.route == route }
    var lastTab by rememberSaveable { mutableStateOf(Tab.Oracle) }
    SideEffect { if (tab != null) lastTab = tab }

    // What stands next to the list when there is room for both.
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    var chosenAt by rememberSaveable { mutableLongStateOf(-1L) }

    val sideBySide by rememberUpdatedState(wide)
    val ways = remember(nav) {
        Ways(nav) { id, at ->
            if (sideBySide) {
                chosen = id
                chosenAt = at
                nav.goTo(Tab.Dialogues)
            } else {
                nav.navigate(Places.dialogue(id, at)) { launchSingleTop = true }
            }
        }
    }
    LaunchedEffect(wide) {
        val here = nav.currentBackStackEntry ?: return@LaunchedEffect
        if (wide && here.destination.route == Places.DIALOGUE) {
            chosen = here.arguments?.getLong("id")
            chosenAt = -1
            nav.popBackStack()
            nav.goTo(Tab.Dialogues)
        } else if (!wide) {
            chosen?.let { if (here.destination.route == Tab.Dialogues.route) nav.navigate(Places.dialogue(it)) }
            chosen = null
        }
    }
    LaunchedEffect(model) {
        model.goTo.collect { place ->
            val asked = Tab.entries.firstOrNull { it.route == place }
            val dialogue = place.removePrefix("dialogue/").toLongOrNull()
            if (asked != null) nav.goTo(asked) else if (dialogue != null) ways.dialogue(dialogue, -1) else if (place == Places.WORKSHOP) ways.workshop()
        }
    }

    val signals = BarSignals(
        recording = model.recording.collectAsStateWithLifecycle().value,
        level = model.level.collectAsStateWithLifecycle(0f).let { level -> { level.value } },
        processing = model.processing.collectAsStateWithLifecycle().value,
        thinking = model.thinking.collectAsStateWithLifecycle().value,
    )
    val select: (Tab) -> Unit = { chosenTab ->
        // Touching the cell one is already in leads back to its beginning.
        if (chosenTab == lastTab && tab == null) nav.popBackStack(chosenTab.route, inclusive = false) else if (chosenTab != tab) nav.goTo(chosenTab)
    }

    Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        if (wide) AxonBar(tab ?: lastTab, select, signals, Modifier.statusBarsPadding().navigationBarsPadding(), vertical = true)
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Screens(nav, ways, model.open, wide, chosen, chosenAt) { chosen = null }
            if (!wide) {
                androidx.compose.animation.AnimatedVisibility(
                    tab != null && !WindowInsets.isImeVisible, Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically(spring(0.8f, 300f)) { it } + fadeIn(), exit = slideOutVertically(tween(260)) { it } + fadeOut(tween(200)),
                ) {
                    Box(Modifier.background(Brush.verticalGradient(0f to Ink.Void.copy(alpha = 0f), 0.45f to Ink.Void.copy(alpha = 0.72f), 1f to Ink.Void.copy(alpha = 0.92f)))) {
                        AxonBar(tab ?: lastTab, select, signals, Modifier.navigationBarsPadding())
                    }
                }
            }
        }
    }
}

/** Every way that leads from one screen to another. */
private class Ways(private val nav: NavHostController, val dialogue: (id: Long, at: Long) -> Unit) {
    val dialogueFromStart: (Long) -> Unit = { dialogue(it, -1) }
    val person: (Long) -> Unit = { nav.navigate(Places.person(it)) { launchSingleTop = true } }
    val workshop: () -> Unit = { nav.navigate(Places.WORKSHOP) { launchSingleTop = true } }
    val licences: () -> Unit = { nav.navigate(Places.LICENCES) { launchSingleTop = true } }
    val oracle: () -> Unit = { nav.goTo(Tab.Oracle) }
    val dialogues: () -> Unit = { nav.goTo(Tab.Dialogues) }
    val hearing: () -> Unit = { nav.goTo(Tab.Hearing) }

    /** Goes back once, however often it is touched. */
    fun back(from: NavBackStackEntry): () -> Unit = { if (from.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) nav.popBackStack() }
}

private fun NavHostController.goTo(tab: Tab) = navigate(tab.route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
private fun Screens(nav: NavHostController, ways: Ways, open: OpenDialogues, wide: Boolean, chosen: Long?, chosenAt: Long, unchoose: () -> Unit) {
    SharedTransitionLayout(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalShared provides this) {
            // Going somewhere means flying deeper into the brain: what was near passes by, what comes grows out of the distance.
            NavHost(
                nav, Tab.Oracle.route, Modifier.fillMaxSize(),
                enterTransition = { fadeIn(tween(340, 70)) + scaleIn(tween(620, easing = Glide), if (betweenTabs()) 0.93f else 0.84f) },
                exitTransition = { fadeOut(tween(190)) + scaleOut(tween(480), if (betweenTabs()) 1.07f else 1.18f) },
                popEnterTransition = { fadeIn(tween(320, 60)) + scaleIn(tween(560, easing = Glide), if (betweenTabs()) 1.07f else 1.16f) },
                popExitTransition = { fadeOut(tween(200)) + scaleOut(tween(480), if (betweenTabs()) 0.93f else 0.84f) },
            ) {
                place(Tab.Oracle.route) { OracleScreen(hiltViewModel(), ways.dialogue, ways.workshop, ways.hearing) }
                place(Tab.Dialogues.route) {
                    if (wide) {
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(0.45f)) { DialoguesScreen(hiltViewModel(), chosen, ways.dialogue, ways.hearing) }
                            Box(Modifier.weight(0.55f)) { Beside(chosen, chosenAt, ways, open, unchoose) }
                        }
                    } else {
                        DialoguesScreen(hiltViewModel(), null, ways.dialogue, ways.hearing)
                    }
                }
                place(Tab.Hearing.route) { HearingScreen(hiltViewModel(), ways.dialogueFromStart, ways.workshop) }
                place(Tab.People.route) { PeopleScreen(hiltViewModel(), ways.person, ways.dialogues) }
                place(Tab.Self.route) { SelfScreen(hiltViewModel(), ways.workshop, ways.licences) }
                place(
                    Places.DIALOGUE,
                    listOf(navArgument("id") { type = NavType.LongType }, navArgument("at") { type = NavType.LongType; defaultValue = -1L }),
                ) { entry ->
                    val id = entry.arguments!!.getLong("id")
                    val back = remember(entry) { ways.back(entry) }
                    OpenDialogue(id, open) { DialogueScreen(it, entry.arguments!!.getLong("at"), back, back, ways.oracle, ways.person) }
                }
                place(Places.PERSON, listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                    val id = entry.arguments!!.getLong("id")
                    PersonScreen(
                        hiltViewModel<PersonModel, PersonModel.Factory>(key = "person $id") { it.create(id) }, remember(entry) { ways.back(entry) }, ways.dialogueFromStart, ways.oracle,
                    )
                }
                place(Places.WORKSHOP) { entry -> WorkshopScreen(hiltViewModel(), remember(entry) { ways.back(entry) }, ways.oracle) }
                place(Places.LICENCES) { entry -> LicencesScreen(remember(entry) { ways.back(entry) }) }
            }
        }
    }
}

private fun AnimatedContentTransitionScope<NavBackStackEntry>.betweenTabs(): Boolean =
    Tab.entries.any { it.route == initialState.destination.route } && Tab.entries.any { it.route == targetState.destination.route }

private fun NavGraphBuilder.place(route: String, arguments: List<NamedNavArgument> = emptyList(), content: @Composable (NavBackStackEntry) -> Unit) =
    composable(route, arguments) { entry -> CompositionLocalProvider(LocalPlace provides this) { content(entry) } }

/** The conversation next to the list, on a screen that has room for both. */
@Composable
private fun Beside(id: Long?, at: Long, ways: Ways, open: OpenDialogues, unchoose: () -> Unit) {
    AnimatedContent(
        id to at,
        transitionSpec = { (fadeIn(tween(340, 90)) + scaleIn(tween(620, easing = Glide), 0.90f)) togetherWith (fadeOut(tween(180)) + scaleOut(tween(420), 1.10f)) },
        label = "beside",
    ) { (shown, from) ->
        if (shown == null) {
            Column(Modifier.fillMaxSize(), Arrangement.spacedBy(18.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                ThinkingNet(Modifier.size(150.dp, 86.dp), hurry = 0.4f)
                Text("Διάλεξε μια συνομιλία", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge, color = Ink.Soft)
            }
        } else {
            OpenDialogue(shown, open) { DialogueScreen(it, from, null, unchoose, ways.oracle, ways.person) }
        }
    }
}

/** Gives [content] the model of a conversation. It is the same one in the next frame of a phone that is being unfolded. */
@Composable
private fun OpenDialogue(id: Long, open: OpenDialogues, content: @Composable (DialogueModel) -> Unit) {
    val parent = LocalViewModelStoreOwner.current as HasDefaultViewModelProviderFactory
    val owner = remember(id) { DialogueOwner(open.enter(id), parent) }
    DisposableEffect(id) { onDispose { open.leave(id) } }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        content(hiltViewModel<DialogueModel, DialogueModel.Factory>(key = "dialogue $id") { it.create(id) })
    }
}

private class DialogueOwner(override val viewModelStore: ViewModelStore, parent: HasDefaultViewModelProviderFactory) :
    ViewModelStoreOwner, HasDefaultViewModelProviderFactory by parent
