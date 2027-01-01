#define _POSIX_C_SOURCE 200809L
#include <inttypes.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifdef _WIN32
#include <windows.h>
#else
#include <pthread.h>
#include <time.h>
#endif

#define REVISION 1
#define WORKERS 4
#define WORDS (1u << 20)
#define STANDARD_STEPS (UINT64_C(1) << 24)
#define QUICK_STEPS (UINT64_C(1) << 12)

struct work {
    uint32_t *memory;
    uint64_t steps, seed, result;
};

static uint64_t mix(uint64_t x) {
    x ^= x >> 30;
    x *= UINT64_C(0xbf58476d1ce4e5b9);
    x ^= x >> 27;
    x *= UINT64_C(0x94d049bb133111eb);
    return x ^ (x >> 31);
}

static void run_work(struct work *work) {
    uint64_t x = work->seed;
    for (uint64_t i = 0; i < work->steps; ++i) {
        uint32_t index = (uint32_t)x & (WORDS - 1);
        uint32_t value = work->memory[index];
        x = mix(x + value + i);
        if ((x & 3) == 0)
            x ^= (x << 17) | (x >> 47);
        else
            x += (x << 9) ^ (x >> 13);
        work->memory[index] = (uint32_t)x;
    }
    work->result = x;
}

#ifdef _WIN32
typedef HANDLE worker_thread;
static DWORD WINAPI worker_entry(LPVOID arg) {
    run_work(arg);
    return 0;
}
static int worker_start(worker_thread *thread, struct work *work) {
    *thread = CreateThread(NULL, 0, worker_entry, work, 0, NULL);
    return *thread != NULL;
}
static int worker_join(worker_thread thread) {
    DWORD result = WaitForSingleObject(thread, INFINITE);
    CloseHandle(thread);
    return result == WAIT_OBJECT_0;
}
static double seconds(void) {
    LARGE_INTEGER ticks, frequency;
    QueryPerformanceCounter(&ticks);
    QueryPerformanceFrequency(&frequency);
    return (double)ticks.QuadPart / (double)frequency.QuadPart;
}
#else
typedef pthread_t worker_thread;
static void *worker_entry(void *arg) {
    run_work(arg);
    return NULL;
}
static int worker_start(worker_thread *thread, struct work *work) {
    return pthread_create(thread, NULL, worker_entry, work) == 0;
}
static int worker_join(worker_thread thread) {
    return pthread_join(thread, NULL) == 0;
}
static double seconds(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0)
        abort();
    return (double)now.tv_sec + (double)now.tv_nsec / 1e9;
}
#endif

static int phase(FILE *log, const char *name, unsigned count, uint64_t steps, unsigned pass) {
    struct work work[WORKERS] = {0};
    worker_thread threads[WORKERS];
    unsigned started = 0;
    int success = 1;
    uint64_t checksum = 0;
    double start, elapsed;
    for (unsigned i = 0; i < count; ++i) {
        work[i].memory = malloc(WORDS * sizeof(uint32_t));
        if (!work[i].memory) {
            success = 0;
            goto cleanup;
        }
        work[i].seed = mix(UINT64_C(0x43a9dfbf37e12485) + i);
        work[i].steps = steps;
        for (unsigned j = 0; j < WORDS; ++j)
            work[i].memory[j] = (uint32_t)mix(work[i].seed + j);
    }
    start = seconds();
    if (count == 1) {
        run_work(&work[0]);
    } else {
        for (; started < count; ++started) {
            if (!worker_start(&threads[started], &work[started])) {
                success = 0;
                break;
            }
        }
        for (unsigned i = 0; i < started; ++i)
            if (!worker_join(threads[i]))
                success = 0;
    }
    elapsed = seconds() - start;
    if (!success || elapsed <= 0) {
        success = 0;
        goto cleanup;
    }
    for (unsigned i = 0; i < count; ++i)
        checksum = mix(checksum ^ work[i].result);
    if (fprintf(log, "{\"event\":\"phase\",\"name\":\"%s\",\"pass\":%u,\"threads\":%u,"
                     "\"steps\":%" PRIu64 ",\"elapsed_ms\":%.3f,\"checksum\":\"%016" PRIx64 "\"}\n",
                name, pass, count, steps * count, elapsed * 1000, checksum) < 0 || fflush(log) != 0)
        success = 0;
cleanup:
    for (unsigned i = 0; i < count; ++i)
        free(work[i].memory);
    return success;
}

int main(int argc, char **argv) {
    const char *output = NULL;
    int quick = 0, success = 1;
    for (int i = 1; i < argc; ++i) {
        if (!strcmp(argv[i], "--quick")) quick = 1;
        else if (!strcmp(argv[i], "--output") && i + 1 < argc) output = argv[++i];
        else return 2;
    }
    FILE *log = output ? fopen(output, "w") : stdout;
    if (!log) return 1;
    uint64_t steps = quick ? QUICK_STEPS : STANDARD_STEPS;
#if defined(__x86_64__) || defined(_M_X64)
    const char *architecture = "x86_64";
#else
    const char *architecture = "other";
#endif
    if (fprintf(log, "{\"event\":\"start\",\"revision\":%d,\"profile\":\"%s\",\"architecture\":\"%s\","
                     "\"words_per_worker\":%u,\"steps_per_worker\":%" PRIu64 "}\n",
                REVISION, quick ? "quick" : "standard", architecture, WORDS, steps) < 0 || fflush(log) != 0)
        success = 0;
    for (unsigned pass = 1; success && pass <= 3; ++pass)
        success = phase(log, "single", 1, steps, pass) && phase(log, "multi", WORKERS, steps, pass);
    if (fprintf(log, "{\"event\":\"end\",\"complete\":%s}\n", success ? "true" : "false") < 0 || fflush(log) != 0)
        success = 0;
    if (output && fclose(log) != 0) success = 0;
    return success ? 0 : 1;
}
