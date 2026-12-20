//! Mappa di calore da misure puntuali.
//!
//! Regola di progetto: **la mappa non inventa**. Una cella riceve un valore solo se
//! c'è almeno una misura entro `max_dist_m`; altrimenti resta "non misurata" (NaN).
//! Dentro quel raggio il valore è una media pesata per l'inverso della distanza (IDW).

/// Una misura: posizione in metri e valore (per esempio dBm).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Point {
    pub x: f32,
    pub y: f32,
    pub value: f32,
}

/// Parametri del calcolo.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Params {
    /// Lato della cella, in metri.
    pub cell_m: f32,
    /// Oltre questa distanza dalla misura più vicina la cella è "non misurata".
    pub max_dist_m: f32,
    /// Esponente IDW: più alto = ogni misura conta di più vicino a sé.
    pub power: f32,
    /// Bordo aggiunto attorno alle misure, in metri.
    pub margin_m: f32,
}

impl Default for Params {
    fn default() -> Self {
        Self { cell_m: 0.25, max_dist_m: 1.5, power: 2.0, margin_m: 1.0 }
    }
}

/// Griglia risultante. La cella (c, r) copre
/// `[x0 + c*cell, x0 + (c+1)*cell) × [y0 + r*cell, y0 + (r+1)*cell)`.
#[derive(Debug, Clone, PartialEq)]
pub struct Grid {
    pub x0: f32,
    pub y0: f32,
    pub cell_m: f32,
    pub cols: usize,
    pub rows: usize,
    /// Valori riga per riga; `f32::NAN` = non misurato.
    pub values: Vec<f32>,
}

impl Grid {
    pub fn get(&self, col: usize, row: usize) -> f32 {
        self.values[row * self.cols + col]
    }

    /// Quota di celle con un valore (0..1).
    pub fn coverage(&self) -> f32 {
        if self.values.is_empty() {
            return 0.0;
        }
        self.values.iter().filter(|v| !v.is_nan()).count() as f32 / self.values.len() as f32
    }
}

/// Limite di sicurezza sulle dimensioni della griglia (celle).
const MAX_CELLS: usize = 400_000;

/// Calcola la mappa di calore. Senza misure restituisce una griglia vuota.
pub fn compute(points: &[Point], p: &Params) -> Grid {
    let pts: Vec<Point> = points
        .iter()
        .copied()
        .filter(|q| q.x.is_finite() && q.y.is_finite() && q.value.is_finite())
        .collect();
    if pts.is_empty() || !(p.cell_m > 0.0) {
        return Grid { x0: 0.0, y0: 0.0, cell_m: p.cell_m, cols: 0, rows: 0, values: Vec::new() };
    }

    let (mut min_x, mut max_x, mut min_y, mut max_y) = (f32::MAX, f32::MIN, f32::MAX, f32::MIN);
    for q in &pts {
        min_x = min_x.min(q.x);
        max_x = max_x.max(q.x);
        min_y = min_y.min(q.y);
        max_y = max_y.max(q.y);
    }
    let mut cell = p.cell_m;
    let x0 = min_x - p.margin_m;
    let y0 = min_y - p.margin_m;
    let w = max_x - min_x + 2.0 * p.margin_m;
    let h = max_y - min_y + 2.0 * p.margin_m;
    // area enorme (dati sbagliati): allarga le celle invece di esaurire la memoria
    while ((w / cell).ceil() as usize).saturating_mul((h / cell).ceil() as usize) > MAX_CELLS {
        cell *= 2.0;
    }
    let cols = ((w / cell).ceil() as usize).max(1);
    let rows = ((h / cell).ceil() as usize).max(1);

    let max_d2 = p.max_dist_m * p.max_dist_m;
    let half_power = p.power / 2.0;
    let mut values = vec![f32::NAN; cols * rows];

    for r in 0..rows {
        let cy = y0 + (r as f32 + 0.5) * cell;
        for c in 0..cols {
            let cx = x0 + (c as f32 + 0.5) * cell;
            let (mut num, mut den, mut nearest) = (0.0f64, 0.0f64, f32::MAX);
            let mut exact = None;
            for q in &pts {
                let d2 = (q.x - cx).powi(2) + (q.y - cy).powi(2);
                nearest = nearest.min(d2);
                if d2 > max_d2 * 4.0 {
                    continue; // troppo lontana per contare
                }
                if d2 < 1e-6 {
                    exact = Some(q.value);
                    break;
                }
                let wgt = 1.0 / (d2 as f64).powf(half_power as f64);
                num += wgt * q.value as f64;
                den += wgt;
            }
            if let Some(v) = exact {
                values[r * cols + c] = v;
            } else if nearest <= max_d2 && den > 0.0 {
                values[r * cols + c] = (num / den) as f32;
            }
        }
    }

    Grid { x0, y0, cell_m: cell, cols, rows, values }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pt(x: f32, y: f32, v: f32) -> Point {
        Point { x, y, value: v }
    }

    #[test]
    fn senza_misure_griglia_vuota() {
        let g = compute(&[], &Params::default());
        assert_eq!(g.cols * g.rows, 0);
    }

    #[test]
    fn lontano_dalle_misure_resta_non_misurato() {
        let g = compute(&[pt(0.0, 0.0, -50.0), pt(10.0, 0.0, -70.0)], &Params::default());
        // la cella a metà strada (5 m) è oltre 1,5 m da entrambe
        let col = ((5.0 - g.x0) / g.cell_m) as usize;
        let row = ((0.0 - g.y0) / g.cell_m) as usize;
        assert!(g.get(col, row).is_nan());
        assert!(g.coverage() > 0.0 && g.coverage() < 0.5);
    }

    #[test]
    fn vicino_a_una_misura_vale_quasi_quella() {
        let g = compute(&[pt(0.0, 0.0, -40.0), pt(3.0, 0.0, -80.0)], &Params::default());
        let col = ((0.1 - g.x0) / g.cell_m) as usize;
        let row = ((0.0 - g.y0) / g.cell_m) as usize;
        let v = g.get(col, row);
        assert!(v > -45.0 && v <= -40.0, "valore {v}");
    }

    #[test]
    fn tra_due_misure_il_valore_sta_in_mezzo() {
        let g = compute(&[pt(0.0, 0.0, -40.0), pt(2.0, 0.0, -60.0)], &Params::default());
        for c in 0..g.cols {
            for r in 0..g.rows {
                let v = g.get(c, r);
                if !v.is_nan() {
                    assert!((-60.0..=-40.0).contains(&v), "fuori intervallo: {v}");
                }
            }
        }
    }

    #[test]
    fn valori_non_validi_ignorati() {
        let g = compute(&[pt(f32::NAN, 0.0, -40.0), pt(0.0, 0.0, f32::INFINITY), pt(1.0, 1.0, -55.0)], &Params::default());
        assert!(g.values.iter().filter(|v| !v.is_nan()).all(|v| (*v - -55.0).abs() < 1e-3));
    }

    #[test]
    fn area_enorme_non_esaurisce_la_memoria() {
        let g = compute(&[pt(0.0, 0.0, -40.0), pt(5000.0, 5000.0, -60.0)], &Params::default());
        assert!(g.cols * g.rows <= MAX_CELLS);
    }
}
