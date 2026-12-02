// Снимает ограничение на скрытые API (hidden API blacklist) для нашего процесса.
//
// Android не даёт обычным приложениям вызывать конструктор BluetoothSocket
// для классического L2CAP (PSM 0x1001) — на нём работает протокол AAP.
// Через VMRuntime.setHiddenApiExemptions разрешаем только классы Bluetooth.
// Тот же приём использует LibrePods (bluetooth_socket.cpp).

#include <jni.h>
#include <pthread.h>
#include <android/log.h>

#define LOG_TAG "WearAncHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static JavaVM* gVm = nullptr;

static void* exemptHiddenApi(void* /*unused*/) {
    JNIEnv* env = nullptr;
    if (gVm->AttachCurrentThread(&env, nullptr) != JNI_OK || env == nullptr) {
        LOGE("AttachCurrentThread failed");
        return nullptr;
    }

    jclass vmRuntimeClass = env->FindClass("dalvik/system/VMRuntime");
    if (vmRuntimeClass == nullptr) {
        LOGE("VMRuntime not found");
        gVm->DetachCurrentThread();
        return nullptr;
    }

    jmethodID getRuntime = env->GetStaticMethodID(
            vmRuntimeClass, "getRuntime", "()Ldalvik/system/VMRuntime;");
    jmethodID setExemptions = env->GetMethodID(
            vmRuntimeClass, "setHiddenApiExemptions", "([Ljava/lang/String;)V");

    if (getRuntime == nullptr || setExemptions == nullptr) {
        LOGE("VMRuntime methods not found");
        gVm->DetachCurrentThread();
        return nullptr;
    }

    jclass stringClass = env->FindClass("java/lang/String");
    jobjectArray prefixes = env->NewObjectArray(2, stringClass, nullptr);
    env->SetObjectArrayElement(prefixes, 0, env->NewStringUTF("Landroid/bluetooth/BluetoothSocket;"));
    env->SetObjectArrayElement(prefixes, 1, env->NewStringUTF("Landroid/bluetooth/BluetoothDevice;"));

    jobject runtime = env->CallStaticObjectMethod(vmRuntimeClass, getRuntime);
    env->CallVoidMethod(runtime, setExemptions, prefixes);

    LOGI("hidden API exemptions set");
    gVm->DetachCurrentThread();
    return nullptr;
}

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    gVm = vm;
    pthread_t thread;
    if (pthread_create(&thread, nullptr, exemptHiddenApi, nullptr) == 0) {
        pthread_join(thread, nullptr);
    }
    return JNI_VERSION_1_6;
}
