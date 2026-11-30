package vendor.hardware.light;

@VintfStability
interface ILightsExtensionStateListener {
    void onStateChange(int state, int param);
}
