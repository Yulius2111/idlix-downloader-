//! Torrent/download engine removed: every non-filter export answers without doing anything.
#![allow(unused_imports, unused_mut, non_snake_case)]
use jni::objects::{JByteArray, JByteBuffer, JClass, JObject, JShortArray, JString};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;

fn reply(env: &mut JNIEnv, out: &str) -> jstring {
    env.new_string(out).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

const OK: &str = r#"{"ok":true,"torrents":[],"downloads":[],"jobs":[],"value":[]}"#;
const GONE: &str = r#"{"ok":false,"code":"UNSUPPORTED","message":"Downloads were removed from this build."}"#;

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeInit(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString, _a2: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeShutdown(mut env: JNIEnv, _c: JClass) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetDebridToken(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeAddDebridTorrent(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridJobAction(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridChooseFiles(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridToTorrent(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridRefreshLink(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridCheck(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridSignInStart(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridSignInPoll(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridSignInCancel(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridCheckKey(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDebridAccount(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeResolveMetadata(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: jlong) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeResolveActivity(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeCancelResolve(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeAddTorrent(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeTakeOver(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JObject) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeCancelTakeOver(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeTakeOverDownload(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JObject) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeTakeOversWaiting(mut env: JNIEnv, _c: JClass) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeListTorrents(mut env: JNIEnv, _c: JClass) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeGetDetail(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativePause(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeResume(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeResumeAnyway(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeRecheck(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeDelete(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: jboolean) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetIncludedFiles(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetFilePriorities(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeRemoveFiles(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeReannounce(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeAddTrackers(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeRemoveTracker(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeExportTorrent(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetGlobalLimits(mut env: JNIEnv, _c: JClass, _a0: jlong, _a1: jlong) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeApplyConfig(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeGetEffectiveConfig(mut env: JNIEnv, _c: JClass) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetTransfersAllowed(mut env: JNIEnv, _c: JClass, _a0: jboolean, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetNetworkMetered(mut env: JNIEnv, _c: JClass, _a0: jboolean) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetNetworkOff(mut env: JNIEnv, _c: JClass, _a0: jboolean) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeNetworkChanged(mut env: JNIEnv, _c: JClass) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetBoostNetwork(mut env: JNIEnv, _c: JClass, _a0: jlong) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetBoostLimit(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeResetBoostCount(mut env: JNIEnv, _c: JClass) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeBoostStatus(mut env: JNIEnv, _c: JClass) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeGetPieceBitfield(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JByteBuffer) -> jint {
    -1
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetTorrentLimits(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeMoveStorage(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetHealth(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeReleaseToHealth(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeScanFileHealth(mut env: JNIEnv, _c: JClass) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeFileHealth(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeResolveFiles(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString, _a2: JString, _a3: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeStreamUrl(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: jint) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeProbeUrl(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString, _a2: jlong) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeAddDownload(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativePauseDownload(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeResumeDownload(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeResumeDownloadAnyway(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeResolveExistingDownload(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeRetryDownload(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeRemoveDownload(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: jboolean) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeCancelDownload(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeRefreshDownloadUrl(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString, _a2: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSetDownloadLimits(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeAllowLanHost(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeProbeStream(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JString, _a2: jlong) -> jstring {
    reply(&mut env, GONE)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeFinishMux(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: jboolean, _a2: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeMuxProgress(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: jint) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeMp3Open(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: jint, _a2: jint, _a3: jint, _a4: JString, _a5: JString, _a6: JByteArray) -> jlong {
    0
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeMp3Encode(mut env: JNIEnv, _c: JClass, _a0: jlong, _a1: JShortArray, _a2: jint) -> jint {
    -1
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeMp3Finish(mut env: JNIEnv, _c: JClass, _a0: jlong) -> jint {
    -1
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeMp3Abort(mut env: JNIEnv, _c: JClass, _a0: jlong) {
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeOpusOpen(mut env: JNIEnv, _c: JClass, _a0: JString, _a1: JByteArray, _a2: JString, _a3: JString, _a4: JByteArray, _a5: JString) -> jlong {
    0
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeOpusWrite(mut env: JNIEnv, _c: JClass, _a0: jlong, _a1: JByteArray) -> jint {
    -1
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeOpusFinish(mut env: JNIEnv, _c: JClass, _a0: jlong) -> jint {
    -1
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeOpusAbort(mut env: JNIEnv, _c: JClass, _a0: jlong) {
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeSortPreview(mut env: JNIEnv, _c: JClass, _a0: JString) -> jstring {
    reply(&mut env, OK)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_engine_NativeCore_nativeVersion(mut env: JNIEnv, _c: JClass) -> jstring {
    reply(&mut env, OK)
}
