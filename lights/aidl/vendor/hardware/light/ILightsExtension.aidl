package vendor.hardware.light;

import vendor.hardware.light.HwExtLight;
import vendor.hardware.light.ILightsExtensionStateListener;
import vendor.hardware.light.IGlyphTouchCallback;
import vendor.hardware.light.LightBatteryState;
import vendor.hardware.light.LightExclamationState;
import vendor.hardware.light.LightMusicState;
import vendor.hardware.light.LightRearCamState;
import vendor.hardware.light.LightSettingState;

@VintfStability
interface ILightsExtension {
    void setLightExtensionState(int id, long state, int brightness);
    void setLightFrame(int id, boolean enable, in int[] frame, int brightness);
    void setLightMusicState(int id, in LightMusicState state);
    void setLightBatteryState(int id, in LightBatteryState state);
    void setLightRearCameraState(int id, in LightRearCamState state);
    void setLightExclamationState(int id, in LightExclamationState state);
    void setLightSettingState(int id, in LightSettingState state);
    void registerStateListener(in ILightsExtensionStateListener listener);
    void unregisterStateListener(in ILightsExtensionStateListener listener);
    void registerTouchCallback(in IGlyphTouchCallback callback);
    void unregisterTouchCallback(in IGlyphTouchCallback callback);
    int getTempCsvBuildID(in String str);
    HwExtLight[] getLights();
}
