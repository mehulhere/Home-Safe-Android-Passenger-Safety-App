#ifndef HS_ZIP_H
#define HS_ZIP_H

#include <stddef.h>

// Store UTF-8 paths relative to root in a new, unencrypted ZIP32 archive.
// Returns zero on success. Existing destinations and recordings are untouched.
int HSWriteZip(const char *destination, const char *root, const char *const paths[], size_t count);

#endif
