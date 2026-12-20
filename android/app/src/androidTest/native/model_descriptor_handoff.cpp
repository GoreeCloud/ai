// Instrumentation-only bridge. It never links an engine or opens a model path.
#include <jni.h>
#include <fcntl.h>
#include <unistd.h>
#include "approved_model_file.h"

extern "C" JNIEXPORT jint JNICALL
Java_com_goreecloud_ai_preview_QualificationModelDescriptorRuntimeTest_readSyntheticTail(
        JNIEnv *, jclass, jint fd) {
    std::FILE *fixture = duplicate_qualification_model_file(fd);
    if (fixture == nullptr) return -1;
    const int borrowed = fileno(fixture);
    const int flags = fcntl(borrowed, F_GETFD);
    unsigned char marker = 0;
    const bool read = flags >= 0 && (flags & FD_CLOEXEC) != 0
            && pread(borrowed, &marker, 1, 65536) == 1;
    const int closed = fclose(fixture);
    return read && closed == 0 ? marker : -2;
}
