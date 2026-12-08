#define LOG_TAG "nt-charging-control.service"

#include <aidl/android/hardware/health/IHealth.h>
#include <android/binder_manager.h>
#include <android/binder_process.h>
#include <log/log.h>

#include "charging-control.h"

using aidl::android::hardware::health::IHealth;

int main() {
    const std::string instance = std::string(IHealth::descriptor) + "/default";
    auto health = IHealth::fromBinder(
            ndk::SpAIBinder(AServiceManager_waitForService(instance.c_str())));
    if (!health) {
        ALOGE("Failed to get %s", instance.c_str());
        return 1;
    }

    auto callback = ndk::SharedRefBase::make<ChargingControl>();
    if (auto status = health->registerCallback(callback); !status.isOk()) {
        ALOGE("Failed to register health callback: %s", status.getDescription().c_str());
        return 1;
    }

    ABinderProcess_setThreadPoolMaxThreadCount(0);
    ABinderProcess_joinThreadPool();
    return 1;  // Should never be reached.
}
