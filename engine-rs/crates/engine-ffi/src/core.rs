use std::sync::Arc;

use aether_audio_dsp::AudioAssetStore;
use aether_core_types::{CapabilityFlags, Rational};
use aether_history::HistoryManager;
use aether_scene_model::Project;
use arc_swap::ArcSwap;
use parking_lot::Mutex;

use crate::ui_bridge::{EditError, StateChangeCallback};

/// Immutable snapshot read lock-free by the 60fps Render Thread & 48kHz Audio Thread (ADR-003).
pub struct ProjectSnapshot {
    pub state_version: i64,
    pub capabilities: CapabilityFlags,
    pub project: Arc<Project>,
    pub can_undo: bool,
    pub can_redo: bool,
}

/// Mutable editing state guarded exclusively by the UI mutation mutex.
/// Never locked on Render or Audio hot paths.
pub struct EditorController {
    pub project: Project,
    pub history: HistoryManager,
    pub capabilities: CapabilityFlags,
    pub state_version: i64,
}

/// Shared engine core owned jointly via `Arc` by UniFFI (`AetherEngine`) and C-ABI (`EngineHandle`).
pub struct EngineCore {
    pub snapshot: ArcSwap<ProjectSnapshot>,
    pub audio_store: AudioAssetStore,
    pub editor: Mutex<EditorController>,
    pub listeners: Mutex<Vec<Arc<dyn StateChangeCallback>>>,
}

impl Default for EngineCore {
    fn default() -> Self {
        Self::new()
    }
}

impl EngineCore {
    pub fn new() -> Self {
        let project = Project::new_default("Untitled Project", 1080, 1920, Rational::FPS_30);
        let capabilities = CapabilityFlags::default();
        let initial_snapshot = Arc::new(ProjectSnapshot {
            state_version: 1,
            capabilities,
            project: Arc::new(project.clone()),
            can_undo: false,
            can_redo: false,
        });
        Self {
            snapshot: ArcSwap::new(initial_snapshot),
            audio_store: AudioAssetStore::new(),
            editor: Mutex::new(EditorController {
                project,
                history: HistoryManager::default(),
                capabilities,
                state_version: 1,
            }),
            listeners: Mutex::new(Vec::new()),
        }
    }

    pub fn set_capabilities(&self, mut flags: CapabilityFlags) -> i64 {
        flags.tier = flags.classify_tier() as u8;
        let version = {
            let mut guard = self.editor.lock();
            guard.capabilities = flags;
            guard.state_version += 1;
            let snap = Self::build_snapshot(&guard);
            self.snapshot.store(snap);
            guard.state_version
        };
        self.notify_listeners(version);
        version
    }

    /// Executes a UI mutation under `editor`, atomically publishes a new immutable
    /// `Arc<ProjectSnapshot>`, drops all locks, and then notifies registered listeners.
    pub fn mutate<F>(&self, f: F) -> Result<i64, EditError>
    where
        F: FnOnce(&mut EditorController) -> Result<(), EditError>,
    {
        let version = {
            let mut guard = self.editor.lock();
            f(&mut guard)?;
            guard.state_version += 1;
            let snap = Self::build_snapshot(&guard);
            self.snapshot.store(snap);
            guard.state_version
        };
        self.notify_listeners(version);
        Ok(version)
    }

    pub fn register_listener(&self, cb: Arc<dyn StateChangeCallback>) {
        self.listeners.lock().push(cb);
    }

    pub fn clear_listeners(&self) {
        self.listeners.lock().clear();
    }

    fn build_snapshot(ctrl: &EditorController) -> Arc<ProjectSnapshot> {
        Arc::new(ProjectSnapshot {
            state_version: ctrl.state_version,
            capabilities: ctrl.capabilities,
            project: Arc::new(ctrl.project.clone()),
            can_undo: ctrl.history.can_undo(),
            can_redo: ctrl.history.can_redo(),
        })
    }

    fn notify_listeners(&self, version: i64) {
        let listeners: Vec<Arc<dyn StateChangeCallback>> = self.listeners.lock().clone();
        for cb in listeners {
            cb.on_state_changed(version);
        }
    }
}
