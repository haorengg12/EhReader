/* Copyright 2026 haorengg12. Licensed under GPL-3.0-or-later. */
#include <archive.h>
#include <archive_entry.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>

// One read-only mapping and cursor per gallery. The Kotlin owner serializes access.
typedef struct {
    void *address;
    size_t size;
    struct archive *reader;
    int64_t next;
} cbz_session;

static void reset_reader(cbz_session *session) {
    if (session->reader) archive_read_free(session->reader);
    session->reader = NULL;
    session->next = 0;
}

static int start_reader(cbz_session *session) {
    session->reader = archive_read_new();
    if (!session->reader) return 0;
    // The ZIP central directory lets libarchive skip compressed data without inflating it.
    if (archive_read_support_format_zip_seekable(session->reader) != ARCHIVE_OK ||
        archive_read_open_memory(session->reader, session->address, session->size) != ARCHIVE_OK) {
        reset_reader(session);
        return 0;
    }
    return 1;
}

JNIEXPORT jlong JNICALL
Java_com_hippo_ehviewer_jni_CbzKt_openCbz(JNIEnv *env, jclass cls, jint fd) {
    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0 ||
        (uint64_t) st.st_size > SIZE_MAX) return 0;
    cbz_session *session = calloc(1, sizeof(*session));
    if (!session) return 0;
    session->size = (size_t) st.st_size;
    session->address = mmap(NULL, session->size, PROT_READ, MAP_PRIVATE, fd, 0);
    if (session->address == MAP_FAILED || !start_reader(session)) {
        if (session->address != MAP_FAILED) munmap(session->address, session->size);
        free(session);
        return 0;
    }
    return (jlong) (intptr_t) session;
}

JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_CbzKt_seekCbzPage(JNIEnv *env, jclass cls, jlong handle,
                                              jint index, jstring name) {
    cbz_session *session = (cbz_session *) (intptr_t) handle;
    if (!session || index < 0 || !name) return -1;
    if (index < session->next) reset_reader(session);
    if (!session->reader && !start_reader(session)) return -1;
    struct archive_entry *entry = NULL;
    while (session->next <= index) {
        if (archive_read_next_header(session->reader, &entry) != ARCHIVE_OK) {
            reset_reader(session);
            return -1;
        }
        session->next++;
    }
    const char *actual = archive_entry_pathname(entry);
    if (!actual || archive_entry_filetype(entry) != AE_IFREG || archive_entry_is_encrypted(entry)) return -1;
    const char *expected = (*env)->GetStringUTFChars(env, name, NULL);
    if (!expected) return -1;
    int match = strcmp(actual, expected) == 0;
    (*env)->ReleaseStringUTFChars(env, name, expected);
    int64_t size = archive_entry_size(entry);
    return match && size > 0 && size <= INT32_MAX ? (jint) size : -1;
}

JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_CbzKt_readCbzPage(JNIEnv *env, jclass cls, jlong handle, jobject buffer) {
    cbz_session *session = (cbz_session *) (intptr_t) handle;
    if (!session || !session->reader || !buffer) return JNI_FALSE;
    void *dst = (*env)->GetDirectBufferAddress(env, buffer);
    jlong size = (*env)->GetDirectBufferCapacity(env, buffer);
    if (!dst || size <= 0 || size > INT32_MAX) return JNI_FALSE;
    // Pages outlive the archive during animation and refresh. Never expose a view of the map.
    char extra;
    if (archive_read_data(session->reader, dst, (size_t) size) != size ||
        archive_read_data(session->reader, &extra, 1) != 0) {
        reset_reader(session);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_hippo_ehviewer_jni_CbzKt_closeCbz(JNIEnv *env, jclass cls, jlong handle) {
    cbz_session *session = (cbz_session *) (intptr_t) handle;
    if (!session) return;
    reset_reader(session);
    munmap(session->address, session->size);
    free(session);
}
