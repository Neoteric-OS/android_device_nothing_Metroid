#define LOG_TAG "nt-charging-control"

#include "charging-control.h"

#include <array>
#include <charconv>
#include <chrono>
#include <cstring>
#include <fstream>
#include <memory>

#include <dirent.h>
#include <fcntl.h>
#include <log/log.h>
#include <unistd.h>

using aidl::android::hardware::health::BatteryStatus;
using aidl::android::hardware::health::HealthInfo;

namespace {

constexpr auto kInterval = std::chrono::milliseconds(1000);

constexpr char kScenarioFcc[] = "/proc/charger/scenario_fcc";
constexpr char kUsbOnline[] = "/sys/class/power_supply/usb/online";
constexpr char kUsbType[] = "/proc/charger/usb_real_type";
constexpr char kWlsOnline[] = "/sys/class/power_supply/wireless/online";
constexpr char kThermalDir[] = "/sys/class/thermal/";
constexpr char kThermalZonePrefix[] = "thermal_zone";

constexpr const char* kPanelPowerStatePaths[] = {
        "/sys/devices/platform/soc/ae00000.qcom,mdss_mdp/drm/card0/sde-conn-2-DSI-1/panel_power_state",
        "/sys/class/drm/sde-conn-2-DSI-1/panel_power_state",
        "/sys/devices/platform/soc/ae00000.qcom,mdss_mdp/drm/card0/sde-conn-1-DSI-1/panel_power_state",
        "/sys/class/drm/sde-conn-1-DSI-1/panel_power_state",
};
constexpr int kPanelPowerOff = 5;  // SDE_MODE_DPMS_OFF

/*
 * Metroid (Project 7) charging current limits, matching the per-region ibat values of
 * vendor.noth.hardware.charge-service.
 */
constexpr int kMaxCurrentMa = 13000;

struct Step {
    int temp;     // milli-°C
    int current;  // mA
};

using Profile = std::array<Step, 4>;

/*
 * Thermal charging profiles: {temp_mC, current_mA}, sorted ascending by temp.
 * Each step kicks in once the sensor reaches its temperature; anything below
 * the first threshold falls back to kMaxCurrentMa.
 */
constexpr Profile kWls     = {{{35000, 2800}, {41000, 2000}, {43000, 1000}, {48000,  500}}};
constexpr Profile kPpsOn   = {{{37000, 7000}, {39000, 4000}, {41000, 2000}, {50000, 1600}}};
constexpr Profile kPpsOff  = {{{38500, 6500}, {39000, 6000}, {41000, 4000}, {50000, 3000}}};
constexpr Profile kUfcsOn  = {{{37000, 6000}, {39000, 4000}, {41000, 2000}, {50000, 1600}}};
constexpr Profile kUfcsOff = {{{39500, 5000}, {42000, 3500}, {43000, 2000}, {50000, 1300}}};
constexpr Profile kPdOn    = {{{37000, 3000}, {39000, 2000}, {41000, 1500}, {50000,  500}}};
constexpr Profile kPdOff   = {{{39000, 3000}, {42000, 2200}, {44000, 1400}, {50000, 1000}}};

bool readLine(const std::string& path, std::string* out) {
    std::ifstream file(path);
    return static_cast<bool>(std::getline(file, *out));
}

bool readInt(const std::string& path, int* out) {
    std::string line;
    if (!readLine(path, &line)) return false;
    const char* end = line.data() + line.size();
    return std::from_chars(line.data(), end, *out).ec == std::errc();
}

bool writeInt(const char* path, int value) {
    // The trailing NUL is written as well, as the driver has always received it.
    const std::string buf = std::to_string(value);
    const ssize_t len = buf.size() + 1;

    int fd = TEMP_FAILURE_RETRY(open(path, O_WRONLY | O_CLOEXEC));
    if (fd < 0) {
        ALOGE("Failed to open %s: %s", path, strerror(errno));
        return false;
    }
    bool ok = TEMP_FAILURE_RETRY(write(fd, buf.c_str(), len)) == len;
    if (!ok) ALOGE("Failed to write %s: %s", path, strerror(errno));
    close(fd);
    return ok;
}

const char* toString(Charger charger) {
    switch (charger) {
        case Charger::WLS: return "WLS";
        case Charger::PD: return "PD/QC";
        case Charger::PPS: return "PPS";
        case Charger::UFCS: return "UFCS";
        case Charger::NONE: break;
    }
    return "no";
}

Charger detectCharger() {
    int online;
    if (readInt(kUsbOnline, &online) && online) {
        // Re-read every time: PPS/UFCS may only be negotiated after plug-in.
        std::string type;
        readLine(kUsbType, &type);
        if (type.find("PD_PPS") != std::string::npos) return Charger::PPS;
        if (type.find("UFCS") != std::string::npos) return Charger::UFCS;
        return Charger::PD;
    }
    if (readInt(kWlsOnline, &online) && online) return Charger::WLS;
    return Charger::NONE;
}

// Returns the temp path of the thermal zone whose type matches |type| exactly, falling
// back to the first zone whose type starts with |type|. Empty if none matches.
std::string findThermalZone(const std::string& type) {
    std::unique_ptr<DIR, decltype(&closedir)> dir(opendir(kThermalDir), closedir);
    if (!dir) {
        ALOGE("Failed to open %s: %s", kThermalDir, strerror(errno));
        return {};
    }

    std::string prefixMatch;
    while (const dirent* ent = readdir(dir.get())) {
        if (strncmp(ent->d_name, kThermalZonePrefix, strlen(kThermalZonePrefix)) != 0) continue;

        const std::string zone = std::string(kThermalDir) + ent->d_name;
        std::string zoneType;
        if (!readLine(zone + "/type", &zoneType)) continue;

        if (zoneType == type) return zone + "/temp";
        if (prefixMatch.empty() && zoneType.compare(0, type.size(), type) == 0) {
            prefixMatch = zone + "/temp";
        }
    }
    return prefixMatch;
}

}  // namespace

ChargingControl::ChargingControl() : mThread(&ChargingControl::loop, this) {}

ChargingControl::~ChargingControl() {
    {
        std::lock_guard lock(mLock);
        mExit = true;
    }
    mCv.notify_one();
    mThread.join();
}

ndk::ScopedAStatus ChargingControl::healthInfoChanged(const HealthInfo& info) {
    const bool charging = info.batteryStatus == BatteryStatus::CHARGING;
    {
        std::lock_guard lock(mLock);
        if (charging == mCharging) return ndk::ScopedAStatus::ok();
        mCharging = charging;
    }
    ALOGD("Battery status changed: %s", toString(info.batteryStatus).c_str());
    mCv.notify_one();
    return ndk::ScopedAStatus::ok();
}

void ChargingControl::loop() {
    std::unique_lock lock(mLock);
    while (true) {
        mCv.wait(lock, [this] { return mCharging || mExit; });
        if (mExit) return;

        ALOGD("Start charging limit process");
        while (mCharging && !mExit) {
            lock.unlock();
            update();
            lock.lock();
            mCv.wait_for(lock, kInterval, [this] { return !mCharging || mExit; });
        }
        ALOGD("Stop charging limit process");
        mCharger = Charger::NONE;
    }
}

void ChargingControl::update() {
    const Charger charger = detectCharger();
    if (charger != mCharger) {
        ALOGD("%s charger connected", toString(charger));
        mCharger = charger;
    }
    if (charger == Charger::NONE) return;

    int temp;
    if (!readChargerTemp(charger, &temp)) {
        if (!mTempError) ALOGE("Failed to read %s charger temperature", toString(charger));
        mTempError = true;
        return;
    }
    mTempError = false;

    const bool screenOn = isScreenOn();
    const Profile* profile;
    switch (charger) {
        case Charger::WLS: profile = &kWls; break;
        case Charger::PPS: profile = screenOn ? &kPpsOn : &kPpsOff; break;
        case Charger::UFCS: profile = screenOn ? &kUfcsOn : &kUfcsOff; break;
        default: profile = screenOn ? &kPdOn : &kPdOff; break;
    }

    int target = kMaxCurrentMa;
    for (const auto& step : *profile) {
        if (temp < step.temp) break;
        target = step.current;
    }

    int current = -1;
    if (readInt(kScenarioFcc, &current) && current == target) return;

    ALOGD("Current temp: %d, limit charging to %dmA, last charging limit %dmA, charger: %s, "
          "screen: %s",
          temp, target, current, toString(charger), screenOn ? "on" : "off");
    writeInt(kScenarioFcc, target);
}

// Prefers the skin sensor closest to the charging coil/port, falling back to the NTC.
bool ChargingControl::readChargerTemp(Charger charger, int* temp) {
    const bool wls = charger == Charger::WLS;
    return (readThermalZone(wls ? "shell_back" : "shell_front", temp) && *temp > 0) ||
           readThermalZone(wls ? "wls_ntc" : "battery", temp);
}

bool ChargingControl::readThermalZone(const std::string& type, int* temp) {
    auto it = mThermalZones.find(type);
    if (it == mThermalZones.end()) {
        it = mThermalZones.emplace(type, findThermalZone(type)).first;
        if (it->second.empty()) ALOGW("Thermal zone %s not found", type.c_str());
    }
    return !it->second.empty() && readInt(it->second, temp);
}

bool ChargingControl::isScreenOn() {
    int state;
    if (mPanelPath && readInt(mPanelPath, &state)) return state != kPanelPowerOff;

    mPanelPath = nullptr;
    for (const char* path : kPanelPowerStatePaths) {
        if (readInt(path, &state)) {
            mPanelPath = path;
            return state != kPanelPowerOff;
        }
    }
    return true;  // Assume on if the panel state is unknown.
}
