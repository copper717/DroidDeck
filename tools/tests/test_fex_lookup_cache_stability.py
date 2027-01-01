import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

PATCHES = pathlib.Path(__file__).resolve().parents[1] / "fex/patches"


def postimage(name):
    source = os.environ.get("FEX_PATCHED_SOURCE")
    if source:
        core = pathlib.Path(source) / "FEXCore/Source/Interface/Core"
        names = ("LookupCache.cpp", "LookupCache.h") if name.startswith("0069") else ("DiskCache.cpp", "DiskCache.h")
        return "\n".join((core / filename).read_text() for filename in names)
    patch = next(PATCHES.glob(name)).read_text()
    return "\n".join(line[1:] for line in patch.splitlines()
                     if line.startswith((" ", "+")) and not line.startswith("+++"))


def function(text, signature):
    start = text.index(signature)
    brace = text.index("{", start)
    depth = 1
    end = brace + 1
    while depth:
        depth += (text[end] == "{") - (text[end] == "}")
        end += 1
    return text[start:end]


@unittest.skipUnless(shutil.which("g++"), "requires native C++ compiler")
class LookupCacheStabilityTest(unittest.TestCase):
    def run_cpp(self, source):
        with tempfile.TemporaryDirectory() as tmp:
            p = pathlib.Path(tmp) / "test.cpp"
            p.write_text(source)
            subprocess.run(["g++", "-std=c++20", "-Wall", "-Wextra", "-Werror", "-pthread",
                            str(p), "-o", str(p.with_suffix(""))], check=True)
            subprocess.run([str(p.with_suffix(""))], check=True)

    @unittest.skipUnless(os.environ.get("FEX_PATCHED_SOURCE"), "requires the complete patched FEX source")
    def test_preserves_previous_lookup_invalidation_fixes(self):
        source = postimage("0069-*.patch")
        self.assertIn("bool HasBlockExecutableRange(uint64_t Page", source)
        self.assertIn("L1Entry.GuestCode = ~Address;", source)

    def test_dynamic_l1_debounces_shrink_and_samples_clock(self):
        text = postimage("0069-*.patch")
        policy = function(text, "void UpdateDynamicL1Stats(")
        policy = policy.replace("std::chrono::steady_clock::now()", "fake_now()")
        self.run_cpp(r"""
#include <cassert>
#include <chrono>
#include <cstdint>
#include <cstddef>
using namespace std::chrono;
static steady_clock::time_point fake_time{};
static unsigned reads=0, discards=0;
static auto fake_now() { ++reads; return fake_time; }
namespace FEXCore {
namespace Core { struct InternalThreadState { struct Frame { struct { uintptr_t L1Mask; } State; } *CurrentFrame; }; }
namespace Allocator { void VirtualDontNeed(void*, size_t, bool) { ++discards; } }
}
struct Cache {
    struct LookupCacheEntry { uintptr_t GuestCode, HostCode; };
    LookupCacheEntry backing[64]{};
    uintptr_t L1Pointer = reinterpret_cast<uintptr_t>(backing);
    static constexpr size_t MIN_L1_ENTRIES=8, MAX_L1_ENTRIES=64;
    size_t CurrentL1Entries=8;
    uintptr_t L1PointerMask=7;
    uint64_t L2L3CacheHits=0;
    unsigned LowHitWindows=0, adds=0;
    steady_clock::time_point LastPeriod{};
    static constexpr seconds SamplePeriod{1};
    unsigned DynamicL1CacheIncreaseCountHeuristic() { return 250; }
    unsigned DynamicL1CacheDecreaseCountHeuristic() { return 50; }
    uintptr_t GetScaledL1PointerMask() { return L1PointerMask*16; }
    void AddL1Entry(uint64_t, uint64_t) { ++adds; }
""" + policy + r"""
};
int main() {
    Cache c;
    FEXCore::Core::InternalThreadState::Frame frame{};
    FEXCore::Core::InternalThreadState thread{&frame};
    auto hit=[&] { c.UpdateDynamicL1Stats(&thread,1,2); };
    for (int i=0;i<400;i++) hit();
    assert(reads==25);
    fake_time += seconds(1);
    hit(); // 401st hit samples the clock
    assert(c.CurrentL1Entries==16 && discards==1 && c.adds==1);
    for(int i=0;i<2;i++) { fake_time += seconds(1); hit(); }
    assert(c.CurrentL1Entries==16);
    fake_time += seconds(1); hit();
    assert(c.CurrentL1Entries==8 && discards==2);
    assert(frame.State.L1Mask==7*16);
}
""")

    def test_l2_allocator_uses_last_page_and_reset(self):
        text = postimage("0069-*.patch")
        allocate = function(text, "uintptr_t AllocateBackingForPage()")
        clear = function(text, "void LookupCache::ClearThreadLocalCaches(")
        self.assertIn("AllocateOffset = 0;", clear)
        self.run_cpp(r"""
#include <cassert>
#include <cstdint>
#include <cstddef>
struct Cache {
    static constexpr size_t CODE_SIZE=128, SIZE_PER_PAGE=32;
    uintptr_t PageMemory=1024;
    size_t AllocateOffset=0;
""" + allocate + r"""
};
int main() {
    Cache c;
    for(unsigned i=0;i<4;i++) assert(c.AllocateBackingForPage()==1024+i*32);
    assert(c.AllocateBackingForPage()==0);
    c.AllocateOffset=0;
    assert(c.AllocateBackingForPage()==1024);
}
""")

    def test_prune_queue_coalesces_concurrent_requests(self):
        text = postimage("0070-*.patch")
        method = function(text, "void DiskCache::QueueMemoryLRUPrune()")
        self.run_cpp(r"""
#include <atomic>
#include <cassert>
#include <memory>
#include <thread>
#include <vector>
namespace fextl { using std::make_unique; }
struct DiskCache {
    struct PruneMemoryLRUWorkItem { explicit PruneMemoryLRUWorkItem(DiskCache*) {} };
    struct Queue {
        std::atomic<unsigned> count{0};
        void QueueWork(std::unique_ptr<PruneMemoryLRUWorkItem>) { ++count; }
    } queue, *Writer=&queue;
    std::atomic<uint64_t> MemoryLRUCurrentSize{0};
    uint64_t MemoryLRUMaxSize=100, MemoryLRUEvictThreshold=4;
    std::atomic<bool> MemoryLRUPruneQueued{};
    void QueueMemoryLRUPrune();
};
""" + method + r"""
int main() {
    DiskCache c;
    c.QueueMemoryLRUPrune();
    assert(c.queue.count==0);
    c.MemoryLRUCurrentSize=200;
    std::vector<std::thread> threads;
    for(int i=0;i<8;i++) threads.emplace_back([&] { for(int j=0;j<1000;j++) c.QueueMemoryLRUPrune(); });
    for(auto& t:threads) t.join();
    assert(c.queue.count==1);
    c.MemoryLRUPruneQueued.store(false);
    c.QueueMemoryLRUPrune();
    assert(c.queue.count==2);
    c.Writer=nullptr;
    c.MemoryLRUPruneQueued.store(false);
    c.QueueMemoryLRUPrune();
    assert(c.queue.count==2);
}
""")
