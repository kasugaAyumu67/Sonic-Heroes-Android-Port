// POSIX (Linux) side of the platform layer. See platform.h.
#include "platform.h"
#ifdef __ANDROID__
#include <SDL3/SDL_iostream.h>
#include <SDL3/SDL_system.h>
#endif

#include <SDL3/SDL_messagebox.h>

#include <iconv.h>
#include <pthread.h>
#include <sys/mman.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

#include <chrono>
#include <condition_variable>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <thread>

#ifdef __ANDROID__
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <signal.h>
// Android only: everything the process prints goes to files/android-stdio.log in the app's data folder
// (readable from a file manager / adb pull, no logcat needed), and fatal signals are written there with the
// faulting address and program counter. Runs when libmain.so loads, so it covers crashes before SDL starts;
// the path is fixed (not from SDL) because SDL's JNI helpers are not ready that early.
namespace {
constexpr char kAndroidStdioLog[] =
    "/storage/emulated/0/Android/data/com.heroesrecomp.sonicheroes/files/android-stdio.log";
int g_stdioLogFd = -1;

void LogRaw(const char* s) {
    if (g_stdioLogFd >= 0)
        (void)!write(g_stdioLogFd, s, strlen(s));
}

void LogHex(uintptr_t v) {
    char buf[24];
    int n = 0;
    do {
        buf[n++] = "0123456789abcdef"[v & 15];
        v >>= 4;
    } while (v != 0);
    char out[32];
    int k = 0;
    out[k++] = '0';
    out[k++] = 'x';
    while (n > 0)
        out[k++] = buf[--n];
    out[k] = '\0';
    LogRaw(out);
}

void OnFatalSignal(int sig, siginfo_t* info, void* uctx) {
    LogRaw("\n*** fatal signal ");
    LogHex((uintptr_t)sig);
    LogRaw(" at address ");
    LogHex((uintptr_t)(info ? info->si_addr : nullptr));
#if defined(__aarch64__)
    if (uctx) {
        const auto* uc = static_cast<const ucontext_t*>(uctx);
        LogRaw(" pc ");
        LogHex((uintptr_t)uc->uc_mcontext.pc);
        LogRaw(" lr ");
        LogHex((uintptr_t)uc->uc_mcontext.regs[30]);
        Dl_info di{};
        if (dladdr((const void*)uc->uc_mcontext.pc, &di) && di.dli_sname) {
            LogRaw(" in ");
            LogRaw(di.dli_sname);
        }
    }
#endif
    LogRaw("\n");
    signal(sig, SIG_DFL);
    raise(sig);
}

__attribute__((constructor)) void StartAndroidStdioLog() {
    // Bionic's libc++ throws "locale not supported" for locales it doesn't have (for example the device's
    // es-US). The game runs in the C locale everywhere else, so pin it before any code runs.
    setenv("LC_ALL", "C", 1);
    setenv("LANG", "C", 1);
    // Once per second: where the game is (pc~), frames presented, retraces and draws. Diagnostic for a black screen.
    setenv("SH_TRACE_PC", "1", 1);
    // Android creates the app's external folder lazily, so it may not exist yet on a first launch.
    mkdir("/storage/emulated/0/Android/data/com.heroesrecomp.sonicheroes", 0775);
    mkdir("/storage/emulated/0/Android/data/com.heroesrecomp.sonicheroes/files", 0775);
    g_stdioLogFd = open(kAndroidStdioLog, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (g_stdioLogFd < 0)
        return;  // folder missing or no access: the game still runs, without this file
    dup2(g_stdioLogFd, STDOUT_FILENO);
    dup2(g_stdioLogFd, STDERR_FILENO);
    struct sigaction sa {};
    sa.sa_sigaction = OnFatalSignal;
    sa.sa_flags = SA_SIGINFO;
    sigemptyset(&sa.sa_mask);
    for (int sig : {SIGSEGV, SIGBUS, SIGILL, SIGFPE, SIGABRT})
        sigaction(sig, &sa, nullptr);
    LogRaw("android-stdio log started\n");
}
}  // namespace
#endif

namespace sh::plat {

void* Reserve(size_t size) {
    void* p = mmap(nullptr, size, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    return p == MAP_FAILED ? nullptr : p;
}
bool Commit(void* p, size_t size) { return mprotect(p, size, PROT_READ | PROT_WRITE) == 0; }

// ---- Fibers. Android/arm64: a small assembly switch, because bionic at minSdk 29 has no
// getcontext/makecontext/swapcontext for arm64. Elsewhere: ucontext on an mmap'd stack with a guard page.
// All fibers run on the same OS thread; only the stack pointer and callee-saved registers change.
#if defined(__ANDROID__) && defined(__aarch64__)
#define SH_FIBER_ASM 1
__asm__(
    ".text\n"
    ".global sh_fiber_switch\n"
    ".type sh_fiber_switch,%function\n"
    "sh_fiber_switch:\n"  // x0 = void** save_sp, x1 = void* load_sp
    "  sub sp, sp, #176\n"
    "  stp x19, x20, [sp, #0]\n"
    "  stp x21, x22, [sp, #16]\n"
    "  stp x23, x24, [sp, #32]\n"
    "  stp x25, x26, [sp, #48]\n"
    "  stp x27, x28, [sp, #64]\n"
    "  stp x29, x30, [sp, #80]\n"
    "  stp d8, d9, [sp, #96]\n"
    "  stp d10, d11, [sp, #112]\n"
    "  stp d12, d13, [sp, #128]\n"
    "  stp d14, d15, [sp, #144]\n"
    "  mov x2, sp\n"
    "  str x2, [x0]\n"
    "  mov sp, x1\n"
    "  ldp x19, x20, [sp, #0]\n"
    "  ldp x21, x22, [sp, #16]\n"
    "  ldp x23, x24, [sp, #32]\n"
    "  ldp x25, x26, [sp, #48]\n"
    "  ldp x27, x28, [sp, #64]\n"
    "  ldp x29, x30, [sp, #80]\n"
    "  ldp d8, d9, [sp, #96]\n"
    "  ldp d10, d11, [sp, #112]\n"
    "  ldp d12, d13, [sp, #128]\n"
    "  ldp d14, d15, [sp, #144]\n"
    "  add sp, sp, #176\n"
    "  ret\n"
    ".global sh_fiber_boot\n"
    ".type sh_fiber_boot,%function\n"
    "sh_fiber_boot:\n"  // first switch lands here: x19 = Fiber*, x20 = entry C function
    "  mov x0, x19\n"
    "  blr x20\n"
    "  brk #0\n");
extern "C" void sh_fiber_switch(void** save_sp, void* load_sp);
extern "C" void sh_fiber_boot();
#else
#define SH_FIBER_ASM 0
#endif

namespace {
constexpr size_t kGuard = 64 * 1024;

struct Fiber {
#if SH_FIBER_ASM
    void* sp = nullptr;
#else
    ucontext_t ctx{};
#endif
    void* stack = nullptr;
    size_t stack_size = 0;
    void (*entry)(void*) = nullptr;
    void* param = nullptr;
};
thread_local Fiber* t_current = nullptr;

#if SH_FIBER_ASM
void FiberEntryC(void* p) {
    Fiber* f = static_cast<Fiber*>(p);
    f->entry(f->param);
    std::abort();  // fiber entries never return
}
#else
void FiberTrampoline(unsigned lo, unsigned hi) {
    Fiber* f = reinterpret_cast<Fiber*>((uintptr_t)hi << 32 | lo);
    f->entry(f->param);
    std::abort();  // fiber entries never return
}
#endif
}  // namespace

void* FiberFromThread() {
    auto* f = new Fiber();
    t_current = f;
    return f;
}

void* FiberCreate(size_t stack_size, void (*entry)(void*), void* param) {
    auto* f = new Fiber();
    f->stack_size = stack_size + kGuard;
    f->stack = mmap(nullptr, f->stack_size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE,
                    -1, 0);
    if (f->stack == MAP_FAILED) {
        delete f;
        return nullptr;
    }
    mprotect(f->stack, kGuard, PROT_NONE);
    f->entry = entry;
    f->param = param;
#if SH_FIBER_ASM
    // The first switch "returns" into sh_fiber_boot: x19 = fiber, x20 = FiberEntryC, x30 = sh_fiber_boot.
    const uintptr_t top = (reinterpret_cast<uintptr_t>(f->stack) + f->stack_size) & ~uintptr_t(15);
    auto* frame = reinterpret_cast<uintptr_t*>(top - 176);
    memset(frame, 0, 176);
    frame[0] = reinterpret_cast<uintptr_t>(f);                   // x19 (offset 0)
    frame[1] = reinterpret_cast<uintptr_t>(&FiberEntryC);        // x20 (offset 8)
    frame[11] = reinterpret_cast<uintptr_t>(&sh_fiber_boot);     // x30 (offset 88)
    f->sp = frame;
#else
    getcontext(&f->ctx);
    f->ctx.uc_stack.ss_sp = static_cast<char*>(f->stack) + kGuard;
    f->ctx.uc_stack.ss_size = stack_size;
    f->ctx.uc_link = nullptr;
    const uintptr_t v = reinterpret_cast<uintptr_t>(f);
    makecontext(&f->ctx, reinterpret_cast<void (*)()>(FiberTrampoline), 2, (unsigned)(v & 0xFFFFFFFFu),
                (unsigned)(v >> 32));
#endif
    return f;
}

void FiberSwitch(void* fiber) {
    Fiber* from = t_current;
    Fiber* to = static_cast<Fiber*>(fiber);
    t_current = to;
#if SH_FIBER_ASM
    sh_fiber_switch(&from->sp, to->sp);
#else
    swapcontext(&from->ctx, &to->ctx);
#endif
}

void FiberDelete(void* fiber) {
    Fiber* f = static_cast<Fiber*>(fiber);
    if (f->stack)
        munmap(f->stack, f->stack_size);
    delete f;
}

// ---- Clock and idle.
uint64_t Ticks() {
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec;
}
uint64_t TickFreq() { return 1000000000ull; }

namespace {
std::mutex g_idle_mutex;
std::condition_variable g_idle_cv;
bool g_idle_wake = false;
}  // namespace

void IdleWait(uint64_t ns) {
    std::unique_lock lk(g_idle_mutex);
    g_idle_cv.wait_for(lk, std::chrono::nanoseconds(ns), [] { return g_idle_wake; });
    g_idle_wake = false;
}
void IdleWake() {
    {
        std::lock_guard lk(g_idle_mutex);
        g_idle_wake = true;
    }
    g_idle_cv.notify_one();
}

// ---- Threads.
void StartThread(const char* name, void (*fn)(void*), void* arg) {
    std::string n = name ? name : "";
    std::thread([n, fn, arg] {
        if (!n.empty())
            SetThreadName(n.c_str());
        fn(arg);
    }).detach();
}
void SetThreadName(const char* name) {
    char buf[16];  // Linux limit: 15 chars + NUL
    std::strncpy(buf, name, sizeof buf - 1);
    buf[sizeof buf - 1] = 0;
    pthread_setname_np(pthread_self(), buf);
}
void SleepMs(unsigned ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); }
void TimerResolution1ms() {}
unsigned long ThreadId() { return (unsigned long)gettid(); }

// ---- Files and environment.
#ifdef __ANDROID__
// The executable sits in the read-only native library folder, so the game's files go to the app's
// external files folder (Android/data/<package>/files): no permission needed, and adb can reach it.
std::filesystem::path AndroidFilesDir() {
    static const std::filesystem::path dir = [] {
        const char* p = SDL_GetAndroidExternalStoragePath();
        if (p == nullptr || *p == '\0')
            p = SDL_GetAndroidInternalStoragePath();
        if (p == nullptr || *p == '\0')
            return std::filesystem::current_path();
        std::error_code ec;
        std::filesystem::create_directories(p, ec);
        return std::filesystem::path(p);
    }();
    return dir;
}
#endif
std::filesystem::path ResourceDir() {
#ifdef __ANDROID__
    return AndroidFilesDir();
#else
    std::error_code ec;
    const auto exe = std::filesystem::read_symlink("/proc/self/exe", ec);
    return ec ? std::filesystem::current_path() : exe.parent_path();
#endif
}
#ifdef __ANDROID__
void AndroidTrace(const char* msg) {
    LogRaw(msg);
    LogRaw("\n");
}

// The .pak files (our own drawings: HD font, button art) are packed in the APK's assets. SDL reads
// them from there; the runtime reads them from ResourceDir(), so they are copied over on every start
// (written under a temporary name first, so a failed copy never leaves a broken pak behind).
void StageAndroidAssets() {
    const char* name = "SonicHeroes.pak";
    AndroidTrace("stage: opening pak");
    SDL_IOStream* in = SDL_IOFromFile(name, "rb");
    AndroidTrace(in ? "stage: pak opened" : "stage: no pak in assets");
    if (in == nullptr)
        return;  // not packaged: the game runs with the system fonts and the plain button art
    std::vector<uint8_t> bytes;
    const Sint64 size = SDL_GetIOSize(in);
    if (size > 0 && size < (Sint64(64) << 20)) {
        bytes.resize((size_t)size);
        if (SDL_ReadIO(in, bytes.data(), bytes.size()) != bytes.size())
            bytes.clear();
    }
    SDL_CloseIO(in);
    if (bytes.empty())
        return;
    const std::filesystem::path dst = ResourceDir() / name;
    const std::filesystem::path tmp = dst.string() + ".tmp";
    FILE* f = std::fopen(tmp.c_str(), "wb");
    if (f == nullptr)
        return;
    const bool ok = std::fwrite(bytes.data(), 1, bytes.size(), f) == bytes.size();
    std::fclose(f);
    std::error_code ec;
    if (ok)
        std::filesystem::rename(tmp, dst, ec);
    else
        std::filesystem::remove(tmp, ec);
}
#endif
// Started by RecompLauncher: RECOMPLAUNCHER set, or a launcher install (see LauncherGameDir).
bool FromRecompLauncher() {
    const char* v = std::getenv("RECOMPLAUNCHER");
    return (v != nullptr && *v != '\0' && std::strcmp(v, "0") != 0) || !LauncherGameDir().empty();
}
std::filesystem::path LauncherGameDir() {
    static const std::filesystem::path dir = [] {
        std::error_code ec;
        const std::filesystem::path exe = ResourceDir();
        const char* d = std::getenv("RECOMPLAUNCHER_DATA");
        if (d == nullptr || *d == '\0') {
            // Started by hand inside a launcher install (binary in {install}, or the unpacked AppImage's
            // {install}/usr/bin): same files.
            if (std::filesystem::is_directory(exe / "recompdata", ec))
                return exe;
            const std::filesystem::path up = exe.parent_path().parent_path();
            if (exe.filename() == "bin" && exe.parent_path().filename() == "usr" &&
                std::filesystem::is_directory(up / "recompdata", ec))
                return up;
            return std::filesystem::path();
        }
        std::filesystem::path p = std::filesystem::absolute(d, ec);  // a relative value: from the start folder
        if (ec)
            p = d;
        if (p.filename().empty())  // trailing separator
            p = p.parent_path();
        // {data} = {install}/recompdata: the game's folder when our binary is in it ({install}, or
        // {install}/usr/bin for the AppImage the launcher unpacks, whose usr/ every update replaces).
        const std::filesystem::path install = p.parent_path();
        const auto rel = std::filesystem::weakly_canonical(exe, ec).lexically_relative(
            std::filesystem::weakly_canonical(install, ec));
        if (!install.empty() && !rel.empty() && *rel.begin() != "..")
            return install;
        std::filesystem::create_directories(p, ec);  // any other layout: everything in {data}
        return p;
    }();
    return dir;
}
std::filesystem::path ExeDir() {
    if (auto d = LauncherGameDir(); !d.empty())
        return d;
    // AppImage: the runtime mounts the image read-only and sets APPIMAGE to the .AppImage file.
    if (const char* a = std::getenv("APPIMAGE"); a && *a) {
        const auto dir = std::filesystem::path(a).parent_path();
        if (!dir.empty())
            return dir;
    }
    return ResourceDir();
}
std::filesystem::path UserDataDir() {
#ifdef __ANDROID__
    return AndroidFilesDir() / "cache";  // HOME is not set on Android
#endif
    if (auto d = LauncherGameDir(); !d.empty())
        return d / "cache" / "shaders";  // custom_assets' CacheDir is cache/generated beside it
    // Same place SDL_GetPrefPath(nullptr, "Sonic Heroes") uses (aurora's caches).
    if (const char* x = std::getenv("XDG_DATA_HOME"); x && *x)
        return std::filesystem::path(x) / "Sonic Heroes";
    if (const char* h = std::getenv("HOME"); h && *h)
        return std::filesystem::path(h) / ".local" / "share" / "Sonic Heroes";
    return {};
}
FILE* Fopen(const std::filesystem::path& p, const char* mode) { return std::fopen(p.c_str(), mode); }
bool HasEnv(const char* name) { return std::getenv(name) != nullptr; }
std::filesystem::path PathFromUtf8(const std::string& s) { return std::filesystem::path(s); }

std::filesystem::path FstName(const std::string& name) {
    bool ascii = true;
    for (unsigned char c : name)
        ascii &= c < 0x80;
    if (ascii)
        return std::filesystem::path(name);
    iconv_t cd = iconv_open("UTF-8", "CP932");
    if (cd == (iconv_t)-1)
        cd = iconv_open("UTF-8", "SHIFT_JIS");
    if (cd == (iconv_t)-1)
        return std::filesystem::path(name);
    std::string out(name.size() * 3 + 4, '\0');
    char* in = const_cast<char*>(name.data());
    size_t in_left = name.size();
    char* dst = out.data();
    size_t out_left = out.size();
    const size_t r = iconv(cd, &in, &in_left, &dst, &out_left);
    iconv_close(cd);
    if (r == (size_t)-1)
        return std::filesystem::path(name);
    out.resize(out.size() - out_left);
    return std::filesystem::path(out);
}

namespace {
std::vector<std::string> g_args;
}
const std::vector<std::string>& Args() { return g_args; }
void SetArgs(int argc, char** argv) {
    g_args.clear();
    for (int i = 0; i < argc; i++)
        g_args.emplace_back(argv[i] ? argv[i] : "");
}

// ---- Errors.
void ErrorBox(const char* title, const char* message) {
    SDL_ShowSimpleMessageBox(SDL_MESSAGEBOX_ERROR, title, message, nullptr);
}
void DebugOut(const char*) {}
void ExitNow(int code) { _exit(code); }

}  // namespace sh::plat
