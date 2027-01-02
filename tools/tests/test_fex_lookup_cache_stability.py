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
        if name.startswith(("0072", "0075")):
            return (core.parent / "IR/Passes/RegisterAllocationPass.cpp").read_text()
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


    def test_register_spill_source_mask_and_candidate(self):
        source = postimage("0072-*.patch")
        mask = function(source, "uint32_t SourceRegisterMask(")
        start = source.index("Ref Candidate = nullptr;")
        stop = source.index('LOGMAN_THROW_A_FMT(Candidate != nullptr', start)
        candidate = source[start:stop]
        self.run_cpp(r"""
#include <cassert>
#include <bit>
#include <cstdint>
#include <random>
#include <vector>
struct Arg {
    enum Kind {Immediate, SSA, Inline, Invalid};
    Kind kind=Invalid;
    unsigned value=0;
    bool kill=false;
    bool IsImmediate() const {return kind==Immediate;}
    void ClearKill() {kill=false;}
    struct Id {unsigned Value;};
    Id ID() const {return {value};}
};
struct PhysicalRegister {
    uint8_t Class=0, Reg=0;
    PhysicalRegister()=default;
    PhysicalRegister(unsigned c,unsigned r):Class(c),Reg(r){}
    explicit PhysicalRegister(Arg a):Class(a.value >> 5),Reg(a.value & 31){}
    static PhysicalRegister Invalid() {return {};}
    bool operator==(const PhysicalRegister&) const=default;
};
struct IROp_Header {int Op=0;Arg Args[8];};
namespace IR {int GetRAArgs(int n) {return n;}}
struct Node {unsigned id; bool remat;};
using Ref=Node*;
struct RegisterClassData {uint32_t Available=0,Count=16;Ref RegToSSA[32]{};};
struct View {
    Arg::Id GetID(Ref n) {return {n->id};}
    template<class T> Ref GetOp(Ref n) {return n;}
};
#define LOGMAN_THROW_A_FMT(cond,...) assert(cond)
#define foreach_bit(b,x) for(uint32_t bits=(x),b;bits && ((b)=std::countr_zero(bits),true);bits &= bits-1)
struct Allocator {
    RegisterClassData Classes[8];
    std::vector<PhysicalRegister> SSAToReg=std::vector<PhysicalRegister>(32);
    std::vector<uint32_t> NextUses=std::vector<uint32_t>(32);
    Node nodes[32]{};
    View view,*IR=&view;
    unsigned classifications=0;
    bool IsValidArg(Arg a) {++classifications;assert(!a.kill);return a.kind==Arg::SSA;}
    static uint32_t GetRegBits(PhysicalRegister r) {return 1u<<r.Reg;}
    static bool Rematerializable(Ref n) {return n->remat;}
""" + mask + r"""
    int Select(RegisterClassData* Class,IROp_Header* Exclude) {
""" + candidate + r"""
        return Candidate ? int(BestReg) : -1;
    }
    bool ReferenceHasSource(IROp_Header* op, PhysicalRegister reg, unsigned& checks) {
        for(int i=0;i<op->Op;++i) {
            ++checks;
            auto a=op->Args[i];
            if(a.kind==Arg::Immediate && PhysicalRegister(a)==reg) return true;
            if(a.kind==Arg::SSA && SSAToReg[a.value]==reg) return true;
        }
        return false;
    }
    int ReferenceSelect(unsigned cls,IROp_Header* op,unsigned& checks) {
        const auto& c=Classes[cls];
        unsigned best=UINT32_MAX;int reg=-1;
        for(unsigned i=0;i<c.Count;++i) {
            if((c.Available & (1u<<i)) || ReferenceHasSource(op,PhysicalRegister(cls,i),checks)) continue;
            auto n=c.RegToSSA[i];
            auto score=NextUses[n->id]+(n->remat ? 0u : 100000u);
            if(score<best) {best=score;reg=int(i);}
        }
        return reg;
    }
    void Setup(unsigned cls,unsigned count,uint32_t available) {
        auto& c=Classes[cls];c.Count=count;c.Available=available;
        for(unsigned i=0;i<32;++i) {
            nodes[i]={i,false};c.RegToSSA[i]=&nodes[i];
            SSAToReg[i]=PhysicalRegister(cls,i);NextUses[i]=i;
        }
    }
};
int main() {
    Allocator a;
    a.Setup(1,16,0);
    IROp_Header op{};op.Op=4;
    for(unsigned i=0;i<4;++i) op.Args[i]={Arg::SSA,i,true};
    unsigned scans=0;
    assert(a.ReferenceSelect(1,&op,scans)==4 && scans==58);
    assert(a.Select(&a.Classes[1],&op)==4 && a.classifications==4);
    std::mt19937 rng(7201);
    for(unsigned trial=0;trial<25000;++trial) {
        unsigned cls=1+rng()%7,count=1+rng()%31;
        auto available=rng() & ((1u<<count)-1);
        a.Setup(cls,count,available);
        for(unsigned i=0;i<32;++i) {
            a.nodes[i].remat=(rng()%4)==0;
            a.NextUses[i]=rng()%100;
            if(i>=count) a.SSAToReg[i]=PhysicalRegister((cls+1)%8,i);
        }
        op.Op=rng()%9;
        for(int i=0;i<op.Op;++i) {
            auto kind=Arg::Kind(rng()%4);
            unsigned value=kind==Arg::Immediate ? rng()%256 : rng()%32;
            op.Args[i]={kind,value,true};
        }
        unsigned checks=0;
        uint32_t expected=0;
        for(unsigned r=0;r<32;++r)
            if(a.ReferenceHasSource(&op,PhysicalRegister(cls,r),checks)) expected |= 1u<<r;
        assert(a.SourceRegisterMask(&op,&a.Classes[cls])==expected);
        assert(a.Select(&a.Classes[cls],&op)==a.ReferenceSelect(cls,&op,checks));
    }
}
""")

    def test_post_ra_merge_rejects_impossible_register_pairs(self):
        source = postimage("0075-*.patch")
        start = source.index("  const bool SameRegister =")
        stop = source.index("  auto LastOp", start)
        guard = source[start:stop]
        self.assertIn("if (SameRegister && KillMove(", source)
        self.run_cpp(r"""
#include <cassert>
enum Opcode { OP_PUSH, OP_POP, OP_DIV, OP_UDIV, OP_XGETBV, OP_AND, OP_OR, OP_STORE, OP_COPY };
struct IROp_Header { Opcode Op; };
int PhysicalRegister(int node) { return node; }
bool reaches_merge(int LastNode, int CodeNode, IROp_Header* IROp) {
""" + guard + r"""
    return true;
}
int main() {
    unsigned checked=0, skipped=0;
    for(int op=OP_PUSH; op<=OP_COPY; ++op) {
        IROp_Header header{static_cast<Opcode>(op)};
        for(int last=0; last<32; ++last) for(int current=0; current<32; ++current) {
            bool expected = (last == current || op <= OP_XGETBV);
            bool actual = reaches_merge(last, current, &header);
            assert(actual == expected);
            ++checked;
            if (!actual) ++skipped;
        }
    }
    assert(checked==9216 && skipped==3968);
}
""")

    @unittest.skipUnless(os.environ.get("FEX_PATCHED_SOURCE"), "requires the complete patched FEX source")
    def test_guest_hash_copy_batches_preserve_bytes_and_faults(self):
        method = function(postimage("0073-*.patch"), "bool HashGuestMemory(")
        self.run_cpp(r"""
#include <algorithm>
#include <cassert>
#include <cstdint>
#include <cstring>
#include <vector>
static unsigned copies;
static uintptr_t start, limit;
namespace FEXCore::Utils::FaultSafeRead {
bool Copy(void* to,const void* from,size_t size) {
    ++copies;
    auto address=reinterpret_cast<uintptr_t>(from);
    if(address<start || address>limit || size>limit-address) return false;
    std::memcpy(to,from,size);
    return true;
}
}
template<typename UpdateFn>
""" + method + r"""
int main() {
    std::vector<uint8_t> data(8192);
    for(size_t i=0;i<data.size();i++) data[i]=uint8_t(i*37);
    start=reinterpret_cast<uintptr_t>(data.data());
    limit=start+data.size();
    for(size_t length: {0,1,255,256,257,1023,1024,1025,4096,8192}) {
        copies=0;
        std::vector<uint8_t> out;
        auto update=[&](const uint8_t* p,size_t n){out.insert(out.end(),p,p+n);};
        assert(HashGuestMemory(update,start,length));
        assert(out==std::vector<uint8_t>(data.begin(),data.begin()+length));
        assert(copies==(length+1023)/1024);
    }
    limit=start+1500;
    unsigned updated=0;
    assert(!HashGuestMemory([&](const uint8_t*,size_t n){updated+=n;},start,2048));
    assert(updated==1024);
}
""")

    @unittest.skipUnless(os.environ.get("FEX_PATCHED_SOURCE"), "requires the complete patched FEX source")
    def test_index_batch_capacity_precedes_file_locks(self):
        method = function(postimage("0074-*.patch"), "bool IndexedDB::StoreCacheBlobs(")
        self.assertLess(method.index("IndexData.reserve("), method.index("CacheFOZ.Lock("))
        self.assertLess(method.index("CacheData.reserve("), method.index("CacheFOZ.Lock("))
        self.assertIn("TotalIndexSize += Store.IndexBlob.size();", method)
        self.assertIn("BlobOverhead + sizeof(MesaFOZ::mesa_index_db_file_entry)", method)
        self.assertIn("CacheFOZ.Append(CacheData) && IndexFOZ.Append(IndexData)", method)
        self.run_cpp(r"""
#include <cassert>
#include <cstdint>
#include <vector>
#include <span>
#include <initializer_list>
#include <sys/types.h>
using std::size_t;
namespace MesaFOZ {
struct foz_payload_key {uint8_t bytes[40];};
struct foz_payload_header {uint32_t words[4];};
struct __attribute__((packed)) mesa_index_db_file_entry {
    uint64_t hash; uint32_t size; uint64_t last_access_time; uint64_t cache_db_file_offset;
};
}
namespace fextl {using std::vector;}
static bool locked=false;
static unsigned appends=0;
static void AddBlob(std::vector<uint8_t>& data,const MesaFOZ::foz_payload_key&,
                    std::initializer_list<std::span<const uint8_t>> chunks) {
    assert(locked);
    auto cap=data.capacity();
    data.resize(data.size()+sizeof(MesaFOZ::foz_payload_key)+sizeof(MesaFOZ::foz_payload_header));
    for(auto bytes:chunks) data.insert(data.end(),bytes.begin(),bytes.end());
    assert(data.capacity()==cap);
}
struct File {
    bool Lock(int) {locked=true;return true;}
    void Unlock(){locked=false;}
    long Size(){return 16;}
    bool Append(const std::vector<uint8_t>& data){assert(locked && !data.empty());++appends;return true;}
};
struct IndexedDB {
    bool ReadOnly=false,MaxSizeReached=false,CacheFileMapping=true;
    uint64_t CacheFileSize=16,MaxFileSize=1<<20;
    File CacheFOZ,IndexFOZ;
    static constexpr int STORE_LOCK_TIMEOUT_MS=1;
    struct CacheStore {
        MesaFOZ::foz_payload_key UniqueKey{};
        uint64_t LookupKey=0;
        std::vector<uint8_t> Blob,IndexBlob;
        uint64_t Offset=0;
    };
    bool StoreCacheBlobs(std::span<CacheStore> Stores);
};
""" + method + r"""
int main() {
    IndexedDB db;
    std::vector<IndexedDB::CacheStore> stores(200);
    for(size_t i=0;i<stores.size();i++) {
        stores[i].Blob.resize(13+i);
        stores[i].IndexBlob.resize(8+i%31);
    }
    assert(db.StoreCacheBlobs(stores));
    assert(appends==2 && !locked);
    uint64_t offset=16;
    for(const auto& store:stores) {
        offset+=sizeof(MesaFOZ::foz_payload_key)+sizeof(MesaFOZ::foz_payload_header);
        assert(store.Offset==offset);
        offset+=store.Blob.size();
    }
    assert(db.CacheFileSize==offset);
    db.MaxFileSize=offset;
    assert(!db.StoreCacheBlobs(stores));
    assert(appends==2);
}
""")
