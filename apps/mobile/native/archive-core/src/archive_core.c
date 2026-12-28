#include "archive_core.h"
#include "seven_zip_reader.h"
#include "reader_safety_policy.generated.h"

#include <archive.h>
#include <archive_entry.h>
#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>

typedef struct {
    char *path;
    char *canonical_path;
    int64_t size_bytes;
} ermao_archive_page;

struct ermao_archive {
    char *path;
    char *password;
    ermao_archive_limits limits;
    ermao_archive_page *pages;
    size_t page_count;
};

static void set_error(ermao_archive_error *error, const char *code, const char *message) {
    if (error == NULL) return;
    snprintf(error->code, sizeof(error->code), "%s", code == NULL ? "ARCHIVE_ERROR" : code);
    snprintf(error->message, sizeof(error->message), "%s", message == NULL ? "Archive operation failed" : message);
}

static int contains_case_insensitive(const char *value, const char *needle) {
    size_t value_length;
    size_t needle_length;
    size_t start;
    size_t index;
    if (value == NULL || needle == NULL) return 0;
    value_length = strlen(value);
    needle_length = strlen(needle);
    if (needle_length == 0 || needle_length > value_length) return 0;
    for (start = 0; start + needle_length <= value_length; start++) {
        for (index = 0; index < needle_length; index++) {
            if (tolower((unsigned char)value[start + index]) !=
                tolower((unsigned char)needle[index])) break;
        }
        if (index == needle_length) return 1;
    }
    return 0;
}

static void set_reader_error(
    ermao_archive_error *error,
    const char *fallback_code,
    const char *message
) {
    set_error(
        error,
        (contains_case_insensitive(message, "encrypt") || contains_case_insensitive(message, "passphrase")) ? "COMIC_PASSWORD_REQUIRED" :
            contains_case_insensitive(message, "volume") ? "ARCHIVE_PART_MISSING" : fallback_code,
        message
    );
}

static char *copy_string(const char *value) {
    size_t length;
    char *copy;
    if (value == NULL) return NULL;
    length = strlen(value);
    copy = malloc(length + 1U);
    if (copy == NULL) return NULL;
    memcpy(copy, value, length + 1U);
    return copy;
}

static struct archive *new_reader(ermao_archive_error *error) {
    struct archive *reader = archive_read_new();
    if (reader == NULL) {
        set_error(error, "ARCHIVE_OUT_OF_MEMORY", "Unable to allocate archive reader");
        return NULL;
    }
    if (archive_read_support_filter_none(reader) != ARCHIVE_OK ||
        archive_read_support_format_zip(reader) != ARCHIVE_OK ||
        archive_read_support_format_rar(reader) != ARCHIVE_OK ||
        archive_read_support_format_rar5(reader) != ARCHIVE_OK) {
        set_error(error, "ARCHIVE_FORMAT_SETUP_FAILED", archive_error_string(reader));
        archive_read_free(reader);
        return NULL;
    }
    return reader;
}

/*
 * Keep the archive spelling for the libarchive lookup, while normalizing a
 * second identity for ordering and collision detection.  Backslashes are
 * ordinary archive separators and dot segments are harmless when they stay
 * inside the archive root.  Only an absolute path, a drive-qualified path,
 * or a parent segment that escapes the root makes the resource unusable.
 *
 * Return 1 for a usable path, 0 for an isolated path, and -1 for allocation
 * failure.  The caller deliberately treats an unusable path as a resource
 * fact rather than a publication-fatal archive error.
 */
static int canonicalize_path(const char *path, char **canonical_out) {
    size_t length;
    size_t index = 0;
    size_t canonical_length = 0;
    char *canonical;

    if (canonical_out != NULL) *canonical_out = NULL;
    if (path == NULL || path[0] == '\0' || path[0] == '/' || path[0] == '\\') return 0;
    if (isalpha((unsigned char)path[0]) && path[1] == ':') return 0;
    length = strlen(path);
    canonical = malloc(length + 1U);
    if (canonical == NULL) return -1;

    while (index < length) {
        size_t component_start;
        size_t component_length;

        while (index < length && (path[index] == '/' || path[index] == '\\')) index++;
        if (index == length) break;
        component_start = index;
        while (index < length && path[index] != '/' && path[index] != '\\') index++;
        component_length = index - component_start;
        if (component_length == 1 && path[component_start] == '.') continue;
        if (component_length == 2 && path[component_start] == '.' && path[component_start + 1U] == '.') {
            size_t component_end;
            if (canonical_length == 0) {
                free(canonical);
                return 0;
            }
            component_end = canonical_length;
            while (component_end > 0 && canonical[component_end - 1U] != '/') component_end--;
            canonical_length = component_end == 0 ? 0 : component_end - 1U;
            continue;
        }
        if (canonical_length != 0) canonical[canonical_length++] = '/';
        memcpy(canonical + canonical_length, path + component_start, component_length);
        canonical_length += component_length;
    }
    if (canonical_length == 0) {
        free(canonical);
        return 0;
    }
    canonical[canonical_length] = '\0';
    *canonical_out = canonical;
    return 1;
}

static int compression_ratio_exceeded(int64_t expanded_bytes, int64_t compressed_bytes) {
    const int64_t maximum_ratio = ERMAO_READER_SAFETY_COMIC_COMPRESSION_RATIO_MAX;
    int64_t quotient;
    if (expanded_bytes <= 0) return 0;
    if (compressed_bytes <= 0 || maximum_ratio <= 0) return 1;
    quotient = expanded_bytes / compressed_bytes;
    return quotient > maximum_ratio ||
        (quotient == maximum_ratio && expanded_bytes % compressed_bytes != 0);
}

static int natural_compare(const void *left_value, const void *right_value) {
    const char *left_identity = ((const ermao_archive_page *)left_value)->canonical_path;
    const char *right_identity = ((const ermao_archive_page *)right_value)->canonical_path;
    const unsigned char *left = (const unsigned char *)left_identity;
    const unsigned char *right = (const unsigned char *)right_identity;
    while (*left != '\0' && *right != '\0') {
        if (isdigit(*left) && isdigit(*right)) {
            const unsigned char *left_end = left;
            const unsigned char *right_end = right;
            while (*left_end == '0') left_end++;
            while (*right_end == '0') right_end++;
            const unsigned char *left_digits = left_end;
            const unsigned char *right_digits = right_end;
            while (isdigit(*left_end)) left_end++;
            while (isdigit(*right_end)) right_end++;
            size_t left_length = (size_t)(left_end - left_digits);
            size_t right_length = (size_t)(right_end - right_digits);
            if (left_length != right_length) return left_length < right_length ? -1 : 1;
            int digits = memcmp(left_digits, right_digits, left_length);
            if (digits != 0) return digits;
            left = left_end;
            right = right_end;
            continue;
        }
        int left_char = tolower(*left);
        int right_char = tolower(*right);
        if (left_char != right_char) return left_char < right_char ? -1 : 1;
        left++;
        right++;
    }
    if (*left != *right) return *left == '\0' ? -1 : 1;
    /* Case-distinct archive identities are different resources. */
    return strcmp(left_identity, right_identity);
}

static void free_pages(ermao_archive *value) {
    size_t index;
    if (value == NULL) return;
    for (index = 0; index < value->page_count; index++) {
        free(value->pages[index].path);
        free(value->pages[index].canonical_path);
    }
    free(value->pages);
}

static int append_page(
    ermao_archive *value,
    const char *path,
    char *canonical_path,
    int64_t size,
    ermao_archive_error *error
) {
    ermao_archive_page *pages = realloc(value->pages, (value->page_count + 1) * sizeof(*pages));
    if (pages == NULL) {
        set_error(error, "ARCHIVE_OUT_OF_MEMORY", "Unable to allocate archive page index");
        return 0;
    }
    value->pages = pages;
    value->pages[value->page_count].path = copy_string(path);
    if (value->pages[value->page_count].path == NULL) {
        set_error(error, "ARCHIVE_OUT_OF_MEMORY", "Unable to copy archive page path");
        return 0;
    }
    value->pages[value->page_count].canonical_path = canonical_path;
    value->pages[value->page_count].size_bytes = size;
    value->page_count++;
    return 1;
}

static int set_zip_crc_mode(struct archive *reader, int ignore, ermao_archive_error *error) {
    /* libarchive requires options before the stream is opened.  A non-empty
     * value enables ZIP CRC suppression for the indexing pass; normal page
     * readers leave the default strict mode in place. */
    const char *option = ignore ? "zip:ignorecrc32=1" : "zip:ignorecrc32";
    int status = archive_read_set_options(reader, option);
    if (status == ARCHIVE_FATAL) {
        set_reader_error(error, "ARCHIVE_FORMAT_SETUP_FAILED", archive_error_string(reader));
        return 0;
    }
    return 1;
}

static void discard_canonical_conflicts(ermao_archive *value) {
    size_t read_index = 0;
    size_t write_index = 0;
    while (read_index < value->page_count) {
        size_t end_index = read_index + 1U;
        while (end_index < value->page_count &&
               strcmp(value->pages[read_index].canonical_path,
                      value->pages[end_index].canonical_path) == 0) {
            end_index++;
        }
        if (end_index - read_index == 1U) {
            if (write_index != read_index) value->pages[write_index] = value->pages[read_index];
            write_index++;
        } else {
            size_t index;
            for (index = read_index; index < end_index; index++) {
                free(value->pages[index].path);
                free(value->pages[index].canonical_path);
            }
        }
        read_index = end_index;
    }
    value->page_count = write_index;
}

typedef struct {
    struct archive *plain;
    ermao_seven_reader *codec;
} comic_reader;

typedef struct {
    const char *path;
    int64_t size;
    int encrypted;
} comic_entry;

static int is_container(const char *path) {
    static const char *const extensions[] = { ERMAO_READER_SAFETY_COMIC_ARCHIVE_EXTENSIONS };
    const char *suffix = strrchr(path, '.');
    if (!suffix) return 0;
    for (size_t i = 0; i < sizeof(extensions) / sizeof(extensions[0]); ++i) {
        if (strlen(suffix) == strlen(extensions[i]) && contains_case_insensitive(suffix, extensions[i])) return 1;
    }
    return 0;
}

static void close_reader(comic_reader *reader) {
    if (reader->plain) archive_read_free(reader->plain);
    if (reader->codec) ermao_seven_close(reader->codec);
    *reader = (comic_reader){0};
}

static int open_reader(
    comic_reader *reader, const ermao_archive *volume, const unsigned char *memory,
    size_t length, int indexing, ermao_archive_error *error
) {
    unsigned char header[6] = {0};
    if (!memory && !volume->password) {
        FILE *stream = fopen(volume->path, "rb");
        if (!stream) {
            set_error(error, "ARCHIVE_OPEN_FAILED", "Cannot open comic archive");
            return 0;
        }
        size_t read_size = fread(header, 1, sizeof(header), stream);
        fclose(stream);
        if (read_size != sizeof(header)) {
            set_error(error, "ARCHIVE_HEADER_INVALID", "Missing comic archive header");
            return 0;
        }
    }
    /* Downloaded files can be named by their asset id, not their extension. */
    if (volume->password || memory || memcmp(header, "7z\xbc\xaf\x27\x1c", 6) == 0) {
        reader->codec = ermao_seven_open(volume->path, memory, length, volume->password, error);
        return reader->codec != NULL;
    }
    reader->plain = new_reader(error);
    if (!reader->plain) return 0;
    if (indexing && !set_zip_crc_mode(reader->plain, 1, error)) {
        close_reader(reader);
        return 0;
    }
    if (archive_read_open_filename(reader->plain, volume->path, 64 * 1024) != ARCHIVE_OK) {
        set_reader_error(error, "ARCHIVE_OPEN_FAILED", archive_error_string(reader->plain));
        close_reader(reader);
        return 0;
    }
    return 1;
}

/* One directory record per call, even for non-readable entries. The same
 * entry/expanded budget therefore covers every level of a nested volume. */
static int next_entry(comic_reader *reader, comic_entry *item, ermao_archive_error *error) {
    *item = (comic_entry){0};
    if (reader->codec) {
        return ermao_seven_next(reader->codec, &item->path, &item->size, &item->encrypted, error);
    }
    struct archive_entry *entry = NULL;
    int status = archive_read_next_header(reader->plain, &entry);
    if (status == ARCHIVE_EOF) return 0;
    if (status != ARCHIVE_OK) {
        set_reader_error(error, "ARCHIVE_HEADER_INVALID", archive_error_string(reader->plain));
        return -1;
    }
    if (!archive_entry_size_is_set(entry) || archive_entry_size(entry) < 0) return 1;
    item->size = archive_entry_size(entry);
    if (archive_entry_filetype(entry) != AE_IFREG || archive_entry_symlink(entry) ||
        archive_entry_hardlink(entry)) return 1;
    item->path = archive_entry_pathname_utf8(entry);
    if (!item->path) item->path = archive_entry_pathname(entry);
    item->encrypted = archive_entry_is_encrypted(entry) > 0;
    return 1;
}

static int read_entry(
    comic_reader *reader, unsigned char *output, size_t capacity, ermao_archive_error *error
) {
    if (reader->codec) return ermao_seven_read(reader->codec, output, capacity, error);
    size_t total = 0;
    while (total < capacity) {
        la_ssize_t count = archive_read_data(reader->plain, output + total, capacity - total);
        if (count < 0) {
            set_reader_error(error, "ARCHIVE_DATA_INVALID", archive_error_string(reader->plain));
            return 0;
        }
        if (count == 0) {
            set_error(error, "ARCHIVE_DATA_TRUNCATED", "Archive page ended before its declared size");
            return 0;
        }
        total += (size_t)count;
    }
    unsigned char extra;
    if (archive_read_data(reader->plain, &extra, 1) != 0) {
        set_reader_error(error, "ARCHIVE_DATA_INVALID", archive_error_string(reader->plain));
        return 0;
    }
    return 1;
}

static unsigned char *nested_bytes(comic_reader *reader, int64_t size, ermao_archive_error *error) {
    if (size <= 0 || (uint64_t)size > SIZE_MAX) {
        set_error(error, "ARCHIVE_DATA_INVALID", "Invalid subarchive size");
        return NULL;
    }
    unsigned char *bytes = malloc((size_t)size);
    if (!bytes) {
        set_error(error, "ARCHIVE_OUT_OF_MEMORY", "Cannot allocate subarchive buffer");
        return NULL;
    }
    if (read_entry(reader, bytes, (size_t)size, error)) return bytes;
    free(bytes);
    return NULL;
}

static char *virtual_path(const char *parent, const char *path) {
    if (!parent) return copy_string(path);
    size_t len = strlen(parent) + strlen(path) + 3;
    char *result = malloc(len);
    if (result) snprintf(result, len, "%s!/%s", parent, path);
    return result;
}

typedef struct {
    size_t entries;
    size_t oversize;
    int64_t expanded;
    int checked_password;
} index_totals;

static int scan_directory(
    ermao_archive *volume, comic_reader *reader, const char *parent,
    index_totals *totals, ermao_archive_error *error
) {
    comic_entry entry;
    int status;
    while ((status = next_entry(reader, &entry, error)) > 0) {
        if (++totals->entries > volume->limits.maximum_entries) {
            set_error(error, "ARCHIVE_PAGE_COUNT_EXCEEDED", "Archive contains too many archive entries");
            return 0;
        }
        if (totals->expanded > volume->limits.maximum_expanded_bytes - entry.size) {
            set_error(error, "ARCHIVE_EXPANDED_LIMIT_EXCEEDED", "Archive expanded size is too large");
            return 0;
        }
        totals->expanded += entry.size;
        if (!entry.path || entry.size <= 0) continue;
        char *canonical = NULL;
        int valid = canonicalize_path(entry.path, &canonical);
        if (!valid) continue;
        if (valid < 0) goto allocation_failed;
        if (entry.encrypted && !volume->password) {
            free(canonical);
            set_error(error, "COMIC_PASSWORD_REQUIRED", "An archive password is required");
            return 0;
        }
        char *name = virtual_path(parent, entry.path);
        if (!name) { free(canonical); goto allocation_failed; }
        if (is_container(entry.path)) {
            free(canonical);
            comic_reader child = {0};
            ermao_archive_error issue = {{0}, {0}};
            unsigned char *bytes = nested_bytes(reader, entry.size, &issue);
            int ok = 1;
            if (bytes && open_reader(&child, volume, bytes, (size_t)entry.size, 1, &issue)) {
                ok = scan_directory(volume, &child, name, totals, error);
                close_reader(&child);
            } else if (!strcmp(issue.code, "COMIC_PASSWORD_REQUIRED") ||
                       !strcmp(issue.code, "COMIC_PASSWORD_INVALID") ||
                       !strcmp(issue.code, "ARCHIVE_OUT_OF_MEMORY")) {
                if (error) *error = issue;
                ok = 0;
            }
            free(name);
            free(bytes);
            if (!ok) return 0;
            continue;
        }
        if (entry.size > volume->limits.maximum_page_bytes) {
            totals->oversize++;
            free(canonical);
            free(name);
            continue;
        }
        if (entry.encrypted && !totals->checked_password) {
            unsigned char *probe = nested_bytes(reader, entry.size, error);
            if (!probe) {
                free(canonical);
                free(name);
                return 0;
            }
            free(probe);
            totals->checked_password = 1;
        }
        if (parent) {
            free(canonical);
            if (canonicalize_path(name, &canonical) != 1) {
                free(name);
                goto allocation_failed;
            }
        }
        int appended = append_page(volume, name, canonical, entry.size, error);
        free(name);
        if (!appended) { free(canonical); return 0; }
    }
    return status == 0;

allocation_failed:
    set_error(error, "ARCHIVE_OUT_OF_MEMORY", "Unable to allocate archive path");
    return 0;
}

int ermao_archive_open(
    const char *path, ermao_archive_limits limits, ermao_archive **result, ermao_archive_error *error
) {
    return ermao_archive_open_with_password(path, NULL, limits, result, error);
}

int ermao_archive_open_with_password(
    const char *path, const char *password, ermao_archive_limits limits, ermao_archive **result,
    ermao_archive_error *error
) {
    comic_reader reader = {0};
    index_totals totals = {0};
#if defined(_WIN32)
    struct _stat64 archive_info;
#else
    struct stat archive_info;
#endif
    if (result) *result = NULL;
    if (!path || !result || !limits.maximum_entries || limits.maximum_page_bytes <= 0 ||
        limits.maximum_expanded_bytes <= 0) {
        set_error(error, "ARCHIVE_ARGUMENT_INVALID", "Archive arguments are invalid");
        return 0;
    }
    ermao_archive *value = calloc(1, sizeof(*value));
    if (!value || !(value->path = copy_string(path)) ||
        (password && *password && !(value->password = copy_string(password)))) {
        set_error(error, "ARCHIVE_OUT_OF_MEMORY", "Unable to allocate archive state");
        goto failure;
    }
    value->limits = limits;
    if (!open_reader(&reader, value, NULL, 0, 1, error) ||
        !scan_directory(value, &reader, NULL, &totals, error)) goto failure;
    close_reader(&reader);
#if defined(_WIN32)
    if (_stat64(path, &archive_info) != 0) {
#else
    if (stat(path, &archive_info) != 0) {
#endif
        set_error(error, "ARCHIVE_OPEN_FAILED", "Unable to read archive size");
        goto failure;
    }
    if (compression_ratio_exceeded(totals.expanded, archive_info.st_size)) {
        set_error(error, "ARCHIVE_COMPRESSION_RATIO_EXCEEDED", "Archive compression ratio is too large");
        goto failure;
    }
    if (value->page_count) {
        qsort(value->pages, value->page_count, sizeof(*value->pages), natural_compare);
        discard_canonical_conflicts(value);
    }
    if (!value->page_count) {
        if (totals.oversize) set_error(error, "ARCHIVE_PAGE_LIMIT_EXCEEDED", "Archive resource exceeds its page byte limit");
        else set_error(error, "ARCHIVE_NO_IMAGES", "Archive contains no readable archive resources");
        goto failure;
    }
    *result = value;
    return 1;
failure:
    close_reader(&reader);
    ermao_archive_close(value);
    return 0;
}

size_t ermao_archive_page_count(const ermao_archive *archive) {
    return archive == NULL ? 0 : archive->page_count;
}

int ermao_archive_page_info(
    const ermao_archive *archive,
    size_t index,
    const char **path,
    int64_t *size_bytes,
    ermao_archive_error *error
) {
    if (archive == NULL || path == NULL || size_bytes == NULL || index >= archive->page_count) {
        set_error(error, "ARCHIVE_PAGE_OUT_OF_RANGE", "Archive page index is invalid");
        return 0;
    }
    *path = archive->pages[index].path;
    *size_bytes = archive->pages[index].size_bytes;
    return 1;
}

static int read_selected(
    const ermao_archive *volume, comic_reader *reader, const char *name, unsigned char *output,
    size_t capacity, ermao_archive_error *error
) {
    comic_entry entry;
    int status;
    while ((status = next_entry(reader, &entry, error)) > 0) {
        if (!entry.path) continue;
        if (strcmp(name, entry.path) == 0) {
            if (entry.size != (int64_t)capacity) {
                set_error(error, "ARCHIVE_DATA_INVALID", "Archive page size changed");
                return 0;
            }
            return read_entry(reader, output, capacity, error);
        }
        size_t n = strlen(entry.path);
        if (is_container(entry.path) && strncmp(name, entry.path, n) == 0 &&
            strncmp(name + n, "!/", 2) == 0) {
            if (entry.size > volume->limits.maximum_expanded_bytes) {
                set_error(error, "ARCHIVE_EXPANDED_LIMIT_EXCEEDED", "Subarchive size changed");
                return 0;
            }
            unsigned char *bytes = nested_bytes(reader, entry.size, error);
            if (!bytes) return 0;
            comic_reader child = {0};
            int ok = open_reader(&child, volume, bytes, (size_t)entry.size, 0, error) &&
                read_selected(volume, &child, name + n + 2, output, capacity, error);
            close_reader(&child);
            free(bytes);
            return ok;
        }
    }
    if (status == 0) set_error(error, "ARCHIVE_PAGE_MISSING", "Archive page is missing");
    return 0;
}

int ermao_archive_read_page(
    const ermao_archive *archive, size_t index, unsigned char *output,
    size_t capacity, size_t *written, ermao_archive_error *error
) {
    if (written) *written = 0;
    if (!archive || index >= archive->page_count || !output || !written ||
        capacity != (size_t)archive->pages[index].size_bytes) {
        set_error(error, "ARCHIVE_ARGUMENT_INVALID", "Archive page buffer is invalid");
        return 0;
    }
    comic_reader reader = {0};
    if (!open_reader(&reader, archive, NULL, 0, 0, error)) return 0;
    int ok = read_selected(archive, &reader, archive->pages[index].path, output, capacity, error);
    if (ok) *written = capacity;
    close_reader(&reader);
    return ok;
}

void ermao_archive_close(ermao_archive *archive) {
    if (archive == NULL) return;
    free_pages(archive);
    if (archive->password) {
        volatile char *p = archive->password;
        while (*p) *p++ = 0;
        free(archive->password);
    }
    free(archive->path);
    free(archive);
}

const char *ermao_archive_version(void) {
    return archive_version_string();
}
