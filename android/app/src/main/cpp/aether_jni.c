/*
 * JNI shim for the optional Aether (Cloudflare WARP) backend.
 *
 * Aether ships a stable C ABI in `aether/src/ffi.rs` (AGPL-3.0-only)
 * and builds as a cdylib (`libaether.so`). This file is the only
 * native glue Unbar adds: it forwards the JSON-in/JSON-out calls to
 * that FFI and converts the returned C string into a Java value.
 *
 * The declarations below mirror the pinned upstream revision
 * (see AETHER_INTEGRATION.md). Aether does not ship a C header, so
 * they are declared here rather than included:
 *
 *   char *aether_version(void);
 *   char *aether_core_start(const char *arguments_json);
 *   char *aether_job_poll(uint64_t id);
 *   char *aether_job_cancel(uint64_t id);
 *   char *aether_job_free(uint64_t id);
 *   void  aether_string_free(char *raw);
 *
 * Every returned string is owned by Rust and must be released with
 * aether_string_free() after it has been copied into the JVM.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS FILE LOADS Aether INSTEAD OF LINKING IT
 * ---------------------------------------------------------------------------
 *
 * `libaether.so` is NOT a link-time dependency of this library. It is
 * opened with dlopen() and its six entry points are resolved with
 * dlsym() the first time they are needed. Three reasons:
 *
 *  1. The optional backend must never be able to break the build of
 *     the app itself. Unbar supports Android API 21 and its own
 *     ndk-build runs at `APP_PLATFORM := android-21`; Aether is built
 *     at the app's own minimum API level (see
 *     AETHER_INTEGRATION.md, section 6.3). Linking a prebuilt into
 *     the ndk-build application would tie the two API levels
 *     together, and ndk-build refuses to link a prebuilt that was
 *     built for a newer API level than APP_PLATFORM. With dlopen()
 *     the app's native build never mentions Aether at all: a build
 *     with the library, a build without it, and a build where it was
 *     built for another API level all behave the same way here.
 *
 *  2. A device older than the library's API level cannot load it at
 *     all (the Android linker refuses a library that needs a newer
 *     API than the device provides). dlopen() fails cleanly on such
 *     a device, and the app reports the backend as unavailable
 *     instead of crashing.
 *
 *  3. A library that does not export the expected entry points is
 *     reported as an error, not as a crash at load time.
 *
 * The library is looked up by its bare name, exactly like
 * System.loadLibrary() does: the linker finds it in the APK's own
 * native library directory, which is in the app's own namespace.
 *
 * ---------------------------------------------------------------------------
 * WHY THE REPLIES ARE BYTE ARRAYS AND NOT Java Strings
 * ---------------------------------------------------------------------------
 *
 * Aether's replies are Rust `String`s, i.e. standard UTF-8. The JNI
 * function NewStringUTF() does NOT take standard UTF-8: it expects
 * the JNI "modified UTF-8", in which a code point outside the Basic
 * Multilingual Plane is encoded as a six-byte surrogate pair
 * instead of the standard four-byte sequence. Handing it a standard
 * four-byte sequence produces a mangled string.
 *
 * So the raw UTF-8 bytes are returned as a Java byte[] and decoded
 * on the Kotlin side with String(bytes, Charsets.UTF_8), which is
 * exact for every input. The same applies in the other direction:
 * the argument list is passed in as UTF-8 bytes instead of through
 * GetStringUTFChars(), which would apply the modified-UTF-8
 * conversion to the caller's string.
 *
 * The byte arrays are immutable copies; the Rust-owned string is
 * always released with aether_string_free() before this function
 * returns.
 */

#include <jni.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef char *(*aether_version_fn)(void);
typedef char *(*aether_core_start_fn)(const char *arguments);
typedef char *(*aether_job_poll_fn)(uint64_t id);
typedef char *(*aether_job_cancel_fn)(uint64_t id);
typedef char *(*aether_job_free_fn)(uint64_t id);
typedef void (*aether_string_free_fn)(char *raw);

typedef struct {
    void *handle;
    aether_version_fn version;
    aether_core_start_fn core_start;
    aether_job_poll_fn job_poll;
    aether_job_cancel_fn job_cancel;
    aether_job_free_fn job_free;
    aether_string_free_fn string_free;
} aether_api;

static aether_api g_api;
static int g_state; /* 0 = not tried yet, 1 = loaded, -1 = unavailable */
static char g_reason[256];
static pthread_once_t g_once = PTHREAD_ONCE_INIT;

/*
 * Copy a resolved symbol into a function pointer. The object-to-
 * function pointer conversion is not expressible in C, so POSIX's
 * recommended way — memcpy through a void * — is used here.
 */
static int take_symbol(void *handle, const char *name, void *slot) {
    void *symbol = dlsym(handle, name);
    if (symbol == NULL) {
        return 0;
    }
    memcpy(slot, &symbol, sizeof(symbol));
    return 1;
}

static void load_aether(void) {
    void *handle = dlopen("libaether.so", RTLD_NOW | RTLD_LOCAL);
    if (handle == NULL) {
        const char *why = dlerror();
        snprintf(g_reason, sizeof(g_reason), "libaether.so could not be loaded: %s",
                 why != NULL ? why : "unknown error");
        g_state = -1;
        return;
    }

    int complete = 1;
    complete &= take_symbol(handle, "aether_version", &g_api.version);
    complete &= take_symbol(handle, "aether_core_start", &g_api.core_start);
    complete &= take_symbol(handle, "aether_job_poll", &g_api.job_poll);
    complete &= take_symbol(handle, "aether_job_cancel", &g_api.job_cancel);
    complete &= take_symbol(handle, "aether_job_free", &g_api.job_free);
    complete &= take_symbol(handle, "aether_string_free", &g_api.string_free);

    if (!complete) {
        snprintf(g_reason, sizeof(g_reason),
                 "libaether.so does not export the expected Aether FFI");
        dlclose(handle);
        g_state = -1;
        return;
    }

    g_api.handle = handle;
    g_state = 1;
}

/* The loaded library, or NULL when it is not available on this device. */
static const aether_api *api(void) {
    pthread_once(&g_once, load_aether);
    return g_state == 1 ? &g_api : NULL;
}

/* Why the library is not available (empty when it is). */
static const char *reason(void) {
    pthread_once(&g_once, load_aether);
    return g_state == 1 ? "" : g_reason;
}

/* Copy a C string into a new Java byte array (raw UTF-8 bytes). */
static jbyteArray to_byte_array(JNIEnv *env, const char *text) {
    size_t length = strlen(text);
    jbyteArray out = (*env)->NewByteArray(env, (jsize)length);
    if (out == NULL) {
        return NULL; /* an OutOfMemoryError is pending */
    }
    if (length > 0) {
        (*env)->SetByteArrayRegion(env, out, 0, (jsize)length, (const jbyte *)text);
    }
    return out;
}

/*
 * Copy a Rust-owned reply into a Java byte array and release the
 * original. The reply is freed exactly once, on every path.
 */
static jbyteArray take_reply(JNIEnv *env, const aether_api *lib, char *reply) {
    if (reply == NULL) {
        return NULL;
    }
    jbyteArray out = to_byte_array(env, reply);
    lib->string_free(reply);
    return out;
}

/* A JSON error reply in the shape Aether's own FFI uses. */
static jbyteArray error_reply(JNIEnv *env, const char *message) {
    char json[512];
    size_t at = 0;
    const char *text = message != NULL ? message : "Aether is not available";
    /* {"ok":false,"error":"..."} — the message is escaped for the
       few characters that are not allowed inside a JSON string. */
    json[at++] = '{';
    json[at++] = '"';
    json[at++] = 'o';
    json[at++] = 'k';
    json[at++] = ':';
    json[at++] = 'f';
    json[at++] = 'a';
    json[at++] = 'l';
    json[at++] = 's';
    json[at++] = 'e';
    json[at++] = ',';
    json[at++] = '"';
    json[at++] = 'e';
    json[at++] = 'r';
    json[at++] = 'r';
    json[at++] = 'o';
    json[at++] = 'r';
    json[at++] = '"';
    json[at++] = ':';
    json[at++] = '"';
    for (size_t i = 0; text[i] != '\0' && at + 8 < sizeof(json); i++) {
        unsigned char c = (unsigned char)text[i];
        if (c == '"' || c == '\\') {
            json[at++] = '\\';
            json[at++] = (char)c;
        } else if (c < 0x20) {
            at += (size_t)snprintf(json + at, sizeof(json) - at, "\\u%04x", c);
        } else {
            json[at++] = (char)c;
        }
    }
    json[at++] = '"';
    json[at++] = '}';
    json[at] = '\0';
    return to_byte_array(env, json);
}

JNIEXPORT jboolean JNICALL
Java_com_breakthebarriers_unbar_tunnel_AetherNative_nativeLibraryPresent(
        JNIEnv *env, jobject thiz) {
    (void) thiz;
    return api() != NULL ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_com_breakthebarriers_unbar_tunnel_AetherNative_nativeVersion(
        JNIEnv *env, jobject thiz) {
    (void) thiz;
    const aether_api *lib = api();
    if (lib == NULL) {
        return error_reply(env, reason());
    }
    return take_reply(env, lib, lib->version());
}

JNIEXPORT jbyteArray JNICALL
Java_com_breakthebarriers_unbar_tunnel_AetherNative_nativeCoreStart(
        JNIEnv *env, jobject thiz, jbyteArray arguments) {
    (void) thiz;
    const aether_api *lib = api();
    if (lib == NULL) {
        return error_reply(env, reason());
    }
    if (arguments == NULL) {
        return error_reply(env, "the argument list was null");
    }
    /* The argument list is a JSON array of ASCII strings; it is
       copied into a NUL-terminated buffer for the C ABI. */
    jsize length = (*env)->GetArrayLength(env, arguments);
    char *raw = (char *)malloc((size_t)length + 1);
    if (raw == NULL) {
        return error_reply(env, "out of memory");
    }
    if (length > 0) {
        (*env)->GetByteArrayRegion(env, arguments, 0, length, (jbyte *)raw);
    }
    raw[length] = '\0';
    char *reply = lib->core_start(raw);
    free(raw);
    return take_reply(env, lib, reply);
}

JNIEXPORT jbyteArray JNICALL
Java_com_breakthebarriers_unbar_tunnel_AetherNative_nativeJobPoll(
        JNIEnv *env, jobject thiz, jlong id) {
    (void) thiz;
    const aether_api *lib = api();
    if (lib == NULL) {
        return error_reply(env, reason());
    }
    return take_reply(env, lib, lib->job_poll((uint64_t)id));
}

JNIEXPORT jbyteArray JNICALL
Java_com_breakthebarriers_unbar_tunnel_AetherNative_nativeJobCancel(
        JNIEnv *env, jobject thiz, jlong id) {
    (void) thiz;
    const aether_api *lib = api();
    if (lib == NULL) {
        return error_reply(env, reason());
    }
    return take_reply(env, lib, lib->job_cancel((uint64_t)id));
}

JNIEXPORT jbyteArray JNICALL
Java_com_breakthebarriers_unbar_tunnel_AetherNative_nativeJobFree(
        JNIEnv *env, jobject thiz, jlong id) {
    (void) thiz;
    const aether_api *lib = api();
    if (lib == NULL) {
        return error_reply(env, reason());
    }
    return take_reply(env, lib, lib->job_free((uint64_t)id));
}
