#pragma once
#include "archive_core.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct ermao_seven_reader ermao_seven_reader;

/* File and borrowed memory are mutually exclusive. A borrowed buffer must
 * outlive the reader. Data is only ever extracted into the caller's buffer. */
ermao_seven_reader *ermao_seven_open(
    const char *path, const unsigned char *memory, size_t size, const char *password,
    ermao_archive_error *error
);
void ermao_seven_close(ermao_seven_reader *reader);
int ermao_seven_next(
    ermao_seven_reader *reader, const char **path, int64_t *size, int *encrypted,
    ermao_archive_error *error
);
int ermao_seven_read(
    ermao_seven_reader *reader, unsigned char *output, size_t capacity, ermao_archive_error *error
);

#ifdef __cplusplus
}
#endif
