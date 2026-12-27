#define _POSIX_C_SOURCE 200809L
#include "HSZip.h"
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

typedef struct {
    uint32_t offset, size, crc;
} Entry;

static void put16(unsigned char *p, uint16_t value) {
    p[0] = value & 255;
    p[1] = value >> 8;
}

static void put32(unsigned char *p, uint32_t value) {
    put16(p, value & 65535);
    put16(p + 2, value >> 16);
}

// Walk each component without following symlinks outside the recordings folder.
static int openRecording(int root, const char *path) {
    if (strpbrk(path, "\\:")) return -1;
    char *copy = strdup(path);
    if (!copy) return -1;
    int fd = dup(root);
    char *part = copy;
    while (fd >= 0) {
        char *slash = strchr(part, '/');
        if (slash) *slash = 0;
        if (!*part || !strcmp(part, ".") || !strcmp(part, "..")) {
            close(fd);
            fd = -1;
            break;
        }
        int next = openat(fd, part, O_RDONLY | O_NOFOLLOW | (slash ? O_DIRECTORY : O_NONBLOCK));
        close(fd);
        fd = next;
        if (!slash) break;
        part = slash + 1;
    }
    free(copy);
    return fd;
}

static int writeHeader(FILE *out, const char *name, const Entry *entry, int central) {
    unsigned char header[46] = {0};
    size_t length = central ? 46 : 30;
    put32(header, central ? 0x02014b50 : 0x04034b50);
    if (central) {
        put16(header + 4, 20);
        put32(header + 42, entry->offset);
    }
    unsigned char *fields = header + (central ? 6 : 4);
    put16(fields, 20);
    put16(fields + 2, 0x0800); // UTF-8, stored without compression
    put16(fields + 8, 0x0021); // 1980-01-01, earliest valid DOS date
    put32(fields + 10, entry->crc);
    put32(fields + 14, entry->size);
    put32(fields + 18, entry->size);
    size_t n = strlen(name);
    put16(fields + 22, (uint16_t)n);
    return fwrite(header, 1, length, out) != length || fwrite(name, 1, n, out) != n;
}

static int writeRecording(FILE *out, int fd, const char *name, Entry *entry, const uint32_t table[]) {
    struct stat info;
    long start = ftell(out);
    if (start < 0 || fstat(fd, &info) || !S_ISREG(info.st_mode) || info.st_size < 0 ||
        (uint64_t)start + 30 + strlen(name) + info.st_size >= UINT32_MAX) return -1;
    entry->offset = (uint32_t)start;
    entry->size = (uint32_t)info.st_size;
    if (writeHeader(out, name, entry, 0)) return -1;

    unsigned char buffer[32768];
    uint32_t crc = UINT32_MAX;
    uint32_t remaining = entry->size;
    while (remaining) {
        ssize_t n = read(fd, buffer, remaining < sizeof(buffer) ? remaining : sizeof(buffer));
        if (n <= 0 || fwrite(buffer, 1, (size_t)n, out) != (size_t)n) return -1;
        for (ssize_t i = 0; i < n; i++) crc = table[(crc ^ buffer[i]) & 255] ^ (crc >> 8);
        remaining -= (uint32_t)n;
    }
    // Patch the CRC so readers can stream stored entries without a data descriptor.
    entry->crc = ~crc;
    unsigned char bytes[4];
    put32(bytes, entry->crc);
    return fseek(out, start + 14, SEEK_SET) || fwrite(bytes, 1, 4, out) != 4 ||
           fseek(out, 0, SEEK_END);
}

static int writeArchive(FILE *out, int root, const char *const paths[], Entry *entries, size_t count) {
    uint32_t table[256];
    for (unsigned i = 0; i < 256; i++) {
        uint32_t c = i;
        for (int bit = 0; bit < 8; bit++) c = (c >> 1) ^ ((c & 1) ? 0xedb88320u : 0);
        table[i] = c;
    }
    for (size_t i = 0; i < count; i++) {
        if (!paths[i] || strlen(paths[i]) > UINT16_MAX) return -1;
        int fd = openRecording(root, paths[i]);
        if (fd < 0) return -1;
        int failed = writeRecording(out, fd, paths[i], &entries[i], table);
        close(fd);
        if (failed) return -1;
    }
    long central = ftell(out);
    if (central < 0) return -1;
    for (size_t i = 0; i < count; i++) {
        if (writeHeader(out, paths[i], &entries[i], 1)) return -1;
    }
    long end = ftell(out);
    if (end < central || (uint64_t)end + 22 >= UINT32_MAX) return -1;
    unsigned char footer[22] = {0};
    put32(footer, 0x06054b50);
    put16(footer + 8, (uint16_t)count);
    put16(footer + 10, (uint16_t)count);
    put32(footer + 12, (uint32_t)(end - central));
    put32(footer + 16, (uint32_t)central);
    return fwrite(footer, 1, sizeof(footer), out) != sizeof(footer) || ferror(out);
}

int HSWriteZip(const char *destination, const char *root, const char *const paths[], size_t count) {
    if (!destination || !*destination || !root || (count && !paths) || count >= UINT16_MAX) return -1;
    int dir = open(root, O_RDONLY | O_DIRECTORY);
    if (dir < 0) return -1;
    int result = -1;
    Entry *entries = calloc(count ? count : 1, sizeof(Entry));
    size_t length = strlen(destination) + sizeof(".XXXXXX");
    char *temp = malloc(length);
    if (entries && temp) {
        snprintf(temp, length, "%s.XXXXXX", destination);
        int fd = mkstemp(temp);
        if (fd >= 0) {
            FILE *out = fdopen(fd, "wb");
            if (out) {
                int failed = writeArchive(out, dir, paths, entries, count);
                // Publish only a complete archive. link fails if destination already exists.
                if (!fclose(out) && !failed) result = link(temp, destination);
            } else {
                close(fd);
            }
            unlink(temp);
        }
    }
    free(temp);
    free(entries);
    close(dir);
    return result;
}
