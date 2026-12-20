#pragma once

#include <cstdio>

#if defined(__unix__) || defined(__ANDROID__)
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

// The caller admits and verifies the model separately, then hands over exclusive
// access to a read-only regular file opened at offset zero. This is a boundary
// check, not validation of model contents or a guarantee of file immutability.
inline std::FILE *duplicate_qualification_model_file(int fd) {
#if defined(__unix__) || defined(__ANDROID__)
    struct stat st {};
    const int flags = fcntl(fd, F_GETFL);
    constexpr off_t max_model_bytes = 768 * 1024 * 1024;
    if (flags < 0 || (flags & O_ACCMODE) != O_RDONLY ||
        fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) ||
        st.st_size < 24 || st.st_size > max_model_bytes || lseek(fd, 0, SEEK_CUR) != 0) {
        return nullptr;
    }
    char magic[4];
    if (pread(fd, magic, sizeof(magic), 0) != sizeof(magic) ||
        magic[0] != 'G' || magic[1] != 'G' || magic[2] != 'U' || magic[3] != 'F') {
        return nullptr;
    }
    const int owned = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    if (owned < 0) return nullptr;
    std::FILE *file = fdopen(owned, "rb");
    if (!file) close(owned);
    return file;
#else
    (void)fd;
    return nullptr;
#endif
}
