//! Nucleo condiviso di EasySignal.
//!
//! Principio guida: **la posizione non dipende mai dal segnale**.
//! Ogni campione registra dove si trovava l'utente (da sensori, AR o tocco)
//! e cosa ha visto la radio. Un AP non visto in un campione è un dato
//! ("nessuna copertura"), non un errore.

/// Posizione in metri in un sistema locale (0,0 = punto di partenza).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Position {
    pub x_m: f32,
    pub y_m: f32,
}

/// Da dove viene la posizione di un campione.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PositionSource {
    /// Indicata dall'utente toccando la mappa: la più affidabile.
    Manual,
    /// Tracciamento AR (ARCore).
    Ar,
    /// Contapassi + bussola (stima, deriva nel tempo).
    StepCompass,
    /// Interpolata tra due posizioni note lungo un tratto percorso.
    Interpolated,
}

/// Banda radio.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Band {
    Ghz2_4,
    Ghz5,
    Ghz6,
}

/// Un access point (BSSID) visto in un campione.
#[derive(Debug, Clone, PartialEq)]
pub struct Observation {
    pub bssid: [u8; 6],
    pub ssid: String,
    pub rssi_dbm: i16,
    pub frequency_mhz: u16,
    pub band: Band,
}

/// Un campione: posizione + tutto ciò che la radio ha visto in quell'istante.
#[derive(Debug, Clone, PartialEq)]
pub struct Sample {
    pub timestamp_ms: i64,
    pub position: Position,
    pub source: PositionSource,
    /// `true` se è una scansione completa; `false` se è solo l'AP connesso.
    pub full_scan: bool,
    pub observations: Vec<Observation>,
}

pub mod heatmap;
