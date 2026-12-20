#include "approved_model_file.h"

#include <cassert>
#include <cstdlib>

int main() {
    char name[] = "/tmp/gcai-model-file-XXXXXX";
    const int writable = mkstemp(name);
    assert(writable >= 0);
    const char fixture[24] = {'G', 'G', 'U', 'F'};
    assert(write(writable, fixture, sizeof(fixture)) == sizeof(fixture));
    assert(lseek(writable, 0, SEEK_SET) == 0);
    assert(!duplicate_qualification_model_file(writable));
    assert(!duplicate_qualification_model_file(-1));
    const int read_only = open(name, O_RDONLY | O_CLOEXEC);
    assert(read_only >= 0);
    assert(lseek(read_only, 1, SEEK_SET) == 1);
    assert(!duplicate_qualification_model_file(read_only));
    assert(lseek(read_only, 0, SEEK_SET) == 0);
    std::FILE *copy = duplicate_qualification_model_file(read_only);
    assert(copy);
    assert(fileno(copy) != read_only);
    assert((fcntl(fileno(copy), F_GETFD) & FD_CLOEXEC) != 0);
    assert(lseek(read_only, 0, SEEK_CUR) == 0);
    assert(fclose(copy) == 0 && fcntl(read_only, F_GETFD) >= 0);
    assert(pwrite(writable, "X", 1, 0) == 1);
    assert(!duplicate_qualification_model_file(read_only));
    assert(ftruncate(writable, 0) == 0);
    assert(!duplicate_qualification_model_file(read_only));
    assert(ftruncate(writable, static_cast<off_t>(769) * 1024 * 1024) == 0);
    assert(!duplicate_qualification_model_file(read_only));
    int pipes[2];
    assert(pipe(pipes) == 0);
    assert(!duplicate_qualification_model_file(pipes[0]));
    close(pipes[0]);
    close(pipes[1]);
    close(read_only);
    close(writable);
    assert(unlink(name) == 0);
}
