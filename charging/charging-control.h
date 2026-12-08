#pragma once

#include <aidl/android/hardware/health/BnHealthInfoCallback.h>

#include <condition_variable>
#include <map>
#include <mutex>
#include <string>
#include <thread>

enum class Charger { NONE, WLS, PD, PPS, UFCS };

class ChargingControl : public aidl::android::hardware::health::BnHealthInfoCallback {
  public:
    ChargingControl();
    ~ChargingControl() override;

    ndk::ScopedAStatus healthInfoChanged(
            const aidl::android::hardware::health::HealthInfo& info) override;

  private:
    void loop();
    void update();
    bool readChargerTemp(Charger charger, int* temp);
    bool readThermalZone(const std::string& type, int* temp);
    bool isScreenOn();

    std::mutex mLock;
    std::condition_variable mCv;
    bool mCharging = false;  // guarded by mLock
    bool mExit = false;      // guarded by mLock

    // Only accessed from the worker thread.
    std::map<std::string, std::string> mThermalZones;  // type -> temp path
    const char* mPanelPath = nullptr;
    Charger mCharger = Charger::NONE;
    bool mTempError = false;

    std::thread mThread;  // keep last: started once all other members are initialized
};
