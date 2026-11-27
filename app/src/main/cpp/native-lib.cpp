#include <jni.h>
#include <cstdio>

extern "C" JNIEXPORT jlong JNICALL
Java_com_omarea_vtools_SceneJNI_getKernelPropLong(
        JNIEnv *env,
        jobject,
        jstring path) {
    if (path == nullptr) {
        return -1;
    }
    const char *charData = env->GetStringUTFChars(path, nullptr);
    if (charData == nullptr) {
        return -1;
    }

    std::FILE *kernelProp = std::fopen(charData, "r");
    env->ReleaseStringUTFChars(path, charData);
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
