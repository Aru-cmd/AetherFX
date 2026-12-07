package id.ryzaru.effect.editor

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import id.ryzaru.effect.bridge.DeviceCapabilities
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.editor.home.HomeScreen
import id.ryzaru.effect.editor.project.ProjectRepository
import id.ryzaru.effect.editor.project.ProjectSummary
import id.ryzaru.effect.editor.project.StudioPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface StudioRoute {
    data object Home : StudioRoute
    data class Editor(val project: ProjectSummary) : StudioRoute
}

/**
 * Top-level AetherFX Studio navigation host (ADR-010):
 * Owns single shared `EngineSession`, local `.aefx` `ProjectRepository`, and encrypted `StudioPreferences`.
 * Launches directly into Home Hub (Projects / Presets / Settings) and transitions cleanly into EditorScreen.
 */
@Composable
fun AetherStudioRoot(
    session: EngineSession,
    baseCaps: DeviceCapabilities,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val projectRepo = remember(context) { ProjectRepository(context) }
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val effectCatalog = remember(session) { session.uiEngine.listEffectCatalog() }

    var settings by remember { mutableStateOf(studioPrefs.load()) }
    var projects by remember { mutableStateOf(projectRepo.listProjects()) }
    var route by remember { mutableStateOf<StudioRoute>(StudioRoute.Home) }
    var activeTier by remember {
        mutableIntStateOf(
            session.applyCapabilities(baseCaps.copy(forceUnlockOverride = settings.forceTier3Override))
        )
    }

    val effectiveCaps = remember(baseCaps, settings.forceTier3Override, activeTier) {
        baseCaps.copy(
            tier = activeTier,
            forceUnlockOverride = settings.forceTier3Override,
        )
    }

    LaunchedEffect(settings.forceTier3Override) {
        activeTier = session.applyCapabilities(
            baseCaps.copy(forceUnlockOverride = settings.forceTier3Override)
        )
    }

    DisposableEffect(session) {
        onDispose { session.close() }
    }

    fun refreshProjects() {
        projects = projectRepo.listProjects()
    }

    val importAefxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                projectRepo.importAefxFromUri(uri)
            }
            imported.onSuccess { (summary, rawJson) ->
                val maxEdge = if (activeTier <= 1) 1536 else 2048
                val loadRes = session.loadProjectJson(rawJson, maxEdge)
                loadRes.onSuccess {
                    refreshProjects()
                    route = StudioRoute.Editor(summary)
                    Toast.makeText(context, "Imported ${summary.name}", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    projectRepo.deleteProject(summary.id)
                    Toast.makeText(context, "Invalid .aefx file: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }.onFailure { err ->
                Toast.makeText(context, "Import failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    when (val current = route) {
        StudioRoute.Home -> {
            HomeScreen(
                projects = projects,
                effectCatalog = effectCatalog,
                effectiveCaps = effectiveCaps,
                settings = settings,
                onCreateProject = { cfg ->
                    scope.launch {
                        val summary = withContext(Dispatchers.IO) {
                            session.createNewProject(
                                name = cfg.name,
                                width = cfg.width,
                                height = cfg.height,
                                fps = cfg.fps,
                                bgColor = cfg.bgColor,
                                magneticPrimaryTrack = cfg.magneticPrimaryTrack,
                            )
                            val json = session.exportProjectJson()
                            projectRepo.createProjectEntry(
                                name = cfg.name,
                                width = cfg.width,
                                height = cfg.height,
                                fps = cfg.fps,
                                aefxJson = json,
                            )
                        }
                        refreshProjects()
                        route = StudioRoute.Editor(summary)
                    }
                },
                onOpenProject = { summary ->
                    scope.launch {
                        val json = withContext(Dispatchers.IO) {
                            projectRepo.readAefxJson(summary.id)
                        }
                        if (json == null) {
                            Toast.makeText(context, "Project file missing", Toast.LENGTH_SHORT).show()
                            refreshProjects()
                            return@launch
                        }
                        val maxEdge = if (activeTier <= 1) 1536 else 2048
                        val res = session.loadProjectJson(json, maxEdge)
                        res.onSuccess {
                            route = StudioRoute.Editor(summary)
                        }.onFailure { err ->
                            Toast.makeText(context, "Failed to open project: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onImportAefx = {
                    importAefxLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
                },
                onRenameProject = { id, newName ->
                    if (projectRepo.renameProject(id, newName)) {
                        refreshProjects()
                    }
                },
                onDuplicateProject = { id ->
                    if (projectRepo.duplicateProject(id) != null) {
                        refreshProjects()
                        Toast.makeText(context, "Project duplicated", Toast.LENGTH_SHORT).show()
                    }
                },
                onDeleteProject = { id ->
                    projectRepo.deleteProject(id)
                    refreshProjects()
                },
                onUpdateGeneralSettings = { defaultFps, defaultMagnetic, forceTier3 ->
                    settings = studioPrefs.updateGeneral(defaultFps, defaultMagnetic, forceTier3)
                },
                onUpdateApiConfig = { enabled, protocol, baseUrl, model ->
                    settings = studioPrefs.updateApiConfig(enabled, protocol, baseUrl, model)
                    Toast.makeText(context, "API adapter settings saved", Toast.LENGTH_SHORT).show()
                },
                onSaveApiKey = { rawKey ->
                    val ok = studioPrefs.saveApiKey(rawKey)
                    settings = studioPrefs.load()
                    val msg = if (ok) "API key encrypted in Android Keystore" else "Failed to store API key"
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                },
                onClearApiKey = {
                    studioPrefs.clearApiKey()
                    settings = studioPrefs.load()
                    Toast.makeText(context, "API key cleared", Toast.LENGTH_SHORT).show()
                },
                onClearTempCache = {
                    scope.launch {
                        session.proxyManager.clearStatuses()
                        session.filmstripCache.clearMemory()
                        val freed = withContext(Dispatchers.IO) { projectRepo.clearTempCache() }
                        val kb = freed / 1024L
                        Toast.makeText(context, "Cleared ${kb} KB of cache", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = modifier,
            )
        }

        is StudioRoute.Editor -> {
            EditorScreen(
                session = session,
                projectId = current.project.id,
                projectName = current.project.name,
                activeTier = activeTier,
                settings = settings,
                projectRepository = projectRepo,
                onProjectSaved = { _ -> refreshProjects() },
                onNavigateHome = {
                    refreshProjects()
                    route = StudioRoute.Home
                },
                modifier = modifier,
            )
        }
    }
}
