#include <assert.h>
#include <stdlib.h>
#include <string.h>

static int allocations, frees, fail_alloc;

static void *count_malloc(size_t size) {
    allocations++;
    return fail_alloc ? NULL : malloc(size);
}

static void *count_realloc(void *ptr, size_t size) {
    allocations++;
    return fail_alloc ? NULL : realloc(ptr, size);
}

static void *count_calloc(size_t n, size_t size) {
    allocations++;
    return fail_alloc ? NULL : calloc(n, size);
}

static void count_free(void *ptr) {
    if (ptr) frees++;
    free(ptr);
}

#define malloc count_malloc
#define realloc count_realloc
#define calloc count_calloc
#define free count_free
#include "scene_storage.inc"
#undef malloc
#undef realloc
#undef calloc
#undef free

int main(void) {
    for (int frame = 0; frame < 100000; frame++) {
        struct vkp_draw local[INLINE_DRAWS];
        struct draw_list dl = {.d = local, .cap = INLINE_DRAWS, .inline_draws = local};
        assert(reserve_draws(&dl, 1 + CURSOR_MAX_DRAWS));
        dl.d[dl.n++] = (struct vkp_draw){.dw = frame};
        struct hdr_scene hs = {0};
        hs.is_hdr = alloc_hdr_flags(&hs, dl.n);
        assert(hs.is_hdr == hs.inline_hdr);
        for (int i = 0; i < dl.n + CURSOR_MAX_DRAWS; i++) assert(hs.is_hdr[i] == 0);
        release_hdr_flags(&hs);
        release_draws(&dl);
    }
    assert(allocations == 0 && frees == 0);

    struct vkp_draw local[INLINE_DRAWS];
    struct draw_list dl = {.d = local, .cap = INLINE_DRAWS, .inline_draws = local};
    for (int i = 0; i < INLINE_DRAWS; i++) dl.d[dl.n++] = (struct vkp_draw){.dx = i};
    fail_alloc = 1;
    assert(!reserve_draws(&dl, INLINE_DRAWS + 1));
    assert(dl.d == local && dl.cap == INLINE_DRAWS && dl.n == INLINE_DRAWS);
    fail_alloc = 0;
    assert(reserve_draws(&dl, INLINE_DRAWS + CURSOR_MAX_DRAWS));
    assert(dl.d != local && dl.cap >= INLINE_DRAWS + CURSOR_MAX_DRAWS);
    for (int i = 0; i < dl.n; i++) assert(dl.d[i].dx == i);
    struct vkp_draw *heap = dl.d;
    int cap = dl.cap;
    fail_alloc = 1;
    assert(!reserve_draws(&dl, cap + 1));
    assert(dl.d == heap && dl.cap == cap);
    fail_alloc = 0;
    assert(reserve_draws(&dl, cap + 1));
    for (int i = 0; i < dl.n; i++) assert(dl.d[i].dx == i);
    release_draws(&dl);

    struct hdr_scene hs = {0};
    memset(hs.inline_hdr, 0xff, sizeof(hs.inline_hdr));
    hs.is_hdr = alloc_hdr_flags(&hs, INLINE_DRAWS);
    assert(hs.is_hdr == hs.inline_hdr);
    for (int i = 0; i < INLINE_DRAWS + CURSOR_MAX_DRAWS; i++) assert(hs.is_hdr[i] == 0);
    release_hdr_flags(&hs);
    hs.is_hdr = alloc_hdr_flags(&hs, INLINE_DRAWS + 1);
    assert(hs.is_hdr && hs.is_hdr != hs.inline_hdr);
    for (int i = 0; i < INLINE_DRAWS + 1 + CURSOR_MAX_DRAWS; i++) assert(hs.is_hdr[i] == 0);
    release_hdr_flags(&hs);
    fail_alloc = 1;
    hs.is_hdr = alloc_hdr_flags(&hs, INLINE_DRAWS + 1);
    assert(!hs.is_hdr);
    release_hdr_flags(&hs);
    return 0;
}
