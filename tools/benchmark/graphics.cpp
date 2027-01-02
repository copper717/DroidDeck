#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <d3d11.h>
#include <d3d12.h>
#include <dxgi1_4.h>
#include <d3dcompiler.h>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <climits>

extern "C" int benchmark_mixed_cpu(void);

namespace {
constexpr unsigned Width = 1280, Height = 720, Frames = 1200, MixedFrames = 24000, Warmup = 60, Group = 60;
constexpr unsigned Batches = 12;
template<class T> struct Com {
    T *p = nullptr;
    ~Com() { if (p) p->Release(); }
    T *operator->() const { return p; }
    T **put() { return &p; }
    Com() = default;
    Com(const Com&) = delete;
    Com& operator=(const Com&) = delete;
};
struct Error { const char *where; HRESULT code; };
void check(HRESULT hr, const char *where) { if (FAILED(hr)) throw Error{where, hr}; }
void ensure(bool ok, const char *where) { if (!ok) throw Error{where, E_FAIL}; }
struct Module {
    HMODULE p;
    explicit Module(const char *name): p(LoadLibraryA(name)) { ensure(p != nullptr, name); }
    ~Module() { FreeLibrary(p); }
    template<class T> T get(const char *name) {
        auto proc = GetProcAddress(p, name);
        ensure(proc != nullptr, name);
        T result; static_assert(sizeof(result)==sizeof(proc));
        std::memcpy(&result,&proc,sizeof(result)); return result;
    }
};
double now() {
    LARGE_INTEGER t, f; QueryPerformanceCounter(&t); QueryPerformanceFrequency(&f);
    return double(t.QuadPart) / double(f.QuadPart);
}
uint64_t unixms() {
    FILETIME ft; ULARGE_INTEGER ticks; GetSystemTimeAsFileTime(&ft);
    ticks.LowPart=ft.dwLowDateTime; ticks.HighPart=ft.dwHighDateTime;
    return (ticks.QuadPart-116444736000000000ULL)/10000;
}
LRESULT CALLBACK window_proc(HWND h, UINT m, WPARAM w, LPARAM l) {
    if (m == WM_CLOSE) { DestroyWindow(h); return 0; }
    return DefWindowProcA(h,m,w,l);
}
struct Window {
    HWND h;
    explicit Window(const char *title) {
        WNDCLASSA wc{}; wc.lpfnWndProc=window_proc; wc.hInstance=GetModuleHandleA(nullptr);
        wc.lpszClassName="DroidDeckGraphicsBenchmark";
        if (!RegisterClassA(&wc) && GetLastError()!=ERROR_CLASS_ALREADY_EXISTS) ensure(false,"RegisterClass");
        RECT rect{0,0,LONG(Width),LONG(Height)};
        AdjustWindowRect(&rect,WS_OVERLAPPEDWINDOW,FALSE);
        h=CreateWindowExA(0,wc.lpszClassName,title,WS_OVERLAPPEDWINDOW|WS_VISIBLE,CW_USEDEFAULT,CW_USEDEFAULT,
                          rect.right-rect.left,rect.bottom-rect.top,nullptr,nullptr,wc.hInstance,nullptr);
        ensure(h!=nullptr,"CreateWindow");
    }
    ~Window() { if (IsWindow(h)) DestroyWindow(h); }
    void pump() {
        MSG msg;
        while (PeekMessageA(&msg,nullptr,0,0,PM_REMOVE)) { TranslateMessage(&msg); DispatchMessageA(&msg); }
        ensure(IsWindow(h),"window_closed");
    }
};
const char Shader[] = R"(
cbuffer Params : register(b0) { uint frame; uint scene; uint batch; uint pad; };
struct V { float4 pos : SV_POSITION; float2 uv : TEXCOORD0; float3 col : COLOR0; };
V vs(uint id:SV_VertexID, uint inst:SV_InstanceID) {
    V o;
    float2 cell=float2(inst%32, (inst/32)%32);
    float a=frame*0.013+inst*0.017+batch*0.31;
    if(scene==0) {
        float2 corners[6]={float2(-1,-1),float2(-1,1),float2(1,1),float2(-1,-1),float2(1,1),float2(1,-1)};
        float2 q=corners[id]; o.uv=q*0.5+0.5;
        float2 p=(cell+0.5)/16-1;
        p+=float2(sin(a),cos(a))*0.024;
        o.pos=float4(p+q*0.075,0.5,1);
    } else {
        uint indices[36]={0,1,2,0,2,3,4,6,5,4,7,6,0,4,5,0,5,1,3,2,6,3,6,7,0,3,7,0,7,4,1,5,6,1,6,2};
        float3 corners[8]={float3(-1,-1,-1),float3(1,-1,-1),float3(1,1,-1),float3(-1,1,-1),
                           float3(-1,-1,1),float3(1,-1,1),float3(1,1,1),float3(-1,1,1)};
        float3 q=corners[indices[id]]; o.uv=q.xy*0.5+0.5;
        float3 p=float3(q.x*cos(a)+q.z*sin(a),q.y,q.z*cos(a)-q.x*sin(a));
        float2 center=(float2(inst%16,inst/16)+0.5)/8-1;
        float w=1.5+p.z*0.25;
        o.pos=float4(center*w+p.xy*0.082,0.4*w+p.z*0.08,w);
    }
    o.col=0.45+0.4*sin(float3(a,a+2.1,a+4.2)); return o;
}
float4 ps(V v):SV_TARGET {
    float z=0.3+0.2*sin(v.uv.x*25+v.uv.y*18);
    [unroll] for(int i=0;i<8;i++) z=frac(z*1.73+sin(z+v.uv.x+i)*0.41);
    return float4(v.col*(0.6+z*0.4),1);
})";
void compile(Module &compiler, const char *entry, const char *target, Com<ID3DBlob> &out) {
    auto fn=compiler.get<decltype(&D3DCompile)>("D3DCompile");
    Com<ID3DBlob> errors;
    check(fn(Shader,sizeof(Shader)-1,"droiddeck",nullptr,nullptr,entry,target,D3DCOMPILE_OPTIMIZATION_LEVEL3,
             0,out.put(),errors.put()),"D3DCompile");
}
struct Mixed {
    HANDLE thread = nullptr;
    uint64_t started = 0, ended = 0;
    bool success = false;
    static DWORD WINAPI run(void *data) {
        auto *self=static_cast<Mixed*>(data);
        self->started=unixms();
        self->success=benchmark_mixed_cpu()!=0;
        self->ended=unixms();
        return 0;
    }
    void start() {
        thread=CreateThread(nullptr,0,run,this,0,nullptr);
        ensure(thread!=nullptr,"CreateMixedCPU");
    }
    void finish(FILE *log,const char *api,unsigned scene) {
        if (!thread) return;
        ensure(WaitForSingleObject(thread,INFINITE)==WAIT_OBJECT_0,"WaitMixedCPU");
        CloseHandle(thread); thread=nullptr;
        std::fprintf(log,"{\"event\":\"mixed_cpu\",\"api\":\"%s\",\"scene\":%u,\"steps\":8053063680,\"threads\":4,\"start_unix_ms\":%llu,\"end_unix_ms\":%llu,\"complete\":%s}\n",
            api,scene,static_cast<unsigned long long>(started),static_cast<unsigned long long>(ended),success?"true":"false");
        ensure(std::fflush(log)==0,"flush");
        ensure(success,"mixed_cpu_checksum");
    }
    ~Mixed() { if(thread) { WaitForSingleObject(thread,INFINITE); CloseHandle(thread); } }
};
struct Params { unsigned frame,scene,batch,pad; };
bool detail_timing = false;
void frame_records(FILE *log, const char *api, unsigned scene, unsigned end, const double *values, uint64_t begin, uint64_t stamp, double submit, double wait, double present) {
    std::fprintf(log,"{\"event\":\"frames\",\"api\":\"%s\",\"scene\":%u,\"first\":%u,\"start_unix_ms\":%llu,\"unix_ms\":%llu,\"frame_ms\":[",
        api,scene,end-Group+1,static_cast<unsigned long long>(begin),static_cast<unsigned long long>(stamp));
    for(unsigned i=0;i<Group;i++) std::fprintf(log,"%s%.4f",i?",":"",values[i]);
    std::fprintf(log,"]");
    if(detail_timing) std::fprintf(log,",\"submit_ms_total\":%.4f,\"completion_wait_ms_total\":%.4f,\"present_ms_total\":%.4f",submit,wait,present);
    std::fprintf(log,"}\n"); ensure(std::fflush(log)==0,"flush");
}
void warmup_record(FILE *log,const char *api,unsigned scene,double first,double total) {
    std::fprintf(log,"{\"event\":\"graphics_warmup\",\"api\":\"%s\",\"scene\":%u,\"first_frame_ms\":%.4f,\"elapsed_ms\":%.4f}\n",api,scene,first,total);
    ensure(std::fflush(log)==0,"flush");
}
void stage(FILE *log,const char *api,unsigned scene,const char *event) {
    std::fprintf(log,"{\"event\":\"%s\",\"api\":\"%s\",\"scene\":%u,\"unix_ms\":%llu}\n",
        event,api,scene,static_cast<unsigned long long>(unixms())); ensure(std::fflush(log)==0,"flush");
}
void init_record(FILE *log,const char *api,unsigned scene,double ms,double shader_ms,const DXGI_ADAPTER_DESC1 &adapter) {
    std::fprintf(log,"{\"event\":\"graphics_init\",\"api\":\"%s\",\"scene\":%u,\"elapsed_ms\":%.4f,\"shader_compile_ms\":%.4f,\"adapter_vendor\":%u,\"adapter_device\":%u,\"software_adapter\":%s}\n",api,scene,ms,shader_ms,adapter.VendorId,adapter.DeviceId,(adapter.Flags & DXGI_ADAPTER_FLAG_SOFTWARE)?"true":"false");
    ensure(std::fflush(log)==0,"flush");
}
void dx11(FILE *log,unsigned scene) {
    double initial=now();
    Window win(scene==2?"DroidDeck DX11 Mixed":scene?"DroidDeck DX11 3D":"DroidDeck DX11 2D");
    Module dll("d3d11.dll"),compiler("d3dcompiler_47.dll");
    auto create=dll.get<decltype(&D3D11CreateDeviceAndSwapChain)>("D3D11CreateDeviceAndSwapChain");
    DXGI_SWAP_CHAIN_DESC sd{}; sd.BufferDesc.Width=Width; sd.BufferDesc.Height=Height;
    sd.BufferDesc.Format=DXGI_FORMAT_R8G8B8A8_UNORM; sd.SampleDesc.Count=1;
    sd.BufferUsage=DXGI_USAGE_RENDER_TARGET_OUTPUT; sd.BufferCount=2; sd.OutputWindow=win.h; sd.Windowed=TRUE;
    sd.SwapEffect=DXGI_SWAP_EFFECT_DISCARD;
    Com<IDXGISwapChain> swap; Com<ID3D11Device> dev; Com<ID3D11DeviceContext> ctx;
    D3D_FEATURE_LEVEL level=D3D_FEATURE_LEVEL_11_0, actual{};
    check(create(nullptr,D3D_DRIVER_TYPE_HARDWARE,nullptr,0,&level,1,D3D11_SDK_VERSION,&sd,swap.put(),dev.put(),&actual,ctx.put()),"D3D11CreateDeviceAndSwapChain");
    Com<IDXGIDevice> dxgidev; check(dev->QueryInterface(IID_PPV_ARGS(dxgidev.put())),"QueryDXGIDevice");
    Com<IDXGIAdapter> adapter0; check(dxgidev->GetAdapter(adapter0.put()),"GetAdapter");
    Com<IDXGIAdapter1> adapter; check(adapter0->QueryInterface(IID_PPV_ARGS(adapter.put())),"QueryAdapter");
    DXGI_ADAPTER_DESC1 adapterdesc{}; check(adapter->GetDesc1(&adapterdesc),"GetAdapterDesc");
    ensure(!(adapterdesc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE),"software_adapter");
    Com<ID3D11Texture2D> back; Com<ID3D11RenderTargetView> rtv;
    check(swap->GetBuffer(0,IID_PPV_ARGS(back.put())),"GetBuffer");
    check(dev->CreateRenderTargetView(back.p,nullptr,rtv.put()),"CreateRenderTargetView");
    Com<ID3D11Texture2D> depth; Com<ID3D11DepthStencilView> dsv;
    D3D11_TEXTURE2D_DESC dd{}; dd.Width=Width; dd.Height=Height; dd.MipLevels=1; dd.ArraySize=1;
    dd.Format=DXGI_FORMAT_D32_FLOAT; dd.SampleDesc.Count=1; dd.BindFlags=D3D11_BIND_DEPTH_STENCIL;
    check(dev->CreateTexture2D(&dd,nullptr,depth.put()),"CreateDepth");
    check(dev->CreateDepthStencilView(depth.p,nullptr,dsv.put()),"CreateDSV");
    double shader_start=now();
    Com<ID3DBlob> vs,ps; compile(compiler,"vs","vs_5_0",vs); compile(compiler,"ps","ps_5_0",ps);
    double shader_ms=(now()-shader_start)*1000;
    Com<ID3D11VertexShader> vshader; Com<ID3D11PixelShader> pshader;
    check(dev->CreateVertexShader(vs->GetBufferPointer(),vs->GetBufferSize(),nullptr,vshader.put()),"CreateVS");
    check(dev->CreatePixelShader(ps->GetBufferPointer(),ps->GetBufferSize(),nullptr,pshader.put()),"CreatePS");
    D3D11_BUFFER_DESC bd{}; bd.ByteWidth=sizeof(Params); bd.BindFlags=D3D11_BIND_CONSTANT_BUFFER;
    Com<ID3D11Buffer> cb; check(dev->CreateBuffer(&bd,nullptr,cb.put()),"CreateConstants");
    D3D11_RASTERIZER_DESC rd{}; rd.FillMode=D3D11_FILL_SOLID; rd.CullMode=D3D11_CULL_NONE; rd.DepthClipEnable=TRUE;
    Com<ID3D11RasterizerState> rs; check(dev->CreateRasterizerState(&rd,rs.put()),"CreateRasterizer");
    D3D11_DEPTH_STENCIL_DESC dsd{}; dsd.DepthEnable=scene!=0; dsd.DepthWriteMask=D3D11_DEPTH_WRITE_MASK_ALL;
    dsd.DepthFunc=D3D11_COMPARISON_LESS_EQUAL;
    D3D11_DEPTH_STENCILOP_DESC stencil{D3D11_STENCIL_OP_KEEP,D3D11_STENCIL_OP_KEEP,D3D11_STENCIL_OP_KEEP,D3D11_COMPARISON_ALWAYS};
    dsd.FrontFace=stencil; dsd.BackFace=stencil;
    Com<ID3D11DepthStencilState> ds; check(dev->CreateDepthStencilState(&dsd,ds.put()),"CreateDepthState");
    D3D11_QUERY_DESC qd{D3D11_QUERY_EVENT,0}; Com<ID3D11Query> q; check(dev->CreateQuery(&qd,q.put()),"CreateQuery");
    D3D11_VIEWPORT vp{0,0,float(Width),float(Height),0,1};
    ctx->RSSetViewports(1,&vp); ctx->RSSetState(rs.p); ctx->OMSetDepthStencilState(ds.p,0);
    ctx->VSSetShader(vshader.p,nullptr,0); ctx->PSSetShader(pshader.p,nullptr,0);
    ctx->VSSetConstantBuffers(0,1,&cb.p); ctx->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    init_record(log,"dx11",scene,(now()-initial)*1000,shader_ms,adapterdesc);
    double values[Group]{}; double first_frame=0, warmup_total=0, submit_total=0, wait_total=0, present_total=0; Mixed mixed; uint64_t group_started=0;
    for(unsigned f=0;f<Warmup+(scene==2?MixedFrames:Frames);f++) {
        if(f>=Warmup && (f-Warmup)%Group==0) group_started=unixms();
        if(scene==2 && f==Warmup) mixed.start();
        win.pump(); double start=now(); const float clear[4]={0.05f,0.07f,0.12f,1};
        ctx->OMSetRenderTargets(1,&rtv.p,dsv.p); ctx->ClearRenderTargetView(rtv.p,clear);
        ctx->ClearDepthStencilView(dsv.p,D3D11_CLEAR_DEPTH,1,0);
        for(unsigned b=0;b<Batches;b++) {
            Params p{f,scene,b,0}; ctx->UpdateSubresource(cb.p,0,nullptr,&p,0,0);
            ctx->DrawInstanced(scene?36:6,scene?256:1024,0,0);
        }
        ctx->End(q.p); ctx->Flush();
        double submitted=detail_timing?now():0;
        HRESULT hr;
        while((hr=ctx->GetData(q.p,nullptr,0,0))==S_FALSE) {
            if(now()-start>20) throw Error{"gpu_wait_timeout",E_FAIL};
            Sleep(0);
        }
        check(hr,"gpu_query"); double completed=detail_timing?now():0;
        check(swap->Present(0,0),"Present");
        double ended=now(), frame_ms=(ended-start)*1000;
        if(detail_timing && f>=Warmup) {
            submit_total+=(submitted-start)*1000; wait_total+=(completed-submitted)*1000;
            present_total+=(ended-completed)*1000;
        }
        if(f<Warmup) {
            if(f==0) first_frame=frame_ms;
            warmup_total+=frame_ms;
            if(f+1==Warmup) warmup_record(log,"dx11",scene,first_frame,warmup_total);
        } else {
            unsigned idx=f-Warmup; values[idx%Group]=frame_ms;
            if((idx+1)%Group==0) {
                frame_records(log,"dx11",scene,idx+1,values,group_started,unixms(),submit_total,wait_total,present_total);
                submit_total=wait_total=present_total=0;
            }
        }
    }
    mixed.finish(log,"dx11",scene);
    ctx->ClearState(); ctx->Flush();
}
struct Event {
    HANDLE h=CreateEventA(nullptr,FALSE,FALSE,nullptr);
    Event() { ensure(h!=nullptr,"CreateEvent"); }
    ~Event() { CloseHandle(h); }
};
void dx12(FILE *log,unsigned scene) {
    double initial=now();
    Window win(scene==2?"DroidDeck DX12 Mixed":scene?"DroidDeck DX12 3D":"DroidDeck DX12 2D");
    Module d3d("d3d12.dll"),dxgi("dxgi.dll"),compiler("d3dcompiler_47.dll");
    auto create=d3d.get<decltype(&D3D12CreateDevice)>("D3D12CreateDevice");
    auto factoryfn=dxgi.get<decltype(&CreateDXGIFactory1)>("CreateDXGIFactory1");
    Com<IDXGIFactory4> factory; check(factoryfn(IID_PPV_ARGS(factory.put())),"CreateFactory");
    Com<ID3D12Device> dev; DXGI_ADAPTER_DESC1 adapterdesc{};
    for (unsigned i=0;;i++) {
        Com<IDXGIAdapter1> candidate;
        HRESULT hr=factory->EnumAdapters1(i,candidate.put());
        if (hr==DXGI_ERROR_NOT_FOUND) break;
        check(hr,"EnumAdapters");
        check(candidate->GetDesc1(&adapterdesc),"GetAdapterDesc");
        if (adapterdesc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) continue;
        if (SUCCEEDED(create(candidate.p,D3D_FEATURE_LEVEL_11_0,IID_PPV_ARGS(dev.put())))) break;
    }
    ensure(dev.p!=nullptr,"D3D12CreateDevice");
    D3D12_COMMAND_QUEUE_DESC qd{}; qd.Type=D3D12_COMMAND_LIST_TYPE_DIRECT;
    Com<ID3D12CommandQueue> queue; check(dev->CreateCommandQueue(&qd,IID_PPV_ARGS(queue.put())),"CreateQueue");
    DXGI_SWAP_CHAIN_DESC1 sd{}; sd.Width=Width; sd.Height=Height; sd.Format=DXGI_FORMAT_R8G8B8A8_UNORM;
    sd.SampleDesc.Count=1; sd.BufferUsage=DXGI_USAGE_RENDER_TARGET_OUTPUT; sd.BufferCount=2;
    sd.SwapEffect=DXGI_SWAP_EFFECT_FLIP_DISCARD;
    Com<IDXGISwapChain1> base; check(factory->CreateSwapChainForHwnd(queue.p,win.h,&sd,nullptr,nullptr,base.put()),"CreateSwapChain");
    Com<IDXGISwapChain3> swap; check(base->QueryInterface(IID_PPV_ARGS(swap.put())),"SwapChain3");
    D3D12_DESCRIPTOR_HEAP_DESC heapdesc{}; heapdesc.Type=D3D12_DESCRIPTOR_HEAP_TYPE_RTV; heapdesc.NumDescriptors=2;
    Com<ID3D12DescriptorHeap> heap; check(dev->CreateDescriptorHeap(&heapdesc,IID_PPV_ARGS(heap.put())),"CreateRTVHeap");
    auto rtv0=heap->GetCPUDescriptorHandleForHeapStart();
    auto stride=dev->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_RTV);
    Com<ID3D12Resource> back[2];
    for(unsigned i=0;i<2;i++) {
        check(swap->GetBuffer(i,IID_PPV_ARGS(back[i].put())),"GetBackBuffer");
        D3D12_CPU_DESCRIPTOR_HANDLE h{rtv0.ptr+i*stride}; dev->CreateRenderTargetView(back[i].p,nullptr,h);
    }
    D3D12_DESCRIPTOR_HEAP_DESC dsvhd{}; dsvhd.Type=D3D12_DESCRIPTOR_HEAP_TYPE_DSV; dsvhd.NumDescriptors=1;
    Com<ID3D12DescriptorHeap> dsvheap; check(dev->CreateDescriptorHeap(&dsvhd,IID_PPV_ARGS(dsvheap.put())),"CreateDSVHeap");
    auto dsv=dsvheap->GetCPUDescriptorHandleForHeapStart();
    D3D12_HEAP_PROPERTIES hp{}; hp.Type=D3D12_HEAP_TYPE_DEFAULT; hp.CreationNodeMask=1; hp.VisibleNodeMask=1;
    D3D12_RESOURCE_DESC dd{}; dd.Dimension=D3D12_RESOURCE_DIMENSION_TEXTURE2D; dd.Width=Width; dd.Height=Height;
    dd.DepthOrArraySize=1; dd.MipLevels=1; dd.Format=DXGI_FORMAT_D32_FLOAT; dd.SampleDesc.Count=1;
    dd.Layout=D3D12_TEXTURE_LAYOUT_UNKNOWN; dd.Flags=D3D12_RESOURCE_FLAG_ALLOW_DEPTH_STENCIL;
    D3D12_CLEAR_VALUE clearDepth{}; clearDepth.Format=DXGI_FORMAT_D32_FLOAT; clearDepth.DepthStencil.Depth=1;
    Com<ID3D12Resource> depth; check(dev->CreateCommittedResource(&hp,D3D12_HEAP_FLAG_NONE,&dd,D3D12_RESOURCE_STATE_DEPTH_WRITE,&clearDepth,IID_PPV_ARGS(depth.put())),"CreateDepth");
    dev->CreateDepthStencilView(depth.p,nullptr,dsv);
    D3D12_ROOT_PARAMETER rp{}; rp.ParameterType=D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS;
    rp.Constants.Num32BitValues=4; rp.ShaderVisibility=D3D12_SHADER_VISIBILITY_VERTEX;
    D3D12_ROOT_SIGNATURE_DESC rootdesc{}; rootdesc.NumParameters=1; rootdesc.pParameters=&rp;
    Com<ID3DBlob> rsdata,errors;
    auto serialize=d3d.get<decltype(&D3D12SerializeRootSignature)>("D3D12SerializeRootSignature");
    check(serialize(&rootdesc,D3D_ROOT_SIGNATURE_VERSION_1,rsdata.put(),errors.put()),"SerializeRoot");
    Com<ID3D12RootSignature> root; check(dev->CreateRootSignature(0,rsdata->GetBufferPointer(),rsdata->GetBufferSize(),IID_PPV_ARGS(root.put())),"CreateRoot");
    double shader_start=now();
    Com<ID3DBlob> vs,ps; compile(compiler,"vs","vs_5_0",vs); compile(compiler,"ps","ps_5_0",ps);
    double shader_ms=(now()-shader_start)*1000;
    D3D12_GRAPHICS_PIPELINE_STATE_DESC pd{}; pd.pRootSignature=root.p;
    pd.VS={vs->GetBufferPointer(),vs->GetBufferSize()}; pd.PS={ps->GetBufferPointer(),ps->GetBufferSize()};
    pd.RasterizerState.FillMode=D3D12_FILL_MODE_SOLID; pd.RasterizerState.CullMode=D3D12_CULL_MODE_NONE; pd.RasterizerState.DepthClipEnable=TRUE;
    auto &blend=pd.BlendState.RenderTarget[0]; blend.SrcBlend=D3D12_BLEND_ONE; blend.DestBlend=D3D12_BLEND_ZERO;
    blend.BlendOp=D3D12_BLEND_OP_ADD; blend.SrcBlendAlpha=D3D12_BLEND_ONE; blend.DestBlendAlpha=D3D12_BLEND_ZERO;
    blend.BlendOpAlpha=D3D12_BLEND_OP_ADD; blend.LogicOp=D3D12_LOGIC_OP_NOOP; blend.RenderTargetWriteMask=D3D12_COLOR_WRITE_ENABLE_ALL;
    pd.DepthStencilState.DepthEnable=scene!=0; pd.DepthStencilState.DepthWriteMask=D3D12_DEPTH_WRITE_MASK_ALL;
    pd.DepthStencilState.DepthFunc=D3D12_COMPARISON_FUNC_LESS_EQUAL;
    D3D12_DEPTH_STENCILOP_DESC stencil{D3D12_STENCIL_OP_KEEP,D3D12_STENCIL_OP_KEEP,D3D12_STENCIL_OP_KEEP,D3D12_COMPARISON_FUNC_ALWAYS};
    pd.DepthStencilState.FrontFace=stencil; pd.DepthStencilState.BackFace=stencil;
    pd.SampleMask=UINT_MAX; pd.PrimitiveTopologyType=D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
    pd.NumRenderTargets=1; pd.RTVFormats[0]=sd.Format; pd.DSVFormat=DXGI_FORMAT_D32_FLOAT; pd.SampleDesc.Count=1;
    Com<ID3D12PipelineState> pipeline; check(dev->CreateGraphicsPipelineState(&pd,IID_PPV_ARGS(pipeline.put())),"CreatePipeline");
    Com<ID3D12CommandAllocator> alloc; check(dev->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT,IID_PPV_ARGS(alloc.put())),"CreateAllocator");
    Com<ID3D12GraphicsCommandList> list; check(dev->CreateCommandList(0,D3D12_COMMAND_LIST_TYPE_DIRECT,alloc.p,pipeline.p,IID_PPV_ARGS(list.put())),"CreateList");
    check(list->Close(),"CloseInitial"); Com<ID3D12Fence> fence; check(dev->CreateFence(0,D3D12_FENCE_FLAG_NONE,IID_PPV_ARGS(fence.put())),"CreateFence");
    Event event; D3D12_VIEWPORT vp{0,0,float(Width),float(Height),0,1}; D3D12_RECT rect{0,0,LONG(Width),LONG(Height)};
    init_record(log,"dx12",scene,(now()-initial)*1000,shader_ms,adapterdesc);
    double values[Group]{}; double first_frame=0, warmup_total=0, submit_total=0, wait_total=0, present_total=0; Mixed mixed; uint64_t group_started=0;
    for(unsigned f=0;f<Warmup+(scene==2?MixedFrames:Frames);f++) {
        if(f>=Warmup && (f-Warmup)%Group==0) group_started=unixms();
        if(scene==2 && f==Warmup) mixed.start();
        win.pump(); double start=now(); unsigned i=swap->GetCurrentBackBufferIndex();
        check(alloc->Reset(),"ResetAllocator"); check(list->Reset(alloc.p,pipeline.p),"ResetList");
        D3D12_RESOURCE_BARRIER barrier{}; barrier.Type=D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        barrier.Transition={back[i].p,D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,D3D12_RESOURCE_STATE_PRESENT,D3D12_RESOURCE_STATE_RENDER_TARGET};
        list->ResourceBarrier(1,&barrier); D3D12_CPU_DESCRIPTOR_HANDLE rtv{rtv0.ptr+i*stride};
        const float clear[4]={0.05f,0.07f,0.12f,1};
        list->OMSetRenderTargets(1,&rtv,FALSE,&dsv); list->ClearRenderTargetView(rtv,clear,0,nullptr);
        list->ClearDepthStencilView(dsv,D3D12_CLEAR_FLAG_DEPTH,1,0,0,nullptr);
        list->SetGraphicsRootSignature(root.p); list->RSSetViewports(1,&vp); list->RSSetScissorRects(1,&rect);
        list->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        for(unsigned b=0;b<Batches;b++) {
            Params p{f,scene,b,0}; list->SetGraphicsRoot32BitConstants(0,4,&p,0);
            list->DrawInstanced(scene?36:6,scene?256:1024,0,0);
        }
        barrier.Transition.StateBefore=D3D12_RESOURCE_STATE_RENDER_TARGET; barrier.Transition.StateAfter=D3D12_RESOURCE_STATE_PRESENT;
        list->ResourceBarrier(1,&barrier); check(list->Close(),"CloseList");
        ID3D12CommandList *lists[]={list.p}; queue->ExecuteCommandLists(1,lists);
        double submitted=detail_timing?now():0;
        check(swap->Present(0,0),"Present"); double presented=detail_timing?now():0;
        check(queue->Signal(fence.p,f+1),"Signal");
        check(fence->SetEventOnCompletion(f+1,event.h),"FenceEvent");
        ensure(WaitForSingleObject(event.h,20000)==WAIT_OBJECT_0,"gpu_wait_timeout");
        check(dev->GetDeviceRemovedReason(),"device_removed");
        double ended=now(), frame_ms=(ended-start)*1000;
        if(detail_timing && f>=Warmup) {
            submit_total+=(submitted-start)*1000; present_total+=(presented-submitted)*1000;
            wait_total+=(ended-presented)*1000;
        }
        if(f<Warmup) {
            if(f==0) first_frame=frame_ms;
            warmup_total+=frame_ms;
            if(f+1==Warmup) warmup_record(log,"dx12",scene,first_frame,warmup_total);
        } else {
            unsigned idx=f-Warmup; values[idx%Group]=frame_ms;
            if((idx+1)%Group==0) {
                frame_records(log,"dx12",scene,idx+1,values,group_started,unixms(),submit_total,wait_total,present_total);
                submit_total=wait_total=present_total=0;
            }
        }
    }
    mixed.finish(log,"dx12",scene);
}
}
extern "C" int benchmark_graphics(FILE *log, int detail) {
    detail_timing=detail!=0;
    bool ok=true;
    for(unsigned api=0;api<2;api++) for(unsigned scene=0;scene<3;scene++) {
        const char *name=api?"dx12":"dx11";
        try {
            stage(log,name,scene,"graphics_start");
            if(api) dx12(log,scene); else dx11(log,scene);
            stage(log,name,scene,"graphics_end");
        } catch(const Error &e) {
            std::fprintf(log,"{\"event\":\"graphics_error\",\"api\":\"%s\",\"scene\":%u,\"step\":\"%s\",\"hresult\":\"%08lx\"}\n",
                name,scene,e.where,static_cast<unsigned long>(e.code)); std::fflush(log); ok=false;
            if(e.where && std::strcmp(e.where,"window_closed")==0) return 0;
        }
    }
    return ok?1:0;
}

