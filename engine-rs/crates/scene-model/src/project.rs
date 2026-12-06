use aether_core_types::{Rational, TimeUs};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::asset::{AssetRegistry, TemplateSlot};
use crate::composition::Composition;
use crate::layer::Layer;

pub const AEFX_SCHEMA_VERSION: u32 = 1;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Project {
    pub schema_version: u32,
    pub id: Uuid,
    pub name: String,
    pub assets: AssetRegistry,
    pub compositions: Vec<Composition>,
    pub root_comp_id: Uuid,
    pub template_slots: Vec<TemplateSlot>,
}

impl Project {
    pub fn new_default(name: impl Into<String>, width: u32, height: u32, fps: Rational) -> Self {
        let root_comp =
            Composition::new("Main Comp", width, height, fps, TimeUs::from_millis(10_000));
        let root_comp_id = root_comp.id;
        Self {
            schema_version: AEFX_SCHEMA_VERSION,
            id: Uuid::new_v4(),
            name: name.into(),
            assets: AssetRegistry::default(),
            compositions: vec![root_comp],
            root_comp_id,
            template_slots: Vec::new(),
        }
    }

    pub fn composition(&self, comp_id: Uuid) -> Option<&Composition> {
        self.compositions.iter().find(|c| c.id == comp_id)
    }

    pub fn composition_mut(&mut self, comp_id: Uuid) -> Option<&mut Composition> {
        self.compositions.iter_mut().find(|c| c.id == comp_id)
    }

    pub fn root_composition(&self) -> Option<&Composition> {
        self.composition(self.root_comp_id)
    }

    pub fn find_layer(&self, layer_id: Uuid) -> Option<(&Composition, &Layer)> {
        for comp in &self.compositions {
            if let Some(layer) = comp.layer_by_id(layer_id) {
                return Some((comp, layer));
            }
        }
        None
    }
}
