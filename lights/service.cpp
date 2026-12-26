/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "android.hardware.lights-service.nothing"

#include "Lights.h"
#include "LightsExtension.h"

#include <android-base/logging.h>
#include <android/binder_ibinder.h>
#include <android/binder_manager.h>
#include <android/binder_process.h>

using aidl::android::hardware::light::Lights;
using aidl::vendor::hardware::light::LightsExtension;

int main(int argc, char* argv[]) {
    ::android::base::InitLogging(argv, ::android::base::LogdLogger(::android::base::SYSTEM));
    ABinderProcess_setThreadPoolMaxThreadCount(4);

    std::shared_ptr<Lights> lights = ndk::SharedRefBase::make<Lights>();
    std::shared_ptr<LightsExtension> lightsExt = ndk::SharedRefBase::make<LightsExtension>();
    lights->setLightsExtension(lightsExt);

    // Hold strong SpAIBinder references to ensure the target binder instances persist
    ::ndk::SpAIBinder lightBinder = lights->asBinder();
    ::ndk::SpAIBinder extBinder = lightsExt->asBinder();

    // Register vendor extension on standard Lights binder
    binder_status_t extStatus = AIBinder_setExtension(lightBinder.get(), extBinder.get());
    if (extStatus != STATUS_OK) {
        LOG(ERROR) << "Failed to set lights extension: " << extStatus;
    } else {
        LOG(INFO) << "Successfully attached LightsExtension to ILights binder";
    }

    const std::string instance = std::string(Lights::descriptor) + "/default";
    binder_status_t status = AServiceManager_addService(lightBinder.get(), instance.c_str());
    CHECK_EQ(status, STATUS_OK) << "Failed to register ILights service";

    // Also register vendor.hardware.light.ILightsExtension/default directly for direct AIDL clients
    const std::string extInstance = "vendor.hardware.light.ILightsExtension/default";
    binder_status_t extRegStatus = AServiceManager_addService(extBinder.get(), extInstance.c_str());
    if (extRegStatus == STATUS_OK) {
        LOG(INFO) << "Successfully registered " << extInstance;
    } else {
        LOG(WARNING) << "Direct registration of " << extInstance << " returned: " << extRegStatus;
    }

    LOG(INFO) << "Nothing Lights HAL service started successfully";
    ABinderProcess_joinThreadPool();

    return EXIT_FAILURE; // Should not reach here
}