/*
 * Pure-C11 ONNX Runtime JNI shim dynamically resolved against libonnxruntime.so.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "include/onnxruntime_c_api.h"

#ifndef RTLD_NOLOAD
#define RTLD_NOLOAD 0
#endif

#define LOG_TAG "RamblerOrtJni"
#define MAX_TENSORS 32

typedef const OrtApiBase* (*OrtGetApiBaseFn)(void);

typedef struct RamblerOrtSession {
    OrtSession* session;
} RamblerOrtSession;

typedef struct InputPin {
    int type_id;
    jarray j_arr;
    void* c_ptr;
    const char* name;
    int64_t* shape;
    jsize shape_len;
    OrtValue* tensor;
} InputPin;

static pthread_mutex_t g_init_mutex = PTHREAD_MUTEX_INITIALIZER;
static char g_ort_lib_path[512] = {0};
static const OrtApiBase* g_api_base = NULL;
static const OrtApi* g_api = NULL;
static OrtEnv* g_env = NULL;
static OrtMemoryInfo* g_cpu_mem = NULL;
static OrtAllocator* g_alloc = NULL;

static void throw_runtime(JNIEnv* env, const char* msg) {
    if ((*env)->ExceptionCheck(env)) {
        return;
    }
    jclass cls = (*env)->FindClass(env, "java/lang/RuntimeException");
    if (cls != NULL) {
        (*env)->ThrowNew(env, cls, msg != NULL ? msg : "ONNX Runtime error");
    }
}

static int check_ort_status(JNIEnv* env, const OrtApi* api, OrtStatus* status, const char* context) {
    if (status == NULL) {
        return 0;
    }
    const char* ort_msg = (api != NULL && api->GetErrorMessage != NULL)
            ? api->GetErrorMessage(status)
            : "unknown ORT status";
    char buf[512];
    snprintf(buf, sizeof(buf), "%s: %s", context != NULL ? context : "ORT", ort_msg != NULL ? ort_msg : "");
    if (api != NULL && api->ReleaseStatus != NULL) {
        api->ReleaseStatus(status);
    }
    throw_runtime(env, buf);
    return -1;
}

static void* lookup_ort_symbol(const char* path) {
    if (path == NULL || path[0] == '\0') {
        return NULL;
    }
    void* handle = dlopen(path, RTLD_NOW | RTLD_NOLOAD);
    if (handle == NULL) {
        handle = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    }
    return handle != NULL ? dlsym(handle, "OrtGetApiBase") : NULL;
}

static int ensure_ort_initialized(JNIEnv* env) {
    pthread_mutex_lock(&g_init_mutex);
    if (g_api != NULL && g_env != NULL && g_cpu_mem != NULL && g_alloc != NULL) {
        pthread_mutex_unlock(&g_init_mutex);
        return 0;
    }

    if (g_api_base == NULL) {
        void* sym = lookup_ort_symbol(g_ort_lib_path);
        if (sym == NULL) {
            sym = lookup_ort_symbol("libonnxruntime.so");
        }
        if (sym == NULL) {
            sym = dlsym(RTLD_DEFAULT, "OrtGetApiBase");
        }
        if (sym == NULL) {
            pthread_mutex_unlock(&g_init_mutex);
            throw_runtime(env, "OrtGetApiBase symbol unavailable; load libonnxruntime.so first");
            return -1;
        }
        g_api_base = ((OrtGetApiBaseFn)sym)();
    }

    if (g_api == NULL) {
        static const uint32_t versions[] = {ORT_API_VERSION, 24u, 23u, 22u, 21u, 17u};
        for (size_t i = 0; i < sizeof(versions) / sizeof(versions[0]); i++) {
            g_api = g_api_base->GetApi(versions[i]);
            if (g_api != NULL) {
                break;
            }
        }
        if (g_api == NULL) {
            pthread_mutex_unlock(&g_init_mutex);
            throw_runtime(env, "Failed to resolve compatible OrtApi table");
            return -1;
        }
    }

    if (g_env == NULL) {
        OrtStatus* st = g_api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "RamblerOrt", &g_env);
        if (check_ort_status(env, g_api, st, "CreateEnv") != 0) {
            pthread_mutex_unlock(&g_init_mutex);
            return -1;
        }
    }

    if (g_cpu_mem == NULL) {
        OrtStatus* st = g_api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &g_cpu_mem);
        if (check_ort_status(env, g_api, st, "CreateCpuMemoryInfo") != 0) {
            pthread_mutex_unlock(&g_init_mutex);
            return -1;
        }
    }

    if (g_alloc == NULL) {
        OrtStatus* st = g_api->GetAllocatorWithDefaultOptions(&g_alloc);
        if (check_ort_status(env, g_api, st, "GetAllocatorWithDefaultOptions") != 0) {
            pthread_mutex_unlock(&g_init_mutex);
            return -1;
        }
    }

    pthread_mutex_unlock(&g_init_mutex);
    return 0;
}

JNIEXPORT void JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerOrtBridge_nativeSetOrtLibraryPath(
        JNIEnv* env, jclass clazz, jstring j_path) {
    if (j_path == NULL) {
        return;
    }
    const char* utf = (*env)->GetStringUTFChars(env, j_path, NULL);
    if (utf == NULL) {
        return;
    }
    pthread_mutex_lock(&g_init_mutex);
    snprintf(g_ort_lib_path, sizeof(g_ort_lib_path), "%s", utf);
    pthread_mutex_unlock(&g_init_mutex);
    (*env)->ReleaseStringUTFChars(env, j_path, utf);
}

JNIEXPORT jstring JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerOrtBridge_nativeGetOrtVersion(
        JNIEnv* env, jclass clazz) {
    if (ensure_ort_initialized(env) != 0) {
        return NULL;
    }
    const char* ver = g_api_base->GetVersionString != NULL
            ? g_api_base->GetVersionString()
            : "unknown";
    return (*env)->NewStringUTF(env, ver != NULL ? ver : "unknown");
}

JNIEXPORT jlong JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerOrtBridge_nativeCreateSession(
        JNIEnv* env, jclass clazz, jstring j_path, jint threads) {
    if (j_path == NULL) {
        throw_runtime(env, "Model path is null");
        return 0;
    }
    if (ensure_ort_initialized(env) != 0) {
        return 0;
    }

    const char* model_path = (*env)->GetStringUTFChars(env, j_path, NULL);
    if (model_path == NULL) {
        throw_runtime(env, "OutOfMemory reading model path");
        return 0;
    }

    OrtSessionOptions* opts = NULL;
    OrtSession* sess = NULL;
    OrtStatus* st = g_api->CreateSessionOptions(&opts);
    if (check_ort_status(env, g_api, st, "CreateSessionOptions") != 0) {
        (*env)->ReleaseStringUTFChars(env, j_path, model_path);
        return 0;
    }

    int t = (int)threads;
    if (t < 1) t = 1;
    if (t > 4) t = 4;

    st = g_api->SetIntraOpNumThreads(opts, t);
    if (check_ort_status(env, g_api, st, "SetIntraOpNumThreads") != 0) {
        g_api->ReleaseSessionOptions(opts);
        (*env)->ReleaseStringUTFChars(env, j_path, model_path);
        return 0;
    }
    st = g_api->SetInterOpNumThreads(opts, 1);
    if (check_ort_status(env, g_api, st, "SetInterOpNumThreads") != 0) {
        g_api->ReleaseSessionOptions(opts);
        (*env)->ReleaseStringUTFChars(env, j_path, model_path);
        return 0;
    }
    st = g_api->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL);
    if (check_ort_status(env, g_api, st, "SetSessionGraphOptimizationLevel") != 0) {
        g_api->ReleaseSessionOptions(opts);
        (*env)->ReleaseStringUTFChars(env, j_path, model_path);
        return 0;
    }

    st = g_api->CreateSession(g_env, model_path, opts, &sess);
    g_api->ReleaseSessionOptions(opts);
    (*env)->ReleaseStringUTFChars(env, j_path, model_path);
    if (check_ort_status(env, g_api, st, "CreateSession") != 0) {
        return 0;
    }

    RamblerOrtSession* wrapper = (RamblerOrtSession*)calloc(1, sizeof(RamblerOrtSession));
    if (wrapper == NULL) {
        g_api->ReleaseSession(sess);
        throw_runtime(env, "OutOfMemory allocating session wrapper");
        return 0;
    }
    wrapper->session = sess;
    return (jlong)(uintptr_t)wrapper;
}

JNIEXPORT void JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerOrtBridge_nativeReleaseSession(
        JNIEnv* env, jclass clazz, jlong ptr) {
    if (ptr == 0) {
        return;
    }
    RamblerOrtSession* wrapper = (RamblerOrtSession*)(uintptr_t)ptr;
    if (wrapper->session != NULL && g_api != NULL) {
        g_api->ReleaseSession(wrapper->session);
        wrapper->session = NULL;
    }
    free(wrapper);
}

static size_t compute_elem_count(const int64_t* dims, jsize rank) {
    size_t count = 1u;
    for (jsize i = 0; i < rank; i++) {
        if (dims[i] < 0) {
            return 0u;
        }
        count *= (size_t)dims[i];
    }
    return count;
}

JNIEXPORT jobjectArray JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerOrtBridge_nativeRun(
        JNIEnv* env,
        jclass clazz,
        jlong ptr,
        jobjectArray in_names,
        jintArray in_types,
        jobjectArray in_buffers,
        jobjectArray in_shapes,
        jobjectArray out_names,
        jintArray out_types_out,
        jobjectArray out_shapes_out) {
    if (ptr == 0) {
        throw_runtime(env, "ORT session already released");
        return NULL;
    }
    if (ensure_ort_initialized(env) != 0) {
        return NULL;
    }
    if (in_names == NULL || in_types == NULL || in_buffers == NULL || in_shapes == NULL || out_names == NULL) {
        throw_runtime(env, "Null tensor arguments passed to RamblerOrtBridge.nativeRun");
        return NULL;
    }

    RamblerOrtSession* wrapper = (RamblerOrtSession*)(uintptr_t)ptr;
    jsize n_in = (*env)->GetArrayLength(env, in_names);
    jsize n_out = (*env)->GetArrayLength(env, out_names);
    if (n_in < 0 || n_in > MAX_TENSORS || n_out <= 0 || n_out > MAX_TENSORS) {
        throw_runtime(env, "Invalid input/output tensor count");
        return NULL;
    }
    if ((*env)->GetArrayLength(env, in_types) != n_in
            || (*env)->GetArrayLength(env, in_buffers) != n_in
            || (*env)->GetArrayLength(env, in_shapes) != n_in) {
        throw_runtime(env, "Mismatched input metadata array lengths");
        return NULL;
    }

    InputPin pins[MAX_TENSORS];
    memset(pins, 0, sizeof(pins));
    jstring j_in_name_refs[MAX_TENSORS];
    const char* c_in_names[MAX_TENSORS];
    const OrtValue* c_in_vals[MAX_TENSORS];
    jstring j_out_name_refs[MAX_TENSORS];
    const char* c_out_names[MAX_TENSORS];
    OrtValue* c_out_vals[MAX_TENSORS];
    memset(j_in_name_refs, 0, sizeof(j_in_name_refs));
    memset(c_in_names, 0, sizeof(c_in_names));
    memset(c_in_vals, 0, sizeof(c_in_vals));
    memset(j_out_name_refs, 0, sizeof(j_out_name_refs));
    memset(c_out_names, 0, sizeof(c_out_names));
    memset(c_out_vals, 0, sizeof(c_out_vals));

    jint* raw_in_types = (*env)->GetIntArrayElements(env, in_types, NULL);
    if (raw_in_types == NULL) {
        throw_runtime(env, "OutOfMemory reading input types");
        return NULL;
    }

    jobjectArray result = NULL;

    for (jsize i = 0; i < n_in; i++) {
        jstring jname = (jstring)(*env)->GetObjectArrayElement(env, in_names, i);
        jarray jbuf = (jarray)(*env)->GetObjectArrayElement(env, in_buffers, i);
        jlongArray jshape = (jlongArray)(*env)->GetObjectArrayElement(env, in_shapes, i);
        if (jname == NULL || jbuf == NULL || jshape == NULL) {
            if (jname) (*env)->DeleteLocalRef(env, jname);
            if (jbuf) (*env)->DeleteLocalRef(env, jbuf);
            if (jshape) (*env)->DeleteLocalRef(env, jshape);
            throw_runtime(env, "Null input tensor name, buffer, or shape");
            goto cleanup;
        }
        j_in_name_refs[i] = jname;
        pins[i].name = (*env)->GetStringUTFChars(env, jname, NULL);
        c_in_names[i] = pins[i].name;

        pins[i].shape_len = (*env)->GetArrayLength(env, jshape);
        if (pins[i].shape_len > 0) {
            pins[i].shape = (int64_t*)malloc((size_t)pins[i].shape_len * sizeof(int64_t));
            if (pins[i].shape == NULL) {
                (*env)->DeleteLocalRef(env, jshape);
                (*env)->DeleteLocalRef(env, jbuf);
                throw_runtime(env, "OutOfMemory copying shape");
                goto cleanup;
            }
            jlong* s_elems = (*env)->GetLongArrayElements(env, jshape, NULL);
            if (s_elems == NULL) {
                (*env)->DeleteLocalRef(env, jshape);
                (*env)->DeleteLocalRef(env, jbuf);
                throw_runtime(env, "OutOfMemory pinning shape");
                goto cleanup;
            }
            for (jsize d = 0; d < pins[i].shape_len; d++) {
                pins[i].shape[d] = (int64_t)s_elems[d];
            }
            (*env)->ReleaseLongArrayElements(env, jshape, s_elems, JNI_ABORT);
        }
        (*env)->DeleteLocalRef(env, jshape);

        size_t expected_elems = compute_elem_count(pins[i].shape, pins[i].shape_len);
        jsize actual_elems = (*env)->GetArrayLength(env, jbuf);
        if ((size_t)actual_elems < expected_elems) {
            (*env)->DeleteLocalRef(env, jbuf);
            throw_runtime(env, "Input buffer shorter than declared tensor shape");
            goto cleanup;
        }

        pins[i].j_arr = jbuf;
        pins[i].type_id = (int)raw_in_types[i];
        size_t byte_len = 0u;
        ONNXTensorElementDataType ort_type = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;

        if (pins[i].type_id == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
            pins[i].c_ptr = (*env)->GetFloatArrayElements(env, (jfloatArray)jbuf, NULL);
            byte_len = expected_elems * sizeof(float);
            ort_type = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT;
        } else if (pins[i].type_id == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64) {
            pins[i].c_ptr = (*env)->GetLongArrayElements(env, (jlongArray)jbuf, NULL);
            byte_len = expected_elems * sizeof(int64_t);
            ort_type = ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64;
        } else if (pins[i].type_id == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32) {
            pins[i].c_ptr = (*env)->GetIntArrayElements(env, (jintArray)jbuf, NULL);
            byte_len = expected_elems * sizeof(int32_t);
            ort_type = ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32;
        } else if (pins[i].type_id == ONNX_TENSOR_ELEMENT_DATA_TYPE_BOOL) {
            pins[i].c_ptr = (*env)->GetBooleanArrayElements(env, (jbooleanArray)jbuf, NULL);
            byte_len = expected_elems * sizeof(uint8_t);
            ort_type = ONNX_TENSOR_ELEMENT_DATA_TYPE_BOOL;
        } else {
            throw_runtime(env, "Unsupported input tensor element type");
            goto cleanup;
        }

        if (pins[i].c_ptr == NULL && expected_elems > 0u) {
            throw_runtime(env, "Failed to pin input array elements");
            goto cleanup;
        }

        OrtStatus* st = g_api->CreateTensorWithDataAsOrtValue(
                g_cpu_mem,
                pins[i].c_ptr,
                byte_len,
                pins[i].shape,
                (size_t)pins[i].shape_len,
                ort_type,
                &pins[i].tensor);
        if (check_ort_status(env, g_api, st, "CreateTensorWithDataAsOrtValue") != 0) {
            goto cleanup;
        }
        c_in_vals[i] = pins[i].tensor;
    }

    for (jsize o = 0; o < n_out; o++) {
        jstring jon = (jstring)(*env)->GetObjectArrayElement(env, out_names, o);
        if (jon == NULL) {
            throw_runtime(env, "Null output tensor name");
            goto cleanup;
        }
        j_out_name_refs[o] = jon;
        c_out_names[o] = (*env)->GetStringUTFChars(env, jon, NULL);
    }

    OrtStatus* run_st = g_api->Run(
            wrapper->session,
            NULL,
            c_in_names,
            c_in_vals,
            (size_t)n_in,
            c_out_names,
            (size_t)n_out,
            c_out_vals);
    if (check_ort_status(env, g_api, run_st, "OrtRun") != 0) {
        goto cleanup;
    }

    jclass obj_cls = (*env)->FindClass(env, "java/lang/Object");
    if (obj_cls == NULL) {
        goto cleanup;
    }
    result = (*env)->NewObjectArray(env, n_out, obj_cls, NULL);
    (*env)->DeleteLocalRef(env, obj_cls);
    if (result == NULL) {
        goto cleanup;
    }

    for (jsize o = 0; o < n_out; o++) {
        if (c_out_vals[o] == NULL) {
            result = NULL;
            throw_runtime(env, "ORT returned null output tensor");
            goto cleanup;
        }
        OrtTensorTypeAndShapeInfo* info = NULL;
        OrtStatus* st = g_api->GetTensorTypeAndShape(c_out_vals[o], &info);
        if (check_ort_status(env, g_api, st, "GetTensorTypeAndShape") != 0) {
            result = NULL;
            goto cleanup;
        }
        ONNXTensorElementDataType out_type = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
        size_t ndims = 0u;
        size_t elem_count = 0u;
        st = g_api->GetTensorElementType(info, &out_type);
        if (check_ort_status(env, g_api, st, "GetTensorElementType") != 0) {
            g_api->ReleaseTensorTypeAndShapeInfo(info);
            result = NULL;
            goto cleanup;
        }
        st = g_api->GetDimensionsCount(info, &ndims);
        if (check_ort_status(env, g_api, st, "GetDimensionsCount") != 0) {
            g_api->ReleaseTensorTypeAndShapeInfo(info);
            result = NULL;
            goto cleanup;
        }
        st = g_api->GetTensorShapeElementCount(info, &elem_count);
        if (check_ort_status(env, g_api, st, "GetTensorShapeElementCount") != 0) {
            g_api->ReleaseTensorTypeAndShapeInfo(info);
            result = NULL;
            goto cleanup;
        }

        if (out_types_out != NULL && (*env)->GetArrayLength(env, out_types_out) > o) {
            jint t_val = (jint)out_type;
            (*env)->SetIntArrayRegion(env, out_types_out, o, 1, &t_val);
        }

        if (ndims > 0u && ndims <= 16u && out_shapes_out != NULL
                && (*env)->GetArrayLength(env, out_shapes_out) > o) {
            int64_t dims[16];
            st = g_api->GetDimensions(info, dims, ndims);
            if (check_ort_status(env, g_api, st, "GetDimensions") != 0) {
                g_api->ReleaseTensorTypeAndShapeInfo(info);
                result = NULL;
                goto cleanup;
            }
            jlongArray jdims = (*env)->NewLongArray(env, (jsize)ndims);
            if (jdims != NULL) {
                jlong jtmp[16];
                for (size_t d = 0u; d < ndims; d++) {
                    jtmp[d] = (jlong)dims[d];
                }
                (*env)->SetLongArrayRegion(env, jdims, 0, (jsize)ndims, jtmp);
                (*env)->SetObjectArrayElement(env, out_shapes_out, o, jdims);
                (*env)->DeleteLocalRef(env, jdims);
            }
        }
        g_api->ReleaseTensorTypeAndShapeInfo(info);

        void* raw_out = NULL;
        st = g_api->GetTensorMutableData(c_out_vals[o], &raw_out);
        if (check_ort_status(env, g_api, st, "GetTensorMutableData") != 0) {
            result = NULL;
            goto cleanup;
        }

        if (out_type == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
            jfloatArray arr = (*env)->NewFloatArray(env, (jsize)elem_count);
            if (arr != NULL && elem_count > 0u) {
                (*env)->SetFloatArrayRegion(env, arr, 0, (jsize)elem_count, (const jfloat*)raw_out);
            }
            (*env)->SetObjectArrayElement(env, result, o, arr);
            if (arr != NULL) (*env)->DeleteLocalRef(env, arr);
        } else if (out_type == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64) {
            jlongArray arr = (*env)->NewLongArray(env, (jsize)elem_count);
            if (arr != NULL && elem_count > 0u) {
                (*env)->SetLongArrayRegion(env, arr, 0, (jsize)elem_count, (const jlong*)raw_out);
            }
            (*env)->SetObjectArrayElement(env, result, o, arr);
            if (arr != NULL) (*env)->DeleteLocalRef(env, arr);
        } else if (out_type == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32) {
            jintArray arr = (*env)->NewIntArray(env, (jsize)elem_count);
            if (arr != NULL && elem_count > 0u) {
                (*env)->SetIntArrayRegion(env, arr, 0, (jsize)elem_count, (const jint*)raw_out);
            }
            (*env)->SetObjectArrayElement(env, result, o, arr);
            if (arr != NULL) (*env)->DeleteLocalRef(env, arr);
        } else if (out_type == ONNX_TENSOR_ELEMENT_DATA_TYPE_BOOL) {
            jbooleanArray arr = (*env)->NewBooleanArray(env, (jsize)elem_count);
            if (arr != NULL && elem_count > 0u) {
                (*env)->SetBooleanArrayRegion(env, arr, 0, (jsize)elem_count, (const jboolean*)raw_out);
            }
            (*env)->SetObjectArrayElement(env, result, o, arr);
            if (arr != NULL) (*env)->DeleteLocalRef(env, arr);
        } else {
            __android_log_print(ANDROID_LOG_WARN, LOG_TAG, "Unhandled output type=%d", (int)out_type);
        }
    }

cleanup:
    for (jsize o = 0; o < n_out; o++) {
        if (c_out_vals[o] != NULL && g_api != NULL) {
            g_api->ReleaseValue(c_out_vals[o]);
        }
        if (j_out_name_refs[o] != NULL && c_out_names[o] != NULL) {
            (*env)->ReleaseStringUTFChars(env, j_out_name_refs[o], c_out_names[o]);
        }
        if (j_out_name_refs[o] != NULL) {
            (*env)->DeleteLocalRef(env, j_out_name_refs[o]);
        }
    }
    for (jsize i = 0; i < n_in; i++) {
        if (pins[i].tensor != NULL && g_api != NULL) {
            g_api->ReleaseValue(pins[i].tensor);
        }
        if (pins[i].c_ptr != NULL && pins[i].j_arr != NULL) {
            if (pins[i].type_id == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
                (*env)->ReleaseFloatArrayElements(env, (jfloatArray)pins[i].j_arr, (jfloat*)pins[i].c_ptr, JNI_ABORT);
            } else if (pins[i].type_id == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64) {
                (*env)->ReleaseLongArrayElements(env, (jlongArray)pins[i].j_arr, (jlong*)pins[i].c_ptr, JNI_ABORT);
            } else if (pins[i].type_id == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32) {
                (*env)->ReleaseIntArrayElements(env, (jintArray)pins[i].j_arr, (jint*)pins[i].c_ptr, JNI_ABORT);
            } else if (pins[i].type_id == ONNX_TENSOR_ELEMENT_DATA_TYPE_BOOL) {
                (*env)->ReleaseBooleanArrayElements(env, (jbooleanArray)pins[i].j_arr, (jboolean*)pins[i].c_ptr, JNI_ABORT);
            }
        }
        if (pins[i].j_arr != NULL) {
            (*env)->DeleteLocalRef(env, pins[i].j_arr);
        }
        if (pins[i].shape != NULL) {
            free(pins[i].shape);
        }
        if (j_in_name_refs[i] != NULL && pins[i].name != NULL) {
            (*env)->ReleaseStringUTFChars(env, j_in_name_refs[i], pins[i].name);
        }
        if (j_in_name_refs[i] != NULL) {
            (*env)->DeleteLocalRef(env, j_in_name_refs[i]);
        }
    }
    (*env)->ReleaseIntArrayElements(env, in_types, raw_in_types, JNI_ABORT);
    return result;
}
