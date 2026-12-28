#include "vk_api.hpp"
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <string>
#if defined(__ANDROID__) || defined(ANDROID)
#include <android/log.h>
#include <dlfcn.h>
#include <mutex>
#ifdef OR2_HAVE_ADRENOTOOLS
#include <adrenotools/driver.h>
#endif
#endif
#ifdef OR2_PS5_PAYLOAD
extern "C" PFN_vkVoidFunction vk_icdGetInstanceProcAddr(VkInstance, const char*);
#elif defined(_WIN32)
// Windows loads vulkan-1.dll at run time: without a Vulkan driver the game still
// starts (load_global throws, the port falls back to another API).
#include <windows.h>
#else
extern "C" VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance, const char*);
#endif
namespace outrun::render::vulkan {
namespace {
#if defined(__ANDROID__) || defined(ANDROID)
struct AndroidDriverState {
    std::mutex mu;
    bool initialized = false;
    bool custom_active = false;
    bool sentinel_cleared = false;
    std::string hook_lib_dir;
    std::string driver_dir;
    std::string driver_soname;
    std::string sentinel_path;
    PFN_vkGetInstanceProcAddr gipa = nullptr;
};
AndroidDriverState& android_driver_state() {
    static AndroidDriverState s;
    return s;
}
PFN_vkGetInstanceProcAddr android_resolve_gipa() {
    auto& s = android_driver_state();
    std::lock_guard<std::mutex> lock(s.mu);
    if (s.initialized) return s.gipa;
    s.initialized = true;
    s.gipa = &::vkGetInstanceProcAddr;
#ifdef OR2_HAVE_ADRENOTOOLS
    if (!s.driver_dir.empty() && !s.driver_soname.empty() && !s.hook_lib_dir.empty()) {
        // Write crash-guard sentinel BEFORE attempting to load the custom Vulkan driver.
        if (!s.sentinel_path.empty()) {
            if (std::FILE* f = std::fopen(s.sentinel_path.c_str(), "wb")) {
                std::fputs("1\n", f);
                std::fflush(f);
                std::fclose(f);
            }
        }
        // No Adreno-only vendor/GPU check: supports both Turnip (Adreno) and PanVK/MaliSX2 (Mali).
        void* handle = adrenotools_open_libvulkan(
            RTLD_NOW,
            ADRENOTOOLS_DRIVER_CUSTOM,
            s.driver_dir.c_str(),
            s.hook_lib_dir.c_str(),
            s.driver_dir.c_str(),
            s.driver_soname.c_str(),
            nullptr,
            nullptr);
        if (handle) {
            auto fn = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
                dlsym(handle, "vkGetInstanceProcAddr"));
            if (fn) {
                s.gipa = fn;
                s.custom_active = true;
                __android_log_print(ANDROID_LOG_INFO, "OutRun2006-Android",
                    "[vk-adrenotools] Loaded custom driver %s from %s",
                    s.driver_soname.c_str(), s.driver_dir.c_str());
                std::fprintf(stdout, "[vk-adrenotools] Loaded custom driver %s from %s\n",
                    s.driver_soname.c_str(), s.driver_dir.c_str());
                std::fflush(stdout);
                return s.gipa;
            }
            dlclose(handle);
        }
        __android_log_print(ANDROID_LOG_WARN, "OutRun2006-Android",
            "[vk-adrenotools] Failed to load custom driver %s; falling back to system libvulkan.so",
            s.driver_soname.c_str());
        if (!s.sentinel_path.empty()) std::remove(s.sentinel_path.c_str());
    }
#endif
    return s.gipa;
}
#endif
PFN_vkVoidFunction instance_proc(VkInstance instance, const char* name) {
#ifdef OR2_PS5_PAYLOAD
    return ::vk_icdGetInstanceProcAddr(instance, name);
#elif defined(_WIN32)
    static const auto loader = [] {
        const HMODULE module = LoadLibraryW(L"vulkan-1.dll");
        return module ? reinterpret_cast<PFN_vkGetInstanceProcAddr>(reinterpret_cast<void*>(GetProcAddress(module, "vkGetInstanceProcAddr"))) : nullptr;
    }();
    if (!loader) throw std::runtime_error("Vulkan is not installed (vulkan-1.dll)");
    return loader(instance, name);
#elif defined(__ANDROID__) || defined(ANDROID)
    return android_resolve_gipa()(instance, name);
#else
    return ::vkGetInstanceProcAddr(instance, name);
#endif
}
template<class T> T checked(PFN_vkVoidFunction function, const char* name) {
    if (!function) throw std::runtime_error(std::string("Missing Vulkan entry point: ") + name);
    return reinterpret_cast<T>(function);
}
}
const char* env(const char* name) {
    // OR2_VK_CACHE for "VK_CACHE" (no doubled VK_), then OR2_PS5_VK_CACHE.
    const std::string plain = std::string(name).rfind("VK_", 0) == 0 ? name + 3 : name;
    for (const std::string& key : {"OR2_VK_" + plain, "OR2_PS5_" + std::string(name)}) {
        const auto* value = std::getenv(key.c_str());
        if (value && *value) return value;
    }
    return nullptr;
}
void require(VkResult result, const char* operation) {
    if (result != VK_SUCCESS) throw std::runtime_error(std::string(operation) + ": VkResult " + std::to_string(result));
}
PFN_vkVoidFunction VKAPI_CALL get_instance_proc_addr(VkInstance instance,const char* name){return instance_proc(instance,name);}
void load_global() { vkCreateInstance = checked<PFN_vkCreateInstance>(instance_proc(VK_NULL_HANDLE, "vkCreateInstance"), "vkCreateInstance"); }
void load_instance(VkInstance instance, bool display) {
#define LOAD(name) vk##name = checked<PFN_vk##name>(instance_proc(instance, "vk" #name), "vk" #name);
    OR2_VK_INSTANCE(LOAD)
#ifdef OR2_PS5_PAYLOAD
    if (display) { OR2_VK_DISPLAY(LOAD) }
#else
    if (display) { OR2_VK_SURFACE(LOAD) }
#endif
#undef LOAD
    vkGetPhysicalDeviceFeatures2 = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures2>(
        instance_proc(instance, "vkGetPhysicalDeviceFeatures2"));
    vkGetPhysicalDeviceFeatures2KHR = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures2KHR>(
        instance_proc(instance, "vkGetPhysicalDeviceFeatures2KHR"));
}
void load_device(VkDevice device, bool display) {
#define LOAD(name) vk##name = checked<PFN_vk##name>(vkGetDeviceProcAddr(device, "vk" #name), "vk" #name);
    OR2_VK_DEVICE(LOAD)
    if (display) { OR2_VK_SWAPCHAIN(LOAD) }
#undef LOAD
}
#if defined(__ANDROID__) || defined(ANDROID)
void android_configure_custom_driver(const char* hook_lib_dir, const char* driver_dir,
                                     const char* driver_soname, const char* sentinel_path) {
    auto& s = android_driver_state();
    std::lock_guard<std::mutex> lock(s.mu);
    if (s.initialized) return;
    s.hook_lib_dir = hook_lib_dir ? hook_lib_dir : "";
    s.driver_dir = driver_dir ? driver_dir : "";
    s.driver_soname = driver_soname ? driver_soname : "";
    s.sentinel_path = sentinel_path ? sentinel_path : "";
}
void android_mark_driver_present_ok() {
    auto& s = android_driver_state();
    std::lock_guard<std::mutex> lock(s.mu);
    if (s.sentinel_cleared || !s.custom_active) return;
    s.sentinel_cleared = true;
    if (!s.sentinel_path.empty()) {
        std::remove(s.sentinel_path.c_str());
        __android_log_print(ANDROID_LOG_INFO, "OutRun2006-Android",
            "[vk-adrenotools] Custom driver verified healthy (sentinel cleared)");
        std::fprintf(stdout, "[vk-adrenotools] Custom driver verified healthy (sentinel cleared)\n");
        std::fflush(stdout);
    }
}
bool android_custom_driver_active() {
    auto& s = android_driver_state();
    std::lock_guard<std::mutex> lock(s.mu);
    return s.custom_active;
}
#endif
}
