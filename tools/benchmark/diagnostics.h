#include <stdatomic.h>

#define DIAG_REPEATS 3
#define DIAG_OPS (UINT64_C(1) << 23)

static int diag_row(FILE *log, const char *name, unsigned pass, uint64_t bytes,
                    uint64_t ops, uint64_t checksum, uint64_t begin, double start) {
    double elapsed = (seconds() - start) * 1000;
    return elapsed > 0 && fprintf(log,
        "{\"event\":\"probe\",\"name\":\"%s\",\"pass\":%u,\"bytes\":%" PRIu64
        ",\"operations\":%" PRIu64 ",\"checksum\":\"%016" PRIx64
        "\",\"start_unix_ms\":%" PRIu64 ",\"elapsed_ms\":%.6f}\n",
        name, pass, bytes, ops, checksum, begin, elapsed) > 0 && fflush(log) == 0;
}

static int dia_memory(FILE *log, unsigned pass, unsigned words) {
    uint32_t *order = malloc((size_t)words * sizeof(*order));
    uint32_t *next = malloc((size_t)words * sizeof(*next));
    if (!order || !next) { free(order); free(next); return 0; }
    for (unsigned i = 0; i < words; ++i) order[i] = i;
    uint64_t seed = UINT64_C(0x27dfa3);
    for (unsigned i = words - 1; i > 0; --i) {
        seed = mix(seed);
        unsigned j = (unsigned)(seed % (i + 1));
        uint32_t v = order[i]; order[i] = order[j]; order[j] = v;
    }
    for (unsigned i = 0; i < words; ++i) next[order[i]] = order[(i + 1) % words];
    unsigned cursor = 0;
    uint64_t begin = unix_ms();
    double start = seconds();
    for (uint64_t i = 0; i < DIAG_OPS + 17; ++i) cursor = next[cursor];
    int ok = diag_row(log, "pointer_chase", pass, (uint64_t)words * 4,
                      DIAG_OPS + 17, cursor, begin, start);
    free(order);
    free(next);
    return ok;
}

static int dia_stream(FILE *log, unsigned pass) {
    const unsigned words = 1u << 23;
    volatile uint32_t *data = malloc((size_t)words * sizeof(*data));
    if (!data) return 0;
    for (unsigned i = 0; i < words; ++i) data[i] = i;
    uint64_t sum = 0, begin = unix_ms();
    double start = seconds();
    for (unsigned repeat = 0; repeat < 8; ++repeat)
        for (unsigned i = 0; i < words; ++i) {
            uint32_t value = data[i] + repeat;
            data[i] = value;
            sum += value;
        }
    int ok = diag_row(log, "stream_read_write", pass, (uint64_t)words * 4,
                      (uint64_t)words * 8, sum, begin, start);
    free((void *)data);
    return ok;
}

static atomic_uint contention;
#ifdef _WIN32
static DWORD WINAPI contention_entry(LPVOID unused)
#else
static void *contention_entry(void *unused)
#endif
{
    (void)unused;
    for (unsigned i = 0; i < 262144; ++i)
        atomic_fetch_add_explicit(&contention, 1, memory_order_seq_cst);
    return 0;
}

static int dia_contended(FILE *log, unsigned pass) {
    worker_thread threads[WORKERS];
    unsigned started = 0;
    int ok = 1;
    atomic_store(&contention, 0);
    uint64_t begin = unix_ms();
    double start = seconds();
    for (; started < WORKERS; ++started) {
#ifdef _WIN32
        threads[started] = CreateThread(NULL, 0, contention_entry, NULL, 0, NULL);
        if (!threads[started]) break;
#else
        if (pthread_create(&threads[started], NULL, contention_entry, NULL)) break;
#endif
    }
    for (unsigned i = 0; i < started; ++i) if (!worker_join(threads[i])) ok = 0;
    unsigned value = atomic_load(&contention);
    return ok && started == WORKERS && value == 1048576 &&
        diag_row(log, "atomic_contended_4", pass, 4, 1048576, value, begin, start);
}

static int diagnostics(FILE *log, const char *architecture) {
    if (fprintf(log, "{\"event\":\"start\",\"revision\":4,\"architecture\":\"%s\"}\n",
                architecture) < 0 || fflush(log)) return 0;
    int ok = 1;
    const unsigned sizes[] = {4096, 65536, 524288, 2097152, 8388608};
    for (unsigned pass = 1; ok && pass <= DIAG_REPEATS; ++pass) {
        uint64_t x = UINT64_C(0x3d9485), begin = unix_ms();
        double start = seconds();
        for (uint64_t i = 0; i < DIAG_OPS; ++i) x = mix(x + i);
        ok = diag_row(log, "integer_dependency", pass, 0, DIAG_OPS, x, begin, start);
        double lanes[16];
        for (unsigned i = 0; i < 16; ++i) lanes[i] = i + 1;
        begin = unix_ms(); start = seconds();
        for (unsigned i = 0; i < (1u << 20); ++i)
            for (unsigned j = 0; j < 16; ++j) lanes[j] = lanes[j] * 0.5 + (i & 255);
        uint64_t checksum = 0;
        for (unsigned j = 0; j < 16; ++j) checksum = mix(checksum ^ (uint64_t)(lanes[j] * 1024));
        ok = ok && diag_row(log, "floating_lanes", pass, 128, UINT64_C(16) << 20,
                            checksum, begin, start);
        for (unsigned i = 0; ok && i < sizeof(sizes)/sizeof(sizes[0]); ++i)
            ok = dia_memory(log, pass, sizes[i]);
        ok = ok && dia_stream(log, pass) && dia_contended(log, pass);
    }
    ok = ok && fprintf(log, "{\"event\":\"end\",\"complete\":true}\n") > 0 && fflush(log) == 0;
    return ok;
}
