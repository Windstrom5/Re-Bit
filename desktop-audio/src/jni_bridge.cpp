// JNI surface for com.windstrom5.rebit.desktop.audio.NativeAudio. Handles are raw pointers
// passed to Java as longs; Java owns their lifetime (open -> close). Native errors become
// IllegalStateException with a readable message.
//
// Threading contract (enforced on the Kotlin side): list / open / start / stop / close and
// the ASIO control panel run on one "audio control" thread (COM STA, as ASIO drivers
// expect); write / drain run on the playback thread; dec* and readTags on any thread (MTA).

#include <jni.h>
#include <windows.h>
#include <dpapi.h>

#include <string>
#include <vector>

#include "asio_output.h"
#include "com_util.h"
#include "mf_decoder.h"
#include "wasapi_output.h"

using namespace rebit;

namespace {

void throwJava(JNIEnv* env, const char* msg) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, msg);
}

std::wstring toWide(JNIEnv* env, jstring s) {
    if (!s) return L"";
    const jchar* chars = env->GetStringChars(s, nullptr);
    std::wstring w((const wchar_t*)chars, (size_t)env->GetStringLength(s));
    env->ReleaseStringChars(s, chars);
    return w;
}

std::string toAnsi(JNIEnv* env, jstring s) {
    std::wstring w = toWide(env, s);
    int n = WideCharToMultiByte(CP_ACP, 0, w.c_str(), -1, nullptr, 0, nullptr, nullptr);
    std::string a(n > 0 ? n - 1 : 0, '\0');
    if (n > 1) WideCharToMultiByte(CP_ACP, 0, w.c_str(), -1, &a[0], n, nullptr, nullptr);
    return a;
}

jstring toJava(JNIEnv* env, const std::wstring& w) { return env->NewString((const jchar*)w.c_str(), (jsize)w.size()); }

template <typename F>
auto guarded(JNIEnv* env, F f, decltype(f()) fallback) -> decltype(f()) {
    try {
        return f();
    } catch (const std::exception& e) {
        throwJava(env, e.what());
    } catch (...) {
        throwJava(env, "Native audio error");
    }
    return fallback;
}

Output* out(jlong h) { return reinterpret_cast<Output*>(h); }
MfDecoder* dec(jlong h) { return reinterpret_cast<MfDecoder*>(h); }

}  // namespace

#define FN(ret, name) JNIEXPORT ret JNICALL Java_com_windstrom5_rebit_desktop_audio_NativeAudio_##name

extern "C" {

FN(jstring, listDevices)(JNIEnv* env, jclass) {
    return guarded(env, [&] {
        ComScope com(true);
        std::wstring wasapi = wasapiListJson();
        std::wstring asio;
        try { asio = asioListJson(); } catch (...) { asio = L"[]"; }
        return toJava(env, L"{\"wasapi\":" + wasapi + L",\"asio\":" + asio + L"}");
    }, (jstring) nullptr);
}

FN(jlong, openWasapi)(JNIEnv* env, jclass, jstring id, jboolean exclusive, jint rate, jint bits, jint channels, jint bufferMs) {
    return guarded(env, [&] {
        ComScope com(true);
        return (jlong)openWasapi(toWide(env, id), exclusive == JNI_TRUE, rate, bits, channels, bufferMs);
    }, (jlong)0);
}

FN(jlong, openAsio)(JNIEnv* env, jclass, jstring driver, jint rate, jint bits, jint channels, jboolean dsd) {
    return guarded(env, [&] {
        ComScope com(true);
        return (jlong)openAsio(toAnsi(env, driver), rate, bits, channels, dsd == JNI_TRUE);
    }, (jlong)0);
}

FN(void, asioControlPanel)(JNIEnv* env, jclass, jstring driver) {
    guarded(env, [&] {
        ComScope com(true);
        asioControlPanel(toAnsi(env, driver));
        return 0;
    }, 0);
}

FN(jstring, describe)(JNIEnv* env, jclass, jlong h) {
    return guarded(env, [&] { return toJava(env, out(h)->describeJson()); }, (jstring) nullptr);
}

FN(void, start)(JNIEnv* env, jclass, jlong h) {
    guarded(env, [&] { out(h)->start(); return 0; }, 0);
}

FN(void, stop)(JNIEnv* env, jclass, jlong h) {
    guarded(env, [&] { out(h)->stop(); return 0; }, 0);
}

FN(void, close)(JNIEnv* env, jclass, jlong h) {
    guarded(env, [&] { delete out(h); return 0; }, 0);
}

// Unblocks a writer stuck on a full ring, from any thread, before close.
FN(void, abortWrites)(JNIEnv* env, jclass, jlong h) {
    guarded(env, [&] { out(h)->closeRing(); return 0; }, 0);
}

FN(void, setPaused)(JNIEnv* env, jclass, jlong h, jboolean paused) {
    out(h)->setPaused(paused == JNI_TRUE);
}

FN(void, flush)(JNIEnv* env, jclass, jlong h) {
    out(h)->flush();
}

FN(jint, write)(JNIEnv* env, jclass, jlong h, jbyteArray data, jint off, jint len) {
    return guarded(env, [&] {
        jbyte* p = env->GetByteArrayElements(data, nullptr);
        long long n = out(h)->write((const uint8_t*)p + off, (size_t)len);
        env->ReleaseByteArrayElements(data, p, JNI_ABORT);
        return (jint)n;
    }, (jint)-1);
}

FN(jboolean, drain)(JNIEnv* env, jclass, jlong h, jint timeoutMs) {
    return out(h)->drain(timeoutMs) ? JNI_TRUE : JNI_FALSE;
}

// [framesPlayed, underruns, bufferedFrames, resetRequested]
FN(jlongArray, stats)(JNIEnv* env, jclass, jlong h) {
    Output* o = out(h);
    jlong v[4] = {o->framesPlayed(), o->underruns(), o->bufferedFrames(), o->resetRequested() ? 1 : 0};
    jlongArray a = env->NewLongArray(4);
    env->SetLongArrayRegion(a, 0, 4, v);
    return a;
}

FN(jlong, decOpen)(JNIEnv* env, jclass, jstring path) {
    return guarded(env, [&] {
        ComScope com(false);
        auto* d = new MfDecoder();
        try {
            d->open(toWide(env, path));
        } catch (...) {
            delete d;
            throw;
        }
        return (jlong)d;
    }, (jlong)0);
}

// [rate, bits, channels, durationMs, lossless]
FN(jlongArray, decFormat)(JNIEnv* env, jclass, jlong h) {
    MfDecoder* d = dec(h);
    jlong v[5] = {d->rate, d->bits, d->channels, d->durationMs, d->lossless ? 1 : 0};
    jlongArray a = env->NewLongArray(5);
    env->SetLongArrayRegion(a, 0, 5, v);
    return a;
}

FN(jint, decRead)(JNIEnv* env, jclass, jlong h, jbyteArray buf, jint off, jint len) {
    return guarded(env, [&] {
        ComScope com(false);
        jbyte* p = env->GetByteArrayElements(buf, nullptr);
        int n = 0;
        try {
            n = dec(h)->read((uint8_t*)p + off, len);
        } catch (...) {
            env->ReleaseByteArrayElements(buf, p, JNI_ABORT);
            throw;
        }
        env->ReleaseByteArrayElements(buf, p, 0);
        return (jint)n;
    }, (jint)-1);
}

FN(void, decSeek)(JNIEnv* env, jclass, jlong h, jlong ms) {
    guarded(env, [&] { ComScope com(false); dec(h)->seek(ms); return 0; }, 0);
}

FN(void, decClose)(JNIEnv* env, jclass, jlong h) {
    delete dec(h);
}

FN(jstring, readTags)(JNIEnv* env, jclass, jstring path) {
    return guarded(env, [&] {
        ComScope com(false);
        return toJava(env, readTagsJson(toWide(env, path)));
    }, (jstring) nullptr);
}

// Windows DPAPI: encrypts with a key tied to the signed-in Windows user, for stored
// streaming tokens and keys. protect=false decrypts.
FN(jbyteArray, dpapi)(JNIEnv* env, jclass, jbyteArray data, jboolean protect) {
    jsize n = env->GetArrayLength(data);
    std::vector<BYTE> in((size_t)n);
    if (n) env->GetByteArrayRegion(data, 0, n, (jbyte*)in.data());
    DATA_BLOB src{(DWORD)n, in.data()}, dst{};
    BOOL ok = protect ? CryptProtectData(&src, L"Re:Bit", nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &dst)
                      : CryptUnprotectData(&src, nullptr, nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &dst);
    if (!ok) {
        throwJava(env, protect ? "Can't encrypt the credential" : "Can't decrypt the credential");
        return nullptr;
    }
    jbyteArray out = env->NewByteArray((jsize)dst.cbData);
    env->SetByteArrayRegion(out, 0, (jsize)dst.cbData, (const jbyte*)dst.pbData);
    LocalFree(dst.pbData);
    return out;
}

}  // extern "C"
