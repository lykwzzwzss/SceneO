#include <jni.h>
#include <cstdlib>
#include <cstring>
#include <cstdio>

char* jstringToChar(JNIEnv* env, jstring jstr) {
    if (jstr == nullptr) {
        return nullptr;
    }
    jclass clsstring = env->FindClass("java/lang/String");
    if (clsstring == nullptr) return nullptr;
    jmethodID mid = env->GetMethodID(clsstring, "getBytes", "(Ljava/lang/String;)[B");
    if (mid == nullptr) return nullptr;
    jstring strencode = env->NewStringUTF("GB2312");
    if (strencode == nullptr) return nullptr;
    jbyteArray barr = (jbyteArray) env->CallObjectMethod(jstr, mid, strencode);
    if (barr == nullptr) {
        return nullptr;
    }
    jsize alen = env->GetArrayLength(barr);
    if (alen == 0) return nullptr;
    jbyte* ba = env->GetByteArrayElements(barr, JNI_FALSE);
    if (ba == nullptr) return nullptr;
    char* rtn = static_cast<char*>(std::malloc(static_cast<size_t>(alen) + 1));
    if (rtn != nullptr) {
        std::memcpy(rtn, ba, alen);
        rtn[alen] = 0;
    }
    env->ReleaseByteArrayElements(barr, ba, JNI_ABORT);
    return rtn;
}


extern "C" JNIEXPORT jlong JNICALL
Java_com_omarea_vtools_SceneJNI_getKernelPropLong(
        JNIEnv *env,
        jobject,
        jstring path) {
    // 读取路径 /sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq
    char* charData = jstringToChar(env, path);
    if (charData == nullptr) {
        return -1;
    }

    std::FILE *kernelProp = std::fopen(charData, "r");
    std::free(charData);
    if (kernelProp == nullptr) {
        return -1;
    }
    long freq = -1;
    if (std::fscanf(kernelProp, "%ld", &freq) != 1) {
        freq = -1;
    }
    std::fclose(kernelProp);
    return freq;
}
