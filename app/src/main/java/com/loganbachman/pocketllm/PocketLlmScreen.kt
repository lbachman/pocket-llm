package com.loganbachman.pocketllm

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private enum class Section(val title: Int) {
    Chat(R.string.nav_chat), Models(R.string.nav_models)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PocketLlmScreen(viewModel: ModelImportViewModel, promptViewModel: PromptDraftViewModel) {
    var section by rememberSaveable { mutableStateOf(Section.Chat) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val screenState = rememberSaveableStateHolder()

    BackHandler(enabled = section != Section.Chat && drawer.isClosed) { section = Section.Chat }
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(drawerState = drawer) {
                Text(stringResource(R.string.app_name), Modifier.padding(24.dp), style = MaterialTheme.typography.titleLarge)
                Section.entries.forEach { destination ->
                    NavigationDrawerItem(
                        label = { Text(stringResource(destination.title)) },
                        selected = section == destination,
                        onClick = {
                            focus.clearFocus()
                            section = destination
                            scope.launch { drawer.close() }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopAppBar(
                title = { Text(stringResource(section.title)) },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = {
                        focus.clearFocus()
                        scope.launch { drawer.open() }
                    }) {
                        Icon(painterResource(R.drawable.ic_menu), stringResource(R.string.open_navigation))
                    }
                },
            )
            screenState.SaveableStateProvider(section.name) {
                when (section) {
                    Section.Chat -> ChatScreen(viewModel, promptViewModel)
                    Section.Models -> ModelsScreen(viewModel)
                }
            }
        }
    }
}
