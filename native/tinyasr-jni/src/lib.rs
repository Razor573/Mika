extern crate tinyasr;

use jni::objects::{JClass, JFloatArray, JObjectArray, JString};
use jni::sys::{jint, jlong, jobjectArray, jstring};
use jni::JNIEnv;
use std::ffi::{CStr, CString};
use std::fs;
use std::os::raw::{c_char, c_float, c_int};

#[repr(C)]
struct TinyAsrModels {
    _private: [u8; 0],
}

#[repr(C)]
struct TinyAsrFile {
    _private: [u8; 0],
}

#[repr(C)]
struct TinyLidModel {
    _private: [u8; 0],
}

unsafe extern "C" {
    fn tinyasr_version() -> u32;
    fn tinyasr_load_file(
        asr_path: *const c_char,
        vad_path: *const c_char,
        err: *mut c_char,
        err_len: usize,
    ) -> *mut TinyAsrModels;
    fn tinyasr_free(m: *mut TinyAsrModels);
    fn tinyasr_set_threads(m: *mut TinyAsrModels, threads: u32);
    fn tinyasr_lang_count(m: *const TinyAsrModels) -> u32;
    fn tinyasr_lang(m: *const TinyAsrModels, i: u32) -> *const c_char;

    fn tinyasr_file_new(
        m: *const TinyAsrModels,
        lang: *const c_char,
        beam: u32,
        err: *mut c_char,
        err_len: usize,
    ) -> *mut TinyAsrFile;
    fn tinyasr_file_push(f: *mut TinyAsrFile, pcm: *const c_float, n: usize);
    fn tinyasr_file_finish(f: *mut TinyAsrFile);
    fn tinyasr_file_next(f: *mut TinyAsrFile) -> *const c_char;
    fn tinyasr_file_free(f: *mut TinyAsrFile);

    fn tinylid_load(model: *const u8, len: usize) -> *mut TinyLidModel;
    fn tinylid_free(m: *mut TinyLidModel);
    fn tinylid_set_threads(m: *mut TinyLidModel, threads: u32);
    fn tinylid_detect(
        m: *const TinyLidModel,
        audio: *const c_float,
        n: usize,
        candidates: *const c_char,
        lang_out: *mut c_char,
        lang_len: usize,
        p_out: *mut c_float,
    ) -> i32;
}

pub fn api_version() -> u32 {
    unsafe { tinyasr_version() }
}

pub fn transcribe_pcm_with_files(
    asr_path: &str,
    vad_path: &str,
    pcm: &[f32],
    lang: &str,
    beam: u32,
    threads: u32,
) -> Result<String, String> {
    let c_asr = CString::new(asr_path).map_err(|_| "invalid asr path".to_string())?;
    let c_vad = CString::new(vad_path).map_err(|_| "invalid vad path".to_string())?;
    let c_lang = CString::new(lang).map_err(|_| "invalid lang".to_string())?;
    let mut err_buf = [0u8; 512];
    let models = unsafe {
        tinyasr_load_file(
            c_asr.as_ptr(),
            c_vad.as_ptr(),
            err_buf.as_mut_ptr() as *mut c_char,
            err_buf.len(),
        )
    };
    if models.is_null() {
        let msg = unsafe { CStr::from_ptr(err_buf.as_ptr() as *const c_char) }
            .to_string_lossy()
            .into_owned();
        return Err(if msg.is_empty() { "tinyasr_load_file failed".into() } else { msg });
    }
    if threads > 1 {
        unsafe { tinyasr_set_threads(models, threads) };
    }
    let result = transcribe_with_handle(models, pcm, &c_lang, beam);
    unsafe { tinyasr_free(models) };
    result
}

fn transcribe_with_handle(
    models: *const TinyAsrModels,
    pcm: &[f32],
    c_lang: &CString,
    beam: u32,
) -> Result<String, String> {
    let mut err_buf = [0u8; 512];
    let file_ctx = unsafe {
        tinyasr_file_new(
            models,
            c_lang.as_ptr(),
            beam,
            err_buf.as_mut_ptr() as *mut c_char,
            err_buf.len(),
        )
    };
    if file_ctx.is_null() {
        let msg = unsafe { CStr::from_ptr(err_buf.as_ptr() as *const c_char) }
            .to_string_lossy()
            .into_owned();
        return Err(if msg.is_empty() { "tinyasr_file_new failed".into() } else { msg });
    }

    let mut chunks_json = Vec::new();
    let chunk_size = 16_000 * 5;
    for chunk in pcm.chunks(chunk_size) {
        unsafe { tinyasr_file_push(file_ctx, chunk.as_ptr(), chunk.len()) };
        loop {
            let ptr = unsafe { tinyasr_file_next(file_ctx) };
            if ptr.is_null() {
                break;
            }
            let s = unsafe { CStr::from_ptr(ptr) }.to_string_lossy().into_owned();
            if !s.is_empty() {
                chunks_json.push(s);
            }
        }
    }
    unsafe { tinyasr_file_finish(file_ctx) };
    loop {
        let ptr = unsafe { tinyasr_file_next(file_ctx) };
        if ptr.is_null() {
            break;
        }
        let s = unsafe { CStr::from_ptr(ptr) }.to_string_lossy().into_owned();
        if !s.is_empty() {
            chunks_json.push(s);
        }
    }
    unsafe { tinyasr_file_free(file_ctx) };

    let mut joined = String::from("[");
    for (idx, chunk) in chunks_json.iter().enumerate() {
        if idx > 0 {
            joined.push(',');
        }
        joined.push_str(chunk);
    }
    joined.push(']');
    Ok(joined)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_wangzan101_mika_voice_ondevice_TinyAsrNative_nativeVersion(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    api_version() as jint
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_wangzan101_mika_voice_ondevice_TinyAsrNative_nativeLoadModel(
    mut env: JNIEnv,
    _class: JClass,
    asr_path: JString,
    vad_path: JString,
    threads: jint,
) -> jlong {
    let asr: String = match env.get_string(&asr_path) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    let vad: String = match env.get_string(&vad_path) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    let c_asr = match CString::new(asr) {
        Ok(c) => c,
        Err(_) => return 0,
    };
    let c_vad = match CString::new(vad) {
        Ok(c) => c,
        Err(_) => return 0,
    };
    let mut err_buf = [0u8; 512];
    let handle = unsafe {
        tinyasr_load_file(
            c_asr.as_ptr(),
            c_vad.as_ptr(),
            err_buf.as_mut_ptr() as *mut c_char,
            err_buf.len(),
        )
    };
    if handle.is_null() {
        return 0;
    }
    if threads > 1 {
        unsafe { tinyasr_set_threads(handle, threads as u32) };
    }
    handle as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_wangzan101_mika_voice_ondevice_TinyAsrNative_nativeModelLanguages(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jobjectArray {
    let str_class = match env.find_class("java/lang/String") {
        Ok(c) => c,
        Err(_) => return std::ptr::null_mut(),
    };
    if handle == 0 {
        return env
            .new_object_array(0, str_class, env.new_string("").unwrap())
            .map(JObjectArray::into_raw)
            .unwrap_or(std::ptr::null_mut());
    }
    let models = handle as *const TinyAsrModels;
    let count = unsafe { tinyasr_lang_count(models) } as i32;
    let empty = match env.new_string("") {
        Ok(s) => s,
        Err(_) => return std::ptr::null_mut(),
    };
    let arr = match env.new_object_array(count, str_class, empty) {
        Ok(a) => a,
        Err(_) => return std::ptr::null_mut(),
    };
    for i in 0..count {
        let ptr = unsafe { tinyasr_lang(models, i as u32) };
        if !ptr.is_null() {
            let lang = unsafe { CStr::from_ptr(ptr) }.to_string_lossy();
            if let Ok(jstr) = env.new_string(lang.as_ref()) {
                let _ = env.set_object_array_element(&arr, i, jstr);
            }
        }
    }
    arr.into_raw()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_wangzan101_mika_voice_ondevice_TinyAsrNative_nativeTranscribeFile(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    pcm: JFloatArray,
    lang: JString,
    beam: jint,
) -> jstring {
    if handle == 0 {
        return env.new_string("[]").map(JString::into_raw).unwrap_or(std::ptr::null_mut());
    }
    let lang_str: String = match env.get_string(&lang) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let c_lang = match CString::new(lang_str) {
        Ok(c) => c,
        Err(_) => return std::ptr::null_mut(),
    };
    let len = match env.get_array_length(&pcm) {
        Ok(n) if n > 0 => n as usize,
        _ => return env.new_string("[]").map(JString::into_raw).unwrap_or(std::ptr::null_mut()),
    };
    let mut buf = vec![0f32; len];
    if env.get_float_array_region(&pcm, 0, &mut buf).is_err() {
        return std::ptr::null_mut();
    }
    let models = handle as *const TinyAsrModels;
    let out = transcribe_with_handle(models, &buf, &c_lang, beam.max(0) as u32)
        .unwrap_or_else(|_| "[]".to_string());
    env.new_string(out).map(JString::into_raw).unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_wangzan101_mika_voice_ondevice_TinyAsrNative_nativeFreeModel(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        unsafe { tinyasr_free(handle as *mut TinyAsrModels) };
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_wangzan101_mika_voice_ondevice_TinyAsrNative_nativeLoadLid(
    mut env: JNIEnv,
    _class: JClass,
    lid_path: JString,
    threads: jint,
) -> jlong {
    let path: String = match env.get_string(&lid_path) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    let bytes = match fs::read(&path) {
        Ok(b) => b,
        Err(_) => return 0,
    };
    let handle = unsafe { tinylid_load(bytes.as_ptr(), bytes.len()) };
    if handle.is_null() {
        return 0;
    }
    if threads > 1 {
        unsafe { tinylid_set_threads(handle, threads as u32) };
    }
    handle as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_wangzan101_mika_voice_ondevice_TinyAsrNative_nativeDetectLanguage(
    mut env: JNIEnv,
    _class: JClass,
    lid_handle: jlong,
    pcm: JFloatArray,
    candidates: JString,
) -> jstring {
    if lid_handle == 0 {
        return env.new_string("").map(JString::into_raw).unwrap_or(std::ptr::null_mut());
    }
    let cand_str: String = match env.get_string(&candidates) {
        Ok(s) => s.into(),
        Err(_) => String::new(),
    };
    let c_cand = CString::new(cand_str).ok();
    let len = match env.get_array_length(&pcm) {
        Ok(n) if n > 0 => n as usize,
        _ => return env.new_string("").map(JString::into_raw).unwrap_or(std::ptr::null_mut()),
    };
    let mut buf = vec![0f32; len];
    if env.get_float_array_region(&pcm, 0, &mut buf).is_err() {
        return env.new_string("").map(JString::into_raw).unwrap_or(std::ptr::null_mut());
    }
    let mut lang_out = [0u8; 32];
    let mut prob: c_float = 0.0;
    let rc: c_int = unsafe {
        tinylid_detect(
            lid_handle as *const TinyLidModel,
            buf.as_ptr(),
            buf.len(),
            c_cand.as_ref().map_or(std::ptr::null(), |c| c.as_ptr()),
            lang_out.as_mut_ptr() as *mut c_char,
            lang_out.len(),
            &mut prob,
        )
    };
    let detected = if rc == 1 {
        unsafe { CStr::from_ptr(lang_out.as_ptr() as *const c_char) }
            .to_string_lossy()
            .into_owned()
    } else {
        String::new()
    };
    env.new_string(detected).map(JString::into_raw).unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_wangzan101_mika_voice_ondevice_TinyAsrNative_nativeFreeLid(
    _env: JNIEnv,
    _class: JClass,
    lid_handle: jlong,
) {
    if lid_handle != 0 {
        unsafe { tinylid_free(lid_handle as *mut TinyLidModel) };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tinyasr_c_api_version_is_at_least_10() {
        assert!(api_version() >= 10);
    }
}
