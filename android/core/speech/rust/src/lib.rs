//! What app.coco.core.speech.TinyAsr calls. A handle is a pointer that Kotlin gives back once, to `free` or `finish`.
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::{Arc, Mutex};

use jni::JNIEnv;
use jni::objects::{JClass, JShortArray, JString};
use jni::sys::{jboolean, jint, jlong, jstring};
use tinyasr::{Event, Files, Models, Options, Session, Word};

/// Somebody speaking. The session borrows from the models, which it keeps alive.
struct Speech {
    session: Session<'static>, // before `_models`: dropped first
    _models: Arc<Models>,
    sure: String,
    open: String,
}

impl Speech {
    fn take(&mut self, events: Vec<Event>) {
        for e in events {
            match e {
                Event::Commit(words) => {
                    join(&mut self.sure, &words);
                    self.open.clear();
                }
                Event::Replace(words) => {
                    self.sure.clear();
                    join(&mut self.sure, &words);
                    self.open.clear();
                }
                Event::Partial { open, tail } => {
                    self.open.clear();
                    join(&mut self.open, &open);
                    join(&mut self.open, &tail);
                }
                _ => {}
            }
        }
    }

    fn text(&self) -> String {
        match (self.sure.is_empty(), self.open.is_empty()) {
            (_, true) => self.sure.clone(),
            (true, _) => self.open.clone(),
            _ => format!("{} {}", self.sure, self.open),
        }
    }
}

fn join(to: &mut String, words: &[Word]) {
    for w in words {
        if !to.is_empty() && !w.join {
            to.push(' ');
        }
        to.push_str(&w.text);
    }
}

/// Runs `f`; what goes wrong in it is thrown in Kotlin, and `or` returned.
fn guard<T>(env: &mut JNIEnv, or: T, f: impl FnOnce(&mut JNIEnv) -> Result<T, String>) -> T {
    let result = catch_unwind(AssertUnwindSafe(|| f(env))).unwrap_or_else(|_| Err("the recognizer failed".into()));
    result.unwrap_or_else(|message| {
        if !env.exception_check().unwrap_or(true) {
            let _ = env.throw_new("java/lang/IllegalStateException", message);
        }
        or
    })
}

fn said<E: std::fmt::Display>(e: E) -> String {
    e.to_string()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_coco_core_speech_TinyAsr_load(mut env: JNIEnv, _: JClass, asr: JString, vad: JString, threads: jint) -> jlong {
    guard(&mut env, 0, |env| {
        let mut read = |path: &JString| -> Result<Vec<u8>, String> {
            let path: String = env.get_string(path).map_err(said)?.into();
            std::fs::read(path).map_err(said)
        };
        let (asr, vad) = (read(&asr)?, read(&vad)?);
        let mut models = Models::load(Files { asr: &asr, vad: &vad })?;
        models.set_threads(threads.max(1) as usize);
        Ok(Box::into_raw(Box::new(Arc::new(models))) as jlong)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_coco_core_speech_TinyAsr_free(_: JNIEnv, _: JClass, models: jlong) {
    drop(unsafe { Box::from_raw(models as *mut Arc<Models>) });
}

/// `languages`: comma-separated codes of the model. `quick`: sooner, with less searching for the likeliest words.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_coco_core_speech_TinyAsr_start(mut env: JNIEnv, _: JClass, models: jlong, languages: JString, quick: jboolean) -> jlong {
    guard(&mut env, 0, |env| {
        let languages: String = env.get_string(&languages).map_err(said)?.into();
        let models = unsafe { &*(models as *const Arc<Models>) }.clone();
        let known = models.langs();
        let wanted: Vec<&str> = languages.split(',').filter(|l| known.contains(l)).collect();
        if wanted.is_empty() {
            return Err(format!("this pack doesn't know {languages}"));
        }
        // The Arc in the same Speech outlives the session, and the models don't move inside it.
        let borrowed: &'static Models = unsafe { &*Arc::as_ptr(&models) };
        let mut options = Options { start_lang: wanted[0].into(), ..Options::default() };
        if quick != 0 {
            options.beam = 1;
        }
        let session = Session::new(borrowed, &wanted, options);
        Ok(Box::into_raw(Box::new(Mutex::new(Speech { session, _models: models, sure: String::new(), open: String::new() }))) as jlong)
    })
}

/// 16 kHz mono. Returns all that was understood so far; the end of it may still change.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_coco_core_speech_TinyAsr_hear(mut env: JNIEnv, _: JClass, speech: jlong, pcm: JShortArray, count: jint) -> jstring {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let mut samples = vec![0i16; count.max(0) as usize];
        env.get_short_array_region(&pcm, 0, &mut samples).map_err(said)?;
        let samples: Vec<f32> = samples.iter().map(|s| *s as f32 / 32768.0).collect();
        let mut speech = unsafe { &*(speech as *const Mutex<Speech>) }.lock().map_err(said)?;
        let events = speech.session.push(&samples);
        speech.take(events);
        Ok(env.new_string(speech.text()).map_err(said)?.into_raw())
    })
}

/// The end: all that was said. The handle is gone.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_coco_core_speech_TinyAsr_finish(mut env: JNIEnv, _: JClass, speech: jlong) -> jstring {
    let speech = unsafe { Box::from_raw(speech as *mut Mutex<Speech>) };
    guard(&mut env, std::ptr::null_mut(), |env| {
        let mut speech = speech.into_inner().map_err(said)?;
        let events = speech.session.finish();
        speech.take(events);
        Ok(env.new_string(speech.text()).map_err(said)?.into_raw())
    })
}
