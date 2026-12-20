//! Calcola la mappa di calore da un CSV di rilievo esportato dall'app
//! (righe "connesso" con x_m, y_m, rssi_dbm) e la scrive come griglia testuale.
//!
//! Uso: cargo run -p easysignal-core --example heatmap_csv -- rilievo.csv griglia.txt

use easysignal_core::heatmap::{compute, Params, Point};
use std::io::Write;

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let (input, output) = (&args[1], &args[2]);
    let text = std::fs::read_to_string(input).expect("lettura CSV");
    let mut lines = text.lines();
    let header: Vec<&str> = lines.next().unwrap_or("").split(',').collect();
    let col = |name: &str| header.iter().position(|h| *h == name).expect(name);
    let (ct, cx, cy, cr) = (col("tipo"), col("x_m"), col("y_m"), col("rssi_dbm"));
    let pts: Vec<Point> = lines
        .map(|l| l.split(',').collect::<Vec<_>>())
        .filter(|f| f.len() > cr && f[ct] == "connesso")
        .filter_map(|f| Some(Point { x: f[cx].parse().ok()?, y: f[cy].parse().ok()?, value: f[cr].parse().ok()? }))
        .collect();
    let g = compute(&pts, &Params::default());
    let mut out = std::fs::File::create(output).expect("scrittura");
    writeln!(out, "{} {} {} {} {}", g.x0, g.y0, g.cell_m, g.cols, g.rows).unwrap();
    for r in 0..g.rows {
        let row: Vec<String> = (0..g.cols).map(|c| { let v = g.get(c, r); if v.is_nan() { "nan".into() } else { format!("{v:.1}") } }).collect();
        writeln!(out, "{}", row.join(" ")).unwrap();
    }
    eprintln!("{} misure → griglia {}x{} celle da {} m, misurato {:.0}%", pts.len(), g.cols, g.rows, g.cell_m, g.coverage() * 100.0);
}
