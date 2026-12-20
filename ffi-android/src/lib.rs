//! Funzioni JNI chiamate da `app.easysignal.NativeCore` (Kotlin).

use easysignal_core::heatmap::{compute, Params, Point};
use jni::objects::{JClass, JFloatArray};
use jni::sys::{jfloat, jfloatArray};
use jni::JNIEnv;

/// `NativeCore.heatmap(xs, ys, values, cell, maxDist, power, margin): FloatArray`
///
/// Restituisce `[x0, y0, cell, cols, rows, v0, v1, ...]`, valori riga per riga, NaN = non misurato.
/// In caso di errore restituisce un array vuoto (o null se non si può nemmeno crearlo).
#[no_mangle]
pub extern "system" fn Java_app_easysignal_NativeCore_heatmap<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    xs: JFloatArray<'l>,
    ys: JFloatArray<'l>,
    values: JFloatArray<'l>,
    cell: jfloat,
    max_dist: jfloat,
    power: jfloat,
    margin: jfloat,
) -> jfloatArray {
    let result = (|| -> jni::errors::Result<Vec<f32>> {
        let n = env.get_array_length(&xs)? as usize;
        if env.get_array_length(&ys)? as usize != n || env.get_array_length(&values)? as usize != n {
            return Ok(Vec::new());
        }
        let (mut x, mut y, mut v) = (vec![0f32; n], vec![0f32; n], vec![0f32; n]);
        env.get_float_array_region(&xs, 0, &mut x)?;
        env.get_float_array_region(&ys, 0, &mut y)?;
        env.get_float_array_region(&values, 0, &mut v)?;
        let pts: Vec<Point> = (0..n).map(|i| Point { x: x[i], y: y[i], value: v[i] }).collect();
        let g = compute(&pts, &Params { cell_m: cell, max_dist_m: max_dist, power, margin_m: margin });
        let mut out = Vec::with_capacity(5 + g.values.len());
        out.extend_from_slice(&[g.x0, g.y0, g.cell_m, g.cols as f32, g.rows as f32]);
        out.extend_from_slice(&g.values);
        Ok(out)
    })()
    .unwrap_or_default();

    match env.new_float_array(result.len() as i32) {
        Ok(arr) => {
            let _ = env.set_float_array_region(&arr, 0, &result);
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}
