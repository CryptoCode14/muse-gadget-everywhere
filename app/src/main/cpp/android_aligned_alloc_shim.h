/* aligned_alloc is API 28+ in bionic; the SDK wake runner (and the JNI
 * shim) use it, and this app targets API 24 TVs. Force-included by
 * scripts/build-wakeword-android.sh for every wake-library compile:
 * same contract via posix_memalign (free() releases it). The macro also
 * rewrites std::aligned_alloc to std::muse_aligned_alloc, defined below. */
#pragma once
#include <stddef.h>
#include <stdlib.h>

#if defined(__ANDROID__) && defined(__ANDROID_API__) && __ANDROID_API__ < 28
static inline void* muse_aligned_alloc(size_t alignment, size_t size) {
    void* p = NULL;
    if (alignment < sizeof(void*)) alignment = sizeof(void*);
    return posix_memalign(&p, alignment, size) == 0 ? p : NULL;
}
#ifdef __cplusplus
namespace std {
using ::muse_aligned_alloc;
}  // namespace std
#endif
#define aligned_alloc muse_aligned_alloc
#endif
