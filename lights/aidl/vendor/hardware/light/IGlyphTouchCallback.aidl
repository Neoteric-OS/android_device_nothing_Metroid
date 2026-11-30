package vendor.hardware.light;

@VintfStability
interface IGlyphTouchCallback {
    void onTouchKey(int keyCode, boolean pressed);
}