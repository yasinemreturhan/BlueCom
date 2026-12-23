/* BlueCom local addition: the rnnoise 0.2 release tarball references os_support.h from the
 * NEON and generic vector code paths but does not ship it. This provides the two definitions
 * those paths use, matching their meaning in Opus' celt/os_support.h. */
#ifndef RNNOISE_OS_SUPPORT_H
#define RNNOISE_OS_SUPPORT_H

#include <string.h>
#include <stdlib.h>

#ifndef OPUS_INLINE
#define OPUS_INLINE inline
#endif

#ifndef OPUS_CLEAR
#define OPUS_CLEAR(dst, n) (memset((dst), 0, (n)*sizeof(*(dst))))
#endif

#endif
