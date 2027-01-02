#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <inttypes.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifdef _WIN32
#include <windows.h>
int benchmark_graphics(FILE *log, int detail);
#else
#include <pthread.h>
#include <time.h>
#endif

#define REVISION 3
#define WORKERS 4
#define WORDS (1u << 20)
#define STANDARD_STEPS (UINT64_C(1) << 24)
#define QUICK_STEPS (UINT64_C(1) << 12)
#define STRESS_PASSES 600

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
static HWND progress_window;
static unsigned progress_total = 6;
static HANDLE progress_ready, progress_thread;

static LRESULT CALLBACK progress_proc(HWND window, UINT message, WPARAM value, LPARAM data) {
    if (message == WM_APP + 1) {
        char title[96];
        snprintf(title, sizeof(title), "DroidDeck Benchmark - Phase %u of %u", (unsigned)value, progress_total);
        SetWindowTextA(window, title);
        return 0;
    }
    if (message == WM_CLOSE) {
        DestroyWindow(window);
        return 0;
    }
    if (message == WM_DESTROY) {
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcA(window, message, value, data);
}

static DWORD WINAPI progress_entry(LPVOID unused) {
    (void)unused;
    HINSTANCE instance = GetModuleHandleA(NULL);
    WNDCLASSA type = {0};
    type.lpfnWndProc = progress_proc;
    type.hInstance = instance;
    type.hbrBackground = (HBRUSH)(INT_PTR)(COLOR_WINDOW + 1);
    type.lpszClassName = "DroidDeckFixedWork";
    if (RegisterClassA(&type))
        progress_window = CreateWindowExA(0, type.lpszClassName, "DroidDeck Benchmark",
            WS_OVERLAPPEDWINDOW | WS_VISIBLE, CW_USEDEFAULT, CW_USEDEFAULT, 540, 180,
            NULL, NULL, instance, NULL);
    if (progress_window)
        CreateWindowExA(0, "STATIC", "Fixed CPU workload running. Results are saved automatically.",
            WS_CHILD | WS_VISIBLE | SS_CENTER, 20, 30, 480, 50, progress_window, NULL, instance, NULL);
    SetEvent(progress_ready);
    if (progress_window) {
        MSG message;
        while (GetMessageA(&message, NULL, 0, 0) > 0) {
            TranslateMessage(&message);
            DispatchMessageA(&message);
        }
    }
    return 0;
}

static void progress_start(void) {
    progress_ready = CreateEventA(NULL, TRUE, FALSE, NULL);
    if (progress_ready)
        progress_thread = CreateThread(NULL, 0, progress_entry, NULL, 0, NULL);
    if (progress_thread && WaitForSingleObject(progress_ready, 5000) != WAIT_OBJECT_0)
        return;
}

static void progress(unsigned phase) {
    if (progress_ready && WaitForSingleObject(progress_ready, 0) == WAIT_OBJECT_0 && progress_window)
        PostMessageA(progress_window, WM_APP + 1, phase, 0);
}

static void progress_stop(void) {
    if (progress_ready && WaitForSingleObject(progress_ready, 0) == WAIT_OBJECT_0 && progress_window)
        PostMessageA(progress_window, WM_CLOSE, 0, 0);
    if (progress_thread) {
        WaitForSingleObject(progress_thread, 2000);
        CloseHandle(progress_thread);
    }
}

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
static uint64_t unix_ms(void) {
    FILETIME value;
    ULARGE_INTEGER ticks;
    GetSystemTimeAsFileTime(&value);
    ticks.LowPart = value.dwLowDateTime;
    ticks.HighPart = value.dwHighDateTime;
    return (ticks.QuadPart - UINT64_C(116444736000000000)) / 10000;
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
static uint64_t unix_ms(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_REALTIME, &now) != 0)
        abort();
    return (uint64_t)now.tv_sec * 1000 + (uint64_t)now.tv_nsec / 1000000;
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
    uint64_t started_at = unix_ms();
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
    if (!log) {
        success = checksum == UINT64_C(0x079b82eda49d6f28);
        goto cleanup;
    }
    if (fprintf(log, "{\"event\":\"phase\",\"name\":\"%s\",\"pass\":%u,\"threads\":%u,"
                     "\"steps\":%" PRIu64 ",\"start_unix_ms\":%" PRIu64 ",\"elapsed_ms\":%.3f,\"checksum\":\"%016" PRIx64 "\"}\n",
                name, pass, count, steps * count, started_at, elapsed * 1000, checksum) < 0 || fflush(log) != 0)
        success = 0;
cleanup:
    for (unsigned i = 0; i < count; ++i)
        free(work[i].memory);
    return success;
}

#ifdef _WIN32
int benchmark_mixed_cpu(void) {
    for (unsigned i = 0; i < 120; ++i)
        if (!phase(NULL, "multi", WORKERS, STANDARD_STEPS, i+1))
            return 0;
    return 1;
}
#endif

#include "diagnostics.h"

int main(int argc, char **argv) {
    const char *output = NULL;
    int quick = 0, stress = 0, diagnostic = 0, detail = 0, success = 1;
    for (int i = 1; i < argc; ++i) {
        if (!strcmp(argv[i], "--quick")) quick = 1;
        else if (!strcmp(argv[i], "--stress")) stress = 1;
        else if (!strcmp(argv[i], "--stress-v4")) { stress = 1; detail = 1; }
        else if (!strcmp(argv[i], "--diagnostics")) diagnostic = 1;
        else if (!strcmp(argv[i], "--output") && i + 1 < argc) output = argv[++i];
        else {
            fprintf(stderr, "Benchmark: invalid command line argument %s\n", argv[i]);
            return 2;
        }
    }
    if (quick + stress + diagnostic > 1) return 2;
#ifndef _WIN32
    (void)detail;
#endif
    unsigned passes = stress ? STRESS_PASSES : 3;
    FILE *log = output ? fopen(output, "w") : stdout;
    if (!log) {
        fprintf(stderr, "Benchmark: cannot open output %s: %s\n", output, strerror(errno));
        return 1;
    }
    uint64_t steps = quick ? QUICK_STEPS : STANDARD_STEPS;
#if defined(__x86_64__) || defined(_M_X64)
    const char *architecture = "x86_64";
#elif defined(__aarch64__)
    const char *architecture = "arm64";
#else
    const char *architecture = "other";
#endif
    if (diagnostic) {
#ifdef _WIN32
        progress_start();
#endif
        int ok = diagnostics(log, architecture);
#ifdef _WIN32
        progress_stop();
#endif
        if (output && fclose(log) != 0) ok = 0;
        return ok ? 0 : 1;
    }
    if (fprintf(log, "{\"event\":\"start\",\"revision\":%d,\"profile\":\"%s\",\"architecture\":\"%s\","
                     "\"words_per_worker\":%u,\"steps_per_worker\":%" PRIu64 "}\n",
                REVISION, quick ? "quick" : stress ? "stress" : "standard", architecture, WORDS, steps) < 0 || fflush(log) != 0)
        success = 0;
#ifdef _WIN32
    progress_total = 2 * passes;
    if (!quick) progress_start();
#endif
    for (unsigned pass = 1; success && pass <= passes; ++pass) {
#ifdef _WIN32
        if (!quick) progress(2 * pass - 1);
#endif
        success = phase(log, "single", 1, steps, pass);
#ifdef _WIN32
        if (!quick) progress(2 * pass);
#endif
        if (success) success = phase(log, "multi", WORKERS, steps, pass);
    }
#ifdef _WIN32
    if (!quick) progress_stop();
    if (stress && success) success = benchmark_graphics(log, detail);
#endif
    if (fprintf(log, "{\"event\":\"end\",\"complete\":%s}\n", success ? "true" : "false") < 0 || fflush(log) != 0)
        success = 0;
    if (output && fclose(log) != 0) {
        fprintf(stderr, "Benchmark: cannot close output: %s\n", strerror(errno));
        success = 0;
    }
    if (!success)
        fprintf(stderr, "Benchmark: workload or output failed before completion\n");
    return success ? 0 : 1;
}


